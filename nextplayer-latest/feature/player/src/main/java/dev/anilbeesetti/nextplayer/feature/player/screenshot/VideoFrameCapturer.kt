package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.frame.FrameExtractor
import dev.anilbeesetti.nextplayer.core.common.Logger
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Extracts a full-native-resolution video frame via Media3 [FrameExtractor] and saves it into
 * `Pictures/NextPlayer` with zero scaling and lossless encoding (or Ultra HDR Gainmap JPEG on
 * Android 14+ when selected for HDR content).
 */
@OptIn(UnstableApi::class)
class VideoFrameCapturer(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
) {
    suspend fun captureAndSave(
        mediaItem: MediaItem,
        positionMs: Long,
        title: String,
        isHdr: Boolean,
        sourceColorTransfer: Int = Format.NO_VALUE,
        hdrStaticInfo: ByteArray? = null,
        requestedFormat: ScreenshotFormat,
        dv7Fallback: Boolean,
    ): FrameCaptureResult = withContext(Dispatchers.IO) {
        val effectiveFormat = resolveEffectiveFormat(
            isHdr = isHdr,
            requestedFormat = requestedFormat,
        )
        val uri = mediaItem.localConfiguration?.uri
            ?: return@withContext FrameCaptureResult(
                success = false,
                errorMessage = "Missing video URI",
            )
        val cleanMediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(mediaItem.mediaId)
            .build()

        val extraction = extractWithFallback(
            mediaItem = cleanMediaItem,
            positionMs = positionMs.coerceAtLeast(minimumValue = 0L),
            isHdr = isHdr,
            dv7Fallback = dv7Fallback,
        ) ?: return@withContext FrameCaptureResult(
            success = false,
            errorMessage = "Could not extract video frame",
        )

        val (extractedBitmap, extractedHdrBuffer) = extraction
        val sourcePeakNits = HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = hdrStaticInfo)
        val finalBitmap: Bitmap
        val finalFormat: ScreenshotFormat
        try {
            val converted = convertExtractedBitmap(
                extractedBitmap = extractedBitmap,
                extractedHdrBuffer = extractedHdrBuffer,
                effectiveFormat = effectiveFormat,
                sourcePeakNits = sourcePeakNits,
            )
            finalBitmap = converted.first
            finalFormat = converted.second
        } catch (e: Exception) {
            if (!extractedBitmap.isRecycled) extractedBitmap.recycle()
            Logger.logError(
                tag = TAG,
                message = "HDR color conversion failed: ${e.message}",
            )
            return@withContext FrameCaptureResult(
                success = false,
                errorMessage = e.message ?: "HDR color conversion failed",
            )
        }
        if (finalBitmap !== extractedBitmap && !extractedBitmap.isRecycled) {
            extractedBitmap.recycle()
        }

        try {
            val isUltraHdrJpeg = finalFormat == ScreenshotFormat.ULTRA_HDR &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                finalBitmap.hasGainmap()
            val extension = if (isUltraHdrJpeg) "jpg" else "png"
            val mimeType = if (isUltraHdrJpeg) "image/jpeg" else "image/png"
            val fileName = buildScreenshotFileName(
                title = title,
                positionMs = positionMs,
                extension = extension,
            )
            val saved = saveToPictures(
                fileName = fileName,
                mimeType = mimeType,
            ) { outputStream ->
                writeBitmap(
                    bitmap = finalBitmap,
                    format = finalFormat,
                    sourceColorTransfer = sourceColorTransfer,
                    isUltraHdrJpeg = isUltraHdrJpeg,
                    output = outputStream,
                )
            }
            if (!saved) {
                return@withContext FrameCaptureResult(
                    success = false,
                    errorMessage = "Failed to save image to gallery",
                )
            }
            val label = buildFormatLabel(
                width = finalBitmap.width,
                height = finalBitmap.height,
                format = finalFormat,
                isHdrSource = isHdr,
                sourceColorTransfer = sourceColorTransfer,
                isUltraHdrJpeg = isUltraHdrJpeg,
                bitmap = finalBitmap,
            )
            FrameCaptureResult(
                success = true,
                fileName = fileName,
                width = finalBitmap.width,
                height = finalBitmap.height,
                formatLabel = label,
            )
        } catch (e: Exception) {
            Logger.logError(
                tag = TAG,
                message = "Screenshot save failed: ${e.message}",
            )
            FrameCaptureResult(
                success = false,
                errorMessage = e.message ?: "Failed to save screenshot",
            )
        } finally {
            if (!finalBitmap.isRecycled) {
                finalBitmap.recycle()
            }
        }
    }

    private fun convertExtractedBitmap(
        extractedBitmap: Bitmap,
        extractedHdrBuffer: Boolean,
        effectiveFormat: ScreenshotFormat,
        sourcePeakNits: Float,
    ): Pair<Bitmap, ScreenshotFormat> {
        if (!extractedHdrBuffer || !isHighBitDepthBitmap(extractedBitmap)) {
            return extractedBitmap to ScreenshotFormat.LOSSLESS_SDR_PNG
        }
        return when (effectiveFormat) {
            ScreenshotFormat.LOSSLESS_HDR_PNG ->
                extractedBitmap to ScreenshotFormat.LOSSLESS_HDR_PNG

            ScreenshotFormat.ULTRA_HDR -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val ultraHdr = HdrColorPipeline.createCinemaUltraHdrBitmap(
                        hdrBitmap = extractedBitmap,
                        sourcePeakNits = sourcePeakNits,
                    )
                    if (ultraHdr != null) {
                        ultraHdr to ScreenshotFormat.ULTRA_HDR
                    } else {
                        extractedBitmap to ScreenshotFormat.LOSSLESS_HDR_PNG
                    }
                } else {
                    extractedBitmap to ScreenshotFormat.LOSSLESS_SDR_PNG
                }
            }

            ScreenshotFormat.LOSSLESS_SDR_PNG -> {
                val sdr = HdrColorPipeline.createCinemaSdrBitmap(
                    hdrBitmap = extractedBitmap,
                    sourcePeakNits = sourcePeakNits,
                )
                if (sdr != null) {
                    sdr to ScreenshotFormat.LOSSLESS_SDR_PNG
                } else {
                    extractedBitmap to ScreenshotFormat.LOSSLESS_SDR_PNG
                }
            }
        }
    }

    private fun resolveEffectiveFormat(
        isHdr: Boolean,
        requestedFormat: ScreenshotFormat,
    ): ScreenshotFormat {
        if (!isHdr || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return ScreenshotFormat.LOSSLESS_SDR_PNG
        }
        return requestedFormat
    }

    private fun extractWithFallback(
        mediaItem: MediaItem,
        positionMs: Long,
        isHdr: Boolean,
        dv7Fallback: Boolean,
    ): Pair<Bitmap, Boolean>? {
        val hwSelector = buildCodecSelector(
            preferSoftware = false,
            dv7Fallback = dv7Fallback,
        )
        val swSelector = buildCodecSelector(
            preferSoftware = true,
            dv7Fallback = dv7Fallback,
        )

        // For HDR on API 34+, extract the exact 10-bit/16-bit optical HLG frame once and run our
        // own BT.2390 / PQ / Ultra HDR color pipeline instead of Media3's experimental shaders.
        val wantHdrBuffer = isHdr &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        if (wantHdrBuffer) {
            tryExtractFrame(
                mediaItem = mediaItem,
                positionMs = positionMs,
                extractHdrFrames = true,
                codecSelector = hwSelector,
            )?.let { return it to true }
        }

        // Fallback to Media3 SDR hardware extraction (or primary path for SDR sources).
        tryExtractFrame(
            mediaItem = mediaItem,
            positionMs = positionMs,
            extractHdrFrames = false,
            codecSelector = hwSelector,
        )?.let { return it to false }

        // Final fallback: software decoder selector for exotic codecs.
        tryExtractFrame(
            mediaItem = mediaItem,
            positionMs = positionMs,
            extractHdrFrames = false,
            codecSelector = swSelector,
        )?.let { return it to false }

        return null
    }

    private fun tryExtractFrame(
        mediaItem: MediaItem,
        positionMs: Long,
        extractHdrFrames: Boolean,
        codecSelector: MediaCodecSelector,
    ): Bitmap? = runCatching {
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(dataSourceFactory)
        val builder = FrameExtractor.Builder(
            context,
            mediaItem,
        )
            .setMediaSourceFactory(mediaSourceFactory)
            .setSeekParameters(SeekParameters.EXACT)
            .setMediaCodecSelector(codecSelector)

        if (extractHdrFrames && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            builder.setExtractHdrFrames(true)
        }

        builder.build().use { extractor ->
            extractor.getFrame(positionMs)
                .get(
                    EXTRACTION_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS,
                )
                .bitmap
        }
    }.onFailure { error ->
        Logger.logError(
            tag = TAG,
            message = "Frame extraction attempt (hdr=$extractHdrFrames) failed: ${error.message}",
        )
    }.getOrNull()

    private fun buildCodecSelector(
        preferSoftware: Boolean,
        dv7Fallback: Boolean,
    ): MediaCodecSelector {
        val base = if (preferSoftware) {
            MediaCodecSelector.PREFER_SOFTWARE
        } else {
            MediaCodecSelector.DEFAULT
        }
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            if (MimeTypes.VIDEO_DOLBY_VISION == mimeType) {
                if (dv7Fallback) {
                    MediaCodecUtil.getDecoderInfos(
                        MimeTypes.VIDEO_H265,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    )
                } else {
                    base.getDecoderInfos(
                        mimeType,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    ).ifEmpty {
                        MediaCodecUtil.getDecoderInfos(
                            MimeTypes.VIDEO_H265,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder,
                        )
                    }
                }
            } else {
                base.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
            }
        }
    }

    private fun writeBitmap(
        bitmap: Bitmap,
        format: ScreenshotFormat,
        sourceColorTransfer: Int,
        isUltraHdrJpeg: Boolean,
        output: OutputStream,
    ): Boolean = BufferedOutputStream(
        output,
        65_536,
    ).use { buffered ->
        when {
            isUltraHdrJpeg -> bitmap.compress(
                Bitmap.CompressFormat.JPEG,
                100,
                buffered,
            )

            format == ScreenshotFormat.LOSSLESS_HDR_PNG ->
                LosslessPngEncoder.encodeHdrBitmapToPng16(
                    bitmap = bitmap,
                    sourceColorTransfer = sourceColorTransfer,
                    output = buffered,
                )

            else -> bitmap.compress(
                Bitmap.CompressFormat.PNG,
                100,
                buffered,
            )
        }
    }

    private fun saveToPictures(
        fileName: String,
        mimeType: String,
        write: (OutputStream) -> Boolean,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    fileName,
                )
                put(
                    MediaStore.Images.Media.MIME_TYPE,
                    mimeType,
                )
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/$SCREENSHOT_FOLDER",
                )
                put(
                    MediaStore.Images.Media.IS_PENDING,
                    1,
                )
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
            ) ?: return false

            var written = false
            try {
                written = resolver.openOutputStream(uri)?.use(write) == true
                if (written) {
                    values.clear()
                    values.put(
                        MediaStore.Images.Media.IS_PENDING,
                        0,
                    )
                    resolver.update(
                        uri,
                        values,
                        null,
                        null,
                    )
                }
            } finally {
                if (!written) {
                    resolver.delete(
                        uri,
                        null,
                        null,
                    )
                }
            }
            return written
        }

        @Suppress("DEPRECATION")
        val picturesDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES,
        )
        val targetDir = File(
            picturesDir,
            SCREENSHOT_FOLDER,
        )
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val file = File(
            targetDir,
            fileName,
        )
        val written = FileOutputStream(file).use(write)
        if (written) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
                null,
            )
        } else {
            file.delete()
        }
        return written
    }

    private fun buildFormatLabel(
        width: Int,
        height: Int,
        format: ScreenshotFormat,
        isHdrSource: Boolean,
        sourceColorTransfer: Int,
        isUltraHdrJpeg: Boolean,
        bitmap: Bitmap,
    ): String {
        val modeLabel = when {
            isUltraHdrJpeg -> "Ultra HDR"
            format == ScreenshotFormat.LOSSLESS_HDR_PNG &&
                isHighBitDepthBitmap(bitmap) -> {
                if (sourceColorTransfer != C.COLOR_TRANSFER_HLG) {
                    "16-bit HDR10 PQ PNG"
                } else {
                    "16-bit HLG PNG"
                }
            }

            isHdrSource -> "SDR PNG (BT.2390)"
            else -> "Lossless PNG"
        }
        return "${width}x$height · $modeLabel"
    }

    private fun isHighBitDepthBitmap(bitmap: Bitmap): Boolean {
        val isF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.RGBA_F16
        val is1010102 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            bitmap.config == Bitmap.Config.RGBA_1010102
        return isF16 || is1010102
    }

    companion object {
        private const val TAG = "VideoFrameCapturer"
        private const val SCREENSHOT_FOLDER = "NextPlayer"
        private const val EXTRACTION_TIMEOUT_SECONDS = 15L
        private const val MAX_TITLE_LENGTH = 64
        private val VIDEO_EXTENSIONS = setOf(
            "mkv",
            "mp4",
            "m4v",
            "mov",
            "avi",
            "webm",
            "ts",
            "m2ts",
            "flv",
            "wmv",
            "mpg",
            "mpeg",
            "3gp",
        )

        internal fun buildScreenshotFileName(
            title: String,
            positionMs: Long,
            extension: String,
        ): String {
            val trimmedTitle = title.trim()
            val lastExt = trimmedTitle.substringAfterLast(
                delimiter = '.',
                missingDelimiterValue = "",
            ).lowercase()
            val withoutExt = if (lastExt in VIDEO_EXTENSIONS) {
                trimmedTitle.substringBeforeLast('.')
            } else {
                trimmedTitle
            }
            val baseName = withoutExt
                .replace(
                    Regex("[\\\\/:*?\"<>|\\s]+"),
                    "_",
                )
                .trim('_')
                .take(MAX_TITLE_LENGTH)
                .ifBlank { "NextPlayer" }
            val timestamp = FrameStepperMath
                .formatFrameTimestamp(positionUs = positionMs.coerceAtLeast(0L) * 1_000L)
                .replace(
                    ':',
                    '-',
                )
                .replace(
                    '.',
                    '-',
                )
            return "${baseName}_$timestamp.$extension"
        }
    }
}

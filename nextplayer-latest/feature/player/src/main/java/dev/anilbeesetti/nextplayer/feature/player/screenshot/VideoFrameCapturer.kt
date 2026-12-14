package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.frame.FrameExtractor
import dev.anilbeesetti.nextplayer.core.common.Logger
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Extracts a full-native-resolution video frame via Media3 [FrameExtractor], applies cinema-grade
 * BT.2390 SDR tone-mapping when the source is HDR, and saves a lossless 8-bit RGB PNG with
 * configurable DEFLATE compression (0-9) into `Pictures/NextPlayer`.
 *
 * When Frame Navigation mode is active ([setKeepWarm]), the winning [FrameExtractor] is kept warm
 * between consecutive captures on the same video so Media3 reuses the parsed MKV/MP4 seek index
 * and decoder instead of re-opening the stream and decoding frame 0 on every shot.
 */
@OptIn(UnstableApi::class)
class VideoFrameCapturer(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
) {
    private val captureMutex = Mutex()
    private val warmLock = Any()

    @Volatile
    private var keepExtractorWarm: Boolean = false
    private var warmHandle: WarmExtractorHandle? = null

    fun setKeepWarm(keepWarm: Boolean) {
        val toClose = synchronized(warmLock) {
            keepExtractorWarm = keepWarm
            if (!keepWarm) {
                warmHandle.also { warmHandle = null }
            } else {
                null
            }
        }
        toClose?.extractor?.close()
    }

    fun clearWarmCache() {
        val toClose = synchronized(warmLock) {
            warmHandle.also { warmHandle = null }
        }
        toClose?.extractor?.close()
    }

    fun release() {
        setKeepWarm(keepWarm = false)
    }

    suspend fun captureAndSave(
        mediaItem: MediaItem,
        positionMs: Long,
        title: String,
        isHdr: Boolean,
        hdrStaticInfo: ByteArray? = null,
        pngCompressionLevel: Int = PlayerPreferences.DEFAULT_SCREENSHOT_PNG_COMPRESSION,
        dv7Fallback: Boolean,
        sampleMimeType: String? = null,
        codecs: String? = null,
    ): FrameCaptureResult = withContext(Dispatchers.IO) {
        val clampedCompression = pngCompressionLevel.coerceIn(
            minimumValue = PlayerPreferences.MIN_SCREENSHOT_PNG_COMPRESSION,
            maximumValue = PlayerPreferences.MAX_SCREENSHOT_PNG_COMPRESSION,
        )
        val uri = mediaItem.localConfiguration?.uri
            ?: return@withContext FrameCaptureResult(
                success = false,
                errorMessage = "Missing video URI",
            )
        val cleanMediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(mediaItem.mediaId)
            .setMimeType(mediaItem.localConfiguration?.mimeType)
            .build()

        val extractionOutcome = captureMutex.withLock {
            extractWithFallback(
                mediaItem = cleanMediaItem,
                uriString = uri.toString(),
                positionMs = positionMs.coerceAtLeast(minimumValue = 0L),
                isHdr = isHdr,
                dv7Fallback = dv7Fallback,
                sampleMimeType = sampleMimeType,
                codecs = codecs,
            )
        }

        val extracted = extractionOutcome.extracted
            ?: return@withContext FrameCaptureResult(
                success = false,
                errorMessage = extractionOutcome.errorMessage ?: "Could not extract video frame",
            )

        val extractedBitmap = extracted.bitmap
        val ownedByWarmCache = extracted.ownedByWarmCache
        val sourcePeakNits = HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = hdrStaticInfo)
        val sdrBitmap: Bitmap
        try {
            sdrBitmap = if (extracted.isHdrBuffer && isHighBitDepthBitmap(extractedBitmap)) {
                HdrColorPipeline.createCinemaSdrBitmap(
                    hdrBitmap = extractedBitmap,
                    sourcePeakNits = sourcePeakNits,
                ) ?: extractedBitmap
            } else {
                extractedBitmap
            }
        } catch (e: Exception) {
            if (!ownedByWarmCache && !extractedBitmap.isRecycled) {
                extractedBitmap.recycle()
            }
            Logger.logError(
                tag = TAG,
                message = "HDR tone-mapping failed: ${e.message}",
            )
            return@withContext FrameCaptureResult(
                success = false,
                errorMessage = e.message ?: "HDR tone-mapping failed",
            )
        }
        if (!ownedByWarmCache && sdrBitmap !== extractedBitmap && !extractedBitmap.isRecycled) {
            extractedBitmap.recycle()
        }

        try {
            val fileName = buildScreenshotFileName(
                title = title,
                positionMs = positionMs,
                extension = "png",
            )
            val saved = saveToPictures(
                fileName = fileName,
                mimeType = "image/png",
            ) { outputStream ->
                BufferedOutputStream(
                    outputStream,
                    65_536,
                ).use { buffered ->
                    LosslessPngEncoder.encodeSdrBitmapToRgb8Png(
                        bitmap = sdrBitmap,
                        compressionLevel = clampedCompression,
                        output = buffered,
                    )
                }
            }
            if (!saved) {
                return@withContext FrameCaptureResult(
                    success = false,
                    errorMessage = "Failed to save image to gallery",
                )
            }
            val label = "${sdrBitmap.width}x${sdrBitmap.height} · PNG (L$clampedCompression)"
            FrameCaptureResult(
                success = true,
                fileName = fileName,
                width = sdrBitmap.width,
                height = sdrBitmap.height,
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
            val canRecycleSdr = !ownedByWarmCache || sdrBitmap !== extractedBitmap
            if (canRecycleSdr && !sdrBitmap.isRecycled) {
                sdrBitmap.recycle()
            }
        }
    }

    private fun extractWithFallback(
        mediaItem: MediaItem,
        uriString: String,
        positionMs: Long,
        isHdr: Boolean,
        dv7Fallback: Boolean,
        sampleMimeType: String?,
        codecs: String?,
    ): ExtractionOutcome {
        val supportsHdrExtraction = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val basePlan = buildExtractionPlan(
            isHdr = isHdr,
            dv7Fallback = dv7Fallback,
            sampleMimeType = sampleMimeType,
            codecs = codecs,
            supportsHdrExtraction = supportsHdrExtraction,
        )

        val cachedHandle = checkoutWarmHandle(
            mediaId = mediaItem.mediaId,
            uriString = uriString,
        )
        val reusableHandle = if (cachedHandle != null && cachedHandle.key.attempt in basePlan) {
            cachedHandle
        } else {
            cachedHandle?.extractor?.close()
            null
        }
        val attempts = if (reusableHandle != null) {
            listOf(reusableHandle.key.attempt) +
                basePlan.filterNot { it == reusableHandle.key.attempt }
        } else {
            basePlan
        }

        var lastError: Throwable? = null
        var timeoutsSeen = 0

        for (attempt in attempts) {
            val reusedExtractor = if (reusableHandle?.key?.attempt == attempt) {
                reusableHandle.extractor
            } else {
                null
            }
            val result = tryExtractFrame(
                mediaItem = mediaItem,
                uriString = uriString,
                positionMs = positionMs,
                attempt = attempt,
                reusedExtractor = reusedExtractor,
            )
            if (result.extracted != null) {
                return result
            }

            val error = result.error
            if (error != null) {
                lastError = error
                if (isImmediateAbortError(throwable = error)) {
                    break
                }
                if (unwrapExecutionException(throwable = error) is TimeoutException) {
                    timeoutsSeen++
                    if (timeoutsSeen >= MAX_TIMEOUT_RETRIES) {
                        break
                    }
                }
            }
        }

        return ExtractionOutcome(
            extracted = null,
            error = lastError,
            errorMessage = formatExtractionError(throwable = lastError),
        )
    }

    private fun tryExtractFrame(
        mediaItem: MediaItem,
        uriString: String,
        positionMs: Long,
        attempt: ExtractionAttempt,
        reusedExtractor: FrameExtractor?,
    ): ExtractionOutcome {
        val extractor = reusedExtractor ?: buildFrameExtractor(
            mediaItem = mediaItem,
            attempt = attempt,
        )
        val future = extractor.getFrame(positionMs)
        return try {
            val bitmap = future.get(
                EXTRACTION_TIMEOUT_SECONDS,
                TimeUnit.SECONDS,
            ).bitmap
            if (bitmap.isRecycled) {
                extractor.close()
                throw IllegalStateException("Extracted bitmap was recycled")
            }
            val key = WarmExtractorKey(
                mediaId = mediaItem.mediaId,
                uriString = uriString,
                attempt = attempt,
            )
            val keptWarm = checkinOrCloseWarmHandle(
                key = key,
                extractor = extractor,
            )
            ExtractionOutcome(
                extracted = ExtractedFrame(
                    bitmap = bitmap,
                    isHdrBuffer = attempt.extractHdrFrames,
                    ownedByWarmCache = keptWarm,
                ),
            )
        } catch (error: Throwable) {
            future.cancel(true)
            extractor.close()
            Logger.logError(
                tag = TAG,
                message = "Frame extraction attempt ($attempt) failed: " +
                    formatExtractionError(throwable = error),
            )
            ExtractionOutcome(
                extracted = null,
                error = error,
                errorMessage = formatExtractionError(throwable = error),
            )
        }
    }

    private fun buildFrameExtractor(
        mediaItem: MediaItem,
        attempt: ExtractionAttempt,
    ): FrameExtractor {
        val mediaSourceFactory = if (attempt.rewriteDolbyVisionToBaseLayer) {
            DefaultMediaSourceFactory(
                context,
                DolbyVisionBaseLayerExtractorsFactory(),
            ).setDataSourceFactory(dataSourceFactory)
        } else {
            DefaultMediaSourceFactory(context)
                .setDataSourceFactory(dataSourceFactory)
        }
        val codecSelector = if (attempt.preferSoftwareDecoder) {
            MediaCodecSelector.PREFER_SOFTWARE
        } else {
            MediaCodecSelector.DEFAULT
        }
        val builder = FrameExtractor.Builder(
            context,
            mediaItem,
        )
            .setMediaSourceFactory(mediaSourceFactory)
            .setSeekParameters(SeekParameters.EXACT)
            .setMediaCodecSelector(codecSelector)

        if (attempt.extractHdrFrames &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            builder.setExtractHdrFrames(true)
        }
        return builder.build()
    }

    private fun checkoutWarmHandle(
        mediaId: String,
        uriString: String,
    ): WarmExtractorHandle? {
        var staleHandle: WarmExtractorHandle? = null
        val matchingHandle = synchronized(warmLock) {
            val current = warmHandle
            warmHandle = null
            if (current != null &&
                current.key.mediaId == mediaId &&
                current.key.uriString == uriString
            ) {
                current
            } else {
                staleHandle = current
                null
            }
        }
        staleHandle?.extractor?.close()
        return matchingHandle
    }

    private fun checkinOrCloseWarmHandle(
        key: WarmExtractorKey,
        extractor: FrameExtractor,
    ): Boolean {
        var replacedHandle: WarmExtractorHandle? = null
        val keptWarm = synchronized(warmLock) {
            if (keepExtractorWarm) {
                replacedHandle = warmHandle
                warmHandle = WarmExtractorHandle(
                    key = key,
                    extractor = extractor,
                )
                true
            } else {
                false
            }
        }
        replacedHandle?.extractor?.close()
        if (!keptWarm) {
            extractor.close()
        }
        return keptWarm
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

    private fun isHighBitDepthBitmap(bitmap: Bitmap): Boolean {
        val isF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.RGBA_F16
        val is1010102 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            bitmap.config == Bitmap.Config.RGBA_1010102
        return isF16 || is1010102
    }

    internal data class ExtractionAttempt(
        val extractHdrFrames: Boolean,
        val rewriteDolbyVisionToBaseLayer: Boolean,
        val preferSoftwareDecoder: Boolean,
    )

    private data class WarmExtractorKey(
        val mediaId: String,
        val uriString: String,
        val attempt: ExtractionAttempt,
    )

    private class WarmExtractorHandle(
        val key: WarmExtractorKey,
        val extractor: FrameExtractor,
    )

    private class ExtractedFrame(
        val bitmap: Bitmap,
        val isHdrBuffer: Boolean,
        val ownedByWarmCache: Boolean,
    )

    private class ExtractionOutcome(
        val extracted: ExtractedFrame?,
        val error: Throwable? = null,
        val errorMessage: String? = null,
    )

    companion object {
        private const val TAG = "VideoFrameCapturer"
        private const val SCREENSHOT_FOLDER = "NextPlayer"
        private const val EXTRACTION_TIMEOUT_SECONDS = 30L
        private const val MAX_TIMEOUT_RETRIES = 2
        private const val MAX_ERROR_MESSAGE_LENGTH = 160
        private const val MAX_TITLE_LENGTH = 64
        private const val PLAYBACK_ERROR_IO_MIN = 2000
        private const val PLAYBACK_ERROR_IO_MAX = 2999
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

        internal fun buildExtractionPlan(
            isHdr: Boolean,
            dv7Fallback: Boolean,
            sampleMimeType: String?,
            codecs: String?,
            supportsHdrExtraction: Boolean,
        ): List<ExtractionAttempt> {
            val wantHdr = isHdr && supportsHdrExtraction
            val isDolbyVision = sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
            val isProfile5 = isDolbyVision &&
                DolbyVisionBaseLayerExtractorsFactory.isDolbyVisionProfile5(codecs = codecs)
            val mightBeDolbyVision = isDolbyVision || sampleMimeType.isNullOrBlank()

            if (isProfile5) {
                return buildList {
                    if (wantHdr) {
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = false,
                                preferSoftwareDecoder = false,
                            ),
                        )
                    }
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = false,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = false,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = false,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = true,
                        ),
                    )
                }
            }

            if (mightBeDolbyVision) {
                val preferBaseLayerFirst = dv7Fallback || sampleMimeType.isNullOrBlank()
                return buildList {
                    if (wantHdr) {
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = preferBaseLayerFirst,
                                preferSoftwareDecoder = false,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = !preferBaseLayerFirst,
                                preferSoftwareDecoder = false,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = true,
                                preferSoftwareDecoder = true,
                            ),
                        )
                    }
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = false,
                            rewriteDolbyVisionToBaseLayer = preferBaseLayerFirst,
                            preferSoftwareDecoder = false,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = false,
                            rewriteDolbyVisionToBaseLayer = !preferBaseLayerFirst,
                            preferSoftwareDecoder = false,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = false,
                            rewriteDolbyVisionToBaseLayer = true,
                            preferSoftwareDecoder = true,
                        ),
                    )
                }
            }

            return buildList {
                if (wantHdr) {
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = true,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = false,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = true,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = true,
                        ),
                    )
                }
                add(
                    ExtractionAttempt(
                        extractHdrFrames = false,
                        rewriteDolbyVisionToBaseLayer = false,
                        preferSoftwareDecoder = false,
                    ),
                )
                add(
                    ExtractionAttempt(
                        extractHdrFrames = false,
                        rewriteDolbyVisionToBaseLayer = false,
                        preferSoftwareDecoder = true,
                    ),
                )
            }
        }

        internal fun unwrapExecutionException(throwable: Throwable): Throwable {
            var current: Throwable = throwable
            while (current is ExecutionException && current.cause != null) {
                current = current.cause!!
            }
            return current
        }

        internal fun isImmediateAbortError(throwable: Throwable): Boolean {
            val unwrapped = unwrapExecutionException(throwable = throwable)
            if (unwrapped is InterruptedException) {
                return true
            }
            if (unwrapped is PlaybackException) {
                return unwrapped.errorCode in PLAYBACK_ERROR_IO_MIN..PLAYBACK_ERROR_IO_MAX
            }
            return false
        }

        internal fun formatExtractionError(throwable: Throwable?): String {
            if (throwable == null) return "Could not extract video frame"
            val unwrapped = unwrapExecutionException(throwable = throwable)
            val message = when (unwrapped) {
                is TimeoutException ->
                    "Timed out extracting frame (${EXTRACTION_TIMEOUT_SECONDS}s)"

                is PlaybackException -> {
                    val detail = unwrapped.cause?.message?.takeIf { it.isNotBlank() }
                        ?: unwrapped.message?.takeIf { it.isNotBlank() }
                    if (detail != null) {
                        "${unwrapped.errorCodeName}: $detail"
                    } else {
                        unwrapped.errorCodeName
                    }
                }

                else -> unwrapped.message?.takeIf { it.isNotBlank() }
                    ?: unwrapped.javaClass.simpleName
            }
            return message.take(MAX_ERROR_MESSAGE_LENGTH)
        }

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

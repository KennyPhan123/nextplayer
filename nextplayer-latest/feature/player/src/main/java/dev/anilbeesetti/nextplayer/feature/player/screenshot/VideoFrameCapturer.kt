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
import com.google.common.util.concurrent.ListenableFuture
import dev.anilbeesetti.nextplayer.core.common.Logger
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.feature.player.service.ChainedSeekHeadExtractorsFactory
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Extracts a full-native-resolution video frame via Media3 [FrameExtractor], applies cinema-grade
 * BT.2390 SDR tone-mapping when the source is HDR, and saves a lossless 8-bit RGB PNG with
 * configurable DEFLATE compression (0-9) into `Pictures/NextPlayer`.
 *
 * Each decode uses a fresh [FrameExtractor] that is closed immediately afterward to avoid Media3
 * hardware-decoder flush/effects reuse bugs (`b/350498258`). While Frame Navigation is open
 * ([setFrameCacheEnabled]), the last decoded [Bitmap] is kept in memory so repeated captures of
 * the same frame (for example comparing PNG compression levels 0 vs 9) skip decoding completely.
 */
@OptIn(UnstableApi::class)
class VideoFrameCapturer(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
) {
    private val captureMutex = Mutex()
    private val cacheLock = Any()

    @Volatile
    private var frameCacheEnabled: Boolean = false
    private var cachedFrame: CachedFrame? = null

    fun setFrameCacheEnabled(enabled: Boolean) {
        val toRecycle = synchronized(cacheLock) {
            frameCacheEnabled = enabled
            if (!enabled) {
                evictCachedFrameLocked()
            } else {
                null
            }
        }
        recycleSafely(bitmap = toRecycle)
    }

    fun clearFrameCache() {
        val toRecycle = synchronized(cacheLock) {
            evictCachedFrameLocked()
        }
        recycleSafely(bitmap = toRecycle)
    }

    fun release() {
        setFrameCacheEnabled(enabled = false)
    }

    suspend fun captureAndSave(
        mediaItem: MediaItem,
        positionMs: Long,
        title: String,
        isHdr: Boolean,
        hdrStaticInfo: ByteArray? = null,
        pngCompressionLevel: Int = PlayerPreferences.DEFAULT_SCREENSHOT_PNG_COMPRESSION,
        dv7Fallback: Boolean = true,
        sampleMimeType: String? = null,
        codecs: String? = null,
    ): FrameCaptureResult = withContext(Dispatchers.IO) {
        try {
            captureAndSaveInternal(
                mediaItem = mediaItem,
                positionMs = positionMs,
                title = title,
                isHdr = isHdr,
                hdrStaticInfo = hdrStaticInfo,
                pngCompressionLevel = pngCompressionLevel,
                dv7Fallback = dv7Fallback,
                sampleMimeType = sampleMimeType,
                codecs = codecs,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            val detail = formatExtractionError(throwable = error)
            Logger.logError(
                tag = TAG,
                message = "Unexpected screenshot capture error: $detail",
            )
            FrameCaptureResult(
                success = false,
                errorMessage = detail,
            )
        }
    }

    private suspend fun captureAndSaveInternal(
        mediaItem: MediaItem,
        positionMs: Long,
        title: String,
        isHdr: Boolean,
        hdrStaticInfo: ByteArray?,
        pngCompressionLevel: Int,
        dv7Fallback: Boolean,
        sampleMimeType: String?,
        codecs: String?,
    ): FrameCaptureResult {
        val clampedCompression = pngCompressionLevel.coerceIn(
            minimumValue = PlayerPreferences.MIN_SCREENSHOT_PNG_COMPRESSION,
            maximumValue = PlayerPreferences.MAX_SCREENSHOT_PNG_COMPRESSION,
        )
        val uri = mediaItem.localConfiguration?.uri
            ?: return FrameCaptureResult(
                success = false,
                errorMessage = "Missing video URI",
            )
        val safePositionMs = positionMs.coerceAtLeast(minimumValue = 0L)
        val uriString = uri.toString()
        val cleanMediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(mediaItem.mediaId)
            .setMimeType(mediaItem.localConfiguration?.mimeType)
            .build()

        return captureMutex.withLock {
            val extracted = getCachedFrame(
                mediaId = mediaItem.mediaId,
                uriString = uriString,
                positionMs = safePositionMs,
            ) ?: run {
                val outcome = extractWithFallback(
                    mediaItem = cleanMediaItem,
                    positionMs = safePositionMs,
                    isHdr = isHdr,
                    dv7Fallback = dv7Fallback,
                    sampleMimeType = sampleMimeType,
                    codecs = codecs,
                )
                val fresh = outcome.extracted ?: return@withLock FrameCaptureResult(
                    success = false,
                    errorMessage = outcome.errorMessage ?: "Could not extract video frame",
                )
                val cachedEntry = storeCachedFrameIfEnabled(
                    mediaId = mediaItem.mediaId,
                    uriString = uriString,
                    positionMs = safePositionMs,
                    bitmap = fresh.bitmap,
                    isHdrBuffer = fresh.isHdrBuffer,
                    transferEncoding = fresh.transferEncoding,
                )
                ExtractedFrame(
                    bitmap = fresh.bitmap,
                    isHdrBuffer = fresh.isHdrBuffer,
                    transferEncoding = fresh.transferEncoding,
                    cachedEntry = cachedEntry,
                )
            }

            encodeAndSave(
                extracted = extracted,
                positionMs = safePositionMs,
                title = title,
                hdrStaticInfo = hdrStaticInfo,
                compressionLevel = clampedCompression,
            )
        }
    }

    private fun encodeAndSave(
        extracted: ExtractedFrame,
        positionMs: Long,
        title: String,
        hdrStaticInfo: ByteArray?,
        compressionLevel: Int,
    ): FrameCaptureResult {
        val extractedBitmap = extracted.bitmap
        val transferEncoding = extracted.transferEncoding
        val sourcePeakNits = HdrColorPipeline.parseSourcePeakNits(
            hdrStaticInfo = hdrStaticInfo,
            maxCeilingNits = HdrColorPipeline.ceilingNitsFor(transferEncoding = transferEncoding),
        )
        val streamHdrToneMap = extracted.isHdrBuffer && isHighBitDepthBitmap(extractedBitmap)
        val width = extractedBitmap.width
        val height = extractedBitmap.height

        return try {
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
                    if (streamHdrToneMap) {
                        HdrColorPipeline.encodeHdrBitmapToSdrRgb8Png(
                            hdrBitmap = extractedBitmap,
                            sourcePeakNits = sourcePeakNits,
                            compressionLevel = compressionLevel,
                            output = buffered,
                            transferEncoding = transferEncoding,
                        ) || LosslessPngEncoder.encodeSdrBitmapToRgb8Png(
                            bitmap = extractedBitmap,
                            compressionLevel = compressionLevel,
                            output = buffered,
                        )
                    } else {
                        LosslessPngEncoder.encodeSdrBitmapToRgb8Png(
                            bitmap = extractedBitmap,
                            compressionLevel = compressionLevel,
                            output = buffered,
                        )
                    }
                }
            }
            if (!saved) {
                return FrameCaptureResult(
                    success = false,
                    errorMessage = "Failed to save image to gallery",
                )
            }
            val label = "${width}x$height · PNG (L$compressionLevel)"
            FrameCaptureResult(
                success = true,
                fileName = fileName,
                width = width,
                height = height,
                formatLabel = label,
            )
        } catch (error: Throwable) {
            val detail = formatExtractionError(throwable = error)
            Logger.logError(
                tag = TAG,
                message = "Screenshot save failed: $detail",
            )
            FrameCaptureResult(
                success = false,
                errorMessage = "Save: $detail",
            )
        } finally {
            releaseExtractedFrame(extracted = extracted)
        }
    }

    private suspend fun extractWithFallback(
        mediaItem: MediaItem,
        positionMs: Long,
        isHdr: Boolean,
        dv7Fallback: Boolean,
        sampleMimeType: String?,
        codecs: String?,
    ): ExtractionOutcome {
        val supportsHdrExtraction = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val attempts = buildExtractionPlan(
            isHdr = isHdr,
            dv7Fallback = dv7Fallback,
            sampleMimeType = sampleMimeType,
            codecs = codecs,
            supportsHdrExtraction = supportsHdrExtraction,
        )

        val attemptErrors = mutableListOf<String>()
        var lastError: Throwable? = null
        var timeoutsSeen = 0
        var ioErrorsSeen = 0

        for ((index, attempt) in attempts.withIndex()) {
            val result = tryExtractFrame(
                mediaItem = mediaItem,
                positionMs = positionMs,
                attempt = attempt,
            )
            if (result.extracted != null) {
                return result
            }

            val error = result.error
            if (error != null) {
                lastError = error
                val errText = formatExtractionError(throwable = error)
                attemptErrors += "${attempt.shortLabel}: $errText"

                val unwrapped = unwrapExecutionException(throwable = error)
                if (unwrapped is InterruptedException) {
                    break
                }
                if (unwrapped is TimeoutException) {
                    timeoutsSeen++
                    if (timeoutsSeen >= MAX_TIMEOUT_RETRIES) {
                        break
                    }
                }
                if (isIoPlaybackError(throwable = error)) {
                    ioErrorsSeen++
                    if (ioErrorsSeen >= MAX_IO_RETRIES) {
                        break
                    }
                    if (index < attempts.lastIndex) {
                        delay(timeMillis = IO_RETRY_DELAY_MS)
                    }
                }
            }
        }

        val combinedError = attemptErrors
            .distinct()
            .joinToString(separator = " | ")
            .take(MAX_ERROR_MESSAGE_LENGTH)
            .ifBlank { formatExtractionError(throwable = lastError) }

        return ExtractionOutcome(
            extracted = null,
            error = lastError,
            errorMessage = combinedError,
        )
    }

    private fun tryExtractFrame(
        mediaItem: MediaItem,
        positionMs: Long,
        attempt: ExtractionAttempt,
    ): ExtractionOutcome {
        var extractor: FrameExtractor? = null
        var future: ListenableFuture<FrameExtractor.Frame>? = null
        return try {
            val built = buildFrameExtractor(
                mediaItem = mediaItem,
                attempt = attempt,
            )
            extractor = built
            val activeFuture = built.getFrame(positionMs)
            future = activeFuture
            val bitmap = activeFuture.get(
                EXTRACTION_TIMEOUT_SECONDS,
                TimeUnit.SECONDS,
            ).bitmap
            if (bitmap.isRecycled) {
                throw IllegalStateException("Extracted bitmap was recycled")
            }
            val transferEncoding = if (attempt.extractHdrFrames && attempt.usePqPassthrough) {
                HdrTransferEncoding.PQ_10000_NITS
            } else {
                HdrTransferEncoding.HLG_1000_NITS
            }
            ExtractionOutcome(
                extracted = ExtractedFrame(
                    bitmap = bitmap,
                    isHdrBuffer = attempt.extractHdrFrames,
                    transferEncoding = transferEncoding,
                    cachedEntry = null,
                ),
            )
        } catch (error: Throwable) {
            future?.cancel(true)
            Logger.logError(
                tag = TAG,
                message = "Frame extraction attempt (${attempt.shortLabel}) failed: " +
                    formatExtractionError(throwable = error),
            )
            ExtractionOutcome(
                extracted = null,
                error = error,
                errorMessage = formatExtractionError(throwable = error),
            )
        } finally {
            runCatching { extractor?.close() }
        }
    }

    private fun buildFrameExtractor(
        mediaItem: MediaItem,
        attempt: ExtractionAttempt,
    ): FrameExtractor {
        val mediaSourceFactory = if (attempt.rewriteDolbyVisionToBaseLayer) {
            DefaultMediaSourceFactory(
                context,
                DolbyVisionBaseLayerExtractorsFactory(
                    delegate = ChainedSeekHeadExtractorsFactory(),
                ),
            ).setDataSourceFactory(dataSourceFactory)
        } else {
            DefaultMediaSourceFactory(
                context,
                ChainedSeekHeadExtractorsFactory(),
            ).setDataSourceFactory(dataSourceFactory)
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
            if (attempt.usePqPassthrough) {
                builder.setEffects(listOf(PqEncodingGlEffect))
            }
        }
        return builder.build()
    }

    private fun getCachedFrame(
        mediaId: String,
        uriString: String,
        positionMs: Long,
    ): ExtractedFrame? = synchronized(cacheLock) {
        val cached = cachedFrame ?: return@synchronized null
        if (!frameCacheEnabled || cached.bitmap.isRecycled) {
            cachedFrame = null
            cached.evicted = true
            return@synchronized null
        }
        if (cached.mediaId == mediaId &&
            cached.uriString == uriString &&
            cached.positionMs == positionMs
        ) {
            cached.activeUsers += 1
            ExtractedFrame(
                bitmap = cached.bitmap,
                isHdrBuffer = cached.isHdrBuffer,
                transferEncoding = cached.transferEncoding,
                cachedEntry = cached,
            )
        } else {
            null
        }
    }

    private fun storeCachedFrameIfEnabled(
        mediaId: String,
        uriString: String,
        positionMs: Long,
        bitmap: Bitmap,
        isHdrBuffer: Boolean,
        transferEncoding: HdrTransferEncoding,
    ): CachedFrame? {
        var bitmapToRecycle: Bitmap? = null
        val storedEntry = synchronized(cacheLock) {
            if (frameCacheEnabled && !bitmap.isRecycled) {
                val previous = cachedFrame
                if (previous != null && previous.bitmap !== bitmap) {
                    previous.evicted = true
                    if (previous.activeUsers == 0) {
                        bitmapToRecycle = previous.bitmap
                    }
                }
                val entry = CachedFrame(
                    mediaId = mediaId,
                    uriString = uriString,
                    positionMs = positionMs,
                    isHdrBuffer = isHdrBuffer,
                    transferEncoding = transferEncoding,
                    bitmap = bitmap,
                    activeUsers = 1,
                )
                cachedFrame = entry
                entry
            } else {
                null
            }
        }
        recycleSafely(bitmap = bitmapToRecycle)
        return storedEntry
    }

    private fun evictCachedFrameLocked(): Bitmap? {
        val existing = cachedFrame ?: return null
        cachedFrame = null
        existing.evicted = true
        return if (existing.activeUsers == 0) existing.bitmap else null
    }

    private fun releaseExtractedFrame(extracted: ExtractedFrame) {
        val cachedEntry = extracted.cachedEntry
        if (cachedEntry == null) {
            recycleSafely(bitmap = extracted.bitmap)
            return
        }
        val bitmapToRecycle = synchronized(cacheLock) {
            cachedEntry.activeUsers = (cachedEntry.activeUsers - 1).coerceAtLeast(minimumValue = 0)
            if (cachedEntry.evicted && cachedEntry.activeUsers == 0) {
                cachedEntry.bitmap
            } else {
                null
            }
        }
        recycleSafely(bitmap = bitmapToRecycle)
    }

    private fun recycleSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) {
            runCatching { bitmap.recycle() }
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
        val usePqPassthrough: Boolean = false,
    ) {
        val shortLabel: String
            get() {
                val dec = if (preferSoftwareDecoder) "SW" else "HW"
                val hdr = when {
                    extractHdrFrames && usePqPassthrough -> "PQ"
                    extractHdrFrames -> "HLG"
                    else -> "SDR"
                }
                val dv = if (rewriteDolbyVisionToBaseLayer) "BL" else "NAT"
                return "$dec-$hdr-$dv"
            }
    }

    private class CachedFrame(
        val mediaId: String,
        val uriString: String,
        val positionMs: Long,
        val isHdrBuffer: Boolean,
        val transferEncoding: HdrTransferEncoding,
        val bitmap: Bitmap,
        var activeUsers: Int = 0,
        var evicted: Boolean = false,
    )

    private class ExtractedFrame(
        val bitmap: Bitmap,
        val isHdrBuffer: Boolean,
        val transferEncoding: HdrTransferEncoding,
        val cachedEntry: CachedFrame?,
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
        private const val MAX_IO_RETRIES = 2
        private const val IO_RETRY_DELAY_MS = 250L
        private const val MAX_ERROR_MESSAGE_LENGTH = 260
        private const val MAX_SINGLE_ERROR_LENGTH = 110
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
                                usePqPassthrough = true,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = false,
                                preferSoftwareDecoder = false,
                                usePqPassthrough = false,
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
                                usePqPassthrough = true,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = preferBaseLayerFirst,
                                preferSoftwareDecoder = false,
                                usePqPassthrough = false,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = !preferBaseLayerFirst,
                                preferSoftwareDecoder = false,
                                usePqPassthrough = true,
                            ),
                        )
                        add(
                            ExtractionAttempt(
                                extractHdrFrames = true,
                                rewriteDolbyVisionToBaseLayer = true,
                                preferSoftwareDecoder = true,
                                usePqPassthrough = true,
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
                            usePqPassthrough = true,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = true,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = false,
                            usePqPassthrough = false,
                        ),
                    )
                    add(
                        ExtractionAttempt(
                            extractHdrFrames = true,
                            rewriteDolbyVisionToBaseLayer = false,
                            preferSoftwareDecoder = true,
                            usePqPassthrough = true,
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

        internal fun isIoPlaybackError(throwable: Throwable): Boolean {
            val unwrapped = unwrapExecutionException(throwable = throwable)
            return unwrapped is PlaybackException &&
                unwrapped.errorCode in PLAYBACK_ERROR_IO_MIN..PLAYBACK_ERROR_IO_MAX
        }

        internal fun formatExtractionError(throwable: Throwable?): String {
            if (throwable == null) return "Could not extract video frame"
            val unwrapped = unwrapExecutionException(throwable = throwable)
            val message = when (unwrapped) {
                is TimeoutException ->
                    "Timeout (${EXTRACTION_TIMEOUT_SECONDS}s)"

                is PlaybackException -> {
                    val rootCause = unwrapped.cause?.cause ?: unwrapped.cause
                    val detail = rootCause?.message?.takeIf { it.isNotBlank() }
                        ?: unwrapped.cause?.message?.takeIf { it.isNotBlank() }
                        ?: unwrapped.message?.takeIf { it.isNotBlank() }
                    if (detail != null) {
                        "${unwrapped.errorCodeName}: $detail"
                    } else {
                        unwrapped.errorCodeName
                    }
                }

                else -> unwrapped.message?.takeIf { it.isNotBlank() }
                    ?: unwrapped.javaClass.simpleName.ifBlank { "Error" }
            }
            return message.take(MAX_SINGLE_ERROR_LENGTH)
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

package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Cinema-grade HDR color conversion pipeline operating on Media3 FrameExtractor's BT.2020 HLG
 * optical frames (where linear 1.0 = 1000 nits).
 *
 * Fixes three known issues in Media3's built-in FrameExtractor shaders on PQ/HDR10 movies:
 * 1. Built-in Ultra HDR shader forgets to scale 1000-nit HDR to 203-nit SDR white (~5x too dark).
 * 2. Built-in SDR tone-mapper uses sdrMaxLuminance = 500 nits (~2.5x darker midtones than madVR).
 * 3. Built-in HDR output forces PQ Blu-ray sources into HLG instead of preserving native PQ.
 */
object HdrColorPipeline {
    const val HLG_MAX_NITS = 1000.0f
    const val PQ_MAX_NITS = 10000.0f
    const val SDR_REFERENCE_WHITE_NITS = 203.0f
    const val ULTRA_HDR_MAX_BOOST = HLG_MAX_NITS / SDR_REFERENCE_WHITE_NITS
    const val GAINMAP_EPSILON = 1.0f / 64.0f
    const val GAINMAP_SCALE_FACTOR = 4

    private const val HLG_A = 0.17883277
    private const val HLG_B = 0.28466892
    private const val HLG_C = 0.55991073

    private const val PQ_M1 = 2610.0 / 16384.0
    private const val PQ_M2 = (2523.0 / 4096.0) * 128.0
    private const val PQ_C1 = 3424.0 / 4096.0
    private const val PQ_C2 = (2413.0 / 4096.0) * 32.0
    private const val PQ_C3 = (2392.0 / 4096.0) * 32.0

    private const val SRGB_LUT_SIZE = 4096
    private const val TONE_MAP_LUT_SIZE = 4096
    private const val CTA861_STATIC_METADATA_SIZE = 25
    private const val CTA861_MAX_MASTERING_OFFSET = 17
    private const val CTA861_MAX_CLL_OFFSET = 21

    internal val hlg10BitToNitsLut: FloatArray = FloatArray(1024) { i ->
        hlgEotfToNits(hlg = i / 1023.0f)
    }

    internal val hlg10BitToPq16BitLut: IntArray = IntArray(1024) { i ->
        val nits = hlg10BitToNitsLut[i]
        val pq = pqOetfFromNits(nits = nits)
        (pq * 65_535.0f + 0.5f).toInt().coerceIn(
            minimumValue = 0,
            maximumValue = 65_535,
        )
    }

    private val linearToSrgbByteLut: IntArray = IntArray(SRGB_LUT_SIZE + 1) { i ->
        val linear = i / SRGB_LUT_SIZE.toDouble()
        val srgb = if (linear <= 0.0031308) {
            linear * 12.92
        } else {
            1.055 * linear.pow(1.0 / 2.4) - 0.055
        }
        (srgb * 255.0 + 0.5).toInt().coerceIn(
            minimumValue = 0,
            maximumValue = 255,
        )
    }

    /** Exact inverse of Media3's hlgOetfSingleChannel, returning optical linear nits [0..1000]. */
    fun hlgEotfToNits(hlg: Float): Float {
        val v = hlg.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        ).toDouble()
        val linear = if (v <= 0.5) {
            (v * v) / 3.0
        } else {
            (exp((v - HLG_C) / HLG_A) + HLG_B) / 12.0
        }
        return (linear * HLG_MAX_NITS).toFloat().coerceIn(
            minimumValue = 0f,
            maximumValue = HLG_MAX_NITS,
        )
    }

    /** Exact SMPTE ST.2084 PQ OETF mapping optical linear nits [0..10000] to PQ signal [0..1]. */
    fun pqOetfFromNits(nits: Float): Float {
        val y = (nits / PQ_MAX_NITS).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        ).toDouble()
        if (y <= 0.0) return 0f
        val ym1 = y.pow(PQ_M1)
        val num = PQ_C1 + PQ_C2 * ym1
        val den = 1.0 + PQ_C3 * ym1
        return (num / den).pow(PQ_M2).toFloat().coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
    }

    /** Exact SMPTE ST.2084 PQ EOTF mapping PQ signal [0..1] to optical linear nits [0..10000]. */
    fun pqEotfToNits(pq: Float): Float {
        val v = pq.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        ).toDouble()
        if (v <= 0.0) return 0f
        val vp = v.pow(1.0 / PQ_M2)
        val num = max(
            vp - PQ_C1,
            0.0,
        )
        val den = PQ_C2 - PQ_C3 * vp
        if (den <= 0.0) return PQ_MAX_NITS
        return ((num / den).pow(1.0 / PQ_M1) * PQ_MAX_NITS).toFloat().coerceIn(
            minimumValue = 0f,
            maximumValue = PQ_MAX_NITS,
        )
    }

    /**
     * Parses CTA-861.3 static HDR metadata (as emitted by Media3 MatroskaExtractor/Mp4Extractor)
     * to obtain content peak luminance for BT.2390 roll-off, capped to Media3's 1000-nit HLG range.
     */
    fun parseSourcePeakNits(hdrStaticInfo: ByteArray?): Float {
        if (hdrStaticInfo == null || hdrStaticInfo.size < CTA861_STATIC_METADATA_SIZE) {
            return HLG_MAX_NITS
        }
        val buf = ByteBuffer.wrap(hdrStaticInfo).order(ByteOrder.LITTLE_ENDIAN)
        val maxMastering = buf.getShort(CTA861_MAX_MASTERING_OFFSET).toInt() and 0xFFFF
        val maxCll = buf.getShort(CTA861_MAX_CLL_OFFSET).toInt() and 0xFFFF
        val rawPeak = when {
            maxCll in 250..10_000 -> maxCll.toFloat()
            maxMastering in 250..10_000 -> maxMastering.toFloat()
            else -> HLG_MAX_NITS
        }
        return rawPeak.coerceIn(
            minimumValue = 250f,
            maximumValue = HLG_MAX_NITS,
        )
    }

    /**
     * ITU-R BT.2390 Hermite spline tone-mapping in perceptual PQ space (same curve family used by
     * madVR and libplacebo). Shadows and midtones up to the knee pass through 1:1 untouched; bright
     * highlights roll off smoothly into [targetPeakNits] without clipping.
     */
    fun bt2390ToneMapNits(
        yNits: Float,
        sourcePeakNits: Float,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
    ): Float {
        if (yNits <= 0f) return 0f
        val effectiveSource = sourcePeakNits.coerceAtLeast(minimumValue = targetPeakNits + 1f)
        val eSrcMax = pqOetfFromNits(nits = effectiveSource)
        val eDstMax = pqOetfFromNits(nits = targetPeakNits)
        val maxLum = (eDstMax / eSrcMax).coerceIn(
            minimumValue = 0.1f,
            maximumValue = 1.0f,
        )
        val ks = (1.5f * maxLum - 0.5f).coerceIn(
            minimumValue = 0f,
            maximumValue = maxLum,
        )
        val e1 = (pqOetfFromNits(nits = yNits) / eSrcMax).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val e2 = if (e1 <= ks || ks >= 1f) {
            e1
        } else {
            val t = (e1 - ks) / (1f - ks)
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2f * t3 - 3f * t2 + 1f
            val h10 = t3 - 2f * t2 + t
            val h01 = -2f * t3 + 3f * t2
            h00 * ks + h10 * (1f - ks) + h01 * maxLum
        }
        return pqEotfToNits(pq = e2 * eSrcMax).coerceAtMost(maximumValue = targetPeakNits)
    }

    internal fun buildBt2390ScaleLut(
        sourcePeakNits: Float,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
    ): FloatArray = FloatArray(TONE_MAP_LUT_SIZE + 1) { i ->
        if (i == 0) {
            1.0f
        } else {
            val yIn = (i / TONE_MAP_LUT_SIZE.toFloat()) * HLG_MAX_NITS
            val yOut = bt2390ToneMapNits(
                yNits = yIn,
                sourcePeakNits = sourcePeakNits,
                targetPeakNits = targetPeakNits,
            )
            yOut / yIn
        }
    }

    /**
     * Streams a high-bit-depth HDR [Bitmap] (`RGBA_1010102` or `RGBA_F16`) directly through our
     * BT.2390 203-nit cinema tone-mapper into a lossless 8-bit RGB PNG one scanline at a time.
     *
     * Copies raw pixels into an off-heap direct [ByteBuffer] and processes a single row (~15-30 KB)
     * at a time on the Java heap, avoiding the ~133 MB of full-frame `IntArray`/intermediate
     * `Bitmap` allocations that previously caused OOM on 4K multi-track Blu-ray REMUXes.
     */
    fun encodeHdrBitmapToSdrRgb8Png(
        hdrBitmap: Bitmap,
        sourcePeakNits: Float,
        compressionLevel: Int,
        output: OutputStream,
    ): Boolean {
        val width = hdrBitmap.width
        val height = hdrBitmap.height
        if (width <= 0 || height <= 0) return false

        val scaleLut = buildBt2390ScaleLut(sourcePeakNits = sourcePeakNits)

        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                hdrBitmap.config == Bitmap.Config.RGBA_1010102 -> {
                val directBuffer = ByteBuffer
                    .allocateDirect(width * height * 4)
                    .order(ByteOrder.nativeOrder())
                hdrBitmap.copyPixelsToBuffer(directBuffer)
                directBuffer.rewind()
                val intBuf = directBuffer.asIntBuffer()
                val rowPacked = IntArray(width)
                LosslessPngEncoder.encodeRgb8SrgbRows(
                    width = width,
                    height = height,
                    compressionLevel = compressionLevel,
                    output = output,
                ) { _, rowRgb ->
                    intBuf.get(rowPacked)
                    toneMapRgba1010102RowToRgb8(
                        packedRow = rowPacked,
                        width = width,
                        scaleLut = scaleLut,
                        outRgb = rowRgb,
                    )
                }
                true
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                hdrBitmap.config == Bitmap.Config.RGBA_F16 -> {
                val directBuffer = ByteBuffer
                    .allocateDirect(width * height * 8)
                    .order(ByteOrder.nativeOrder())
                hdrBitmap.copyPixelsToBuffer(directBuffer)
                directBuffer.rewind()
                val shortBuf = directBuffer.asShortBuffer()
                val rowHalf = ShortArray(width * 4)
                LosslessPngEncoder.encodeRgb8SrgbRows(
                    width = width,
                    height = height,
                    compressionLevel = compressionLevel,
                    output = output,
                ) { _, rowRgb ->
                    shortBuf.get(rowHalf)
                    toneMapRgbaF16RowToRgb8(
                        halfRow = rowHalf,
                        width = width,
                        scaleLut = scaleLut,
                        outRgb = rowRgb,
                    )
                }
                true
            }

            else -> false
        }
    }

    internal fun toneMapRgba1010102RowToRgb8(
        packedRow: IntArray,
        width: Int,
        scaleLut: FloatArray,
        outRgb: ByteArray,
    ) {
        var outIdx = 0
        for (x in 0 until width) {
            val packed = packedRow[x]
            val rNits = hlg10BitToNitsLut[packed and 0x3FF]
            val gNits = hlg10BitToNitsLut[(packed ushr 10) and 0x3FF]
            val bNits = hlg10BitToNitsLut[(packed ushr 20) and 0x3FF]
            val argb = toneMapNitsToArgb(
                rNits = rNits,
                gNits = gNits,
                bNits = bNits,
                scaleLut = scaleLut,
            )
            outRgb[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
            outRgb[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
            outRgb[outIdx++] = (argb and 0xFF).toByte()
        }
    }

    internal fun toneMapRgbaF16RowToRgb8(
        halfRow: ShortArray,
        width: Int,
        scaleLut: FloatArray,
        outRgb: ByteArray,
    ) {
        var outIdx = 0
        for (x in 0 until width) {
            val base = x * 4
            val rNits = hlgEotfToNits(
                hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base]),
            )
            val gNits = hlgEotfToNits(
                hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base + 1]),
            )
            val bNits = hlgEotfToNits(
                hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base + 2]),
            )
            val argb = toneMapNitsToArgb(
                rNits = rNits,
                gNits = gNits,
                bNits = bNits,
                scaleLut = scaleLut,
            )
            outRgb[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
            outRgb[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
            outRgb[outIdx++] = (argb and 0xFF).toByte()
        }
    }

    internal data class ToneMappedFrameData(
        val sdrArgb: IntArray,
        val gainmapWidth: Int,
        val gainmapHeight: Int,
        val gainmapBytes: ByteArray?,
    )

    internal fun toneMapRgba1010102ToSdrAndGainmap(
        width: Int,
        height: Int,
        pixels: IntArray,
        sourcePeakNits: Float,
        computeGainmap: Boolean,
    ): ToneMappedFrameData {
        val scaleLut = buildBt2390ScaleLut(sourcePeakNits = sourcePeakNits)
        val sdrArgb = IntArray(width * height)
        val gmWidth = max(
            1,
            width / GAINMAP_SCALE_FACTOR,
        )
        val gmHeight = max(
            1,
            height / GAINMAP_SCALE_FACTOR,
        )
        val gmSums = if (computeGainmap) FloatArray(gmWidth * gmHeight) else null
        val gmCounts = if (computeGainmap) IntArray(gmWidth * gmHeight) else null
        val invLogMaxBoost = 1.0f / ln(ULTRA_HDR_MAX_BOOST.toDouble()).toFloat()

        for (y in 0 until height) {
            val rowOffset = y * width
            val gmY = min(
                y / GAINMAP_SCALE_FACTOR,
                gmHeight - 1,
            )
            val gmRowOffset = gmY * gmWidth
            for (x in 0 until width) {
                val packed = pixels[rowOffset + x]
                val rNits = hlg10BitToNitsLut[packed and 0x3FF]
                val gNits = hlg10BitToNitsLut[(packed ushr 10) and 0x3FF]
                val bNits = hlg10BitToNitsLut[(packed ushr 20) and 0x3FF]

                val argb = toneMapNitsToArgb(
                    rNits = rNits,
                    gNits = gNits,
                    bNits = bNits,
                    scaleLut = scaleLut,
                )
                sdrArgb[rowOffset + x] = argb
                if (gmSums != null && gmCounts != null) {
                    val gmIdx = gmRowOffset + min(
                        x / GAINMAP_SCALE_FACTOR,
                        gmWidth - 1,
                    )
                    gmSums[gmIdx] += computeGainNorm(
                        rNits = rNits,
                        gNits = gNits,
                        bNits = bNits,
                        scaleLut = scaleLut,
                        invLogMaxBoost = invLogMaxBoost,
                    )
                    gmCounts[gmIdx]++
                }
            }
        }

        val gainmapBytes = if (gmSums != null && gmCounts != null) {
            ByteArray(gmWidth * gmHeight) { idx ->
                val count = gmCounts[idx]
                val avg = if (count > 0) gmSums[idx] / count else 0f
                (avg * 255.0f + 0.5f).toInt().coerceIn(
                    minimumValue = 0,
                    maximumValue = 255,
                ).toByte()
            }
        } else {
            null
        }

        return ToneMappedFrameData(
            sdrArgb = sdrArgb,
            gainmapWidth = gmWidth,
            gainmapHeight = gmHeight,
            gainmapBytes = gainmapBytes,
        )
    }

    internal fun toneMapRgbaF16ToSdrAndGainmap(
        width: Int,
        height: Int,
        halfChannels: ShortArray,
        sourcePeakNits: Float,
        computeGainmap: Boolean,
    ): ToneMappedFrameData {
        val scaleLut = buildBt2390ScaleLut(sourcePeakNits = sourcePeakNits)
        val sdrArgb = IntArray(width * height)
        val gmWidth = max(
            1,
            width / GAINMAP_SCALE_FACTOR,
        )
        val gmHeight = max(
            1,
            height / GAINMAP_SCALE_FACTOR,
        )
        val gmSums = if (computeGainmap) FloatArray(gmWidth * gmHeight) else null
        val gmCounts = if (computeGainmap) IntArray(gmWidth * gmHeight) else null
        val invLogMaxBoost = 1.0f / ln(ULTRA_HDR_MAX_BOOST.toDouble()).toFloat()

        for (y in 0 until height) {
            val rowOffset = y * width
            val gmY = min(
                y / GAINMAP_SCALE_FACTOR,
                gmHeight - 1,
            )
            val gmRowOffset = gmY * gmWidth
            for (x in 0 until width) {
                val base = (rowOffset + x) * 4
                val rNits = hlgEotfToNits(
                    hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base]),
                )
                val gNits = hlgEotfToNits(
                    hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base + 1]),
                )
                val bNits = hlgEotfToNits(
                    hlg = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base + 2]),
                )

                val argb = toneMapNitsToArgb(
                    rNits = rNits,
                    gNits = gNits,
                    bNits = bNits,
                    scaleLut = scaleLut,
                )
                sdrArgb[rowOffset + x] = argb
                if (gmSums != null && gmCounts != null) {
                    val gmIdx = gmRowOffset + min(
                        x / GAINMAP_SCALE_FACTOR,
                        gmWidth - 1,
                    )
                    gmSums[gmIdx] += computeGainNorm(
                        rNits = rNits,
                        gNits = gNits,
                        bNits = bNits,
                        scaleLut = scaleLut,
                        invLogMaxBoost = invLogMaxBoost,
                    )
                    gmCounts[gmIdx]++
                }
            }
        }

        val gainmapBytes = if (gmSums != null && gmCounts != null) {
            ByteArray(gmWidth * gmHeight) { idx ->
                val count = gmCounts[idx]
                val avg = if (count > 0) gmSums[idx] / count else 0f
                (avg * 255.0f + 0.5f).toInt().coerceIn(
                    minimumValue = 0,
                    maximumValue = 255,
                ).toByte()
            }
        } else {
            null
        }

        return ToneMappedFrameData(
            sdrArgb = sdrArgb,
            gainmapWidth = gmWidth,
            gainmapHeight = gmHeight,
            gainmapBytes = gainmapBytes,
        )
    }

    /** Creates a madVR-grade BT.2390 SDR ARGB_8888 Bitmap from an extracted HLG HDR Bitmap. */
    fun createCinemaSdrBitmap(hdrBitmap: Bitmap, sourcePeakNits: Float): Bitmap? {
        val data = extractAndToneMap(
            hdrBitmap = hdrBitmap,
            sourcePeakNits = sourcePeakNits,
            computeGainmap = false,
        ) ?: return null
        val sdr = Bitmap.createBitmap(
            hdrBitmap.width,
            hdrBitmap.height,
            Bitmap.Config.ARGB_8888,
        )
        sdr.setPixels(
            data.sdrArgb,
            0,
            hdrBitmap.width,
            0,
            0,
            hdrBitmap.width,
            hdrBitmap.height,
        )
        return sdr
    }

    /**
     * Creates a properly exposed Ultra HDR Bitmap (203-nit BT.2390 SDR base + ISO 21496-1 Gainmap)
     * on Android 14+ from an extracted HLG HDR Bitmap.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun createCinemaUltraHdrBitmap(hdrBitmap: Bitmap, sourcePeakNits: Float): Bitmap? {
        val data = extractAndToneMap(
            hdrBitmap = hdrBitmap,
            sourcePeakNits = sourcePeakNits,
            computeGainmap = true,
        ) ?: return null
        val gmBytes = data.gainmapBytes ?: return null

        val sdr = Bitmap.createBitmap(
            hdrBitmap.width,
            hdrBitmap.height,
            Bitmap.Config.ARGB_8888,
        )
        sdr.setPixels(
            data.sdrArgb,
            0,
            hdrBitmap.width,
            0,
            0,
            hdrBitmap.width,
            hdrBitmap.height,
        )

        val gmBitmap = Bitmap.createBitmap(
            data.gainmapWidth,
            data.gainmapHeight,
            Bitmap.Config.ALPHA_8,
        )
        gmBitmap.copyPixelsFromBuffer(ByteBuffer.wrap(gmBytes))

        val gainmap = Gainmap(gmBitmap).apply {
            setRatioMin(
                1.0f,
                1.0f,
                1.0f,
            )
            setRatioMax(
                ULTRA_HDR_MAX_BOOST,
                ULTRA_HDR_MAX_BOOST,
                ULTRA_HDR_MAX_BOOST,
            )
            setGamma(
                1.0f,
                1.0f,
                1.0f,
            )
            setEpsilonSdr(
                GAINMAP_EPSILON,
                GAINMAP_EPSILON,
                GAINMAP_EPSILON,
            )
            setEpsilonHdr(
                GAINMAP_EPSILON,
                GAINMAP_EPSILON,
                GAINMAP_EPSILON,
            )
            minDisplayRatioForHdrTransition = 1.0f
            displayRatioForFullHdr = ULTRA_HDR_MAX_BOOST
        }
        sdr.gainmap = gainmap
        return sdr
    }

    private fun extractAndToneMap(
        hdrBitmap: Bitmap,
        sourcePeakNits: Float,
        computeGainmap: Boolean,
    ): ToneMappedFrameData? {
        val width = hdrBitmap.width
        val height = hdrBitmap.height
        if (width <= 0 || height <= 0) return null

        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                hdrBitmap.config == Bitmap.Config.RGBA_1010102 -> {
                val pixelCount = width * height
                val buffer = ByteBuffer
                    .allocateDirect(pixelCount * 4)
                    .order(ByteOrder.nativeOrder())
                hdrBitmap.copyPixelsToBuffer(buffer)
                buffer.rewind()
                val pixels = IntArray(pixelCount)
                buffer.asIntBuffer().get(pixels)
                toneMapRgba1010102ToSdrAndGainmap(
                    width = width,
                    height = height,
                    pixels = pixels,
                    sourcePeakNits = sourcePeakNits,
                    computeGainmap = computeGainmap,
                )
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                hdrBitmap.config == Bitmap.Config.RGBA_F16 -> {
                val channelCount = width * height * 4
                val buffer = ByteBuffer
                    .allocateDirect(channelCount * 2)
                    .order(ByteOrder.nativeOrder())
                hdrBitmap.copyPixelsToBuffer(buffer)
                buffer.rewind()
                val channels = ShortArray(channelCount)
                buffer.asShortBuffer().get(channels)
                toneMapRgbaF16ToSdrAndGainmap(
                    width = width,
                    height = height,
                    halfChannels = channels,
                    sourcePeakNits = sourcePeakNits,
                    computeGainmap = computeGainmap,
                )
            }

            else -> null
        }
    }

    private fun toneMapNitsToArgb(
        rNits: Float,
        gNits: Float,
        bNits: Float,
        scaleLut: FloatArray,
    ): Int {
        val yNits = 0.2627f * rNits + 0.6780f * gNits + 0.0593f * bNits
        val lutIdx = ((yNits / HLG_MAX_NITS) * TONE_MAP_LUT_SIZE)
            .toInt()
            .coerceIn(
                minimumValue = 0,
                maximumValue = TONE_MAP_LUT_SIZE,
            )
        val scale = scaleLut[lutIdx]
        val invTarget = scale / SDR_REFERENCE_WHITE_NITS
        val r2020 = rNits * invTarget
        val g2020 = gNits * invTarget
        val b2020 = bNits * invTarget

        // Exact ITU-R BT.2087 BT.2020 linear RGB -> BT.709 / sRGB linear RGB matrix.
        var r709 = 1.6604910f * r2020 - 0.5876411f * g2020 - 0.0728499f * b2020
        var g709 = -0.1245505f * r2020 + 1.1328999f * g2020 - 0.0083494f * b2020
        var b709 = -0.0181508f * r2020 - 0.1005789f * g2020 + 1.1187297f * b2020

        // Luminance-preserving gamut compression so saturated BT.2020 colors and bright
        // highlights stay hue-accurate instead of hard-clipping individual channels.
        val y709 = (0.2126f * r709 + 0.7152f * g709 + 0.0722f * b709).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val minC = min(
            r709,
            min(
                g709,
                b709,
            ),
        )
        if (minC < 0f && y709 > minC) {
            val t = y709 / (y709 - minC)
            r709 = y709 + (r709 - y709) * t
            g709 = y709 + (g709 - y709) * t
            b709 = y709 + (b709 - y709) * t
        }
        val maxC = max(
            r709,
            max(
                g709,
                b709,
            ),
        )
        if (maxC > 1f && maxC > y709) {
            val t = (1f - y709) / (maxC - y709)
            r709 = y709 + (r709 - y709) * t
            g709 = y709 + (g709 - y709) * t
            b709 = y709 + (b709 - y709) * t
        }

        val rLin = r709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val gLin = g709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val bLin = b709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )

        val rByte = linearToSrgbByteLut[(rLin * SRGB_LUT_SIZE + 0.5f).toInt()]
        val gByte = linearToSrgbByteLut[(gLin * SRGB_LUT_SIZE + 0.5f).toInt()]
        val bByte = linearToSrgbByteLut[(bLin * SRGB_LUT_SIZE + 0.5f).toInt()]
        return (0xFF shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
    }

    private fun computeGainNorm(
        rNits: Float,
        gNits: Float,
        bNits: Float,
        scaleLut: FloatArray,
        invLogMaxBoost: Float,
    ): Float {
        val yNits = 0.2627f * rNits + 0.6780f * gNits + 0.0593f * bNits
        val lutIdx = ((yNits / HLG_MAX_NITS) * TONE_MAP_LUT_SIZE)
            .toInt()
            .coerceIn(
                minimumValue = 0,
                maximumValue = TONE_MAP_LUT_SIZE,
            )
        val invTarget = scaleLut[lutIdx] / SDR_REFERENCE_WHITE_NITS
        val r2020 = rNits * invTarget
        val g2020 = gNits * invTarget
        val b2020 = bNits * invTarget

        var r709 = 1.6604910f * r2020 - 0.5876411f * g2020 - 0.0728499f * b2020
        var g709 = -0.1245505f * r2020 + 1.1328999f * g2020 - 0.0083494f * b2020
        var b709 = -0.0181508f * r2020 - 0.1005789f * g2020 + 1.1187297f * b2020

        val y709 = (0.2126f * r709 + 0.7152f * g709 + 0.0722f * b709).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val minC = min(
            r709,
            min(
                g709,
                b709,
            ),
        )
        if (minC < 0f && y709 > minC) {
            val t = y709 / (y709 - minC)
            r709 = y709 + (r709 - y709) * t
            g709 = y709 + (g709 - y709) * t
            b709 = y709 + (b709 - y709) * t
        }
        val maxC = max(
            r709,
            max(
                g709,
                b709,
            ),
        )
        if (maxC > 1f && maxC > y709) {
            val t = (1f - y709) / (maxC - y709)
            r709 = y709 + (r709 - y709) * t
            g709 = y709 + (g709 - y709) * t
            b709 = y709 + (b709 - y709) * t
        }

        val rLin = r709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val gLin = g709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val bLin = b709.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val hdrMaxRel = max(
            rNits,
            max(
                gNits,
                bNits,
            ),
        ) / SDR_REFERENCE_WHITE_NITS
        val sdrMaxRel = max(
            rLin,
            max(
                gLin,
                bLin,
            ),
        )
        val ratio = ((hdrMaxRel + GAINMAP_EPSILON) / (sdrMaxRel + GAINMAP_EPSILON)).coerceIn(
            minimumValue = 1.0f,
            maximumValue = ULTRA_HDR_MAX_BOOST,
        )
        return (ln(ratio.toDouble()).toFloat() * invLogMaxBoost).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
    }
}

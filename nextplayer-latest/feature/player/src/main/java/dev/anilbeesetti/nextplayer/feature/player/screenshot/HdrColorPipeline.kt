package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.ShortBuffer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Transfer encoding carried in the high-bit-depth HDR [Bitmap] returned by `FrameExtractor`. */
enum class HdrTransferEncoding {
    /** Standard Media3 `FrameExtractor` HLG output (`0..1` maps `0..1,000` optical nits). */
    HLG_1000_NITS,

    /** Full-range ST.2084 PQ passthrough via [PqEncodingGlEffect] (`0..1` maps `0..10k` nits). */
    PQ_10000_NITS,
}

/**
 * Cinema-grade HDR color conversion pipeline combining madVR Dynamic Target Nits (DTN) scene
 * adaptation with a C1-smooth PQ-space Mobius highlight shoulder, color preservation, and smooth
 * 8-bit output.
 *
 * Uses [PqEncodingGlEffect] to carry unclipped `0..10,000` nit PQ optical data out of Media3's
 * `FrameExtractor`, measures per-frame peak (99.995th percentile, floored by container metadata up
 * to 1,000 nits) and frame-average light level (FALL), adapts exposure gently on ultra-bright
 * high-FALL scenes (e.g. 5,180-nit / 1,577-FALL daylight masters), applies `maxRGB` PQ-Mobius
 * roll-off with a strictly positive highlight slope (preventing bright foliage/clouds from
 * collapsing into clipped white), and finishes with soft BT.2020 -> BT.709 gamut compression and
 * 8x8 Bayer ordered dithering.
 */
object HdrColorPipeline {
    const val HLG_MAX_NITS = 1000.0f
    const val PQ_MAX_NITS = 10000.0f
    const val SDR_REFERENCE_WHITE_NITS = 203.0f
    const val MIN_DYNAMIC_PEAK_NITS = 280.0f
    const val TONE_MAP_KNEE_NITS = 50.0f
    const val DYNAMIC_PEAK_METADATA_FLOOR_CAP_NITS = 1000.0f
    const val HIGH_FALL_ADAPT_START_NITS = 120.0f
    const val MIN_HIGH_FALL_EXPOSURE_SCALE = 0.55f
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

    private const val SRGB_LUT_SIZE = 8192
    private const val TONE_MAP_LUT_SIZE = 4096
    private const val DYNAMIC_PEAK_SAMPLE_STRIDE = 2
    private const val DYNAMIC_PEAK_TAIL_DIVISOR = 20_000
    private const val HIGH_FALL_ADAPT_POWER = 0.35
    private const val HIGHLIGHT_DESAT_START = 0.72f
    private const val HIGHLIGHT_DESAT_STRENGTH = 0.28f
    private const val HIGHLIGHT_WHITE_MIX = 0.75f
    private const val GAMUT_LOWER_SOFT_THRESHOLD = 0.85f
    private const val GAMUT_UPPER_SOFT_THRESHOLD = 0.82f
    private const val CTA861_STATIC_METADATA_SIZE = 25
    private const val CTA861_MAX_MASTERING_OFFSET = 17
    private const val CTA861_MAX_CLL_OFFSET = 21

    internal val hlg10BitToNitsLut: FloatArray = FloatArray(1024) { i ->
        hlgEotfToNits(hlg = i / 1023.0f)
    }

    internal val pq10BitToNitsLut: FloatArray = FloatArray(1024) { i ->
        pqEotfToNits(pq = i / 1023.0f)
    }

    internal val hlg10BitToPq16BitLut: IntArray = IntArray(1024) { i ->
        val nits = hlg10BitToNitsLut[i]
        val pq = pqOetfFromNits(nits = nits)
        (pq * 65_535.0f + 0.5f).toInt().coerceIn(
            minimumValue = 0,
            maximumValue = 65_535,
        )
    }

    private val linearToSrgbFloatLut: FloatArray = FloatArray(SRGB_LUT_SIZE + 1) { i ->
        val linear = i / SRGB_LUT_SIZE.toDouble()
        val srgb = if (linear <= 0.0031308) {
            linear * 12.92
        } else {
            1.055 * linear.pow(1.0 / 2.4) - 0.055
        }
        (srgb * 255.0).toFloat().coerceIn(
            minimumValue = 0f,
            maximumValue = 255f,
        )
    }

    /** Standard 8x8 Bayer ordered-dither threshold matrix normalized to `(0, 1)` with mean 0.5. */
    internal val bayer8x8Lut: FloatArray = FloatArray(64) { index ->
        val x = index and 7
        val y = index ushr 3
        val v = x xor y
        val rank = ((v and 1) shl 5) or
            ((y and 1) shl 4) or
            (((v ushr 1) and 1) shl 3) or
            (((y ushr 1) and 1) shl 2) or
            (((v ushr 2) and 1) shl 1) or
            ((y ushr 2) and 1)
        (rank + 0.5f) / 64.0f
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

    /** Exact Media3 HLG OETF mapping normalized linear [0..1] (0..1000 nits) to HLG [0..1]. */
    fun hlgOetfFromNormalized(linear: Float): Float {
        val v = linear.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        ).toDouble()
        val encoded = if (v <= 1.0 / 12.0) {
            sqrt(3.0 * v)
        } else {
            HLG_A * ln(12.0 * v - HLG_B) + HLG_C
        }
        return encoded.toFloat().coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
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
     * to obtain content peak luminance for BT.2390 roll-off, capped to [maxCeilingNits].
     */
    fun parseSourcePeakNits(
        hdrStaticInfo: ByteArray?,
        maxCeilingNits: Float = PQ_MAX_NITS,
    ): Float {
        val defaultPeak = min(
            HLG_MAX_NITS,
            maxCeilingNits,
        )
        if (hdrStaticInfo == null || hdrStaticInfo.size < CTA861_STATIC_METADATA_SIZE) {
            return defaultPeak
        }
        val buf = ByteBuffer.wrap(hdrStaticInfo).order(ByteOrder.LITTLE_ENDIAN)
        val maxMastering = buf.getShort(CTA861_MAX_MASTERING_OFFSET).toInt() and 0xFFFF
        val maxCll = buf.getShort(CTA861_MAX_CLL_OFFSET).toInt() and 0xFFFF
        val rawPeak = when {
            maxCll in 250..10_000 -> maxCll.toFloat()
            maxMastering in 250..10_000 -> maxMastering.toFloat()
            else -> defaultPeak
        }
        return rawPeak.coerceIn(
            minimumValue = 250f,
            maximumValue = maxCeilingNits,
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

    /**
     * C1-smooth rational (Mobius) highlight shoulder in perceptual PQ space.
     *
     * Shadows and lower midtones up to [kneeNits] pass through 1:1 untouched with slope 1.0.
     * Above [kneeNits], the curve rolls off smoothly to [targetPeakNits] at [sourcePeakNits] with
     * a strictly positive end slope `(H / dx)^2 > 0` across the entire 0-10,000 nit range. Unlike
     * BT.2390's zero-slope top tangent (which flattens bright sunlit foliage, branches, and clouds
     * into clipped 250-255 white), this preserves crisp tonal separation right up to peak white
     * with mathematically guaranteed monotonicity and zero overshoot.
     */
    fun toneMapHighlightPreservingNits(
        yNits: Float,
        sourcePeakNits: Float,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
        kneeNits: Float = TONE_MAP_KNEE_NITS,
    ): Float {
        if (yNits <= 0f) return 0f
        val effectiveSource = sourcePeakNits.coerceAtLeast(minimumValue = targetPeakNits + 1f)
        val eSrc = pqOetfFromNits(nits = effectiveSource)
        val eDst = pqOetfFromNits(nits = targetPeakNits)
        val ks = min(
            pqOetfFromNits(nits = kneeNits),
            eDst * 0.85f,
        )
        val e1 = min(
            eSrc,
            pqOetfFromNits(nits = yNits),
        )
        val e2 = if (e1 <= ks || eSrc <= ks) {
            e1
        } else {
            val dx = eSrc - ks
            val headroom = eDst - ks
            val mBar = headroom / dx
            val u = (e1 - ks) / dx
            ks + headroom * (u / (mBar + (1.0f - mBar) * u))
        }
        return pqEotfToNits(pq = e2).coerceAtMost(maximumValue = targetPeakNits)
    }

    /**
     * Computes a madVR Dynamic Target Nits (DTN) inspired exposure scale from a frame's average
     * light level (FALL). Normal and dark cinema frames (`<= 120 nits` FALL) stay at `1.0`
     * untouched; ultra-bright daylight HDR frames (e.g. `MaxFALL = 1,577 nits`) pull down smoothly
     * so bright outdoor skies and sunlit foliage retain headroom without crushing into white.
     */
    internal fun computeHighFallExposureScale(frameFallNits: Float): Float {
        if (frameFallNits <= HIGH_FALL_ADAPT_START_NITS) return 1.0f
        return (HIGH_FALL_ADAPT_START_NITS / frameFallNits)
            .toDouble()
            .pow(HIGH_FALL_ADAPT_POWER)
            .toFloat()
            .coerceIn(
                minimumValue = MIN_HIGH_FALL_EXPOSURE_SCALE,
                maximumValue = 1.0f,
            )
    }

    /**
     * C1-smooth hyperbolic gamut knee: leaves in-gamut distances `<= threshold` 100% untouched and
     * smoothly compresses out-of-gamut excursions asymptotically toward `1.0` with slope 1 at
     * [threshold], eliminating visible contour ridges at the BT.709 gamut boundary.
     */
    internal fun softCompressGamutDistance(
        distance: Float,
        threshold: Float,
    ): Float {
        if (distance <= threshold) return distance
        val headroom = 1.0f - threshold
        val excess = distance - threshold
        return threshold + headroom * (excess / (excess + headroom))
    }

    internal data class FrameToneMetrics(
        val effectivePeakNits: Float,
        val frameFallNits: Float,
        val exposureScale: Float,
    )

    /**
     * Builds a 1024-entry highlight-preserving perceptual scale LUT indexed directly by the 10-bit
     * `maxRGB` code (`0..1023`), eliminating shadow quantization error across 0-10,000 nits.
     */
    internal fun buildBt2390ScaleLutFor10Bit(
        sourcePeakNits: Float,
        transferEncoding: HdrTransferEncoding,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
        exposureScale: Float = 1.0f,
    ): FloatArray {
        val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
        val exposedPeak = max(
            MIN_DYNAMIC_PEAK_NITS,
            sourcePeakNits * exposureScale,
        )
        return FloatArray(1024) { code ->
            val maxNits = nitsLut[code]
            if (maxNits <= 0f) {
                exposureScale
            } else {
                val mapped = toneMapHighlightPreservingNits(
                    yNits = maxNits * exposureScale,
                    sourcePeakNits = exposedPeak,
                    targetPeakNits = targetPeakNits,
                )
                mapped / maxNits
            }
        }
    }

    /** Builds a 4097-entry highlight-preserving perceptual scale LUT indexed by PQ `[0..1]`. */
    internal fun buildBt2390ScaleLutByPq(
        sourcePeakNits: Float,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
        exposureScale: Float = 1.0f,
    ): FloatArray {
        val exposedPeak = max(
            MIN_DYNAMIC_PEAK_NITS,
            sourcePeakNits * exposureScale,
        )
        return FloatArray(TONE_MAP_LUT_SIZE + 1) { i ->
            if (i == 0) {
                exposureScale
            } else {
                val yIn = pqEotfToNits(pq = i / TONE_MAP_LUT_SIZE.toFloat())
                if (yIn <= 0f) {
                    exposureScale
                } else {
                    val yOut = toneMapHighlightPreservingNits(
                        yNits = yIn * exposureScale,
                        sourcePeakNits = exposedPeak,
                        targetPeakNits = targetPeakNits,
                    )
                    yOut / yIn
                }
            }
        }
    }

    internal fun resolveFrameToneMetricsFromHistogram(
        histogram10Bit: IntArray,
        totalSamples: Int,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): FrameToneMetrics {
        val ceiling = ceilingNitsFor(transferEncoding = transferEncoding)
        val metadataFloor = min(
            fallbackPeakNits,
            DYNAMIC_PEAK_METADATA_FLOOR_CAP_NITS,
        )
        if (totalSamples <= 0) {
            val safePeak = fallbackPeakNits.coerceIn(
                minimumValue = MIN_DYNAMIC_PEAK_NITS,
                maximumValue = ceiling,
            )
            return FrameToneMetrics(
                effectivePeakNits = safePeak,
                frameFallNits = 0f,
                exposureScale = 1.0f,
            )
        }
        val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
        val tailThreshold = max(
            1,
            totalSamples / DYNAMIC_PEAK_TAIL_DIVISOR,
        )
        var cumulative = 0
        var peakBin = 0
        for (bin in 1023 downTo 0) {
            cumulative += histogram10Bit[bin]
            if (cumulative >= tailThreshold) {
                peakBin = bin
                break
            }
        }
        var weightedNitsSum = 0.0
        for (bin in 0..1023) {
            val count = histogram10Bit[bin]
            if (count > 0) {
                weightedNitsSum += count.toDouble() * nitsLut[bin].toDouble()
            }
        }
        val measuredNits = nitsLut[peakBin]
        val effectivePeak = if (measuredNits <= 0f) {
            fallbackPeakNits
        } else {
            max(
                measuredNits,
                metadataFloor,
            )
        }.coerceIn(
            minimumValue = MIN_DYNAMIC_PEAK_NITS,
            maximumValue = ceiling,
        )
        val frameFallNits = (weightedNitsSum / totalSamples.toDouble()).toFloat()
        return FrameToneMetrics(
            effectivePeakNits = effectivePeak,
            frameFallNits = frameFallNits,
            exposureScale = computeHighFallExposureScale(frameFallNits = frameFallNits),
        )
    }

    internal fun resolveDynamicPeakNitsFromHistogram(
        histogram10Bit: IntArray,
        totalSamples: Int,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): Float = resolveFrameToneMetricsFromHistogram(
        histogram10Bit = histogram10Bit,
        totalSamples = totalSamples,
        transferEncoding = transferEncoding,
        fallbackPeakNits = fallbackPeakNits,
    ).effectivePeakNits

    /**
     * Streams a high-bit-depth HDR [Bitmap] (`RGBA_1010102` or `RGBA_F16`) directly through our
     * dynamic-peak `maxRGB` BT.2390 203-nit tone-mapper with smooth highlight desaturation, soft
     * gamut compression, and 8x8 Bayer dithering into a lossless 8-bit RGB PNG one scanline at a
     * time (~90 KB peak Java heap even for 4K frames).
     */
    fun encodeHdrBitmapToSdrRgb8Png(
        hdrBitmap: Bitmap,
        sourcePeakNits: Float,
        compressionLevel: Int,
        output: OutputStream,
        transferEncoding: HdrTransferEncoding = HdrTransferEncoding.HLG_1000_NITS,
    ): Boolean {
        val width = hdrBitmap.width
        val height = hdrBitmap.height
        if (width <= 0 || height <= 0) return false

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
                val toneMetrics = measureFrameToneMetricsFrom10BitBuffer(
                    intBuf = intBuf,
                    width = width,
                    height = height,
                    rowBuf = rowPacked,
                    transferEncoding = transferEncoding,
                    fallbackPeakNits = sourcePeakNits,
                )
                intBuf.rewind()
                val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
                val scaleByCodeLut = buildBt2390ScaleLutFor10Bit(
                    sourcePeakNits = toneMetrics.effectivePeakNits,
                    transferEncoding = transferEncoding,
                    exposureScale = toneMetrics.exposureScale,
                )
                LosslessPngEncoder.encodeRgb8SrgbRows(
                    width = width,
                    height = height,
                    compressionLevel = compressionLevel,
                    output = output,
                ) { y, rowRgb ->
                    intBuf.get(rowPacked)
                    toneMapRgba1010102RowToRgb8(
                        packedRow = rowPacked,
                        width = width,
                        rowY = y,
                        nitsLut = nitsLut,
                        scaleByCodeLut = scaleByCodeLut,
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
                val toneMetrics = measureFrameToneMetricsFromF16Buffer(
                    shortBuf = shortBuf,
                    width = width,
                    height = height,
                    rowBuf = rowHalf,
                    transferEncoding = transferEncoding,
                    fallbackPeakNits = sourcePeakNits,
                )
                shortBuf.rewind()
                val scaleByPqLut = buildBt2390ScaleLutByPq(
                    sourcePeakNits = toneMetrics.effectivePeakNits,
                    exposureScale = toneMetrics.exposureScale,
                )
                LosslessPngEncoder.encodeRgb8SrgbRows(
                    width = width,
                    height = height,
                    compressionLevel = compressionLevel,
                    output = output,
                ) { y, rowRgb ->
                    shortBuf.get(rowHalf)
                    toneMapRgbaF16RowToRgb8(
                        halfRow = rowHalf,
                        width = width,
                        rowY = y,
                        transferEncoding = transferEncoding,
                        scaleByPqLut = scaleByPqLut,
                        outRgb = rowRgb,
                    )
                }
                true
            }

            else -> false
        }
    }

    private fun measureFrameToneMetricsFrom10BitBuffer(
        intBuf: IntBuffer,
        width: Int,
        height: Int,
        rowBuf: IntArray,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): FrameToneMetrics {
        val histogram = IntArray(1024)
        var totalSamples = 0
        for (y in 0 until height) {
            intBuf.get(rowBuf)
            if (y % DYNAMIC_PEAK_SAMPLE_STRIDE != 0) continue
            var x = 0
            while (x < width) {
                val packed = rowBuf[x]
                val rCode = packed and 0x3FF
                val gCode = (packed ushr 10) and 0x3FF
                val bCode = (packed ushr 20) and 0x3FF
                val maxCode = max(
                    rCode,
                    max(
                        gCode,
                        bCode,
                    ),
                )
                histogram[maxCode]++
                totalSamples++
                x += DYNAMIC_PEAK_SAMPLE_STRIDE
            }
        }
        return resolveFrameToneMetricsFromHistogram(
            histogram10Bit = histogram,
            totalSamples = totalSamples,
            transferEncoding = transferEncoding,
            fallbackPeakNits = fallbackPeakNits,
        )
    }

    private fun measureFrameToneMetricsFromF16Buffer(
        shortBuf: ShortBuffer,
        width: Int,
        height: Int,
        rowBuf: ShortArray,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): FrameToneMetrics {
        val histogram = IntArray(1024)
        var totalSamples = 0
        for (y in 0 until height) {
            shortBuf.get(rowBuf)
            if (y % DYNAMIC_PEAK_SAMPLE_STRIDE != 0) continue
            var x = 0
            while (x < width) {
                val base = x * 4
                val r = LosslessPngEncoder.halfFloatToUnitFloat(rowBuf[base])
                val g = LosslessPngEncoder.halfFloatToUnitFloat(rowBuf[base + 1])
                val b = LosslessPngEncoder.halfFloatToUnitFloat(rowBuf[base + 2])
                val maxSignal = max(
                    r,
                    max(
                        g,
                        b,
                    ),
                )
                val bin = (maxSignal * 1023.0f + 0.5f).toInt().coerceIn(
                    minimumValue = 0,
                    maximumValue = 1023,
                )
                histogram[bin]++
                totalSamples++
                x += DYNAMIC_PEAK_SAMPLE_STRIDE
            }
        }
        return resolveFrameToneMetricsFromHistogram(
            histogram10Bit = histogram,
            totalSamples = totalSamples,
            transferEncoding = transferEncoding,
            fallbackPeakNits = fallbackPeakNits,
        )
    }

    internal fun toneMapRgba1010102RowToRgb8(
        packedRow: IntArray,
        width: Int,
        rowY: Int,
        nitsLut: FloatArray,
        scaleByCodeLut: FloatArray,
        outRgb: ByteArray,
    ) {
        val bayerRowBase = (rowY and 7) shl 3
        var outIdx = 0
        for (x in 0 until width) {
            val packed = packedRow[x]
            val rCode = packed and 0x3FF
            val gCode = (packed ushr 10) and 0x3FF
            val bCode = (packed ushr 20) and 0x3FF
            val maxCode = max(
                rCode,
                max(
                    gCode,
                    bCode,
                ),
            )
            val argb = toneMapMaxRgbNitsToArgb(
                rNits = nitsLut[rCode],
                gNits = nitsLut[gCode],
                bNits = nitsLut[bCode],
                scale = scaleByCodeLut[maxCode],
                ditherOffset = bayer8x8Lut[bayerRowBase or (x and 7)],
            )
            outRgb[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
            outRgb[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
            outRgb[outIdx++] = (argb and 0xFF).toByte()
        }
    }

    internal fun toneMapRgbaF16RowToRgb8(
        halfRow: ShortArray,
        width: Int,
        rowY: Int,
        transferEncoding: HdrTransferEncoding,
        scaleByPqLut: FloatArray,
        outRgb: ByteArray,
    ) {
        val bayerRowBase = (rowY and 7) shl 3
        var outIdx = 0
        for (x in 0 until width) {
            val base = x * 4
            val rSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base])
            val gSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base + 1])
            val bSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfRow[base + 2])
            val rNits: Float
            val gNits: Float
            val bNits: Float
            val maxPq: Float
            if (transferEncoding == HdrTransferEncoding.PQ_10000_NITS) {
                rNits = pqEotfToNits(pq = rSignal)
                gNits = pqEotfToNits(pq = gSignal)
                bNits = pqEotfToNits(pq = bSignal)
                maxPq = max(
                    rSignal,
                    max(
                        gSignal,
                        bSignal,
                    ),
                )
            } else {
                rNits = hlgEotfToNits(hlg = rSignal)
                gNits = hlgEotfToNits(hlg = gSignal)
                bNits = hlgEotfToNits(hlg = bSignal)
                val maxNits = max(
                    rNits,
                    max(
                        gNits,
                        bNits,
                    ),
                )
                maxPq = pqOetfFromNits(nits = maxNits)
            }
            val lutIdx = (maxPq * TONE_MAP_LUT_SIZE + 0.5f).toInt().coerceIn(
                minimumValue = 0,
                maximumValue = TONE_MAP_LUT_SIZE,
            )
            val argb = toneMapMaxRgbNitsToArgb(
                rNits = rNits,
                gNits = gNits,
                bNits = bNits,
                scale = scaleByPqLut[lutIdx],
                ditherOffset = bayer8x8Lut[bayerRowBase or (x and 7)],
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
        transferEncoding: HdrTransferEncoding = HdrTransferEncoding.HLG_1000_NITS,
    ): ToneMappedFrameData {
        val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
        val scaleByCodeLut = buildBt2390ScaleLutFor10Bit(
            sourcePeakNits = sourcePeakNits,
            transferEncoding = transferEncoding,
        )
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
            val bayerRowBase = (y and 7) shl 3
            val gmY = min(
                y / GAINMAP_SCALE_FACTOR,
                gmHeight - 1,
            )
            val gmRowOffset = gmY * gmWidth
            for (x in 0 until width) {
                val packed = pixels[rowOffset + x]
                val rCode = packed and 0x3FF
                val gCode = (packed ushr 10) and 0x3FF
                val bCode = (packed ushr 20) and 0x3FF
                val maxCode = max(
                    rCode,
                    max(
                        gCode,
                        bCode,
                    ),
                )
                val rNits = nitsLut[rCode]
                val gNits = nitsLut[gCode]
                val bNits = nitsLut[bCode]
                val scale = scaleByCodeLut[maxCode]

                val argb = toneMapMaxRgbNitsToArgb(
                    rNits = rNits,
                    gNits = gNits,
                    bNits = bNits,
                    scale = scale,
                    ditherOffset = bayer8x8Lut[bayerRowBase or (x and 7)],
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
                        scale = scale,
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
        transferEncoding: HdrTransferEncoding = HdrTransferEncoding.HLG_1000_NITS,
    ): ToneMappedFrameData {
        val scaleByPqLut = buildBt2390ScaleLutByPq(sourcePeakNits = sourcePeakNits)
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
            val bayerRowBase = (y and 7) shl 3
            val gmY = min(
                y / GAINMAP_SCALE_FACTOR,
                gmHeight - 1,
            )
            val gmRowOffset = gmY * gmWidth
            for (x in 0 until width) {
                val base = (rowOffset + x) * 4
                val rSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base])
                val gSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base + 1])
                val bSignal = LosslessPngEncoder.halfFloatToUnitFloat(halfChannels[base + 2])
                val rNits: Float
                val gNits: Float
                val bNits: Float
                val maxPq: Float
                if (transferEncoding == HdrTransferEncoding.PQ_10000_NITS) {
                    rNits = pqEotfToNits(pq = rSignal)
                    gNits = pqEotfToNits(pq = gSignal)
                    bNits = pqEotfToNits(pq = bSignal)
                    maxPq = max(
                        rSignal,
                        max(
                            gSignal,
                            bSignal,
                        ),
                    )
                } else {
                    rNits = hlgEotfToNits(hlg = rSignal)
                    gNits = hlgEotfToNits(hlg = gSignal)
                    bNits = hlgEotfToNits(hlg = bSignal)
                    val maxNits = max(
                        rNits,
                        max(
                            gNits,
                            bNits,
                        ),
                    )
                    maxPq = pqOetfFromNits(nits = maxNits)
                }
                val lutIdx = (maxPq * TONE_MAP_LUT_SIZE + 0.5f).toInt().coerceIn(
                    minimumValue = 0,
                    maximumValue = TONE_MAP_LUT_SIZE,
                )
                val scale = scaleByPqLut[lutIdx]

                val argb = toneMapMaxRgbNitsToArgb(
                    rNits = rNits,
                    gNits = gNits,
                    bNits = bNits,
                    scale = scale,
                    ditherOffset = bayer8x8Lut[bayerRowBase or (x and 7)],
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
                        scale = scale,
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

    /** Creates a madVR-grade BT.2390 SDR ARGB_8888 Bitmap from an extracted HDR Bitmap. */
    fun createCinemaSdrBitmap(
        hdrBitmap: Bitmap,
        sourcePeakNits: Float,
        transferEncoding: HdrTransferEncoding = HdrTransferEncoding.HLG_1000_NITS,
    ): Bitmap? {
        val data = extractAndToneMap(
            hdrBitmap = hdrBitmap,
            sourcePeakNits = sourcePeakNits,
            computeGainmap = false,
            transferEncoding = transferEncoding,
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
     * on Android 14+ from an extracted HDR Bitmap.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun createCinemaUltraHdrBitmap(
        hdrBitmap: Bitmap,
        sourcePeakNits: Float,
        transferEncoding: HdrTransferEncoding = HdrTransferEncoding.HLG_1000_NITS,
    ): Bitmap? {
        val data = extractAndToneMap(
            hdrBitmap = hdrBitmap,
            sourcePeakNits = sourcePeakNits,
            computeGainmap = true,
            transferEncoding = transferEncoding,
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
        transferEncoding: HdrTransferEncoding,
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
                    transferEncoding = transferEncoding,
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
                    transferEncoding = transferEncoding,
                )
            }

            else -> null
        }
    }

    private fun nitsLutFor(transferEncoding: HdrTransferEncoding): FloatArray =
        when (transferEncoding) {
            HdrTransferEncoding.PQ_10000_NITS -> pq10BitToNitsLut
            HdrTransferEncoding.HLG_1000_NITS -> hlg10BitToNitsLut
        }

    internal fun ceilingNitsFor(transferEncoding: HdrTransferEncoding): Float =
        when (transferEncoding) {
            HdrTransferEncoding.PQ_10000_NITS -> PQ_MAX_NITS
            HdrTransferEncoding.HLG_1000_NITS -> HLG_MAX_NITS
        }

    internal fun quantizeLinearToSrgbByte(
        linear: Float,
        ditherOffset: Float,
    ): Int {
        val clamped = linear.coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        val pos = clamped * SRGB_LUT_SIZE
        val idx = pos.toInt()
        val srgbFloat = if (idx >= SRGB_LUT_SIZE) {
            255f
        } else {
            val frac = pos - idx
            val lo = linearToSrgbFloatLut[idx]
            lo + (linearToSrgbFloatLut[idx + 1] - lo) * frac
        }
        return (srgbFloat + ditherOffset).toInt().coerceIn(
            minimumValue = 0,
            maximumValue = 255,
        )
    }

    internal fun toneMapMaxRgbNitsToArgb(
        rNits: Float,
        gNits: Float,
        bNits: Float,
        scale: Float,
        ditherOffset: Float = 0.5f,
    ): Int {
        val invTarget = scale / SDR_REFERENCE_WHITE_NITS
        var r2020 = rNits * invTarget
        var g2020 = gNits * invTarget
        var b2020 = bNits * invTarget

        // C1-smooth highlight desaturation (madVR / libplacebo style): untouched when scale == 1
        // or below HIGHLIGHT_DESAT_START, gently pulls intense compressed highlights toward bright
        // achromatic white so glowing eyes, LEDs, and flame cores transition smoothly without
        // exposing 4:2:0 chroma artifacts.
        val compression = (1.0f - scale).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
        if (compression > 0f) {
            val max2020 = max(
                r2020,
                max(
                    g2020,
                    b2020,
                ),
            )
            if (max2020 > HIGHLIGHT_DESAT_START) {
                val u = (
                    (max2020 - HIGHLIGHT_DESAT_START) / (1.0f - HIGHLIGHT_DESAT_START)
                    ).coerceIn(
                    minimumValue = 0f,
                    maximumValue = 1f,
                )
                val smooth = u * u * (3.0f - 2.0f * u)
                val desat = HIGHLIGHT_DESAT_STRENGTH * smooth * compression
                val y2020 = 0.2627f * r2020 + 0.6780f * g2020 + 0.0593f * b2020
                val whiteTarget = y2020 + HIGHLIGHT_WHITE_MIX * (max2020 - y2020)
                r2020 += desat * (whiteTarget - r2020)
                g2020 += desat * (whiteTarget - g2020)
                b2020 += desat * (whiteTarget - b2020)
            }
        }

        // Exact ITU-R BT.2087 BT.2020 linear RGB -> BT.709 / sRGB linear RGB matrix.
        var r709 = 1.6604910f * r2020 - 0.5876411f * g2020 - 0.0728499f * b2020
        var g709 = -0.1245505f * r2020 + 1.1328999f * g2020 - 0.0083494f * b2020
        var b709 = -0.0181508f * r2020 - 0.1005789f * g2020 + 1.1187297f * b2020

        // C1-smooth soft gamut compression onto the BT.709 boundary, preventing hard contour
        // kinks around saturated flames, lasers, and bright blue lights.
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
        if (y709 > 1e-6f && minC < y709) {
            val lowerDist = (y709 - minC) / y709
            if (lowerDist > GAMUT_LOWER_SOFT_THRESHOLD) {
                val compressed = softCompressGamutDistance(
                    distance = lowerDist,
                    threshold = GAMUT_LOWER_SOFT_THRESHOLD,
                )
                val factor = compressed / lowerDist
                r709 = y709 + (r709 - y709) * factor
                g709 = y709 + (g709 - y709) * factor
                b709 = y709 + (b709 - y709) * factor
            }
        }
        val maxC = max(
            r709,
            max(
                g709,
                b709,
            ),
        )
        if (y709 < 1.0f - 1e-6f && maxC > y709) {
            val upperDist = (maxC - y709) / (1.0f - y709)
            if (upperDist > GAMUT_UPPER_SOFT_THRESHOLD) {
                val compressed = softCompressGamutDistance(
                    distance = upperDist,
                    threshold = GAMUT_UPPER_SOFT_THRESHOLD,
                )
                val factor = compressed / upperDist
                r709 = y709 + (r709 - y709) * factor
                g709 = y709 + (g709 - y709) * factor
                b709 = y709 + (b709 - y709) * factor
            }
        }

        val rByte = quantizeLinearToSrgbByte(
            linear = r709,
            ditherOffset = ditherOffset,
        )
        val gByte = quantizeLinearToSrgbByte(
            linear = g709,
            ditherOffset = ditherOffset,
        )
        val bByte = quantizeLinearToSrgbByte(
            linear = b709,
            ditherOffset = ditherOffset,
        )
        return (0xFF shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
    }

    private fun computeGainNorm(
        rNits: Float,
        gNits: Float,
        bNits: Float,
        scale: Float,
        invLogMaxBoost: Float,
    ): Float {
        val invTarget = scale / SDR_REFERENCE_WHITE_NITS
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

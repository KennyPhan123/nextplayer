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
 * Cinema-grade HDR color conversion pipeline matching madVR / libplacebo `bt.2390` highlight
 * recovery and color preservation.
 *
 * Uses [PqEncodingGlEffect] to carry unclipped `0..10,000` nit PQ optical data out of Media3's
 * `FrameExtractor`, measures the actual per-frame highlight peak (99.98th percentile), and applies
 * ITU-R BT.2390 Hermite roll-off on `maxRGB` so 4,000-nit highlights (lasers, rocket flames, sun
 * glints) retain rich fire hues and highlight detail instead of clipping to flat white.
 */
object HdrColorPipeline {
    const val HLG_MAX_NITS = 1000.0f
    const val PQ_MAX_NITS = 10000.0f
    const val SDR_REFERENCE_WHITE_NITS = 203.0f
    const val MIN_DYNAMIC_PEAK_NITS = 280.0f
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
    private const val DYNAMIC_PEAK_SAMPLE_STRIDE = 4
    private const val DYNAMIC_PEAK_TAIL_DIVISOR = 5000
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
     * Builds a 1024-entry perceptual BT.2390 scale LUT indexed directly by the 10-bit `maxRGB`
     * code (`0..1023`), eliminating shadow quantization error across the full 0-10,000 nit range.
     */
    internal fun buildBt2390ScaleLutFor10Bit(
        sourcePeakNits: Float,
        transferEncoding: HdrTransferEncoding,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
    ): FloatArray {
        val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
        return FloatArray(1024) { code ->
            val maxNits = nitsLut[code]
            if (maxNits <= 0f) {
                1.0f
            } else {
                val mapped = bt2390ToneMapNits(
                    yNits = maxNits,
                    sourcePeakNits = sourcePeakNits,
                    targetPeakNits = targetPeakNits,
                )
                mapped / maxNits
            }
        }
    }

    /** Builds a 4097-entry perceptual BT.2390 scale LUT indexed by PQ signal `[0..1]`. */
    internal fun buildBt2390ScaleLutByPq(
        sourcePeakNits: Float,
        targetPeakNits: Float = SDR_REFERENCE_WHITE_NITS,
    ): FloatArray = FloatArray(TONE_MAP_LUT_SIZE + 1) { i ->
        if (i == 0) {
            1.0f
        } else {
            val yIn = pqEotfToNits(pq = i / TONE_MAP_LUT_SIZE.toFloat())
            if (yIn <= 0f) {
                1.0f
            } else {
                val yOut = bt2390ToneMapNits(
                    yNits = yIn,
                    sourcePeakNits = sourcePeakNits,
                    targetPeakNits = targetPeakNits,
                )
                yOut / yIn
            }
        }
    }

    internal fun resolveDynamicPeakNitsFromHistogram(
        histogram10Bit: IntArray,
        totalSamples: Int,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): Float {
        val ceiling = ceilingNitsFor(transferEncoding = transferEncoding)
        if (totalSamples <= 0) {
            return fallbackPeakNits.coerceIn(
                minimumValue = MIN_DYNAMIC_PEAK_NITS,
                maximumValue = ceiling,
            )
        }
        val nitsLut = nitsLutFor(transferEncoding = transferEncoding)
        val tailThreshold = max(
            1,
            totalSamples / DYNAMIC_PEAK_TAIL_DIVISOR,
        )
        var cumulative = 0
        var p9998Bin = 0
        for (bin in 1023 downTo 0) {
            cumulative += histogram10Bit[bin]
            if (cumulative >= tailThreshold) {
                p9998Bin = bin
                break
            }
        }
        val measuredNits = nitsLut[p9998Bin]
        return if (measuredNits <= 0f) {
            fallbackPeakNits.coerceIn(
                minimumValue = MIN_DYNAMIC_PEAK_NITS,
                maximumValue = ceiling,
            )
        } else {
            measuredNits.coerceIn(
                minimumValue = MIN_DYNAMIC_PEAK_NITS,
                maximumValue = ceiling,
            )
        }
    }

    /**
     * Streams a high-bit-depth HDR [Bitmap] (`RGBA_1010102` or `RGBA_F16`) directly through our
     * dynamic-peak `maxRGB` BT.2390 203-nit tone-mapper into a lossless 8-bit RGB PNG one scanline
     * at a time.
     *
     * Copies raw pixels into an off-heap direct [ByteBuffer] and processes a single row (~15-30 KB)
     * at a time on the Java heap, avoiding OOM on 4K multi-track Blu-ray REMUXes.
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
                val dynamicPeakNits = measureDynamicPeakNitsFrom10BitBuffer(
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
                    sourcePeakNits = dynamicPeakNits,
                    transferEncoding = transferEncoding,
                )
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
                val dynamicPeakNits = measureDynamicPeakNitsFromF16Buffer(
                    shortBuf = shortBuf,
                    width = width,
                    height = height,
                    rowBuf = rowHalf,
                    transferEncoding = transferEncoding,
                    fallbackPeakNits = sourcePeakNits,
                )
                shortBuf.rewind()
                val scaleByPqLut = buildBt2390ScaleLutByPq(sourcePeakNits = dynamicPeakNits)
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

    private fun measureDynamicPeakNitsFrom10BitBuffer(
        intBuf: IntBuffer,
        width: Int,
        height: Int,
        rowBuf: IntArray,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): Float {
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
        return resolveDynamicPeakNitsFromHistogram(
            histogram10Bit = histogram,
            totalSamples = totalSamples,
            transferEncoding = transferEncoding,
            fallbackPeakNits = fallbackPeakNits,
        )
    }

    private fun measureDynamicPeakNitsFromF16Buffer(
        shortBuf: ShortBuffer,
        width: Int,
        height: Int,
        rowBuf: ShortArray,
        transferEncoding: HdrTransferEncoding,
        fallbackPeakNits: Float,
    ): Float {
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
        return resolveDynamicPeakNitsFromHistogram(
            histogram10Bit = histogram,
            totalSamples = totalSamples,
            transferEncoding = transferEncoding,
            fallbackPeakNits = fallbackPeakNits,
        )
    }

    internal fun toneMapRgba1010102RowToRgb8(
        packedRow: IntArray,
        width: Int,
        nitsLut: FloatArray,
        scaleByCodeLut: FloatArray,
        outRgb: ByteArray,
    ) {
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
            )
            outRgb[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
            outRgb[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
            outRgb[outIdx++] = (argb and 0xFF).toByte()
        }
    }

    internal fun toneMapRgbaF16RowToRgb8(
        halfRow: ShortArray,
        width: Int,
        transferEncoding: HdrTransferEncoding,
        scaleByPqLut: FloatArray,
        outRgb: ByteArray,
    ) {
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

    internal fun toneMapMaxRgbNitsToArgb(
        rNits: Float,
        gNits: Float,
        bNits: Float,
        scale: Float,
    ): Int {
        val invTarget = scale / SDR_REFERENCE_WHITE_NITS
        val r2020 = rNits * invTarget
        val g2020 = gNits * invTarget
        val b2020 = bNits * invTarget

        // Exact ITU-R BT.2087 BT.2020 linear RGB -> BT.709 / sRGB linear RGB matrix.
        var r709 = 1.6604910f * r2020 - 0.5876411f * g2020 - 0.0728499f * b2020
        var g709 = -0.1245505f * r2020 + 1.1328999f * g2020 - 0.0083494f * b2020
        var b709 = -0.0181508f * r2020 - 0.1005789f * g2020 + 1.1187297f * b2020

        // Luminance-preserving gamut compression onto the BT.709 gamut boundary. Because maxRGB
        // BT.2390 already keeps all BT.2020 channels <= 1.0, bright saturated reds and flames keep
        // their fiery hue instead of washing out to white.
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

package dev.anilbeesetti.nextplayer.feature.player.screenshot

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrColorPipelineTest {

    @Test
    fun `pqOetf and pqEotf round-trip accurately across luminance range`() {
        val testNits = floatArrayOf(
            0f,
            1f,
            20f,
            50f,
            100f,
            203f,
            527f,
            1000f,
            4000f,
            10000f,
        )
        for (nits in testNits) {
            val pq = HdrColorPipeline.pqOetfFromNits(nits = nits)
            val recovered = HdrColorPipeline.pqEotfToNits(pq = pq)
            assertEquals(
                "PQ round-trip failed for $nits nits",
                nits,
                recovered,
                maxOf(
                    0.05f,
                    nits * 0.0005f,
                ),
            )
        }
    }

    @Test
    fun `hlgEotfToNits matches exact Media3 HLG OETF inverse`() {
        assertEquals(
            0f,
            HdrColorPipeline.hlgEotfToNits(hlg = 0f),
            1e-4f,
        )
        assertEquals(
            1000f / 12f,
            HdrColorPipeline.hlgEotfToNits(hlg = 0.5f),
            0.05f,
        )
        assertEquals(
            1000f,
            HdrColorPipeline.hlgEotfToNits(hlg = 1.0f),
            0.5f,
        )
    }

    @Test
    fun `parseSourcePeakNits extracts CTA-861-3 MaxCLL and MaxMastering`() {
        assertEquals(
            1000f,
            HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = null),
            1e-4f,
        )

        val strangerThingsMeta = buildCta861StaticInfo(
            maxMastering = 1000,
            maxCll = 527,
            maxFall = 95,
        )
        assertEquals(
            527f,
            HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = strangerThingsMeta),
            1e-4f,
        )

        val highPeakMeta = buildCta861StaticInfo(
            maxMastering = 4000,
            maxCll = 4000,
            maxFall = 400,
        )
        assertEquals(
            4000f,
            HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = highPeakMeta),
            1e-4f,
        )
        assertEquals(
            1000f,
            HdrColorPipeline.parseSourcePeakNits(
                hdrStaticInfo = highPeakMeta,
                maxCeilingNits = HdrColorPipeline.HLG_MAX_NITS,
            ),
            1e-4f,
        )

        val missingCllMeta = buildCta861StaticInfo(
            maxMastering = 800,
            maxCll = 0,
            maxFall = 0,
        )
        assertEquals(
            800f,
            HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = missingCllMeta),
            1e-4f,
        )
    }

    @Test
    fun `bt2390ToneMapNits preserves midtones 1 to 1 and rolls off highlights smoothly`() {
        // With Stranger Things MaxCLL = 527 nits -> knee is ~120 nits; 50 and 100 nits untouched.
        assertEquals(
            50f,
            HdrColorPipeline.bt2390ToneMapNits(
                yNits = 50f,
                sourcePeakNits = 527f,
            ),
            0.2f,
        )
        assertEquals(
            100f,
            HdrColorPipeline.bt2390ToneMapNits(
                yNits = 100f,
                sourcePeakNits = 527f,
            ),
            0.5f,
        )
        val atPeak = HdrColorPipeline.bt2390ToneMapNits(
            yNits = 527f,
            sourcePeakNits = 527f,
        )
        assertEquals(
            HdrColorPipeline.SDR_REFERENCE_WHITE_NITS,
            atPeak,
            0.5f,
        )
    }

    @Test
    fun `cinema Ultra HDR pipeline keeps midtones bright and reconstructs HDR highlights`() {
        val hlg50 = findClosest10BitHlg(targetNits = 50f)
        val hlg500 = findClosest10BitHlg(targetNits = 500f)
        val hlg1000 = 1023

        // 8x4 test grid: left 4x4 block = 50 nits (midtone), right 4x4 block = 500 nits (highlight)
        val width = 8
        val height = 4
        val pixels = IntArray(width * height) { idx ->
            val x = idx % width
            val code = if (x < 4) hlg50 else hlg500
            (3 shl 30) or (code shl 20) or (code shl 10) or code
        }

        val result = HdrColorPipeline.toneMapRgba1010102ToSdrAndGainmap(
            width = width,
            height = height,
            pixels = pixels,
            sourcePeakNits = 527f,
            computeGainmap = true,
        )

        // Left block (50 nits -> 50/203 = 0.2463 linear -> sRGB ~136/255, bright and natural).
        val midSdrR = (result.sdrArgb[0] ushr 16) and 0xFF
        assertTrue(
            "Expected bright ~136/255 midtone, got $midSdrR",
            midSdrR in 130..142,
        )

        // Right block (500 nits -> rolls off near white ~250-255/255).
        val hiSdrR = (result.sdrArgb[4] ushr 16) and 0xFF
        assertTrue(
            "Expected bright highlight near white, got $hiSdrR",
            hiSdrR >= 245,
        )

        // Verify Gainmap values (2x1 downscaled from 8x4 by factor 4).
        val gainmap = result.gainmapBytes
        assertNotNull(gainmap)
        assertEquals(
            2,
            result.gainmapWidth,
        )
        assertEquals(
            1,
            result.gainmapHeight,
        )
        val midGainByte = gainmap!![0].toInt() and 0xFF
        val hiGainByte = gainmap[1].toInt() and 0xFF
        assertTrue(
            "Midtone should need ~0 HDR gain boost, got $midGainByte",
            midGainByte <= 2,
        )

        // Reconstruct right block HDR nits from SDR base + Gainmap via ISO 21496-1 equation.
        val sdrLin = srgbByteToLinear(hiSdrR)
        val gainNorm = hiGainByte / 255.0
        val boost = exp(gainNorm * ln(HdrColorPipeline.ULTRA_HDR_MAX_BOOST.toDouble()))
        val eps = HdrColorPipeline.GAINMAP_EPSILON.toDouble()
        val reconstructedNits = ((sdrLin + eps) * boost - eps) *
            HdrColorPipeline.SDR_REFERENCE_WHITE_NITS
        assertEquals(
            "Ultra HDR gainmap should reconstruct ~500 nits",
            500.0,
            reconstructedNits,
            25.0,
        )

        // Verify 1000-nit peak reaches max gainmap byte ~255.
        val peakPixels = IntArray(16) {
            (3 shl 30) or (hlg1000 shl 20) or (hlg1000 shl 10) or hlg1000
        }
        val peakResult = HdrColorPipeline.toneMapRgba1010102ToSdrAndGainmap(
            width = 4,
            height = 4,
            pixels = peakPixels,
            sourcePeakNits = 1000f,
            computeGainmap = true,
        )
        val peakGainByte = peakResult.gainmapBytes!![0].toInt() and 0xFF
        assertTrue(
            "1000-nit peak should hit near-max gainmap, got $peakGainByte",
            peakGainByte >= 250,
        )
    }

    @Test
    fun `streaming row tone-mapping matches full-frame output bit-for-bit for 10-bit and F16`() {
        val width = 8
        val height = 3
        val sourcePeak = 4000f
        val scaleByCodeLut = HdrColorPipeline.buildBt2390ScaleLutFor10Bit(
            sourcePeakNits = sourcePeak,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
        )

        val packedPixels = IntArray(width * height) { idx ->
            val r = (idx * 41) and 0x3FF
            val g = (idx * 83 + 100) and 0x3FF
            val b = (idx * 29 + 500) and 0x3FF
            (3 shl 30) or (b shl 20) or (g shl 10) or r
        }
        val expected10Bit = HdrColorPipeline.toneMapRgba1010102ToSdrAndGainmap(
            width = width,
            height = height,
            pixels = packedPixels,
            sourcePeakNits = sourcePeak,
            computeGainmap = false,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
        ).sdrArgb

        val expectedPng = ByteArrayOutputStream().also { out ->
            LosslessPngEncoder.encodeRgb8SrgbFromArgb(
                width = width,
                height = height,
                argbPixels = expected10Bit,
                compressionLevel = 4,
                output = out,
            )
        }.toByteArray()

        val rowPacked = IntArray(width)
        val streamedPng = ByteArrayOutputStream().also { out ->
            LosslessPngEncoder.encodeRgb8SrgbRows(
                width = width,
                height = height,
                compressionLevel = 4,
                output = out,
            ) { y, rowRgb ->
                System.arraycopy(
                    packedPixels,
                    y * width,
                    rowPacked,
                    0,
                    width,
                )
                HdrColorPipeline.toneMapRgba1010102RowToRgb8(
                    packedRow = rowPacked,
                    width = width,
                    rowY = y,
                    nitsLut = HdrColorPipeline.pq10BitToNitsLut,
                    scaleByCodeLut = scaleByCodeLut,
                    outRgb = rowRgb,
                )
            }
        }.toByteArray()

        assertArrayEquals(
            expectedPng,
            streamedPng,
        )

        val halfSampleValues = shortArrayOf(
            0x0000.toShort(),
            0x3400.toShort(),
            0x3800.toShort(),
            0x3A00.toShort(),
            0x3C00.toShort(),
        )
        val halfPixels = ShortArray(width * height * 4) { idx ->
            halfSampleValues[idx % halfSampleValues.size]
        }
        val expectedF16 = HdrColorPipeline.toneMapRgbaF16ToSdrAndGainmap(
            width = width,
            height = height,
            halfChannels = halfPixels,
            sourcePeakNits = sourcePeak,
            computeGainmap = false,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
        ).sdrArgb

        val scaleByPqLut = HdrColorPipeline.buildBt2390ScaleLutByPq(sourcePeakNits = sourcePeak)
        val rowHalf = ShortArray(width * 4)
        val rowRgb = ByteArray(width * 3)
        for (y in 0 until height) {
            System.arraycopy(
                halfPixels,
                y * width * 4,
                rowHalf,
                0,
                width * 4,
            )
            HdrColorPipeline.toneMapRgbaF16RowToRgb8(
                halfRow = rowHalf,
                width = width,
                rowY = y,
                transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
                scaleByPqLut = scaleByPqLut,
                outRgb = rowRgb,
            )
            for (x in 0 until width) {
                val argb = expectedF16[y * width + x]
                assertEquals(
                    (argb ushr 16) and 0xFF,
                    rowRgb[x * 3].toInt() and 0xFF,
                )
                assertEquals(
                    (argb ushr 8) and 0xFF,
                    rowRgb[x * 3 + 1].toInt() and 0xFF,
                )
                assertEquals(
                    argb and 0xFF,
                    rowRgb[x * 3 + 2].toInt() and 0xFF,
                )
            }
        }
    }

    @Test
    fun `pq passthrough via hlg round-trip preserves full 0 to 10000 nit range without clipping`() {
        val testNits = floatArrayOf(
            0.5f,
            18f,
            100f,
            203f,
            1000f,
            2500f,
            4000f,
            10000f,
        )
        for (nits in testNits) {
            // Simulate PqEncodingGlEffect -> FrameReader hlgOetf -> 10-bit quantization -> decode.
            val pq = HdrColorPipeline.pqOetfFromNits(nits = nits)
            val preHlg = HdrColorPipeline.hlgEotfToNits(hlg = pq) / HdrColorPipeline.HLG_MAX_NITS
            val frameReaderOut = HdrColorPipeline.hlgOetfFromNormalized(linear = preHlg)
            val code10Bit = (frameReaderOut * 1023f + 0.5f).toInt().coerceIn(
                minimumValue = 0,
                maximumValue = 1023,
            )
            val recoveredNits = HdrColorPipeline.pq10BitToNitsLut[code10Bit]
            assertEquals(
                "10-bit PQ passthrough mismatch for $nits nits",
                nits,
                recoveredNits,
                maxOf(
                    0.5f,
                    nits * 0.015f,
                ),
            )
        }
    }

    @Test
    fun `maxRGB PQ-Mobius preserves fiery red lasers and 4000-nit rocket highlight detail`() {
        val sourcePeak = 4000f

        // Bright 3500-nit red laser: should remain vivid red-orange, not blow out to white.
        val laserMax = 3500f
        val laserScale = HdrColorPipeline.toneMapHighlightPreservingNits(
            yNits = laserMax,
            sourcePeakNits = sourcePeak,
        ) / laserMax
        val laserArgb = HdrColorPipeline.toneMapMaxRgbNitsToArgb(
            rNits = 3500f,
            gNits = 350f,
            bNits = 150f,
            scale = laserScale,
        )
        val laserR = (laserArgb ushr 16) and 0xFF
        val laserG = (laserArgb ushr 8) and 0xFF
        val laserB = laserArgb and 0xFF
        assertTrue(
            "Laser red channel should stay strong, got R=$laserR",
            laserR >= 245,
        )
        assertTrue(
            "Laser green/blue must not wash out to white, got RGB=($laserR,$laserG,$laserB)",
            laserG < 165 && laserB < 165,
        )

        // 3800-nit warm thruster flame vs 4000-nit white core must retain highlight detail.
        val flameScale = HdrColorPipeline.toneMapHighlightPreservingNits(
            yNits = 3800f,
            sourcePeakNits = sourcePeak,
        ) / 3800f
        val flameArgb = HdrColorPipeline.toneMapMaxRgbNitsToArgb(
            rNits = 3800f,
            gNits = 2600f,
            bNits = 1600f,
            scale = flameScale,
        )
        val flameR = (flameArgb ushr 16) and 0xFF
        val flameG = (flameArgb ushr 8) and 0xFF
        val flameB = flameArgb and 0xFF
        assertTrue(
            "Thruster flame should keep warm orange-peach gradation, got ($flameR,$flameG,$flameB)",
            flameR > flameG && flameG > flameB && flameB < 230,
        )

        // Glowing 1500-nit blue eye should gently desaturate toward icy white-blue like madVR.
        val eyeScale = HdrColorPipeline.toneMapHighlightPreservingNits(
            yNits = 1500f,
            sourcePeakNits = sourcePeak,
        ) / 1500f
        val eyeArgb = HdrColorPipeline.toneMapMaxRgbNitsToArgb(
            rNits = 675f,
            gNits = 975f,
            bNits = 1500f,
            scale = eyeScale,
        )
        val eyeR = (eyeArgb ushr 16) and 0xFF
        val eyeG = (eyeArgb ushr 8) and 0xFF
        val eyeB = eyeArgb and 0xFF
        assertTrue(
            "Blue eye should be luminous icy blue-white, got ($eyeR,$eyeG,$eyeB)",
            eyeB >= 235 && eyeG in 200..235 && eyeR in 150..220,
        )
    }

    @Test
    fun `PQ-Mobius highlight shoulder is strictly monotonic and preserves sunlit branches`() {
        val testPeaks = floatArrayOf(
            280f,
            527f,
            1000f,
            4000f,
            5180f,
            10000f,
        )
        for (peak in testPeaks) {
            var previous = -1f
            for (code in 0..1023) {
                val nits = HdrColorPipeline.pq10BitToNitsLut[code]
                val mapped = HdrColorPipeline.toneMapHighlightPreservingNits(
                    yNits = nits,
                    sourcePeakNits = peak,
                )
                assertTrue(
                    "Curve must be monotonic at peak=$peak code=$code ($mapped < $previous)",
                    mapped >= previous - 1e-4f,
                )
                assertTrue(
                    "Curve must never overshoot 203 nits at peak=$peak (got $mapped)",
                    mapped <= HdrColorPipeline.SDR_REFERENCE_WHITE_NITS + 1e-4f,
                )
                previous = mapped
            }
            // Shadows and skin up to 50 nits stay strictly 1:1 untouched.
            assertEquals(
                30f,
                HdrColorPipeline.toneMapHighlightPreservingNits(
                    yNits = 30f,
                    sourcePeakNits = peak,
                ),
                0.05f,
            )
            assertEquals(
                50f,
                HdrColorPipeline.toneMapHighlightPreservingNits(
                    yNits = 50f,
                    sourcePeakNits = peak,
                ),
                0.05f,
            )
        }

        // Gemini Man sunlit palm tip (520 nits) vs bright sky (900 nits) at 1000-nit floor must
        // maintain clear separation instead of collapsing together into clipped 254-255 white.
        val tipScale = HdrColorPipeline.toneMapHighlightPreservingNits(
            yNits = 520f,
            sourcePeakNits = 1000f,
        ) / 520f
        val tipArgb = HdrColorPipeline.toneMapMaxRgbNitsToArgb(
            rNits = 400f,
            gNits = 520f,
            bNits = 450f,
            scale = tipScale,
        )
        val skyScale = HdrColorPipeline.toneMapHighlightPreservingNits(
            yNits = 900f,
            sourcePeakNits = 1000f,
        ) / 900f
        val skyArgb = HdrColorPipeline.toneMapMaxRgbNitsToArgb(
            rNits = 650f,
            gNits = 820f,
            bNits = 900f,
            scale = skyScale,
        )
        val tipB = tipArgb and 0xFF
        val skyB = skyArgb and 0xFF
        assertTrue(
            "Sunlit palm tip must stay well below white clipping, got tipB=$tipB",
            tipB <= 230,
        )
        assertTrue(
            "Bright sky must separate clearly from palm tip (skyB=$skyB, tipB=$tipB)",
            skyB - tipB >= 20,
        )
    }

    @Test
    fun `soft gamut compression is C1 smooth and Bayer 8x8 dithering is unbiased`() {
        // In-gamut distances <= threshold remain 100% untouched.
        assertEquals(
            0.5f,
            HdrColorPipeline.softCompressGamutDistance(
                distance = 0.5f,
                threshold = 0.82f,
            ),
            1e-6f,
        )
        assertEquals(
            0.82f,
            HdrColorPipeline.softCompressGamutDistance(
                distance = 0.82f,
                threshold = 0.82f,
            ),
            1e-6f,
        )
        // Out-of-gamut excursions stay strictly < 1.0 and monotonic with no hard kink.
        val c1 = HdrColorPipeline.softCompressGamutDistance(
            distance = 1.0f,
            threshold = 0.82f,
        )
        val c2 = HdrColorPipeline.softCompressGamutDistance(
            distance = 2.0f,
            threshold = 0.82f,
        )
        assertTrue(c1 > 0.82f && c1 < c2 && c2 < 1.0f)

        // Pure black stays 0 and pure white stays 255 across all 64 Bayer thresholds.
        assertEquals(
            64,
            HdrColorPipeline.bayer8x8Lut.size,
        )
        var sumAtHalfStep = 0
        val linearFor242Half = srgbByteToLinear(242).toFloat().let { lo ->
            val hi = srgbByteToLinear(243).toFloat()
            (lo + hi) * 0.5f
        }
        for (dither in HdrColorPipeline.bayer8x8Lut) {
            assertEquals(
                0,
                HdrColorPipeline.quantizeLinearToSrgbByte(
                    linear = 0f,
                    ditherOffset = dither,
                ),
            )
            assertEquals(
                255,
                HdrColorPipeline.quantizeLinearToSrgbByte(
                    linear = 1f,
                    ditherOffset = dither,
                ),
            )
            sumAtHalfStep += HdrColorPipeline.quantizeLinearToSrgbByte(
                linear = linearFor242Half,
                ditherOffset = dither,
            )
        }
        // Across 64 Bayer cells, a .5 fractional sRGB value averages cleanly to ~242.5.
        val avg = sumAtHalfStep / 64.0
        assertEquals(
            242.5,
            avg,
            0.1,
        )
    }

    @Test
    fun `dynamic histogram peak detects 4000-nit highlights and ignores single-pixel spikes`() {
        val histogram = IntArray(1024)
        val midBin = (HdrColorPipeline.pqOetfFromNits(nits = 100f) * 1023f).toInt()
        val flameBin = (HdrColorPipeline.pqOetfFromNits(nits = 3500f) * 1023f).toInt()
        histogram[midBin] = 1_990_000
        histogram[flameBin] = 9_999
        histogram[1023] = 1 // 1-pixel 10000-nit spike

        val peak = HdrColorPipeline.resolveDynamicPeakNitsFromHistogram(
            histogram10Bit = histogram,
            totalSamples = 2_000_000,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
            fallbackPeakNits = 1000f,
        )
        assertEquals(
            3500f,
            peak,
            150f,
        )
    }

    @Test
    fun `frame tone metrics enforce metadata floor and adapt exposure only on high-FALL scenes`() {
        // Normal dark/overcast cinema frame (FALL ~40 nits, peak ~600 nits) on a 5180-nit disc:
        // peak floors at 1000 nits (not 600), and exposure stays 1.0 untouched.
        val doorwayHist = IntArray(1024)
        val darkBin = (HdrColorPipeline.pqOetfFromNits(nits = 15f) * 1023f).toInt()
        val skyBin = (HdrColorPipeline.pqOetfFromNits(nits = 600f) * 1023f).toInt()
        doorwayHist[darkBin] = 1_850_000
        doorwayHist[skyBin] = 150_000
        val doorwayMetrics = HdrColorPipeline.resolveFrameToneMetricsFromHistogram(
            histogram10Bit = doorwayHist,
            totalSamples = 2_000_000,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
            fallbackPeakNits = 5180f,
        )
        assertEquals(
            1000f,
            doorwayMetrics.effectivePeakNits,
            1f,
        )
        assertEquals(
            1.0f,
            doorwayMetrics.exposureScale,
            1e-4f,
        )

        // Bright high-FALL daylight scene (Gemini Man MaxFALL ~600 nits, peak ~2000 nits):
        // exposure smoothly pulls down without darkening below MIN_HIGH_FALL_EXPOSURE_SCALE.
        val brightHist = IntArray(1024)
        val foliageBin = (HdrColorPipeline.pqOetfFromNits(nits = 400f) * 1023f).toInt()
        val sunSkyBin = (HdrColorPipeline.pqOetfFromNits(nits = 2000f) * 1023f).toInt()
        brightHist[foliageBin] = 1_600_000
        brightHist[sunSkyBin] = 400_000
        val brightMetrics = HdrColorPipeline.resolveFrameToneMetricsFromHistogram(
            histogram10Bit = brightHist,
            totalSamples = 2_000_000,
            transferEncoding = HdrTransferEncoding.PQ_10000_NITS,
            fallbackPeakNits = 5180f,
        )
        assertEquals(
            2000f,
            brightMetrics.effectivePeakNits,
            150f,
        )
        assertTrue(
            "High-FALL daylight frame should adapt exposure, got ${brightMetrics.exposureScale}",
            brightMetrics.exposureScale in HdrColorPipeline.MIN_HIGH_FALL_EXPOSURE_SCALE..0.75f,
        )
    }

    private fun buildCta861StaticInfo(
        maxMastering: Int,
        maxCll: Int,
        maxFall: Int,
    ): ByteArray {
        val data = ByteArray(25)
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0)
        repeat(8) { buf.putShort(0) }
        buf.putShort(maxMastering.toShort())
        buf.putShort(1)
        buf.putShort(maxCll.toShort())
        buf.putShort(maxFall.toShort())
        return data
    }

    private fun findClosest10BitHlg(targetNits: Float): Int {
        var bestIdx = 0
        var bestDiff = Float.MAX_VALUE
        for (i in 0 until 1024) {
            val diff = abs(HdrColorPipeline.hlg10BitToNitsLut[i] - targetNits)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun srgbByteToLinear(value: Int): Double {
        val s = value / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}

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
            1000f,
            HdrColorPipeline.parseSourcePeakNits(hdrStaticInfo = highPeakMeta),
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
        val sourcePeak = 527f
        val scaleLut = HdrColorPipeline.buildBt2390ScaleLut(sourcePeakNits = sourcePeak)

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
                    scaleLut = scaleLut,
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
        ).sdrArgb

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
                scaleLut = scaleLut,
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

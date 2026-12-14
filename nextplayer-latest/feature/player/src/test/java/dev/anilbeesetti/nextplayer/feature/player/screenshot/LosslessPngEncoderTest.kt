package dev.anilbeesetti.nextplayer.feature.player.screenshot

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessPngEncoderTest {

    @Test
    fun `scale10BitTo16Bit expands endpoints and mid values exactly`() {
        assertEquals(
            0,
            LosslessPngEncoder.scale10BitTo16Bit(0),
        )
        assertEquals(
            65_535,
            LosslessPngEncoder.scale10BitTo16Bit(1023),
        )
        assertEquals(
            32_800,
            LosslessPngEncoder.scale10BitTo16Bit(512),
        )
        assertEquals(
            0,
            LosslessPngEncoder.scale10BitTo16Bit(-5),
        )
        assertEquals(
            65_535,
            LosslessPngEncoder.scale10BitTo16Bit(2000),
        )
    }

    @Test
    fun `halfFloatToUnitFloat decodes IEEE 754 binary16 accurately`() {
        assertEquals(
            0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x0000.toShort()),
            1e-6f,
        )
        assertEquals(
            0.5f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x3800.toShort()),
            1e-6f,
        )
        assertEquals(
            1.0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x3C00.toShort()),
            1e-6f,
        )
        // Values > 1.0 (e.g. 2.0f = 0x4000) clamp to 1.0f; negative values clamp to 0.0f.
        assertEquals(
            1.0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x4000.toShort()),
            1e-6f,
        )
        assertEquals(
            0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0xBC00.toShort()),
            1e-6f,
        )
        // NaN (0x7E00) becomes 0f safely.
        assertEquals(
            0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x7E00.toShort()),
            1e-6f,
        )
    }

    @Test
    fun `encodeRgb16FromRgba1010102 produces valid 16-bit lossless HDR PNG with cICP`() {
        val width = 3
        val height = 2
        val expected10Bit = arrayOf(
            intArrayOf(
                1023,
                0,
                512,
            ),
            intArrayOf(
                256,
                768,
                128,
            ),
            intArrayOf(
                0,
                1023,
                1023,
            ),
            intArrayOf(
                50,
                100,
                150,
            ),
            intArrayOf(
                999,
                888,
                777,
            ),
            intArrayOf(
                1,
                2,
                3,
            ),
        )
        val packed = IntArray(width * height) { idx ->
            val (r, g, b) = expected10Bit[idx]
            (3 shl 30) or (b shl 20) or (g shl 10) or r
        }

        val out = ByteArrayOutputStream()
        LosslessPngEncoder.encodeRgb16FromRgba1010102(
            width = width,
            height = height,
            pixels = packed,
            cicp = LosslessPngEncoder.CicpColorInfo.BT2020_HLG,
            output = out,
        )

        val png = out.toByteArray()
        val parsed = parseAndVerifyPng(png = png)

        assertEquals(
            width,
            parsed.width,
        )
        assertEquals(
            height,
            parsed.height,
        )
        assertEquals(
            16,
            parsed.bitDepth,
        )
        assertEquals(
            2,
            parsed.colorType,
        )
        assertNotNull(parsed.cicpBytes)
        assertArrayEquals(
            byteArrayOf(
                9,
                18,
                0,
                1,
            ),
            parsed.cicpBytes,
        )
        assertTrue(parsed.cicpBeforeIdat)

        // Verify bit-for-bit lossless pixel round-trip after PNG Sub unfiltering.
        val rawRgb16 = decodeSubFilteredRgb16(
            idat = parsed.idatData,
            width = width,
            height = height,
        )
        for (i in expected10Bit.indices) {
            val base = i * 6
            val r = ((rawRgb16[base].toInt() and 0xFF) shl 8) or
                (rawRgb16[base + 1].toInt() and 0xFF)
            val g = ((rawRgb16[base + 2].toInt() and 0xFF) shl 8) or
                (rawRgb16[base + 3].toInt() and 0xFF)
            val b = ((rawRgb16[base + 4].toInt() and 0xFF) shl 8) or
                (rawRgb16[base + 5].toInt() and 0xFF)
            assertEquals(
                LosslessPngEncoder.scale10BitTo16Bit(expected10Bit[i][0]),
                r,
            )
            assertEquals(
                LosslessPngEncoder.scale10BitTo16Bit(expected10Bit[i][1]),
                g,
            )
            assertEquals(
                LosslessPngEncoder.scale10BitTo16Bit(expected10Bit[i][2]),
                b,
            )
        }
    }

    @Test
    fun `encodeRgb16FromRgbaF16 produces valid 16-bit lossless HDR PNG with PQ cICP`() {
        val width = 2
        val height = 1
        // Pixel 0: (1.0, 0.5, 0.0, 1.0); Pixel 1: (0.0, 1.0, 0.5, 1.0)
        val halfChannels = shortArrayOf(
            0x3C00.toShort(),
            0x3800.toShort(),
            0x0000.toShort(),
            0x3C00.toShort(),
            0x0000.toShort(),
            0x3C00.toShort(),
            0x3800.toShort(),
            0x3C00.toShort(),
        )

        val out = ByteArrayOutputStream()
        LosslessPngEncoder.encodeRgb16FromRgbaF16(
            width = width,
            height = height,
            halfChannels = halfChannels,
            cicp = LosslessPngEncoder.CicpColorInfo.BT2020_PQ,
            output = out,
        )

        val parsed = parseAndVerifyPng(png = out.toByteArray())
        assertArrayEquals(
            byteArrayOf(
                9,
                16,
                0,
                1,
            ),
            parsed.cicpBytes,
        )
        val rawRgb16 = decodeSubFilteredRgb16(
            idat = parsed.idatData,
            width = width,
            height = height,
        )
        val r0 = ((rawRgb16[0].toInt() and 0xFF) shl 8) or (rawRgb16[1].toInt() and 0xFF)
        val g0 = ((rawRgb16[2].toInt() and 0xFF) shl 8) or (rawRgb16[3].toInt() and 0xFF)
        val b0 = ((rawRgb16[4].toInt() and 0xFF) shl 8) or (rawRgb16[5].toInt() and 0xFF)
        assertEquals(
            65_535,
            r0,
        )
        assertEquals(
            32_768,
            g0,
        )
        assertEquals(
            0,
            b0,
        )
    }

    @Test
    fun `encodeRgb16FromRgba1010102 with convertHlgToPq outputs exact PQ 16-bit PNG`() {
        // HLG 0.5 -> 83.33 nits -> PQ ~0.489 (~32046); HLG 1.0 -> 1000 nits -> PQ ~0.752 (~49270)
        val hlgMid = 512
        val hlgMax = 1023
        val pixels = intArrayOf(
            (3 shl 30) or (hlgMax shl 20) or (hlgMid shl 10) or 0,
        )

        val out = ByteArrayOutputStream()
        LosslessPngEncoder.encodeRgb16FromRgba1010102(
            width = 1,
            height = 1,
            pixels = pixels,
            cicp = LosslessPngEncoder.CicpColorInfo.BT2020_PQ,
            convertHlgToPq = true,
            output = out,
        )

        val parsed = parseAndVerifyPng(png = out.toByteArray())
        assertArrayEquals(
            byteArrayOf(
                9,
                16,
                0,
                1,
            ),
            parsed.cicpBytes,
        )
        val rawRgb16 = decodeSubFilteredRgb16(
            idat = parsed.idatData,
            width = 1,
            height = 1,
        )
        val r = ((rawRgb16[0].toInt() and 0xFF) shl 8) or (rawRgb16[1].toInt() and 0xFF)
        val g = ((rawRgb16[2].toInt() and 0xFF) shl 8) or (rawRgb16[3].toInt() and 0xFF)
        val b = ((rawRgb16[4].toInt() and 0xFF) shl 8) or (rawRgb16[5].toInt() and 0xFF)
        assertEquals(
            0,
            r,
        )
        assertEquals(
            HdrColorPipeline.hlg10BitToPq16BitLut[hlgMid],
            g,
        )
        assertEquals(
            HdrColorPipeline.hlg10BitToPq16BitLut[hlgMax],
            b,
        )
    }

    private data class ParsedPng(
        val width: Int,
        val height: Int,
        val bitDepth: Int,
        val colorType: Int,
        val cicpBytes: ByteArray?,
        val cicpBeforeIdat: Boolean,
        val idatData: ByteArray,
    )

    private fun parseAndVerifyPng(png: ByteArray): ParsedPng {
        val expectedSig = byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
        )
        assertArrayEquals(
            expectedSig,
            png.copyOfRange(
                0,
                8,
            ),
        )

        val buf = ByteBuffer.wrap(png).order(ByteOrder.BIG_ENDIAN)
        buf.position(8)

        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = 0
        var cicpBytes: ByteArray? = null
        var seenIdat = false
        var cicpBeforeIdat = false
        var seenIend = false
        val idatStream = ByteArrayOutputStream()

        while (buf.hasRemaining()) {
            val length = buf.int
            val typeBytes = ByteArray(4)
            buf.get(typeBytes)
            val type = String(
                typeBytes,
                Charsets.US_ASCII,
            )
            val data = ByteArray(length)
            buf.get(data)
            val storedCrc = buf.int

            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            assertEquals(
                "CRC mismatch for chunk $type",
                crc.value.toInt(),
                storedCrc,
            )

            when (type) {
                "IHDR" -> {
                    val ihdr = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
                    width = ihdr.int
                    height = ihdr.int
                    bitDepth = ihdr.get().toInt() and 0xFF
                    colorType = ihdr.get().toInt() and 0xFF
                }

                "cICP" -> {
                    cicpBytes = data
                    cicpBeforeIdat = !seenIdat
                }

                "IDAT" -> {
                    seenIdat = true
                    idatStream.write(data)
                }

                "IEND" -> {
                    seenIend = true
                }
            }
        }
        assertTrue(seenIend)
        return ParsedPng(
            width = width,
            height = height,
            bitDepth = bitDepth,
            colorType = colorType,
            cicpBytes = cicpBytes,
            cicpBeforeIdat = cicpBeforeIdat,
            idatData = idatStream.toByteArray(),
        )
    }

    private fun decodeSubFilteredRgb16(
        idat: ByteArray,
        width: Int,
        height: Int,
    ): ByteArray {
        val inflater = Inflater()
        val decompressed = ByteArrayOutputStream()
        val temp = ByteArray(4096)
        try {
            inflater.setInput(idat)
            while (!inflater.finished()) {
                val n = inflater.inflate(temp)
                if (n <= 0) break
                decompressed.write(
                    temp,
                    0,
                    n,
                )
            }
        } finally {
            inflater.end()
        }

        val scanlines = decompressed.toByteArray()
        val rowBytes = width * 6
        val output = ByteArray(rowBytes * height)
        for (y in 0 until height) {
            val srcOffset = y * (rowBytes + 1)
            val filterType = scanlines[srcOffset].toInt() and 0xFF
            assertEquals(
                1,
                filterType,
            )
            val dstOffset = y * rowBytes
            for (i in 0 until rowBytes) {
                val filtered = scanlines[srcOffset + 1 + i].toInt() and 0xFF
                val left = if (i >= 6) output[dstOffset + i - 6].toInt() and 0xFF else 0
                output[dstOffset + i] = ((filtered + left) and 0xFF).toByte()
            }
        }
        return output
    }
}

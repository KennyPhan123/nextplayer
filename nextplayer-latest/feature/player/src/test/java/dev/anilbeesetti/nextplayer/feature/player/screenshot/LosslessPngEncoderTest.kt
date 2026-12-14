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
        assertEquals(
            0f,
            LosslessPngEncoder.halfFloatToUnitFloat(0x7E00.toShort()),
            1e-6f,
        )
    }

    @Test
    fun `encodeRgb8SrgbFromArgb round-trips bit-for-bit across compression levels 0 to 9`() {
        val width = 32
        val height = 16
        val argbPixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            val r = (x * 8) and 0xFF
            val g = (y * 16) and 0xFF
            val b = ((x + y) * 5) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val sizesByLevel = mutableMapOf<Int, Int>()
        for (level in listOf(
            0,
            1,
            4,
            9,
        )) {
            val out = ByteArrayOutputStream()
            LosslessPngEncoder.encodeRgb8SrgbFromArgb(
                width = width,
                height = height,
                argbPixels = argbPixels,
                compressionLevel = level,
                output = out,
            )
            val png = out.toByteArray()
            sizesByLevel[level] = png.size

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
                8,
                parsed.bitDepth,
            )
            assertEquals(
                2,
                parsed.colorType,
            )
            assertTrue(parsed.hasSrgbChunk)
            assertTrue(parsed.hasGamaChunk)
            assertNotNull(parsed.cicpBytes)
            assertArrayEquals(
                byteArrayOf(
                    1,
                    13,
                    0,
                    1,
                ),
                parsed.cicpBytes,
            )
            assertTrue(parsed.cicpBeforeIdat)

            val rawRgb8 = decodeRgb8Scanlines(
                idat = parsed.idatData,
                width = width,
                height = height,
                expectedFilter = if (level == 0) 0 else 1,
            )
            for (i in argbPixels.indices) {
                val base = i * 3
                val expectedR = (argbPixels[i] ushr 16) and 0xFF
                val expectedG = (argbPixels[i] ushr 8) and 0xFF
                val expectedB = argbPixels[i] and 0xFF
                assertEquals(
                    expectedR,
                    rawRgb8[base].toInt() and 0xFF,
                )
                assertEquals(
                    expectedG,
                    rawRgb8[base + 1].toInt() and 0xFF,
                )
                assertEquals(
                    expectedB,
                    rawRgb8[base + 2].toInt() and 0xFF,
                )
            }
        }

        // Level 9 compressed PNG must be strictly smaller than level 0 uncompressed PNG.
        assertTrue(sizesByLevel[9]!! < sizesByLevel[0]!!)
    }

    private data class ParsedPng(
        val width: Int,
        val height: Int,
        val bitDepth: Int,
        val colorType: Int,
        val hasSrgbChunk: Boolean,
        val hasGamaChunk: Boolean,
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
        var hasSrgb = false
        var hasGama = false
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

                "sRGB" -> hasSrgb = true

                "gAMA" -> hasGama = true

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
            hasSrgbChunk = hasSrgb,
            hasGamaChunk = hasGama,
            cicpBytes = cicpBytes,
            cicpBeforeIdat = cicpBeforeIdat,
            idatData = idatStream.toByteArray(),
        )
    }

    private fun decodeRgb8Scanlines(
        idat: ByteArray,
        width: Int,
        height: Int,
        expectedFilter: Int,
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
        val rowBytes = width * 3
        val output = ByteArray(rowBytes * height)
        for (y in 0 until height) {
            val srcOffset = y * (rowBytes + 1)
            val filterType = scanlines[srcOffset].toInt() and 0xFF
            assertEquals(
                expectedFilter,
                filterType,
            )
            val dstOffset = y * rowBytes
            if (filterType == 0) {
                System.arraycopy(
                    scanlines,
                    srcOffset + 1,
                    output,
                    dstOffset,
                    rowBytes,
                )
            } else {
                for (i in 0 until rowBytes) {
                    val filtered = scanlines[srcOffset + 1 + i].toInt() and 0xFF
                    val left = if (i >= 3) output[dstOffset + i - 3].toInt() and 0xFF else 0
                    output[dstOffset + i] = ((filtered + left) and 0xFF).toByte()
                }
            }
        }
        return output
    }
}

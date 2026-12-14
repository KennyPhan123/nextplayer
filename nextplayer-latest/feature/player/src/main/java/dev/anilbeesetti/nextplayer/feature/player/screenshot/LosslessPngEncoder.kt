package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.graphics.Bitmap
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Lossless 8-bit Truecolor RGB PNG encoder with configurable DEFLATE compression level (0-9),
 * matching `mpv`'s `screenshot-png-compression` behavior.
 *
 * Emits standard `sRGB`, `gAMA` (1/2.2), and `cICP` (BT.709 / sRGB / Full) metadata chunks and
 * strips the unused alpha channel so opaque video frames save cleanly as 8-bit RGB PNG.
 */
object LosslessPngEncoder {
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )
    private const val COLOR_TYPE_TRUECOLOR_RGB = 2
    private const val BIT_DEPTH_8 = 8
    private const val FILTER_NONE = 0
    private const val FILTER_SUB = 1
    private const val BYTES_PER_PIXEL_RGB8 = 3
    private const val IDAT_CHUNK_SIZE = 65_536
    private const val SRGB_GAMMA_SCALED = 45_455

    const val MIN_COMPRESSION_LEVEL = 0
    const val MAX_COMPRESSION_LEVEL = 9
    const val DEFAULT_COMPRESSION_LEVEL = 4

    fun encodeSdrBitmapToRgb8Png(
        bitmap: Bitmap,
        compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
        output: OutputStream,
    ): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false

        val pixels = IntArray(width * height)
        bitmap.getPixels(
            pixels,
            0,
            width,
            0,
            0,
            width,
            height,
        )
        encodeRgb8SrgbFromArgb(
            width = width,
            height = height,
            argbPixels = pixels,
            compressionLevel = compressionLevel,
            output = output,
        )
        return true
    }

    internal fun encodeRgb8SrgbFromArgb(
        width: Int,
        height: Int,
        argbPixels: IntArray,
        compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
        output: OutputStream,
    ) {
        require(argbPixels.size >= width * height) {
            "Pixel buffer too small for ${width}x$height"
        }
        val level = compressionLevel.coerceIn(
            minimumValue = MIN_COMPRESSION_LEVEL,
            maximumValue = MAX_COMPRESSION_LEVEL,
        )
        val useSubFilter = level > 0

        output.write(PNG_SIGNATURE)

        val ihdr = ByteArray(13)
        writeIntBe(
            dest = ihdr,
            offset = 0,
            value = width,
        )
        writeIntBe(
            dest = ihdr,
            offset = 4,
            value = height,
        )
        ihdr[8] = BIT_DEPTH_8.toByte()
        ihdr[9] = COLOR_TYPE_TRUECOLOR_RGB.toByte()
        ihdr[10] = 0
        ihdr[11] = 0
        ihdr[12] = 0
        writeChunk(
            output = output,
            type = "IHDR",
            data = ihdr,
            length = ihdr.size,
        )

        // Standard sRGB + gAMA (0.45455) + cICP (BT.709 primaries, sRGB transfer, RGB, Full)
        writeChunk(
            output = output,
            type = "sRGB",
            data = byteArrayOf(0),
            length = 1,
        )
        val gammaData = ByteArray(4)
        writeIntBe(
            dest = gammaData,
            offset = 0,
            value = SRGB_GAMMA_SCALED,
        )
        writeChunk(
            output = output,
            type = "gAMA",
            data = gammaData,
            length = gammaData.size,
        )
        val cicpData = byteArrayOf(
            1,
            13,
            0,
            1,
        )
        writeChunk(
            output = output,
            type = "cICP",
            data = cicpData,
            length = cicpData.size,
        )

        val rowBytes = width * BYTES_PER_PIXEL_RGB8
        val rowRaw = ByteArray(rowBytes)
        val filteredRow = ByteArray(rowBytes + 1)
        filteredRow[0] = (if (useSubFilter) FILTER_SUB else FILTER_NONE).toByte()

        val deflater = Deflater(level)
        val compressedBuf = ByteArray(IDAT_CHUNK_SIZE)
        try {
            for (y in 0 until height) {
                val rowOffset = y * width
                var outIdx = 0
                for (x in 0 until width) {
                    val argb = argbPixels[rowOffset + x]
                    rowRaw[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
                    rowRaw[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
                    rowRaw[outIdx++] = (argb and 0xFF).toByte()
                }
                if (useSubFilter) {
                    for (i in 0 until BYTES_PER_PIXEL_RGB8.coerceAtMost(rowBytes)) {
                        filteredRow[i + 1] = rowRaw[i]
                    }
                    for (i in BYTES_PER_PIXEL_RGB8 until rowBytes) {
                        val diff = (rowRaw[i].toInt() and 0xFF) -
                            (rowRaw[i - BYTES_PER_PIXEL_RGB8].toInt() and 0xFF)
                        filteredRow[i + 1] = (diff and 0xFF).toByte()
                    }
                } else {
                    System.arraycopy(
                        rowRaw,
                        0,
                        filteredRow,
                        1,
                        rowBytes,
                    )
                }
                deflater.setInput(filteredRow)
                while (!deflater.needsInput()) {
                    val count = deflater.deflate(compressedBuf)
                    if (count > 0) {
                        writeChunk(
                            output = output,
                            type = "IDAT",
                            data = compressedBuf,
                            length = count,
                        )
                    }
                }
            }
            deflater.finish()
            while (!deflater.finished()) {
                val count = deflater.deflate(compressedBuf)
                if (count > 0) {
                    writeChunk(
                        output = output,
                        type = "IDAT",
                        data = compressedBuf,
                        length = count,
                    )
                }
            }
        } finally {
            deflater.end()
        }

        writeChunk(
            output = output,
            type = "IEND",
            data = ByteArray(0),
            length = 0,
        )
        output.flush()
    }

    /** Pure-JVM IEEE-754 binary16 to Float conversion clamped to [0f, 1f]. */
    internal fun halfFloatToUnitFloat(halfBits: Short): Float {
        val h = halfBits.toInt() and 0xFFFF
        val sign = (h and 0x8000) ushr 15
        val exp = (h and 0x7C00) ushr 10
        val mant = h and 0x03FF

        val floatValue = when (exp) {
            0 -> {
                if (mant == 0) {
                    0f
                } else {
                    val subnormal = (mant / 1024.0f) * (1.0f / 16384.0f)
                    if (sign == 1) -subnormal else subnormal
                }
            }

            31 -> {
                if (mant != 0 || sign == 1) 0f else 1f
            }

            else -> {
                val fBits = (sign shl 31) or ((exp + 112) shl 23) or (mant shl 13)
                Float.fromBits(fBits)
            }
        }
        return if (floatValue.isNaN()) {
            0f
        } else {
            floatValue.coerceIn(
                minimumValue = 0f,
                maximumValue = 1f,
            )
        }
    }

    private fun writeChunk(
        output: OutputStream,
        type: String,
        data: ByteArray,
        length: Int,
    ) {
        val header = ByteArray(8)
        writeIntBe(
            dest = header,
            offset = 0,
            value = length,
        )
        header[4] = type[0].code.toByte()
        header[5] = type[1].code.toByte()
        header[6] = type[2].code.toByte()
        header[7] = type[3].code.toByte()
        output.write(header)
        if (length > 0) {
            output.write(
                data,
                0,
                length,
            )
        }
        val crc = CRC32()
        crc.update(
            header,
            4,
            4,
        )
        if (length > 0) {
            crc.update(
                data,
                0,
                length,
            )
        }
        val crcBytes = ByteArray(4)
        writeIntBe(
            dest = crcBytes,
            offset = 0,
            value = crc.value.toInt(),
        )
        output.write(crcBytes)
    }

    private fun writeIntBe(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value ushr 24).toByte()
        dest[offset + 1] = (value ushr 16).toByte()
        dest[offset + 2] = (value ushr 8).toByte()
        dest[offset + 3] = (value and 0xFF).toByte()
    }
}

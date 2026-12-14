package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import androidx.media3.common.C
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Lossless 16-bit RGB PNG encoder supporting the W3C PNG 3rd Edition `cICP` chunk so high-bit-depth
 * HDR frames (10-bit `RGBA_1010102` on Android 16+ or 16-bit float `RGBA_F16` on Android 14-15) are
 * saved without downsampling to 8-bit SDR or applying lossy compression.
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
    private const val BIT_DEPTH_16 = 16
    private const val FILTER_SUB = 1
    private const val BYTES_PER_PIXEL_RGB16 = 6
    private const val IDAT_CHUNK_SIZE = 65_536
    private const val DEFLATE_LEVEL = 4

    data class CicpColorInfo(
        val primaries: Int,
        val transfer: Int,
        val matrix: Int = 0,
        val fullRange: Int = 1,
    ) {
        companion object {
            val BT2020_HLG = CicpColorInfo(
                primaries = 9,
                transfer = 18,
            )
            val BT2020_PQ = CicpColorInfo(
                primaries = 9,
                transfer = 16,
            )
        }
    }

    fun encodeHdrBitmapToPng16(
        bitmap: Bitmap,
        sourceColorTransfer: Int = C.COLOR_TRANSFER_ST2084,
        output: OutputStream,
    ): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false

        val isHlgBitmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            bitmap.colorSpace == ColorSpace.get(ColorSpace.Named.BT2020_HLG)
        val convertHlgToPq = isHlgBitmap && sourceColorTransfer != C.COLOR_TRANSFER_HLG
        val cicp = when {
            convertHlgToPq -> CicpColorInfo.BT2020_PQ
            else -> resolveCicp(bitmap = bitmap)
        }
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                bitmap.config == Bitmap.Config.RGBA_1010102 -> {
                val pixelCount = width * height
                val buffer = ByteBuffer
                    .allocate(pixelCount * 4)
                    .order(ByteOrder.nativeOrder())
                bitmap.copyPixelsToBuffer(buffer)
                buffer.rewind()
                val intBuffer = buffer.asIntBuffer()
                val pixels = IntArray(pixelCount)
                intBuffer.get(pixels)
                encodeRgb16FromRgba1010102(
                    width = width,
                    height = height,
                    pixels = pixels,
                    cicp = cicp,
                    convertHlgToPq = convertHlgToPq,
                    output = output,
                )
                true
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                bitmap.config == Bitmap.Config.RGBA_F16 -> {
                val channelCount = width * height * 4
                val buffer = ByteBuffer
                    .allocate(channelCount * 2)
                    .order(ByteOrder.nativeOrder())
                bitmap.copyPixelsToBuffer(buffer)
                buffer.rewind()
                val shortBuffer = buffer.asShortBuffer()
                val channels = ShortArray(channelCount)
                shortBuffer.get(channels)
                encodeRgb16FromRgbaF16(
                    width = width,
                    height = height,
                    halfChannels = channels,
                    cicp = cicp,
                    convertHlgToPq = convertHlgToPq,
                    output = output,
                )
                true
            }

            else -> bitmap.compress(
                Bitmap.CompressFormat.PNG,
                100,
                output,
            )
        }
    }

    internal fun encodeRgb16FromRgba1010102(
        width: Int,
        height: Int,
        pixels: IntArray,
        cicp: CicpColorInfo?,
        convertHlgToPq: Boolean = false,
        output: OutputStream,
    ) {
        require(pixels.size >= width * height) { "Pixel buffer too small for ${width}x$height" }
        val pqLut = HdrColorPipeline.hlg10BitToPq16BitLut
        encodeRgb16Rows(
            width = width,
            height = height,
            cicp = cicp,
            output = output,
        ) { y, rowRaw ->
            val rowOffset = y * width
            var outIdx = 0
            for (x in 0 until width) {
                val packed = pixels[rowOffset + x]
                val r10 = packed and 0x3FF
                val g10 = (packed ushr 10) and 0x3FF
                val b10 = (packed ushr 20) and 0x3FF
                val r16 = if (convertHlgToPq) pqLut[r10] else scale10BitTo16Bit(r10)
                val g16 = if (convertHlgToPq) pqLut[g10] else scale10BitTo16Bit(g10)
                val b16 = if (convertHlgToPq) pqLut[b10] else scale10BitTo16Bit(b10)
                rowRaw[outIdx++] = (r16 ushr 8).toByte()
                rowRaw[outIdx++] = (r16 and 0xFF).toByte()
                rowRaw[outIdx++] = (g16 ushr 8).toByte()
                rowRaw[outIdx++] = (g16 and 0xFF).toByte()
                rowRaw[outIdx++] = (b16 ushr 8).toByte()
                rowRaw[outIdx++] = (b16 and 0xFF).toByte()
            }
        }
    }

    internal fun encodeRgb16FromRgbaF16(
        width: Int,
        height: Int,
        halfChannels: ShortArray,
        cicp: CicpColorInfo?,
        convertHlgToPq: Boolean = false,
        output: OutputStream,
    ) {
        require(halfChannels.size >= width * height * 4) {
            "Half-float buffer too small for ${width}x$height"
        }
        encodeRgb16Rows(
            width = width,
            height = height,
            cicp = cicp,
            output = output,
        ) { y, rowRaw ->
            var inIdx = y * width * 4
            var outIdx = 0
            for (x in 0 until width) {
                val rUnit = halfFloatToUnitFloat(halfChannels[inIdx])
                val gUnit = halfFloatToUnitFloat(halfChannels[inIdx + 1])
                val bUnit = halfFloatToUnitFloat(halfChannels[inIdx + 2])
                inIdx += 4
                val r16 = unitFloatTo16Bit(
                    unit = if (convertHlgToPq) {
                        HdrColorPipeline.pqOetfFromNits(
                            nits = HdrColorPipeline.hlgEotfToNits(hlg = rUnit),
                        )
                    } else {
                        rUnit
                    },
                )
                val g16 = unitFloatTo16Bit(
                    unit = if (convertHlgToPq) {
                        HdrColorPipeline.pqOetfFromNits(
                            nits = HdrColorPipeline.hlgEotfToNits(hlg = gUnit),
                        )
                    } else {
                        gUnit
                    },
                )
                val b16 = unitFloatTo16Bit(
                    unit = if (convertHlgToPq) {
                        HdrColorPipeline.pqOetfFromNits(
                            nits = HdrColorPipeline.hlgEotfToNits(hlg = bUnit),
                        )
                    } else {
                        bUnit
                    },
                )
                rowRaw[outIdx++] = (r16 ushr 8).toByte()
                rowRaw[outIdx++] = (r16 and 0xFF).toByte()
                rowRaw[outIdx++] = (g16 ushr 8).toByte()
                rowRaw[outIdx++] = (g16 and 0xFF).toByte()
                rowRaw[outIdx++] = (b16 ushr 8).toByte()
                rowRaw[outIdx++] = (b16 and 0xFF).toByte()
            }
        }
    }

    /** Exact bit-replicated 10-bit (0..1023) to 16-bit (0..65535) expansion. */
    internal fun scale10BitTo16Bit(value10: Int): Int {
        val clamped = value10.coerceIn(
            minimumValue = 0,
            maximumValue = 1023,
        )
        return (clamped shl 6) or (clamped ushr 4)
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
                if (mant != 0) {
                    0f
                } else if (sign == 1) {
                    0f
                } else {
                    1f
                }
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

    private fun unitFloatTo16Bit(unit: Float): Int = (unit * 65_535f + 0.5f).toInt().coerceIn(
        minimumValue = 0,
        maximumValue = 65_535,
    )

    private fun resolveCicp(bitmap: Bitmap): CicpColorInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val colorSpace = bitmap.colorSpace ?: return null
        return when (colorSpace) {
            ColorSpace.get(ColorSpace.Named.BT2020_HLG) -> CicpColorInfo.BT2020_HLG
            ColorSpace.get(ColorSpace.Named.BT2020_PQ) -> CicpColorInfo.BT2020_PQ
            else -> null
        }
    }

    private fun encodeRgb16Rows(
        width: Int,
        height: Int,
        cicp: CicpColorInfo?,
        output: OutputStream,
        fillRawRow: (y: Int, rowRaw: ByteArray) -> Unit,
    ) {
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
        ihdr[8] = BIT_DEPTH_16.toByte()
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

        if (cicp != null) {
            val cicpData = byteArrayOf(
                cicp.primaries.toByte(),
                cicp.transfer.toByte(),
                cicp.matrix.toByte(),
                cicp.fullRange.toByte(),
            )
            writeChunk(
                output = output,
                type = "cICP",
                data = cicpData,
                length = cicpData.size,
            )
        }

        val rowBytes = width * BYTES_PER_PIXEL_RGB16
        val rowRaw = ByteArray(rowBytes)
        val filteredRow = ByteArray(rowBytes + 1)
        filteredRow[0] = FILTER_SUB.toByte()

        val deflater = Deflater(DEFLATE_LEVEL)
        val compressedBuf = ByteArray(IDAT_CHUNK_SIZE)
        try {
            for (y in 0 until height) {
                fillRawRow(
                    y,
                    rowRaw,
                )
                for (i in 0 until BYTES_PER_PIXEL_RGB16.coerceAtMost(rowBytes)) {
                    filteredRow[i + 1] = rowRaw[i]
                }
                for (i in BYTES_PER_PIXEL_RGB16 until rowBytes) {
                    val diff = (rowRaw[i].toInt() and 0xFF) -
                        (rowRaw[i - BYTES_PER_PIXEL_RGB16].toInt() and 0xFF)
                    filteredRow[i + 1] = (diff and 0xFF).toByte()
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

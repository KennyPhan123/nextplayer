package dev.anilbeesetti.nextplayer.feature.player.service

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import java.io.EOFException
import kotlin.math.min
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class ChainedSeekHeadExtractorsFactoryTest {

    @Test
    fun realWorldChainedSeekHeadLayout_patchesSeekHead1InPlaceToPointToCues() {
        val segDataStart = 52L
        val cuesSegRel = 15_675_360_993L
        val seekHead2SegRel = 15_675_552_516L
        val fileLength = 15_675_552_638L

        val header = buildEbmlAndSegmentPrefix(
            segmentDataStart = segDataStart,
            seekHead1Payload = buildSeekHead(
                seekEntry(
                    id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                    position = seekHead2SegRel,
                    posByteLen = 5,
                ),
                seekEntry(
                    id = ID_INFO,
                    position = 670L,
                    posByteLen = 2,
                ),
            ),
        )
        val seekHead2 = buildSeekHead(
            seekEntry(
                id = ID_TRACKS,
                position = 4_295L,
                posByteLen = 2,
            ),
            seekEntry(
                id = ChainedSeekHeadExtractorsFactory.ID_CUES,
                position = cuesSegRel,
                posByteLen = 5,
            ),
            seekEntry(
                id = ID_TAGS,
                position = 15_675_551_359L,
                posByteLen = 5,
            ),
            seekEntry(
                id = ID_CHAPTERS,
                position = 71L,
                posByteLen = 1,
            ),
        )

        val chunks = sortedMapOf(
            0L to header,
            (segDataStart + seekHead2SegRel) to seekHead2,
        )
        val backing = SparseSeekableInput(
            chunks = chunks,
            totalLength = fileLength,
        )

        var capturedHeader: ByteArray? = null
        val delegate = object : Extractor {
            override fun sniff(input: ExtractorInput): Boolean = true
            override fun init(output: ExtractorOutput) {}
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
                val out = ByteArray(header.size)
                input.readFully(
                    out,
                    0,
                    out.size,
                )
                capturedHeader = out
                return Extractor.RESULT_END_OF_INPUT
            }
            override fun seek(position: Long, timeUs: Long) {}
            override fun release() {}
        }

        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        val posHolder = PositionHolder()
        // Step 1: initial header probe detects chained SeekHead and seeks to SeekHead #2.
        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                backing,
                posHolder,
            ),
        )
        assertEquals(
            segDataStart + seekHead2SegRel,
            posHolder.position,
        )

        // Step 2: reading SeekHead #2 locates Cues and seeks back to origin.
        backing.moveTo(posHolder.position)
        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                backing,
                posHolder,
            ),
        )
        assertEquals(
            0L,
            posHolder.position,
        )

        // Step 3: delegate reads origin and sees Cues directly inside SeekHead #1.
        backing.moveTo(0L)
        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                backing,
                posHolder,
            ),
        )

        val patched = capturedHeader
        assertNotNull(patched)
        assertEquals(
            header.size,
            patched!!.size,
        )

        val layout = ChainedSeekHeadExtractorsFactory.parseEbmlHeaderLayout(
            buffer = patched,
            length = patched.size,
        )
        assertNotNull(layout)
        val reparsed = ChainedSeekHeadExtractorsFactory.parseSeekHead(
            buffer = patched,
            startOffset = layout!!.seekHeadOffset.toInt(),
            endOffset = layout.seekHeadEnd.toInt(),
            baseFileOffset = 0L,
        )
        assertNotNull(reparsed)
        assertEquals(
            cuesSegRel,
            reparsed!!.cuesSegRelOffset,
        )
        assertTrue(reparsed.seekHeadLinks.isEmpty())
        // Ensure exact same Seek -> Info entry remains intact right after Seek -> Cues.
        assertArrayEquals(
            header.copyOfRange(
                75,
                header.size,
            ),
            patched.copyOfRange(
                75,
                patched.size,
            ),
        )
    }

    @Test
    fun normalMkvWithDirectCues_passesThroughWithoutAnySeek() {
        val header = buildEbmlAndSegmentPrefix(
            segmentDataStart = 52L,
            seekHead1Payload = buildSeekHead(
                seekEntry(
                    id = ChainedSeekHeadExtractorsFactory.ID_CUES,
                    position = 500L,
                    posByteLen = 2,
                ),
            ),
        )
        val input = SparseSeekableInput(
            chunks = sortedMapOf(0L to header),
            totalLength = 4096L,
        )
        var readCalled = false
        val delegate = recordingDelegate { readCalled = true }
        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                input,
                PositionHolder(),
            ),
        )
        assertTrue(readCalled)
    }

    @Test
    fun nonMatroskaFile_passesThroughImmediately() {
        val mp4Header = byteArrayOf(
            0x00,
            0x00,
            0x00,
            0x18,
            'f'.code.toByte(),
            't'.code.toByte(),
            'y'.code.toByte(),
            'p'.code.toByte(),
            'i'.code.toByte(),
            's'.code.toByte(),
            'o'.code.toByte(),
            'm'.code.toByte(),
            0x00,
            0x00,
            0x00,
            0x01,
        )
        val input = SparseSeekableInput(
            chunks = sortedMapOf(0L to mp4Header),
            totalLength = mp4Header.size.toLong(),
        )
        var readCalled = false
        val delegate = recordingDelegate { readCalled = true }
        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                input,
                PositionHolder(),
            ),
        )
        assertTrue(readCalled)
    }

    @Test
    fun unknownLengthStream_passesThroughWithoutSeeking() {
        val header = buildEbmlAndSegmentPrefix(
            segmentDataStart = 52L,
            seekHead1Payload = buildSeekHead(
                seekEntry(
                    id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                    position = 1000L,
                    posByteLen = 2,
                ),
            ),
        )
        val input = SparseSeekableInput(
            chunks = sortedMapOf(0L to header),
            totalLength = C.LENGTH_UNSET.toLong(),
        )
        var readCalled = false
        val delegate = recordingDelegate { readCalled = true }
        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                input,
                PositionHolder(),
            ),
        )
        assertTrue(readCalled)
    }

    @Test
    fun cyclicSeekHeadChain_abortsCleanlyToOrigin() {
        val segDataStart = 52L
        val seekHead2SegRel = 2_000L
        val header = buildEbmlAndSegmentPrefix(
            segmentDataStart = segDataStart,
            seekHead1Payload = buildSeekHead(
                seekEntry(
                    id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                    position = seekHead2SegRel,
                    posByteLen = 4,
                ),
            ),
        )
        val seekHead2 = buildSeekHead(
            seekEntry(
                id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                position = 0L,
                posByteLen = 4,
            ),
        )
        val input = SparseSeekableInput(
            chunks = sortedMapOf(
                0L to header,
                (segDataStart + seekHead2SegRel) to seekHead2,
            ),
            totalLength = 4_096L,
        )
        var captured: ByteArray? = null
        val delegate = object : Extractor {
            override fun sniff(input: ExtractorInput): Boolean = true
            override fun init(output: ExtractorOutput) {}
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
                val out = ByteArray(header.size)
                input.readFully(
                    out,
                    0,
                    out.size,
                )
                captured = out
                return Extractor.RESULT_END_OF_INPUT
            }
            override fun seek(position: Long, timeUs: Long) {}
            override fun release() {}
        }
        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        val posHolder = PositionHolder()
        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        input.moveTo(posHolder.position)
        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        assertEquals(
            0L,
            posHolder.position,
        )
        input.moveTo(0L)
        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        assertArrayEquals(
            header,
            captured,
        )
    }

    @Test
    fun cuesOffsetLargerThanSlot_returnsNullPatches() {
        val target = ChainedSeekHeadExtractorsFactory.SeekHeadLink(
            seekIdValueOffset = 63L,
            seekIdLength = 4,
            seekPosValueOffset = 70L,
            seekPosLength = 2,
            targetSegRelOffset = 500L,
        )
        assertNull(
            ChainedSeekHeadExtractorsFactory.buildCuesPatches(
                target = target,
                cuesSegRelOffset = 0x1_0000L,
            ),
        )
    }

    @Test
    fun multiHopChain_followsThreeSeekHeadsAndPatchesOrigin() {
        val segDataStart = 52L
        val sh2SegRel = 2_000L
        val sh3SegRel = 3_000L
        val cuesSegRel = 2_500L
        val header = buildEbmlAndSegmentPrefix(
            segmentDataStart = segDataStart,
            seekHead1Payload = buildSeekHead(
                seekEntry(
                    id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                    position = sh2SegRel,
                    posByteLen = 4,
                ),
            ),
        )
        val sh2 = buildSeekHead(
            seekEntry(
                id = ChainedSeekHeadExtractorsFactory.ID_SEEK_HEAD,
                position = sh3SegRel,
                posByteLen = 4,
            ),
        )
        val sh3 = buildSeekHead(
            seekEntry(
                id = ChainedSeekHeadExtractorsFactory.ID_CUES,
                position = cuesSegRel,
                posByteLen = 4,
            ),
        )
        val input = SparseSeekableInput(
            chunks = sortedMapOf(
                0L to header,
                (segDataStart + sh2SegRel) to sh2,
                (segDataStart + sh3SegRel) to sh3,
            ),
            totalLength = 4_096L,
        )
        var captured: ByteArray? = null
        val delegate = object : Extractor {
            override fun sniff(input: ExtractorInput): Boolean = true
            override fun init(output: ExtractorOutput) {}
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
                val out = ByteArray(header.size)
                input.peekFully(
                    out,
                    0,
                    out.size,
                )
                captured = out
                return Extractor.RESULT_END_OF_INPUT
            }
            override fun seek(position: Long, timeUs: Long) {}
            override fun release() {}
        }
        val wrapped = ChainedSeekHeadExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(delegate) },
        ).createExtractors().single()

        val posHolder = PositionHolder()
        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        assertEquals(
            segDataStart + sh2SegRel,
            posHolder.position,
        )
        input.moveTo(posHolder.position)

        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        assertEquals(
            segDataStart + sh3SegRel,
            posHolder.position,
        )
        input.moveTo(posHolder.position)

        assertEquals(
            Extractor.RESULT_SEEK,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        assertEquals(
            0L,
            posHolder.position,
        )
        input.moveTo(0L)

        assertEquals(
            Extractor.RESULT_END_OF_INPUT,
            wrapped.read(
                input,
                posHolder,
            ),
        )
        val layout = ChainedSeekHeadExtractorsFactory.parseEbmlHeaderLayout(
            buffer = captured!!,
            length = captured!!.size,
        )
        val reparsed = ChainedSeekHeadExtractorsFactory.parseSeekHead(
            buffer = captured!!,
            startOffset = layout!!.seekHeadOffset.toInt(),
            endOffset = layout.seekHeadEnd.toInt(),
            baseFileOffset = 0L,
        )
        assertEquals(
            cuesSegRel,
            reparsed!!.cuesSegRelOffset,
        )
    }

    private fun recordingDelegate(onRead: () -> Unit): Extractor = object : Extractor {
        override fun sniff(input: ExtractorInput): Boolean = true
        override fun init(output: ExtractorOutput) {}
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            onRead()
            return Extractor.RESULT_END_OF_INPUT
        }
        override fun seek(position: Long, timeUs: Long) {}
        override fun release() {}
    }

    private fun buildEbmlAndSegmentPrefix(
        segmentDataStart: Long,
        seekHead1Payload: ByteArray,
    ): ByteArray {
        require(segmentDataStart == 52L)
        val prefix = ByteArray(52)
        // EBML header: ID 0x1A45DFA3, size 0xA3 (35 bytes) -> ends at byte 40.
        prefix[0] = 0x1A
        prefix[1] = 0x45
        prefix[2] = 0xDF.toByte()
        prefix[3] = 0xA3.toByte()
        prefix[4] = 0xA3.toByte()
        // Segment header: ID 0x18538067, 8-byte size ending at byte 52.
        prefix[40] = 0x18
        prefix[41] = 0x53
        prefix[42] = 0x80.toByte()
        prefix[43] = 0x67
        prefix[44] = 0x01
        prefix[45] = 0x00
        prefix[46] = 0x00
        prefix[47] = 0x03
        prefix[48] = 0xA6.toByte()
        prefix[49] = 0x55
        prefix[50] = 0xF3.toByte()
        prefix[51] = 0x4A
        return prefix + seekHead1Payload
    }

    private fun buildSeekHead(vararg entries: ByteArray): ByteArray {
        val body = entries.fold(ByteArray(0)) { acc, next -> acc + next }
        val sizeByte = (0x80 or body.size).toByte()
        return byteArrayOf(
            0x11,
            0x4D,
            0x9B.toByte(),
            0x74,
            sizeByte,
        ) + body
    }

    private fun seekEntry(
        id: Long,
        position: Long,
        posByteLen: Int,
    ): ByteArray {
        val idBytes = ChainedSeekHeadExtractorsFactory.encodeBigEndianPadded(
            value = id,
            byteLength = 4,
        )!!
        val posBytes = ChainedSeekHeadExtractorsFactory.encodeBigEndianPadded(
            value = position,
            byteLength = posByteLen,
        )!!
        val body = byteArrayOf(
            0x53,
            0xAB.toByte(),
            (0x80 or idBytes.size).toByte(),
        ) + idBytes + byteArrayOf(
            0x53,
            0xAC.toByte(),
            (0x80 or posBytes.size).toByte(),
        ) + posBytes
        return byteArrayOf(
            0x4D,
            0xBB.toByte(),
            (0x80 or body.size).toByte(),
        ) + body
    }

    private class SparseSeekableInput(
        private val chunks: Map<Long, ByteArray>,
        private val totalLength: Long,
    ) : ExtractorInput {
        private var pos = 0L
        private var peekPos = 0L

        fun moveTo(newPosition: Long) {
            pos = newPosition
            peekPos = newPosition
        }

        private fun byteAt(fileOffset: Long): Byte {
            for ((start, data) in chunks) {
                if (fileOffset >= start && fileOffset < start + data.size) {
                    return data[(fileOffset - start).toInt()]
                }
            }
            return 0
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val available = if (totalLength == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                min(
                    a = length.toLong(),
                    b = (totalLength - pos).coerceAtLeast(0L),
                ).toInt()
            }
            if (available == 0) return C.RESULT_END_OF_INPUT
            for (i in 0 until available) {
                buffer[offset + i] = byteAt(pos + i)
            }
            pos += available
            peekPos = pos
            return available
        }

        override fun readFully(
            target: ByteArray,
            offset: Int,
            length: Int,
            allowEndOfInput: Boolean,
        ): Boolean {
            if (totalLength != C.LENGTH_UNSET.toLong() && pos + length > totalLength) {
                if (allowEndOfInput && pos == totalLength) return false
                throw EOFException()
            }
            for (i in 0 until length) {
                target[offset + i] = byteAt(pos + i)
            }
            pos += length
            peekPos = pos
            return true
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(
                target,
                offset,
                length,
                false,
            )
        }

        override fun skip(length: Int): Int {
            pos += length
            peekPos = pos
            return length
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            pos += length
            peekPos = pos
            return true
        }

        override fun skipFully(length: Int) {
            skipFully(
                length,
                false,
            )
        }

        override fun peek(target: ByteArray, offset: Int, length: Int): Int {
            val available = if (totalLength == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                min(
                    a = length.toLong(),
                    b = (totalLength - peekPos).coerceAtLeast(0L),
                ).toInt()
            }
            if (available == 0) return C.RESULT_END_OF_INPUT
            for (i in 0 until available) {
                target[offset + i] = byteAt(peekPos + i)
            }
            peekPos += available
            return available
        }

        override fun peekFully(
            target: ByteArray,
            offset: Int,
            length: Int,
            allowEndOfInput: Boolean,
        ): Boolean {
            if (totalLength != C.LENGTH_UNSET.toLong() && peekPos + length > totalLength) {
                if (allowEndOfInput && peekPos == totalLength) return false
                throw EOFException()
            }
            for (i in 0 until length) {
                target[offset + i] = byteAt(peekPos + i)
            }
            peekPos += length
            return true
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(
                target,
                offset,
                length,
                false,
            )
        }

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            peekPos += length
            return true
        }

        override fun advancePeekPosition(length: Int) {
            peekPos += length
        }

        override fun resetPeekPosition() {
            peekPos = pos
        }

        override fun getPeekPosition(): Long = peekPos

        override fun getPosition(): Long = pos

        override fun getLength(): Long = totalLength

        override fun <E : Throwable> setRetryPosition(position: Long, e: E) {
            moveTo(position)
            throw e
        }
    }

    private companion object {
        const val ID_INFO = 0x1549A966L
        const val ID_TRACKS = 0x1654AE6BL
        const val ID_TAGS = 0x1254C367L
        const val ID_CHAPTERS = 0x1043A770L
    }
}

package dev.anilbeesetti.nextplayer.feature.player.service

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.text.SubtitleParser
import java.io.EOFException
import kotlin.math.max
import kotlin.math.min

/**
 * Wraps an [ExtractorsFactory] to work around AndroidX Media3's `MatroskaExtractor` ignoring
 * chained `SeekHead -> SeekHead -> Cues` pointers (https://github.com/androidx/media/issues/1143).
 *
 * When a Matroska file's primary `SeekHead` lacks a direct `Cues` entry and instead points to a
 * secondary `SeekHead`, this extractor follows the chain (up to [MAX_CHAIN_HOPS] hops) via
 * [Extractor.RESULT_SEEK] and patches only the primary `SeekHead`'s `Seek -> SeekHead` entry in
 * memory to point straight to `Cues`, preserving every byte offset in the file.
 *
 * Non-Matroska files and normal Matroska files with a direct `Cues` entry pass straight through
 * with zero extra I/O.
 */
@OptIn(UnstableApi::class)
internal class ChainedSeekHeadExtractorsFactory(
    private val delegate: ExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> = delegate.createExtractors()
        .map { extractor -> ChainedSeekHeadExtractor(delegate = extractor) }
        .toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = delegate.createExtractors(
        uri,
        responseHeaders,
    ).map { extractor ->
        ChainedSeekHeadExtractor(delegate = extractor)
    }.toTypedArray()

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): ExtractorsFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory {
        delegate.setParseHagcMetadata(parseHagcMetadata)
        return this
    }

    internal data class BytePatch(
        val fileOffset: Long,
        val bytes: ByteArray,
    ) {
        val endOffset: Long
            get() = fileOffset + bytes.size
    }

    internal data class SeekHeadLink(
        val seekIdValueOffset: Long,
        val seekIdLength: Int,
        val seekPosValueOffset: Long,
        val seekPosLength: Int,
        val targetSegRelOffset: Long,
    )

    internal data class ParsedSeekHead(
        val cuesSegRelOffset: Long?,
        val seekHeadLinks: List<SeekHeadLink>,
    )

    internal data class EbmlHeaderLayout(
        val segmentDataStart: Long,
        val seekHeadOffset: Long,
        val seekHeadEnd: Long,
    )

    internal companion object {
        internal const val ID_EBML = 0x1A45DFA3L
        internal const val ID_SEGMENT = 0x18538067L
        internal const val ID_SEEK_HEAD = 0x114D9B74L
        internal const val ID_SEEK = 0x4DBBL
        internal const val ID_SEEK_ID = 0x53ABL
        internal const val ID_SEEK_POSITION = 0x53ACL
        internal const val ID_CUES = 0x1C53BB6BL

        internal const val MAX_CHAIN_HOPS = 4
        internal const val MAX_HEADER_PREFIX_BYTES = 1024
        internal const val MAX_SEEK_HEAD_BYTES = 4096
        private const val SEEK_ID_BYTE_LENGTH = 4

        internal val CUES_ID_BYTES = byteArrayOf(
            0x1C,
            0x53,
            0xBB.toByte(),
            0x6B,
        )

        private val EBML_MAGIC = byteArrayOf(
            0x1A,
            0x45,
            0xDF.toByte(),
            0xA3.toByte(),
        )

        internal fun matchesEbmlMagic(bytes: ByteArray, length: Int = bytes.size): Boolean {
            if (length < EBML_MAGIC.size) return false
            for (i in EBML_MAGIC.indices) {
                if (bytes[i] != EBML_MAGIC[i]) return false
            }
            return true
        }

        internal fun readVintId(
            buffer: ByteArray,
            offset: Int,
            end: Int,
        ): Pair<Long, Int>? {
            if (offset >= end) return null
            val first = buffer[offset].toInt() and 0xFF
            var mask = 0x80
            var length = 1
            while (length <= 4 && (first and mask) == 0) {
                mask = mask shr 1
                length++
            }
            if (length > 4 || offset + length > end) return null
            var value = 0L
            for (i in 0 until length) {
                value = (value shl 8) or (buffer[offset + i].toLong() and 0xFFL)
            }
            return value to (offset + length)
        }

        internal fun readVintSize(
            buffer: ByteArray,
            offset: Int,
            end: Int,
        ): Pair<Long, Int>? {
            if (offset >= end) return null
            val first = buffer[offset].toInt() and 0xFF
            var mask = 0x80
            var length = 1
            while (length <= 8 && (first and mask) == 0) {
                mask = mask shr 1
                length++
            }
            if (length > 8 || offset + length > end) return null
            val dataMask = mask - 1
            var value = (first and dataMask).toLong()
            var allOnes = dataMask.toLong()
            for (i in 1 until length) {
                value = (value shl 8) or (buffer[offset + i].toLong() and 0xFFL)
                allOnes = (allOnes shl 8) or 0xFFL
            }
            val size = if (value == allOnes) -1L else value
            return size to (offset + length)
        }

        internal fun readUnsignedBigEndian(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Long? {
            if (length !in 1..8 || offset < 0 || offset + length > buffer.size) return null
            var value = 0L
            for (i in 0 until length) {
                val b = buffer[offset + i].toLong() and 0xFFL
                if (i == 0 && length == 8 && b >= 0x80L) return null
                value = (value shl 8) or b
            }
            return value
        }

        internal fun encodeBigEndianPadded(value: Long, byteLength: Int): ByteArray? {
            if (value < 0L || byteLength !in 1..8) return null
            val out = ByteArray(byteLength)
            var remaining = value
            for (i in byteLength - 1 downTo 0) {
                out[i] = (remaining and 0xFFL).toByte()
                remaining = remaining ushr 8
            }
            return if (remaining == 0L) out else null
        }

        internal fun parseEbmlHeaderLayout(buffer: ByteArray, length: Int): EbmlHeaderLayout? {
            if (!matchesEbmlMagic(
                    bytes = buffer,
                    length = length,
                )
            ) {
                return null
            }
            val ebmlId = readVintId(
                buffer = buffer,
                offset = 0,
                end = length,
            ) ?: return null
            if (ebmlId.first != ID_EBML) return null
            val ebmlSize = readVintSize(
                buffer = buffer,
                offset = ebmlId.second,
                end = length,
            ) ?: return null
            if (ebmlSize.first < 0L) return null
            val segmentOffsetLong = ebmlSize.second.toLong() + ebmlSize.first
            if (segmentOffsetLong >= length) return null
            val segmentOffset = segmentOffsetLong.toInt()

            val segId = readVintId(
                buffer = buffer,
                offset = segmentOffset,
                end = length,
            ) ?: return null
            if (segId.first != ID_SEGMENT) return null
            val segSize = readVintSize(
                buffer = buffer,
                offset = segId.second,
                end = length,
            ) ?: return null
            val segmentDataStart = segSize.second.toLong()
            if (segmentDataStart >= length) return null

            val firstElemOffset = segmentDataStart.toInt()
            val firstId = readVintId(
                buffer = buffer,
                offset = firstElemOffset,
                end = length,
            ) ?: return null
            if (firstId.first != ID_SEEK_HEAD) return null
            val firstSize = readVintSize(
                buffer = buffer,
                offset = firstId.second,
                end = length,
            ) ?: return null
            val payloadSize = firstSize.first
            if (payloadSize <= 0L || payloadSize > MAX_SEEK_HEAD_BYTES) return null

            return EbmlHeaderLayout(
                segmentDataStart = segmentDataStart,
                seekHeadOffset = segmentDataStart,
                seekHeadEnd = firstSize.second.toLong() + payloadSize,
            )
        }

        internal fun parseSeekHead(
            buffer: ByteArray,
            startOffset: Int,
            endOffset: Int,
            baseFileOffset: Long,
        ): ParsedSeekHead? {
            val safeEnd = min(
                a = endOffset,
                b = buffer.size,
            )
            if (startOffset < 0 || startOffset >= safeEnd) return null
            val shId = readVintId(
                buffer = buffer,
                offset = startOffset,
                end = safeEnd,
            ) ?: return null
            if (shId.first != ID_SEEK_HEAD) return null
            val shSize = readVintSize(
                buffer = buffer,
                offset = shId.second,
                end = safeEnd,
            ) ?: return null
            if (shSize.first <= 0L || shSize.first > MAX_SEEK_HEAD_BYTES) return null
            val payloadEndLong = shSize.second.toLong() + shSize.first
            if (payloadEndLong > safeEnd) return null
            val payloadEnd = payloadEndLong.toInt()

            var cuesSegRel: Long? = null
            val seekHeadLinks = mutableListOf<SeekHeadLink>()
            var pos = shSize.second

            while (pos < payloadEnd) {
                val childId = readVintId(
                    buffer = buffer,
                    offset = pos,
                    end = payloadEnd,
                ) ?: return null
                val childSize = readVintSize(
                    buffer = buffer,
                    offset = childId.second,
                    end = payloadEnd,
                ) ?: return null
                if (childSize.first < 0L) return null
                val childEndLong = childSize.second.toLong() + childSize.first
                if (childEndLong > payloadEnd) return null
                val childEnd = childEndLong.toInt()

                if (childId.first == ID_SEEK) {
                    var seekIdVal: Long? = null
                    var seekIdValueOff = -1L
                    var seekIdLen = 0
                    var seekPosVal: Long? = null
                    var seekPosValueOff = -1L
                    var seekPosLen = 0

                    var entryPos = childSize.second
                    while (entryPos < childEnd) {
                        val fieldId = readVintId(
                            buffer = buffer,
                            offset = entryPos,
                            end = childEnd,
                        ) ?: return null
                        val fieldSize = readVintSize(
                            buffer = buffer,
                            offset = fieldId.second,
                            end = childEnd,
                        ) ?: return null
                        if (fieldSize.first < 0L) return null
                        val fieldEndLong = fieldSize.second.toLong() + fieldSize.first
                        if (fieldEndLong > childEnd) return null
                        val fieldEnd = fieldEndLong.toInt()
                        val fieldLen = fieldSize.first.toInt()

                        when (fieldId.first) {
                            ID_SEEK_ID -> {
                                seekIdVal = readUnsignedBigEndian(
                                    buffer = buffer,
                                    offset = fieldSize.second,
                                    length = fieldLen,
                                )
                                seekIdValueOff = baseFileOffset + fieldSize.second.toLong()
                                seekIdLen = fieldLen
                            }

                            ID_SEEK_POSITION -> {
                                seekPosVal = readUnsignedBigEndian(
                                    buffer = buffer,
                                    offset = fieldSize.second,
                                    length = fieldLen,
                                )
                                seekPosValueOff = baseFileOffset + fieldSize.second.toLong()
                                seekPosLen = fieldLen
                            }
                        }
                        entryPos = fieldEnd
                    }

                    val targetId = seekIdVal
                    val targetPos = seekPosVal
                    if (targetId != null && targetPos != null && targetPos >= 0L) {
                        when (targetId) {
                            ID_CUES -> if (cuesSegRel == null) {
                                cuesSegRel = targetPos
                            }

                            ID_SEEK_HEAD -> seekHeadLinks += SeekHeadLink(
                                seekIdValueOffset = seekIdValueOff,
                                seekIdLength = seekIdLen,
                                seekPosValueOffset = seekPosValueOff,
                                seekPosLength = seekPosLen,
                                targetSegRelOffset = targetPos,
                            )
                        }
                    }
                }
                pos = childEnd
            }

            return ParsedSeekHead(
                cuesSegRelOffset = cuesSegRel,
                seekHeadLinks = seekHeadLinks,
            )
        }

        internal fun buildCuesPatches(
            target: SeekHeadLink,
            cuesSegRelOffset: Long,
        ): List<BytePatch>? {
            if (target.seekIdLength != SEEK_ID_BYTE_LENGTH) return null
            val encodedPos = encodeBigEndianPadded(
                value = cuesSegRelOffset,
                byteLength = target.seekPosLength,
            ) ?: return null
            return listOf(
                BytePatch(
                    fileOffset = target.seekIdValueOffset,
                    bytes = CUES_ID_BYTES,
                ),
                BytePatch(
                    fileOffset = target.seekPosValueOffset,
                    bytes = encodedPos,
                ),
            )
        }

        internal fun applyPatches(
            target: ByteArray,
            offset: Int,
            count: Int,
            startFilePos: Long,
            patches: List<BytePatch>,
            minPatchStart: Long,
            maxPatchEnd: Long,
        ) {
            if (count <= 0) return
            val endFilePos = startFilePos + count.toLong()
            if (startFilePos >= maxPatchEnd || endFilePos <= minPatchStart) return
            for (patch in patches) {
                val overlapStart = max(
                    a = startFilePos,
                    b = patch.fileOffset,
                )
                val overlapEnd = min(
                    a = endFilePos,
                    b = patch.endOffset,
                )
                if (overlapStart < overlapEnd) {
                    val srcOffset = (overlapStart - patch.fileOffset).toInt()
                    val dstOffset = offset + (overlapStart - startFilePos).toInt()
                    val copyLength = (overlapEnd - overlapStart).toInt()
                    System.arraycopy(
                        patch.bytes,
                        srcOffset,
                        target,
                        dstOffset,
                        copyLength,
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class ChainedSeekHeadExtractor(
    private val delegate: Extractor,
) : Extractor {

    private var state = STATE_CHECK_HEADER
    private var segmentDataStart = 0L
    private var patchTarget: ChainedSeekHeadExtractorsFactory.SeekHeadLink? = null
    private var currentTargetSegRel = 0L
    private var chainHops = 0
    private val visitedSegRelOffsets = mutableSetOf<Long>()

    private var patches: List<ChainedSeekHeadExtractorsFactory.BytePatch> = emptyList()
    private var minPatchStart = Long.MAX_VALUE
    private var maxPatchEnd = Long.MIN_VALUE

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails

    override fun init(output: ExtractorOutput) {
        delegate.init(output)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        when (state) {
            STATE_PASSTHROUGH -> return delegate.read(
                input,
                seekPosition,
            )

            STATE_PATCH_READY -> {
                val patchedInput = BytePatchingExtractorInput(
                    delegate = input,
                    patches = patches,
                    minPatchStart = minPatchStart,
                    maxPatchEnd = maxPatchEnd,
                )
                return delegate.read(
                    patchedInput,
                    seekPosition,
                )
            }

            STATE_CHECK_HEADER -> return handleInitialHeaderCheck(
                input = input,
                seekPosition = seekPosition,
            )

            STATE_CHECKING_CHAIN -> return handleChainHop(
                input = input,
                seekPosition = seekPosition,
            )

            else -> return delegate.read(
                input,
                seekPosition,
            )
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        if (state == STATE_CHECKING_CHAIN) {
            state = STATE_PASSTHROUGH
        }
        delegate.seek(
            position,
            timeUs,
        )
    }

    override fun release() {
        delegate.release()
    }

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation

    private fun handleInitialHeaderCheck(
        input: ExtractorInput,
        seekPosition: PositionHolder,
    ): Int {
        val fileLength = input.length
        if (input.position != 0L || fileLength == C.LENGTH_UNSET.toLong() || fileLength < 16L) {
            state = STATE_PASSTHROUGH
            return delegate.read(
                input,
                seekPosition,
            )
        }

        val probeResult = try {
            val magic = ByteArray(4)
            if (!peekAtStart(
                    input = input,
                    target = magic,
                    length = 4,
                ) || !ChainedSeekHeadExtractorsFactory.matchesEbmlMagic(bytes = magic)
            ) {
                null
            } else {
                val initialLen = min(
                    a = ChainedSeekHeadExtractorsFactory.MAX_HEADER_PREFIX_BYTES.toLong(),
                    b = fileLength,
                ).toInt()
                var headerBuf = ByteArray(initialLen)
                if (!peekAtStart(
                        input = input,
                        target = headerBuf,
                        length = initialLen,
                    )
                ) {
                    null
                } else {
                    val layout = ChainedSeekHeadExtractorsFactory.parseEbmlHeaderLayout(
                        buffer = headerBuf,
                        length = initialLen,
                    )
                    if (layout == null) {
                        null
                    } else {
                        val requiredLen = layout.seekHeadEnd
                        if (requiredLen > fileLength ||
                            requiredLen > ChainedSeekHeadExtractorsFactory.MAX_HEADER_PREFIX_BYTES +
                            ChainedSeekHeadExtractorsFactory.MAX_SEEK_HEAD_BYTES
                        ) {
                            null
                        } else {
                            var hasHeader = true
                            if (requiredLen > headerBuf.size) {
                                headerBuf = ByteArray(requiredLen.toInt())
                                hasHeader = peekAtStart(
                                    input = input,
                                    target = headerBuf,
                                    length = headerBuf.size,
                                )
                            }
                            if (!hasHeader) {
                                null
                            } else {
                                val parsed = ChainedSeekHeadExtractorsFactory.parseSeekHead(
                                    buffer = headerBuf,
                                    startOffset = layout.seekHeadOffset.toInt(),
                                    endOffset = layout.seekHeadEnd.toInt(),
                                    baseFileOffset = 0L,
                                )
                                if (parsed == null) null else layout to parsed
                            }
                        }
                    }
                }
            }
        } catch (_: EOFException) {
            null
        } finally {
            input.resetPeekPosition()
        }

        if (probeResult == null || probeResult.second.cuesSegRelOffset != null) {
            state = STATE_PASSTHROUGH
            return delegate.read(
                input,
                seekPosition,
            )
        }

        val (layout, parsed) = probeResult
        val nextLink = parsed.seekHeadLinks.firstOrNull { link ->
            link.seekIdLength == 4 &&
                link.seekPosLength in 1..8 &&
                link.targetSegRelOffset > 0L &&
                layout.segmentDataStart + link.targetSegRelOffset < fileLength
        }
        if (nextLink == null) {
            state = STATE_PASSTHROUGH
            return delegate.read(
                input,
                seekPosition,
            )
        }

        segmentDataStart = layout.segmentDataStart
        patchTarget = nextLink
        visitedSegRelOffsets.clear()
        visitedSegRelOffsets += 0L
        visitedSegRelOffsets += nextLink.targetSegRelOffset
        currentTargetSegRel = nextLink.targetSegRelOffset
        chainHops = 1
        state = STATE_CHECKING_CHAIN
        seekPosition.position = segmentDataStart + currentTargetSegRel
        return Extractor.RESULT_SEEK
    }

    private fun handleChainHop(
        input: ExtractorInput,
        seekPosition: PositionHolder,
    ): Int {
        val expectedPos = segmentDataStart + currentTargetSegRel
        val fileLength = input.length
        val target = patchTarget
        if (target == null ||
            input.position != expectedPos ||
            fileLength == C.LENGTH_UNSET.toLong()
        ) {
            return abortToOrigin(seekPosition = seekPosition)
        }

        val remaining = fileLength - input.position
        if (remaining < 6L) {
            return abortToOrigin(seekPosition = seekPosition)
        }

        val readLen = min(
            a = ChainedSeekHeadExtractorsFactory.MAX_SEEK_HEAD_BYTES.toLong(),
            b = remaining,
        ).toInt()
        val buf = ByteArray(readLen)
        val parsed = try {
            if (!peekAtStart(
                    input = input,
                    target = buf,
                    length = readLen,
                )
            ) {
                null
            } else {
                ChainedSeekHeadExtractorsFactory.parseSeekHead(
                    buffer = buf,
                    startOffset = 0,
                    endOffset = readLen,
                    baseFileOffset = expectedPos,
                )
            }
        } catch (_: EOFException) {
            null
        } finally {
            input.resetPeekPosition()
        }

        if (parsed == null) {
            return abortToOrigin(seekPosition = seekPosition)
        }

        val cuesSegRel = parsed.cuesSegRelOffset
        if (cuesSegRel != null && cuesSegRel > 0L && segmentDataStart + cuesSegRel < fileLength) {
            val builtPatches = ChainedSeekHeadExtractorsFactory.buildCuesPatches(
                target = target,
                cuesSegRelOffset = cuesSegRel,
            )
            if (builtPatches != null) {
                patches = builtPatches
                minPatchStart = builtPatches.minOf { it.fileOffset }
                maxPatchEnd = builtPatches.maxOf { it.endOffset }
                state = STATE_PATCH_READY
                seekPosition.position = 0L
                return Extractor.RESULT_SEEK
            }
        }

        if (chainHops < ChainedSeekHeadExtractorsFactory.MAX_CHAIN_HOPS) {
            val nextLink = parsed.seekHeadLinks.firstOrNull { link ->
                link.targetSegRelOffset !in visitedSegRelOffsets &&
                    link.targetSegRelOffset > 0L &&
                    segmentDataStart + link.targetSegRelOffset < fileLength
            }
            if (nextLink != null) {
                visitedSegRelOffsets += nextLink.targetSegRelOffset
                currentTargetSegRel = nextLink.targetSegRelOffset
                chainHops++
                seekPosition.position = segmentDataStart + currentTargetSegRel
                return Extractor.RESULT_SEEK
            }
        }

        return abortToOrigin(seekPosition = seekPosition)
    }

    private fun abortToOrigin(seekPosition: PositionHolder): Int {
        state = STATE_PASSTHROUGH
        seekPosition.position = 0L
        return Extractor.RESULT_SEEK
    }

    private fun peekAtStart(
        input: ExtractorInput,
        target: ByteArray,
        length: Int,
    ): Boolean {
        input.resetPeekPosition()
        return input.peekFully(
            target,
            0,
            length,
            true,
        )
    }

    private companion object {
        const val STATE_CHECK_HEADER = 0
        const val STATE_CHECKING_CHAIN = 1
        const val STATE_PATCH_READY = 2
        const val STATE_PASSTHROUGH = 3
    }
}

@OptIn(UnstableApi::class)
private class BytePatchingExtractorInput(
    private val delegate: ExtractorInput,
    private val patches: List<ChainedSeekHeadExtractorsFactory.BytePatch>,
    private val minPatchStart: Long,
    private val maxPatchEnd: Long,
) : ExtractorInput by delegate {

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val startPos = delegate.position
        val bytesRead = delegate.read(
            buffer,
            offset,
            length,
        )
        if (bytesRead > 0) {
            ChainedSeekHeadExtractorsFactory.applyPatches(
                target = buffer,
                offset = offset,
                count = bytesRead,
                startFilePos = startPos,
                patches = patches,
                minPatchStart = minPatchStart,
                maxPatchEnd = maxPatchEnd,
            )
        }
        return bytesRead
    }

    override fun readFully(
        target: ByteArray,
        offset: Int,
        length: Int,
        allowEndOfInput: Boolean,
    ): Boolean {
        val startPos = delegate.position
        val success = delegate.readFully(
            target,
            offset,
            length,
            allowEndOfInput,
        )
        if (success) {
            ChainedSeekHeadExtractorsFactory.applyPatches(
                target = target,
                offset = offset,
                count = length,
                startFilePos = startPos,
                patches = patches,
                minPatchStart = minPatchStart,
                maxPatchEnd = maxPatchEnd,
            )
        }
        return success
    }

    override fun readFully(
        target: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val startPos = delegate.position
        delegate.readFully(
            target,
            offset,
            length,
        )
        ChainedSeekHeadExtractorsFactory.applyPatches(
            target = target,
            offset = offset,
            count = length,
            startFilePos = startPos,
            patches = patches,
            minPatchStart = minPatchStart,
            maxPatchEnd = maxPatchEnd,
        )
    }

    override fun peek(
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val startPos = delegate.peekPosition
        val bytesPeeked = delegate.peek(
            target,
            offset,
            length,
        )
        if (bytesPeeked > 0) {
            ChainedSeekHeadExtractorsFactory.applyPatches(
                target = target,
                offset = offset,
                count = bytesPeeked,
                startFilePos = startPos,
                patches = patches,
                minPatchStart = minPatchStart,
                maxPatchEnd = maxPatchEnd,
            )
        }
        return bytesPeeked
    }

    override fun peekFully(
        target: ByteArray,
        offset: Int,
        length: Int,
        allowEndOfInput: Boolean,
    ): Boolean {
        val startPos = delegate.peekPosition
        val success = delegate.peekFully(
            target,
            offset,
            length,
            allowEndOfInput,
        )
        if (success) {
            ChainedSeekHeadExtractorsFactory.applyPatches(
                target = target,
                offset = offset,
                count = length,
                startFilePos = startPos,
                patches = patches,
                minPatchStart = minPatchStart,
                maxPatchEnd = maxPatchEnd,
            )
        }
        return success
    }

    override fun peekFully(
        target: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val startPos = delegate.peekPosition
        delegate.peekFully(
            target,
            offset,
            length,
        )
        ChainedSeekHeadExtractorsFactory.applyPatches(
            target = target,
            offset = offset,
            count = length,
            startFilePos = startPos,
            patches = patches,
            minPatchStart = minPatchStart,
            maxPatchEnd = maxPatchEnd,
        )
    }
}

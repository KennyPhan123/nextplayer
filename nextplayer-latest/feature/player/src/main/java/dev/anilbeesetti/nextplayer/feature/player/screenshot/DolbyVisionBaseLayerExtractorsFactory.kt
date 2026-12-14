package dev.anilbeesetti.nextplayer.feature.player.screenshot

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser

/**
 * Wraps an [ExtractorsFactory] so backward-compatible Dolby Vision video tracks (such as Profile 7
 * and Profile 8 UHD Blu-ray / hybrid REMUX streams) are exposed as their standard base-layer codec
 * (`video/hevc`, `video/avc`, or `video/av01`) with `codecs = null`.
 *
 * Media3's `FrameExtractor` does not expose a `MediaCodecAdapter.Factory` hook to strip
 * `MediaFormat.KEY_PROFILE` before configuring the decoder. Without rewriting the format at the
 * extractor boundary, `MediaCodecVideoRenderer.getMediaFormat` writes a Dolby Vision profile code
 * (e.g. `DolbyVisionProfileDvheSt = 256` for DV Profile 8.6) onto an HEVC decoder, causing codec
 * configuration failures on hardware and software HEVC decoders alike.
 *
 * Profile 5 (`dvhe.05` / `dvh1.05`) uses proprietary IPT-PQ color without an HDR10 base layer and
 * is left untouched so native Dolby Vision decoders handle it.
 */
@OptIn(UnstableApi::class)
internal class DolbyVisionBaseLayerExtractorsFactory(
    private val delegate: ExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> = delegate.createExtractors()
        .map { extractor -> DolbyVisionBaseLayerExtractor(delegate = extractor) }
        .toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = delegate.createExtractors(
        uri,
        responseHeaders,
    ).map { extractor ->
        DolbyVisionBaseLayerExtractor(delegate = extractor)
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

    companion object {
        internal fun isDolbyVisionProfile5(codecs: String?): Boolean {
            val normalized = codecs?.trim()?.lowercase() ?: return false
            return normalized.startsWith("dvhe.05") || normalized.startsWith("dvh1.05")
        }

        internal fun resolveBaseLayerMimeType(codecs: String?): String? {
            val normalized = codecs?.trim()?.lowercase()
            if (normalized.isNullOrEmpty()) {
                return MimeTypes.VIDEO_H265
            }
            return when {
                isDolbyVisionProfile5(codecs = normalized) -> null

                normalized.startsWith("dvhe") || normalized.startsWith("dvh1") ->
                    MimeTypes.VIDEO_H265

                normalized.startsWith("dvav") || normalized.startsWith("dva1") ->
                    MimeTypes.VIDEO_H264

                normalized.startsWith("dav1") -> MimeTypes.VIDEO_AV1

                else -> MimeTypes.VIDEO_H265
            }
        }

        internal fun patchFormat(format: Format): Format {
            if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) {
                return format
            }
            val baseLayerMimeType = resolveBaseLayerMimeType(codecs = format.codecs)
                ?: return format
            return format.buildUpon()
                .setSampleMimeType(baseLayerMimeType)
                .setCodecs(null)
                .build()
        }
    }
}

@OptIn(UnstableApi::class)
private class DolbyVisionBaseLayerExtractor(
    private val delegate: Extractor,
) : Extractor {

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails

    override fun init(output: ExtractorOutput) {
        delegate.init(DolbyVisionBaseLayerExtractorOutput(delegate = output))
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = delegate.read(
        input,
        seekPosition,
    )

    override fun seek(position: Long, timeUs: Long) {
        delegate.seek(
            position,
            timeUs,
        )
    }

    override fun release() {
        delegate.release()
    }

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
}

@OptIn(UnstableApi::class)
private class DolbyVisionBaseLayerExtractorOutput(
    private val delegate: ExtractorOutput,
) : ExtractorOutput {

    override fun track(id: Int, type: Int): TrackOutput {
        val output = delegate.track(
            id,
            type,
        )
        return if (type == C.TRACK_TYPE_VIDEO) {
            DolbyVisionBaseLayerTrackOutput(delegate = output)
        } else {
            output
        }
    }

    override fun endTracks() {
        delegate.endTracks()
    }

    override fun seekMap(seekMap: SeekMap) {
        delegate.seekMap(seekMap)
    }
}

@OptIn(UnstableApi::class)
private class DolbyVisionBaseLayerTrackOutput(
    private val delegate: TrackOutput,
) : TrackOutput {

    override fun durationUs(durationUs: Long) {
        delegate.durationUs(durationUs)
    }

    override fun format(format: Format) {
        delegate.format(DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = format))
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int = delegate.sampleData(
        input,
        length,
        allowEndOfInput,
        sampleDataPart,
    )

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int,
    ) {
        delegate.sampleData(
            data,
            length,
            sampleDataPart,
        )
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        delegate.sampleMetadata(
            timeUs,
            flags,
            size,
            offset,
            cryptoData,
        )
    }
}

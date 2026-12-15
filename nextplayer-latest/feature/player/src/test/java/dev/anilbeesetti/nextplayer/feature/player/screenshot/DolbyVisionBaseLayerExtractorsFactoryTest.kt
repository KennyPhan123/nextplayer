package dev.anilbeesetti.nextplayer.feature.player.screenshot

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class DolbyVisionBaseLayerExtractorsFactoryTest {

    @Test
    fun `patchFormat rewrites DV Profile 8-6 to HEVC and preserves HDR10 metadata`() {
        val hdrStaticInfo = ByteArray(25) { it.toByte() }
        val hvcC = byteArrayOf(
            1,
            2,
            3,
            4,
        )
        val colorInfo = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setHdrStaticInfo(hdrStaticInfo)
            .build()
        val dv8Format = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.06")
            .setWidth(3840)
            .setHeight(2160)
            .setFrameRate(23.976f)
            .setColorInfo(colorInfo)
            .setInitializationData(listOf(hvcC))
            .build()

        val patched = DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv8Format)

        assertEquals(
            MimeTypes.VIDEO_H265,
            patched.sampleMimeType,
        )
        assertNull(patched.codecs)
        assertEquals(
            3840,
            patched.width,
        )
        assertEquals(
            2160,
            patched.height,
        )
        assertEquals(
            23.976f,
            patched.frameRate,
            1e-4f,
        )
        assertEquals(
            colorInfo,
            patched.colorInfo,
        )
        assertArrayEquals(
            hdrStaticInfo,
            patched.colorInfo?.hdrStaticInfo,
        )
        assertEquals(
            1,
            patched.initializationData.size,
        )
        assertArrayEquals(
            hvcC,
            patched.initializationData[0],
        )
    }

    @Test
    fun `patchFormat rewrites DV Profile 7, 9, and 10 to matching base-layer MIME types`() {
        val dv7 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .build()
        val dv9 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.09.03")
            .build()
        val dv10 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.06")
            .build()

        assertEquals(
            MimeTypes.VIDEO_H265,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv7).sampleMimeType,
        )
        assertEquals(
            MimeTypes.VIDEO_H264,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv9).sampleMimeType,
        )
        assertEquals(
            MimeTypes.VIDEO_AV1,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv10).sampleMimeType,
        )
    }

    @Test
    fun `patchFormat leaves DV Profile 5 and non-DV formats untouched`() {
        val dv5 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.05.06")
            .build()
        val dv5Dvh1 = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvh1.05.07")
            .build()
        val hevc = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs("hvc1.2.4.L153.B0")
            .build()

        assertSame(
            dv5,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv5),
        )
        assertSame(
            dv5Dvh1,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = dv5Dvh1),
        )
        assertSame(
            hevc,
            DolbyVisionBaseLayerExtractorsFactory.patchFormat(format = hevc),
        )
        assertTrue(
            DolbyVisionBaseLayerExtractorsFactory.isDolbyVisionProfile5(codecs = "dvhe.05.06"),
        )
        assertTrue(
            DolbyVisionBaseLayerExtractorsFactory.isDolbyVisionProfile5(codecs = "dvh1.05.07"),
        )
        assertFalse(
            DolbyVisionBaseLayerExtractorsFactory.isDolbyVisionProfile5(codecs = "dvhe.08.06"),
        )
        assertFalse(
            DolbyVisionBaseLayerExtractorsFactory.isDolbyVisionProfile5(codecs = "dvhe.07.06"),
        )
    }

    @Test
    fun `wrapped extractor patches video track format while leaving audio tracks unchanged`() {
        var receivedVideoFormat: Format? = null
        var receivedAudioFormat: Format? = null

        val fakeExtractor = object : Extractor {
            override fun sniff(input: ExtractorInput): Boolean = true

            override fun init(output: ExtractorOutput) {
                val videoTrack = output.track(
                    1,
                    C.TRACK_TYPE_VIDEO,
                )
                videoTrack.format(
                    Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                        .setCodecs("dvhe.08.06")
                        .build(),
                )
                val audioTrack = output.track(
                    2,
                    C.TRACK_TYPE_AUDIO,
                )
                audioTrack.format(
                    Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
                        .build(),
                )
                output.endTracks()
            }

            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
                Extractor.RESULT_END_OF_INPUT

            override fun seek(position: Long, timeUs: Long) = Unit

            override fun release() = Unit
        }

        val factory = DolbyVisionBaseLayerExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(fakeExtractor) },
        )
        val wrapped = factory.createExtractors().single()
        wrapped.init(
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                    override fun format(format: Format) {
                        if (type == C.TRACK_TYPE_VIDEO) {
                            receivedVideoFormat = format
                        } else {
                            receivedAudioFormat = format
                        }
                    }

                    override fun sampleData(
                        input: DataReader,
                        length: Int,
                        allowEndOfInput: Boolean,
                        sampleDataPart: Int,
                    ): Int = C.RESULT_END_OF_INPUT

                    override fun sampleData(
                        data: ParsableByteArray,
                        length: Int,
                        sampleDataPart: Int,
                    ) = Unit

                    override fun sampleMetadata(
                        timeUs: Long,
                        flags: Int,
                        size: Int,
                        offset: Int,
                        cryptoData: TrackOutput.CryptoData?,
                    ) = Unit
                }

                override fun endTracks() = Unit

                override fun seekMap(seekMap: SeekMap) = Unit
            },
        )

        assertEquals(
            MimeTypes.VIDEO_H265,
            receivedVideoFormat?.sampleMimeType,
        )
        assertNull(receivedVideoFormat?.codecs)
        assertEquals(
            MimeTypes.AUDIO_TRUEHD,
            receivedAudioFormat?.sampleMimeType,
        )
    }

    @Test
    fun `buildExtractionPlan prioritizes HEVC base-layer HDR for DV8 and native DV for DV5`() {
        val dv8Plan = VideoFrameCapturer.buildExtractionPlan(
            isHdr = true,
            dv7Fallback = true,
            sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
            codecs = "dvhe.08.06",
            supportsHdrExtraction = true,
        )
        assertEquals(
            VideoFrameCapturer.ExtractionAttempt(
                extractHdrFrames = true,
                rewriteDolbyVisionToBaseLayer = true,
                preferSoftwareDecoder = false,
                usePqPassthrough = true,
            ),
            dv8Plan.first(),
        )
        assertTrue(
            dv8Plan.any {
                it.extractHdrFrames &&
                    it.rewriteDolbyVisionToBaseLayer &&
                    !it.preferSoftwareDecoder &&
                    !it.usePqPassthrough
            },
        )
        assertTrue(
            dv8Plan.any {
                it.extractHdrFrames &&
                    !it.rewriteDolbyVisionToBaseLayer &&
                    !it.preferSoftwareDecoder
            },
        )
        assertTrue(
            dv8Plan.any {
                it.extractHdrFrames &&
                    it.rewriteDolbyVisionToBaseLayer &&
                    it.preferSoftwareDecoder
            },
        )
        assertEquals(
            VideoFrameCapturer.ExtractionAttempt(
                extractHdrFrames = false,
                rewriteDolbyVisionToBaseLayer = true,
                preferSoftwareDecoder = true,
            ),
            dv8Plan.last(),
        )

        val dv8NativeFirstPlan = VideoFrameCapturer.buildExtractionPlan(
            isHdr = true,
            dv7Fallback = false,
            sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
            codecs = "dvhe.08.06",
            supportsHdrExtraction = true,
        )
        assertFalse(dv8NativeFirstPlan.first().rewriteDolbyVisionToBaseLayer)
        assertTrue(dv8NativeFirstPlan.any { it.rewriteDolbyVisionToBaseLayer })

        val dv5Plan = VideoFrameCapturer.buildExtractionPlan(
            isHdr = true,
            dv7Fallback = true,
            sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
            codecs = "dvhe.05.06",
            supportsHdrExtraction = true,
        )
        assertTrue(dv5Plan.none { it.rewriteDolbyVisionToBaseLayer })
        assertTrue(dv5Plan.first().extractHdrFrames)
    }

    @Test
    fun `error classification aborts on IO errors and formats unwrapped causes cleanly`() {
        val ioError = ExecutionException(
            PlaybackException(
                "HTTP 403",
                null,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            ),
        )
        val decoderError = ExecutionException(
            PlaybackException(
                "Codec configure failed",
                IllegalArgumentException("Unsupported profile 256"),
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            ),
        )
        val timeout = TimeoutException("timed out")

        assertTrue(VideoFrameCapturer.isIoPlaybackError(throwable = ioError))
        assertFalse(VideoFrameCapturer.isIoPlaybackError(throwable = decoderError))
        assertFalse(VideoFrameCapturer.isIoPlaybackError(throwable = timeout))

        assertTrue(
            VideoFrameCapturer.formatExtractionError(throwable = timeout).contains("Timeout"),
        )
        assertTrue(
            VideoFrameCapturer.formatExtractionError(throwable = decoderError)
                .contains("Unsupported profile 256"),
        )
    }
}

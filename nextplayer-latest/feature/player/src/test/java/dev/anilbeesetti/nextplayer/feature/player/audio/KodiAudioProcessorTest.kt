package dev.anilbeesetti.nextplayer.feature.player.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KodiAudioProcessorTest {

    @Test
    fun stereoPassThrough_atZeroGain_preservesSignalWithinCeiling() {
        val processor = KodiAudioProcessor().apply {
            smartAudioEnabled = true
            routeMode = AudioOutputRouteMode.SPEAKER
            gainMillibels = 0
            configure(
                sampleRate = 48000,
                inputChannelCount = 2,
                inputEncoding = C.ENCODING_PCM_FLOAT,
            )
        }

        val input = floatArrayOf(
            0.25f,
            -0.25f,
            0.5f,
            -0.5f,
            0.8f,
            -0.8f,
        )
        val output = processor.processFloatInterleaved(input)

        for (i in input.indices) {
            assertEquals(
                input[i],
                output[i],
                1e-5f,
            )
        }
    }

    @Test
    fun kodiLimiter_withMax60dBBoostAndOver0dBFloatInput_neverClips() {
        val processor = KodiAudioProcessor().apply {
            smartAudioEnabled = true
            routeMode = AudioOutputRouteMode.SPEAKER
            gainMillibels = KodiAudioProcessor.MAX_GAIN_MILLIBELS
            configure(
                sampleRate = 48000,
                inputChannelCount = 2,
                inputEncoding = C.ENCODING_PCM_FLOAT,
            )
        }

        assertEquals(
            1000.0f,
            processor.amplify,
            1e-2f,
        )

        val input = FloatArray(2000) { idx -> if (idx % 2 == 0) 1.8f else -1.8f }
        val output = processor.processFloatInterleaved(input)

        for (sample in output) {
            assertTrue(
                "Sample $sample exceeded limiter ceiling ${KodiAudioProcessor.LIMITER_CEILING}",
                abs(sample) <= KodiAudioProcessor.LIMITER_CEILING + 1e-4f,
            )
        }
        assertEquals(
            KodiAudioProcessor.LIMITER_CEILING,
            abs(output[0]),
            1e-4f,
        )
    }

    @Test
    fun downmix51_centerMixLevelDb_matchesKodiFormula() {
        val processor = KodiAudioProcessor().apply {
            smartAudioEnabled = true
            routeMode = AudioOutputRouteMode.SPEAKER
            gainMillibels = 0
        }

        val frame51 = floatArrayOf(
            0.0f,
            0.0f,
            0.2f,
            0.8f,
            0.0f,
            0.0f,
        )

        processor.centerMixLevelDb = 0
        processor.configure(
            sampleRate = 48000,
            inputChannelCount = 6,
            inputEncoding = C.ENCODING_PCM_FLOAT,
        )
        val out0dB = processor.processFloatInterleaved(frame51)
        assertEquals(
            0.2f * KodiAudioProcessor.ITU_CENTER_GAIN,
            out0dB[0],
            1e-4f,
        )

        processor.centerMixLevelDb = 6
        processor.configure(
            sampleRate = 48000,
            inputChannelCount = 6,
            inputEncoding = C.ENCODING_PCM_FLOAT,
        )
        val outPlus6dB = processor.processFloatInterleaved(frame51)
        val expectedGain6dB = KodiAudioProcessor.ITU_CENTER_GAIN * 10.0f.pow(6.0f / 20.0f)
        assertEquals(
            0.2f * expectedGain6dB,
            outPlus6dB[0],
            1e-4f,
        )

        processor.centerMixLevelDb = -10
        processor.configure(
            sampleRate = 48000,
            inputChannelCount = 6,
            inputEncoding = C.ENCODING_PCM_FLOAT,
        )
        val outMinus10dB = processor.processFloatInterleaved(frame51)
        val expectedGainMinus10dB = KodiAudioProcessor.ITU_CENTER_GAIN * 10.0f.pow(-10.0f / 20.0f)
        assertEquals(
            0.2f * expectedGainMinus10dB,
            outMinus10dB[0],
            1e-4f,
        )
    }

    @Test
    fun queueInput_51Pcm16WithBigEndianBufferOrder_downmixesCleanlyToStereo() {
        val processor = KodiAudioProcessor().apply {
            smartAudioEnabled = true
            routeMode = AudioOutputRouteMode.SPEAKER
            gainMillibels = 0
        }

        val outFormat = processor.configure(
            AudioProcessor.AudioFormat(
                48000,
                6,
                C.ENCODING_PCM_16BIT,
            ),
        )
        @Suppress("DEPRECATION")
        processor.flush()

        assertEquals(
            2,
            outFormat.channelCount,
        )
        assertEquals(
            C.ENCODING_PCM_16BIT,
            outFormat.encoding,
        )

        // Write Little-Endian 16-bit PCM bytes, then wrap in a BIG_ENDIAN ByteBuffer
        // (matching JNI NewDirectByteBuffer returned by MediaCodec.getOutputBuffer).
        val rawBuffer = ByteBuffer.allocateDirect(6 * 2).order(ByteOrder.LITTLE_ENDIAN)
        rawBuffer.putShort(16384)
        rawBuffer.putShort(-16384)
        rawBuffer.putShort(0)
        rawBuffer.putShort(0)
        rawBuffer.putShort(0)
        rawBuffer.putShort(0)
        rawBuffer.flip()
        val bigEndianView = rawBuffer.order(ByteOrder.BIG_ENDIAN)

        processor.queueInput(bigEndianView)
        assertEquals(
            0,
            bigEndianView.remaining(),
        )

        val outputBuffer = processor.output
        assertEquals(
            4,
            outputBuffer.remaining(),
        )

        val leftSample = outputBuffer.short / 32767.0f
        val rightSample = outputBuffer.short / 32767.0f
        assertEquals(
            0.5f,
            leftSample,
            1e-3f,
        )
        assertEquals(
            -0.5f,
            rightSample,
            1e-3f,
        )
    }

    @Test
    fun volumeAmplificationDb_matchesKodiDrcFormulaAndClamping() {
        val processor = KodiAudioProcessor()

        processor.volumeAmplificationDb = 0.0f
        assertEquals(
            0,
            processor.gainMillibels,
        )
        assertEquals(
            1.0f,
            processor.amplify,
            1e-6f,
        )

        processor.volumeAmplificationDb = 20.0f
        assertEquals(
            2000,
            processor.gainMillibels,
        )
        assertEquals(
            10.0f,
            processor.amplify,
            1e-4f,
        )

        processor.volumeAmplificationDb = 60.0f
        assertEquals(
            6000,
            processor.gainMillibels,
        )
        assertEquals(
            1000.0f,
            processor.amplify,
            1e-2f,
        )

        processor.volumeAmplificationDb = 95.0f
        assertEquals(
            60.0f,
            processor.volumeAmplificationDb,
            1e-6f,
        )
        assertEquals(
            6000,
            processor.gainMillibels,
        )
        assertEquals(
            1000.0f,
            processor.amplify,
            1e-2f,
        )

        processor.volumeAmplificationDb = -12.0f
        assertEquals(
            0.0f,
            processor.volumeAmplificationDb,
            1e-6f,
        )
        assertEquals(
            0,
            processor.gainMillibels,
        )
        assertEquals(
            1.0f,
            processor.amplify,
            1e-6f,
        )

        processor.volumeAmplificationDb = Float.NaN
        assertEquals(
            0.0f,
            processor.volumeAmplificationDb,
            1e-6f,
        )
        assertEquals(
            1.0f,
            processor.amplify,
            1e-6f,
        )
    }

    @Test
    fun kodiLimiter_runsIndependentlyOfSmartAudioWithExactHoldAndRelease() {
        val sampleRate = 48000
        val processor = KodiAudioProcessor().apply {
            smartAudioEnabled = false
            routeMode = AudioOutputRouteMode.STEREO_HEADPHONES
            volumeAmplificationDb = 20.0f // 10x amplification
            configure(
                sampleRate = sampleRate,
                inputChannelCount = 2,
                inputEncoding = C.ENCODING_PCM_FLOAT,
            )
        }

        // Frame 0: peak 0.5 * 10 = 5.0 -> attenuation drops to 0.2 (output hits Kodi 1.0 ceiling)
        // Hold = 25 ms = 1200 frames, Release = 100 ms = 4800 frames.
        val holdFrames = 1200
        val releaseFrames = 4800
        val totalFrames = 1 + holdFrames + releaseFrames + 10
        val input = FloatArray(totalFrames * 2)
        // Frame 0 loud impulse
        input[0] = 0.5f
        input[1] = -0.5f
        // Subsequent frames quiet signal 0.05 (would be 0.5 at full 10x amplification)
        for (frame in 1 until totalFrames) {
            input[frame * 2] = 0.05f
            input[frame * 2 + 1] = -0.05f
        }

        val output = processor.processFloatInterleaved(input)

        // Frame 0 hits exact Kodi 1.0f ceiling without clipping
        assertEquals(
            1.0f,
            output[0],
            1e-5f,
        )
        assertEquals(
            -1.0f,
            output[1],
            1e-5f,
        )

        // During the 25 ms hold window, attenuation remains held at 0.2 -> 0.05 * 10 * 0.2 = 0.1
        assertEquals(
            0.1f,
            output[500 * 2],
            1e-5f,
        )
        assertEquals(
            0.1f,
            output[holdFrames * 2],
            1e-5f,
        )

        // After hold + full 100 ms release window, attenuation returns to 1.0 -> 0.05 * 10 = 0.5
        val afterReleaseFrame = 1 + holdFrames + releaseFrames + 2
        assertEquals(
            0.5f,
            output[afterReleaseFrame * 2],
            1e-4f,
        )
        assertEquals(
            -0.5f,
            output[afterReleaseFrame * 2 + 1],
            1e-4f,
        )
    }
}

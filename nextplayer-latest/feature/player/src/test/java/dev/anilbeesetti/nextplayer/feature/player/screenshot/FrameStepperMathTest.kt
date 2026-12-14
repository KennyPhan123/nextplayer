package dev.anilbeesetti.nextplayer.feature.player.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameStepperMathTest {

    @Test
    fun `step forward and backward always select exact adjacent frame across frame rates`() {
        val frameRates = listOf(
            23.976f,
            24f,
            25f,
            29.97f,
            30f,
            50f,
            59.94f,
            60f,
            120f,
        )
        for (fps in frameRates) {
            val frameDurUs = FrameStepperMath.frameDurationUs(frameRate = fps)
            // Build 10 consecutive frames around 10 seconds with 1 ms Matroska rounding jitter.
            val framesUs = LongArray(10) { idx ->
                val exactUs = 10_000_000L + (idx * frameDurUs)
                (exactUs / 1_000L) * 1_000L
            }
            for (n in 2 until framesUs.size - 1) {
                val forwardTargetUs = FrameStepperMath.computeStepForwardTargetMs(
                    currentPtsUs = framesUs[n],
                    durationMs = 60_000L,
                ) * 1_000L
                val forwardRendered = framesUs.first { it >= forwardTargetUs }
                assertEquals(
                    "Forward step mismatch at $fps fps (frame $n)",
                    framesUs[n + 1],
                    forwardRendered,
                )

                val backwardTargetUs = FrameStepperMath.computeStepBackwardTargetMs(
                    currentPtsUs = framesUs[n],
                    frameDurationUs = frameDurUs,
                ) * 1_000L
                val backwardRendered = framesUs.first { it >= backwardTargetUs }
                assertEquals(
                    "Backward step mismatch at $fps fps (frame $n)",
                    framesUs[n - 1],
                    backwardRendered,
                )
            }
        }
    }

    @Test
    fun `formatFrameTimestamp formats hours minutes seconds and milliseconds`() {
        assertEquals(
            "00:00:00.000",
            FrameStepperMath.formatFrameTimestamp(positionUs = 0L),
        )
        assertEquals(
            "01:02:03.456",
            FrameStepperMath.formatFrameTimestamp(positionUs = 3_723_456_789L),
        )
    }

    @Test
    fun `frame counter computes frame index and total frames accurately`() {
        assertEquals(
            240,
            FrameStepperMath.computeFrameNumber(
                positionUs = 10_000_000L,
                frameRate = 24f,
            ),
        )
        assertEquals(
            1440,
            FrameStepperMath.computeTotalFrames(
                durationMs = 60_000L,
                frameRate = 24f,
            ),
        )
    }

    @Test
    fun `buildScreenshotFileName sanitizes invalid characters and preserves extension`() {
        val name = VideoFrameCapturer.buildScreenshotFileName(
            title = "Stranger Things: S01/E02 <4K HDR>.mkv",
            positionMs = 3_723_456L,
            extension = "png",
        )
        assertEquals(
            "Stranger_Things_S01_E02_4K_HDR_01-02-03-456.png",
            name,
        )
        assertTrue(name.endsWith(".png"))
    }
}

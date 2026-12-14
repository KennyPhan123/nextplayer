package dev.anilbeesetti.nextplayer.feature.player.screenshot

import kotlin.math.roundToInt
import kotlin.math.roundToLong

object FrameStepperMath {
    private const val DEFAULT_FRAME_RATE = 30f
    private const val MICROS_PER_SECOND = 1_000_000.0
    private const val MICROS_PER_MILLISECOND = 1_000L
    private const val FORWARD_STEP_OFFSET_MS = 2L

    fun frameDurationUs(frameRate: Float, measuredFrameDurationUs: Long = 0L): Long {
        if (frameRate > 1f && frameRate.isFinite()) {
            return (MICROS_PER_SECOND / frameRate)
                .roundToLong()
                .coerceAtLeast(minimumValue = 1_000L)
        }
        if (measuredFrameDurationUs in 4_000L..200_000L) {
            return measuredFrameDurationUs
        }
        return (MICROS_PER_SECOND / DEFAULT_FRAME_RATE).roundToLong()
    }

    /**
     * MediaCodecVideoRenderer skips buffers with presentationTimeUs < lastResetPositionUs and
     * renders the first buffer with presentationTimeUs >= lastResetPositionUs. Seeking 2 ms past
     * the floored current frame PTS reliably skips the current frame and lands on the exact next
     * frame for frame rates up to 240 fps (4.16 ms/frame) as well as VFR streams.
     */
    fun computeStepForwardTargetMs(currentPtsUs: Long, durationMs: Long): Long {
        val currentMs = (currentPtsUs / MICROS_PER_MILLISECOND).coerceAtLeast(minimumValue = 0L)
        val targetMs = currentMs + FORWARD_STEP_OFFSET_MS
        return if (durationMs > 0L) {
            targetMs.coerceAtMost(maximumValue = durationMs)
        } else {
            targetMs
        }
    }

    /**
     * Targets the midpoint between frame N-2 and frame N-1 (currentPtsUs - 1.5 * frameDuration) so
     * that frame N-2 (< target) is skipped while frame N-1 (>= target) is rendered, leaving a wide
     * tolerance margin for Matroska 1 ms timestamp quantization jitter.
     */
    fun computeStepBackwardTargetMs(
        currentPtsUs: Long,
        frameDurationUs: Long,
        extraStepsBack: Int = 0,
    ): Long {
        val safeDurationUs = frameDurationUs.coerceAtLeast(minimumValue = 4_000L)
        val extraBackoffUs = extraStepsBack.coerceAtLeast(minimumValue = 0) * safeDurationUs
        val backoffUs = (safeDurationUs * 3L) / 2L + extraBackoffUs
        val targetUs = (currentPtsUs - backoffUs).coerceAtLeast(minimumValue = 0L)
        return targetUs / MICROS_PER_MILLISECOND
    }

    fun computeFrameNumber(positionUs: Long, frameRate: Float): Int {
        if (positionUs <= 0L) return 0
        val effectiveFps = if (frameRate > 1f && frameRate.isFinite()) {
            frameRate
        } else {
            DEFAULT_FRAME_RATE
        }
        return ((positionUs / MICROS_PER_SECOND) * effectiveFps).roundToInt().coerceAtLeast(0)
    }

    fun computeTotalFrames(durationMs: Long, frameRate: Float): Int {
        if (durationMs <= 0L) return 0
        val effectiveFps = if (frameRate > 1f && frameRate.isFinite()) {
            frameRate
        } else {
            DEFAULT_FRAME_RATE
        }
        return ((durationMs / 1_000.0) * effectiveFps).roundToInt().coerceAtLeast(0)
    }

    fun formatFrameTimestamp(positionUs: Long): String {
        val clampedMs = (positionUs / MICROS_PER_MILLISECOND).coerceAtLeast(minimumValue = 0L)
        val millis = clampedMs % 1_000L
        val totalSeconds = clampedMs / 1_000L
        val seconds = totalSeconds % 60L
        val totalMinutes = totalSeconds / 60L
        val minutes = totalMinutes % 60L
        val hours = totalMinutes / 60L
        return "%02d:%02d:%02d.%03d".format(
            hours,
            minutes,
            seconds,
            millis,
        )
    }
}

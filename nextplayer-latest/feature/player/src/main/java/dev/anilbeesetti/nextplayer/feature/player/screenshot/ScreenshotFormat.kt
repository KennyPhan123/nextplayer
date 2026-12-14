package dev.anilbeesetti.nextplayer.feature.player.screenshot

data class FrameInfo(
    val positionUs: Long = 0L,
    val durationMs: Long = 0L,
    val frameRate: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
    val isHdr: Boolean = false,
) {
    val currentFrame: Int
        get() = FrameStepperMath.computeFrameNumber(
            positionUs = positionUs,
            frameRate = frameRate,
        )

    val totalFrames: Int
        get() = FrameStepperMath.computeTotalFrames(
            durationMs = durationMs,
            frameRate = frameRate,
        )

    val formattedTimestamp: String
        get() = FrameStepperMath.formatFrameTimestamp(positionUs = positionUs)
}

data class FrameCaptureResult(
    val success: Boolean,
    val fileName: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val formatLabel: String? = null,
    val errorMessage: String? = null,
)

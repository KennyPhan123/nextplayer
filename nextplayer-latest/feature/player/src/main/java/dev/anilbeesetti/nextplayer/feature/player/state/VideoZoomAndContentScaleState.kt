package dev.anilbeesetti.nextplayer.feature.player.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Constraints
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.listen
import androidx.media3.common.util.UnstableApi
import dev.anilbeesetti.nextplayer.core.model.VideoContentScale
import dev.anilbeesetti.nextplayer.feature.player.extensions.copy
import dev.anilbeesetti.nextplayer.feature.player.extensions.next
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoZoomX
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoZoomY
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@UnstableApi
@Composable
fun rememberVideoZoomAndContentScaleState(
    player: Player,
    initialContentScale: VideoContentScale,
    enableZoomGesture: Boolean,
    independentAxisZoom: Boolean = true,
    enablePanGesture: Boolean,
    onEvent: (VideoZoomEvent) -> Unit = {},
): VideoZoomAndContentScaleState {
    val coroutineScope = rememberCoroutineScope()
    val videoZoomAndContentScaleState = remember(
        player,
        initialContentScale,
    ) {
        VideoZoomAndContentScaleState(
            player = player,
            initialContentScale = initialContentScale,
            enableZoomGesture = enableZoomGesture,
            independentAxisZoom = independentAxisZoom,
            enablePanGesture = enablePanGesture,
            onEvent = onEvent,
            coroutineScope = coroutineScope,
        )
    }.apply {
        this.enableZoomGesture = enableZoomGesture
        this.independentAxisZoom = independentAxisZoom
        this.enablePanGesture = enablePanGesture
    }
    LaunchedEffect(videoZoomAndContentScaleState) { videoZoomAndContentScaleState.observe() }
    return videoZoomAndContentScaleState
}

@Stable
class VideoZoomAndContentScaleState(
    private val player: Player,
    initialContentScale: VideoContentScale,
    enableZoomGesture: Boolean = true,
    independentAxisZoom: Boolean = true,
    enablePanGesture: Boolean = true,
    private val onEvent: (VideoZoomEvent) -> Unit,
    private val coroutineScope: CoroutineScope,
) {
    companion object Companion {
        private const val MIN_ZOOM = 0.25f
        private const val MAX_ZOOM = 4f
        private const val CONTENT_SCALE_INDICATOR_DURATION_MS = 1000L
    }

    var enableZoomGesture: Boolean by mutableStateOf(value = enableZoomGesture)
    var independentAxisZoom: Boolean by mutableStateOf(value = independentAxisZoom)
    var enablePanGesture: Boolean by mutableStateOf(value = enablePanGesture)

    var videoContentScale: VideoContentScale by mutableStateOf(value = initialContentScale)
        private set

    var zoomX: Float by mutableFloatStateOf(value = 1f)
        private set

    var zoomY: Float by mutableFloatStateOf(value = 1f)
        private set

    val zoom: Float
        get() = zoomX

    var offset: Offset by mutableStateOf(Offset.Zero)
        private set

    var isZooming: Boolean by mutableStateOf(value = false)
        private set

    var showContentScaleIndicator: Boolean by mutableStateOf(value = false)
        private set

    private var showContentScaleJob: Job? = null

    fun onVideoContentScaleChanged(newContentScale: VideoContentScale) {
        videoContentScale = newContentScale
        zoomX = 1f
        zoomY = 1f
        offset = Offset.Zero
        onEvent(VideoZoomEvent.ContentScaleChanged(contentScale = videoContentScale))
        updateVideoScaleMetadataAndSendEvent()
        showContentScaleIndicator()
    }

    private fun showContentScaleIndicator() {
        showContentScaleJob?.cancel()
        showContentScaleIndicator = true
        showContentScaleJob = coroutineScope.launch {
            delay(timeMillis = CONTENT_SCALE_INDICATOR_DURATION_MS)
            showContentScaleIndicator = false
            showContentScaleJob = null
        }
    }

    fun switchToNextVideoContentScale() {
        onVideoContentScaleChanged(videoContentScale.next())
    }

    fun onZoomPanGesture(constraints: Constraints, panChange: Offset, zoomChange: Offset) {
        if (player.duration == C.TIME_UNSET) return
        if (!enableZoomGesture) return

        isZooming = true
        if (independentAxisZoom) {
            zoomX = (zoomX * zoomChange.x).coerceIn(
                minimumValue = MIN_ZOOM,
                maximumValue = MAX_ZOOM,
            )
            zoomY = (zoomY * zoomChange.y).coerceIn(
                minimumValue = MIN_ZOOM,
                maximumValue = MAX_ZOOM,
            )
        } else {
            val uniformZoom = (zoomX * zoomChange.x).coerceIn(
                minimumValue = MIN_ZOOM,
                maximumValue = MAX_ZOOM,
            )
            zoomX = uniformZoom
            zoomY = uniformZoom
        }

        val extraWidth = (zoomX - 1) * constraints.maxWidth
        val extraHeight = (zoomY - 1) * constraints.maxHeight

        val maxX = abs(x = extraWidth / 2)
        val maxY = abs(x = extraHeight / 2)

        if (enablePanGesture) {
            offset = Offset(
                x = (offset.x + zoomX * panChange.x).coerceIn(
                    minimumValue = -maxX,
                    maximumValue = maxX,
                ),
                y = (offset.y + zoomY * panChange.y).coerceIn(
                    minimumValue = -maxY,
                    maximumValue = maxY,
                ),
            )
        }
    }

    fun onZoomPanGestureEnd() {
        isZooming = false
        updateVideoScaleMetadataAndSendEvent()
    }

    suspend fun observe() {
        zoomX = player.currentMediaItem?.mediaMetadata?.videoZoomX ?: 1f
        zoomY = player.currentMediaItem?.mediaMetadata?.videoZoomY ?: 1f
        player.listen { events ->
            if (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)) {
                zoomX = player.currentMediaItem?.mediaMetadata?.videoZoomX ?: 1f
                zoomY = player.currentMediaItem?.mediaMetadata?.videoZoomY ?: 1f
            }
        }
    }

    private fun updateVideoScaleMetadataAndSendEvent(
        zoomX: Float = this.zoomX,
        zoomY: Float = this.zoomY,
    ) {
        val currentMediaItem = player.currentMediaItem ?: return
        player.replaceMediaItem(
            player.currentMediaItemIndex,
            currentMediaItem.copy(
                videoZoom = zoomX,
                videoZoomX = zoomX,
                videoZoomY = zoomY,
            ),
        )
        onEvent(
            VideoZoomEvent.ZoomChanged(
                mediaItem = currentMediaItem,
                zoomX = zoomX,
                zoomY = zoomY,
            ),
        )
    }
}

sealed interface VideoZoomEvent {
    data class ContentScaleChanged(val contentScale: VideoContentScale) : VideoZoomEvent
    data class ZoomChanged(
        val mediaItem: MediaItem,
        val zoomX: Float,
        val zoomY: Float,
    ) : VideoZoomEvent
}

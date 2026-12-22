package dev.anilbeesetti.nextplayer.feature.player.ui

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.media3.common.Player
import androidx.media3.extractor.metadata.Chapter
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.core.model.VideoContentScale
import dev.anilbeesetti.nextplayer.feature.player.extensions.noRippleClickable
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotQueueState
import dev.anilbeesetti.nextplayer.feature.player.state.SubtitleOptionsEvent

@Composable
internal fun BoxScope.OverlayShowView(
    player: Player,
    overlayView: OverlayView?,
    videoDecoderMode: DecoderMode?,
    audioDecoderMode: DecoderMode?,
    videoContentScale: VideoContentScale,
    enablePanGesture: Boolean = false,
    independentAxisZoom: Boolean = true,
    volumeAmplificationDb: Float = PlayerPreferences.DEFAULT_VOLUME_AMPLIFICATION_DB,
    centerMixLevelDb: Int = PlayerPreferences.DEFAULT_CENTER_MIX_LEVEL_DB,
    videoTitle: String = "",
    subtitlePinToVideo: Boolean = true,
    subtitleOffsetY: Float = 0f,
    subtitleBitmapOffsetY: Float = 0f,
    subSourceApiKey: String = "",
    subSourceDefaultLanguage: String = "",
    screenshotPngCompression: Int = PlayerPreferences.DEFAULT_SCREENSHOT_PNG_COMPRESSION,
    screenshotQueueState: ScreenshotQueueState = ScreenshotQueueState(),
    chapters: List<Chapter>,
    currentChapterIndex: Int,
    renamedVideoTitles: Map<Uri, String>,
    inlineActionCount: Int,
    onChapterSelected: (Chapter) -> Unit,
    onDismiss: () -> Unit,
    onShowOverlay: (OverlayView) -> Unit,
    onShare: (() -> Unit)?,
    onRename: (() -> Unit)?,
    onVideoDecoderModeSelected: (DecoderMode) -> Unit,
    onAudioDecoderModeSelected: (DecoderMode) -> Unit,
    onSelectSubtitleClick: () -> Unit,
    onSelectAudioClick: () -> Unit,
    onSubtitleOptionEvent: (SubtitleOptionsEvent) -> Unit,
    onVideoContentScaleChanged: (VideoContentScale) -> Unit,
    onEnablePanGestureChanged: (Boolean) -> Unit = {},
    onIndependentAxisZoomChanged: (Boolean) -> Unit = {},
    onVolumeAmplificationChanged: (Float) -> Unit = {},
    onCenterMixLevelChanged: (Int) -> Unit = {},
    onSubtitlePinToVideoChanged: (Boolean) -> Unit = {},
    onSubtitleOffsetYChanged: (Float) -> Unit = {},
    onSubtitleBitmapOffsetYChanged: (Float) -> Unit = {},
    onSaveSubSourceApiKey: (String) -> Unit = {},
    onSubSourceSubtitleDownloaded: (Uri, String) -> Unit = { _, _ -> },
    onScreenshotPngCompressionChanged: (Int) -> Unit = {},
    hdrEnabled: Boolean = false,
    hdrSwitchInProgress: Boolean = false,
    onHdrEnabledChange: ((Boolean) -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .matchParentSize()
            .then(
                other = if (overlayView != null) {
                    Modifier.noRippleClickable(onClick = onDismiss)
                } else {
                    Modifier
                },
            ),
    )

    AudioTrackSelectorView(
        show = overlayView == OverlayView.AUDIO_SELECTOR,
        player = player,
        volumeAmplificationDb = volumeAmplificationDb,
        centerMixLevelDb = centerMixLevelDb,
        onSelectAudioClick = onSelectAudioClick,
        onVolumeAmplificationChanged = onVolumeAmplificationChanged,
        onCenterMixLevelChanged = onCenterMixLevelChanged,
        onDismiss = onDismiss,
    )

    DecoderSelectorView(
        show = overlayView == OverlayView.DECODER_SELECTOR,
        videoMode = videoDecoderMode,
        audioMode = audioDecoderMode,
        onVideoModeSelected = onVideoDecoderModeSelected,
        onAudioModeSelected = onAudioDecoderModeSelected,
    )

    SubtitleSelectorView(
        show = overlayView == OverlayView.SUBTITLE_SELECTOR,
        player = player,
        subtitlePinToVideo = subtitlePinToVideo,
        subtitleOffsetY = subtitleOffsetY,
        subtitleBitmapOffsetY = subtitleBitmapOffsetY,
        onSelectSubtitleClick = onSelectSubtitleClick,
        onSearchSubSourceClick = { onShowOverlay(OverlayView.SUBSOURCE_SUBTITLE_SEARCH) },
        onSubtitlePinToVideoChanged = onSubtitlePinToVideoChanged,
        onSubtitleOffsetYChanged = onSubtitleOffsetYChanged,
        onSubtitleBitmapOffsetYChanged = onSubtitleBitmapOffsetYChanged,
        onEvent = onSubtitleOptionEvent,
        onDismiss = onDismiss,
    )

    SubSourceSubtitleSearchView(
        show = overlayView == OverlayView.SUBSOURCE_SUBTITLE_SEARCH,
        videoTitle = videoTitle,
        apiKey = subSourceApiKey,
        defaultLanguage = subSourceDefaultLanguage,
        onSaveApiKey = onSaveSubSourceApiKey,
        onSubtitleReady = onSubSourceSubtitleDownloaded,
        onBack = { onShowOverlay(OverlayView.SUBTITLE_SELECTOR) },
        onDismiss = onDismiss,
    )

    PlaybackSpeedSelectorView(
        show = overlayView == OverlayView.PLAYBACK_SPEED,
        player = player,
    )

    VideoContentScaleSelectorView(
        show = overlayView == OverlayView.VIDEO_CONTENT_SCALE,
        videoContentScale = videoContentScale,
        enablePanGesture = enablePanGesture,
        independentAxisZoom = independentAxisZoom,
        onVideoContentScaleChanged = onVideoContentScaleChanged,
        onEnablePanGestureChanged = onEnablePanGestureChanged,
        onIndependentAxisZoomChanged = onIndependentAxisZoomChanged,
        onDismiss = onDismiss,
    )

    PlaylistView(
        show = overlayView == OverlayView.PLAYLIST,
        player = player,
        renamedVideoTitles = renamedVideoTitles,
    )

    MoreOptionsView(
        show = overlayView == OverlayView.MORE_OPTIONS || overlayView == OverlayView.PLAYBACK_STATS,
        inlineActionCount = inlineActionCount,
        player = player,
        showingInfo = overlayView == OverlayView.PLAYBACK_STATS,
        onOptionClick = onShowOverlay,
        onShare = onShare,
        onRename = onRename,
        onInfo = if (player.currentMediaItem != null) {
            { onShowOverlay(OverlayView.PLAYBACK_STATS) }
        } else {
            null
        },
        onDismissInfo = { onShowOverlay(OverlayView.MORE_OPTIONS) },
        hdrEnabled = hdrEnabled,
        hdrSwitchInProgress = hdrSwitchInProgress,
        onHdrEnabledChange = onHdrEnabledChange,
    )

    ChaptersView(
        show = overlayView == OverlayView.CHAPTERS,
        chapters = chapters,
        currentChapterIndex = currentChapterIndex,
        onChapterSelected = onChapterSelected,
    )

    FrameNavigationView(
        show = overlayView == OverlayView.FRAME_NAVIGATION,
        player = player,
        pngCompressionLevel = screenshotPngCompression,
        screenshotQueueState = screenshotQueueState,
        onPngCompressionLevelChanged = onScreenshotPngCompressionChanged,
        onDismiss = onDismiss,
    )
}

val Configuration.isPortrait: Boolean
    get() = orientation == Configuration.ORIENTATION_PORTRAIT

enum class OverlayView {
    DECODER_SELECTOR,
    AUDIO_SELECTOR,
    SUBTITLE_SELECTOR,
    PLAYBACK_SPEED,
    VIDEO_CONTENT_SCALE,
    PLAYLIST,
    CHAPTERS,
    MORE_OPTIONS,
    PLAYBACK_STATS,
    FRAME_NAVIGATION,
    SUBSOURCE_SUBTITLE_SEARCH,
}

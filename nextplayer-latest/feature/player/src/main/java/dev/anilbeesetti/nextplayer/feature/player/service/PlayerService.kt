package dev.anilbeesetti.nextplayer.feature.player.service

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION
import androidx.media3.common.Player.DISCONTINUITY_REASON_REMOVE
import androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.session.CommandButton
import androidx.media3.session.CommandButton.ICON_UNDEFINED
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import coil3.ImageLoader
import coil3.request.ImageRequest
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.anilbeesetti.nextplayer.core.common.Logger
import dev.anilbeesetti.nextplayer.core.common.extensions.deleteFiles
import dev.anilbeesetti.nextplayer.core.common.extensions.getFilenameFromUri
import dev.anilbeesetti.nextplayer.core.common.extensions.getLocalSubtitles
import dev.anilbeesetti.nextplayer.core.common.extensions.getPath
import dev.anilbeesetti.nextplayer.core.common.extensions.hasKnownMediaExtension
import dev.anilbeesetti.nextplayer.core.common.extensions.isProbeableHttpUrl
import dev.anilbeesetti.nextplayer.core.common.extensions.resolveHttpStreamFilename
import dev.anilbeesetti.nextplayer.core.common.extensions.subtitleCacheDir
import dev.anilbeesetti.nextplayer.core.data.repository.MediaRepository
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.media.network.NetworkUri
import dev.anilbeesetti.nextplayer.core.media.network.datasource.NextDataSourceFactory
import dev.anilbeesetti.nextplayer.core.model.LoopMode
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.core.model.Resume
import dev.anilbeesetti.nextplayer.core.ui.R as coreUiR
import dev.anilbeesetti.nextplayer.feature.player.PlayerActivity
import dev.anilbeesetti.nextplayer.feature.player.R
import dev.anilbeesetti.nextplayer.feature.player.audio.AudioOutputRouteDetector
import dev.anilbeesetti.nextplayer.feature.player.audio.KodiAudioProcessor
import dev.anilbeesetti.nextplayer.feature.player.extensions.addAdditionalSubtitleConfiguration
import dev.anilbeesetti.nextplayer.feature.player.extensions.audioDecoderMode
import dev.anilbeesetti.nextplayer.feature.player.extensions.audioTrackIndex
import dev.anilbeesetti.nextplayer.feature.player.extensions.copy
import dev.anilbeesetti.nextplayer.feature.player.extensions.externalAudio
import dev.anilbeesetti.nextplayer.feature.player.extensions.externalAudioIndex
import dev.anilbeesetti.nextplayer.feature.player.extensions.getManuallySelectedTrackIndex
import dev.anilbeesetti.nextplayer.feature.player.extensions.positionMs
import dev.anilbeesetti.nextplayer.feature.player.extensions.setExtras
import dev.anilbeesetti.nextplayer.feature.player.extensions.setIsScrubbingModeEnabled
import dev.anilbeesetti.nextplayer.feature.player.extensions.subtitleDelayMilliseconds
import dev.anilbeesetti.nextplayer.feature.player.extensions.subtitleSpeed
import dev.anilbeesetti.nextplayer.feature.player.extensions.subtitleTrackIndex
import dev.anilbeesetti.nextplayer.feature.player.extensions.switchTrack
import dev.anilbeesetti.nextplayer.feature.player.extensions.uriToSubtitleConfiguration
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoDecoderMode
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoZoomX
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoZoomY
import dev.anilbeesetti.nextplayer.feature.player.extensions.withExternalAudio
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderTrackType
import dev.anilbeesetti.nextplayer.feature.player.screenshot.FrameCaptureResult
import dev.anilbeesetti.nextplayer.feature.player.screenshot.FrameInfo
import dev.anilbeesetti.nextplayer.feature.player.screenshot.FrameStepperMath
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotCaptureQueue
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotEnqueueResult
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotQueueState
import dev.anilbeesetti.nextplayer.feature.player.screenshot.VideoFrameCapturer
import dev.anilbeesetti.nextplayer.feature.player.utils.isExplicitPlaylistItem
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderMode
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleDelayMilliseconds
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleSpeed
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.inject

@OptIn(UnstableApi::class)
class PlayerService : MediaSessionService() {

    private val serviceScope: CoroutineScope = CoroutineScope(
        context =
            Dispatchers.Main + SupervisorJob(),
    )
    private var mediaSession: MediaSession? = null
    private var artworkLoadJob: Job? = null
    private var resolveTitleJob: Job? = null
    private val resolvedRemoteTitles = ConcurrentHashMap<String, String>()
    private val explicitTitleMediaIds = ConcurrentHashMap.newKeySet<String>()

    private val preferencesRepository: PreferencesRepository by inject()

    private val dataSourceFactory: NextDataSourceFactory by inject()

    private val mediaRepository: MediaRepository by inject()

    private val imageLoader: ImageLoader by inject()

    private val playerPreferences: PlayerPreferences
        get() = preferencesRepository.playerPreferences.value

    private val customCommands = CustomCommands.asSessionCommands()

    private var isMediaItemReady = false
    private var pendingAudioSelection: Pair<String, Uri>? = null

    private val kodiAudioProcessor = KodiAudioProcessor()
    private var audioOutputRouteDetector: AudioOutputRouteDetector? = null
    private var currentVolumeGain: Int = 0

    private lateinit var decoderManager: DecoderManager
    private lateinit var trackSelector: DefaultTrackSelector
    private val decoderRecoveryManager = DecoderRecoveryManager()
    private lateinit var videoFrameCapturer: VideoFrameCapturer
    private var activeScreenshotToast: Toast? = null
    private val screenshotCaptureQueue = ScreenshotCaptureQueue<PendingCaptureRequest>(
        scope = serviceScope,
        executor = { request ->
            videoFrameCapturer.captureAndSave(
                mediaItem = request.mediaItem,
                positionMs = request.positionMs,
                title = request.title,
                isHdr = request.isHdr,
                hdrStaticInfo = request.hdrStaticInfo,
                pngCompressionLevel = request.pngCompressionLevel,
                dv7Fallback = request.dv7Fallback,
                sampleMimeType = request.sampleMimeType,
                codecs = request.codecs,
            )
        },
        onStateChanged = ::publishScreenshotQueueState,
        onCompleted = { _, _, result ->
            showScreenshotCompletionToast(result = result)
        },
        formatError = VideoFrameCapturer::formatExtractionError,
    )

    @Volatile
    private var lastRenderedFramePtsUs: Long = C.TIME_UNSET

    @Volatile
    private var measuredFrameDurationUs: Long = 0L

    @Volatile
    private var currentVideoFormat: Format? = null

    private val pendingStepFrameDeferred = AtomicReference<CompletableDeferred<Long>?>(null)
    private val stepBackwardHistoryPtsUs = ArrayDeque<Long>()

    private val videoFrameMetadataListener = VideoFrameMetadataListener {
            presentationTimeUs,
            _,
            format,
            _,
        ->
        val previousPts = lastRenderedFramePtsUs
        lastRenderedFramePtsUs = presentationTimeUs
        currentVideoFormat = format
        if (previousPts != C.TIME_UNSET) {
            val deltaUs = presentationTimeUs - previousPts
            if (deltaUs in 4_000L..100_000L) {
                measuredFrameDurationUs = deltaUs
            }
        }
        pendingStepFrameDeferred.getAndSet(null)?.complete(presentationTimeUs)
    }

    private val decoderAnalyticsListener = object : AnalyticsListener {
        override fun onEvents(player: Player, events: AnalyticsListener.Events) {
            publishDecoderState()
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Logger.logInfo(
                tag = DECODER_LOG_TAG,
                message = "Video decoder initialized with requested=${decoderManager.videoMode} " +
                    "as ${decoderManager.activeVideoMode}: $decoderName",
            )
            decoderRecoveryManager.onDecoderInitialized(DecoderTrackType.VIDEO)
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Logger.logInfo(
                tag = DECODER_LOG_TAG,
                message = "Audio decoder initialized with requested=${decoderManager.audioMode} " +
                    "as ${decoderManager.activeAudioMode}: $decoderName",
            )
            decoderRecoveryManager.onDecoderInitialized(DecoderTrackType.AUDIO)
        }

        override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
            val videoTracks = tracks.groups
                .filter { it.type == C.TRACK_TYPE_VIDEO }
                .joinToString { group ->
                    val mimeType = group.mediaTrackGroup.getFormat(0).sampleMimeType
                    "$mimeType(supported=${group.isSupported(true)}, selected=${group.isSelected})"
                }
            Logger.logInfo(
                tag = DECODER_LOG_TAG,
                message = "Video tracks: ${videoTracks.ifEmpty { "none" }}, " +
                    "unmapped=${trackSelector.unmappedTrackCount(C.TRACK_TYPE_VIDEO)}",
            )
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            Logger.logInfo(
                tag = DECODER_LOG_TAG,
                message = "Rendered first frame with video=${decoderManager.activeVideoMode}",
            )
        }

        override fun onPlayerError(
            eventTime: AnalyticsListener.EventTime,
            error: PlaybackException,
        ) {
            Logger.logError(
                tag = DECODER_LOG_TAG,
                message = "Player error with requestedVideo=${decoderManager.videoMode}, " +
                    "activeVideo=${decoderManager.activeVideoMode}, " +
                    "requestedAudio=${decoderManager.audioMode}, " +
                    "activeAudio=${decoderManager.activeAudioMode}: ${error.message}",
            )
        }
    }

    private val playbackStateListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val player = mediaSession?.player as? ExoPlayer ?: return
            // Autoplay controls the implicit folder queue; explicitly chosen playlists play in full.
            player.pauseAtEndOfMediaItems = !playerPreferences.autoplay &&
                player.currentMediaItem?.isExplicitPlaylistItem != true
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            super.onMediaItemTransition(
                mediaItem,
                reason,
            )
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
            resetFrameTracking()
            restoreDecoderChoices(mediaItem = mediaItem)
            isMediaItemReady = false
            loadArtworkForCurrentMediaItem()
            resolveRemoteTitleForCurrentMediaItem()
            mediaItem?.mediaMetadata?.let { metadata ->
                mediaSession?.player?.run {
                    playerSpecificSubtitleDelayMilliseconds =
                        metadata.subtitleDelayMilliseconds ?: 0L
                    playerSpecificSubtitleSpeed = metadata.subtitleSpeed ?: 1f
                }

                metadata.positionMs?.takeIf { playerPreferences.resume == Resume.YES }?.let {
                    mediaSession?.player?.seekTo(it)
                }
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            super.onPositionDiscontinuity(
                oldPosition,
                newPosition,
                reason,
            )
            val oldMediaItem = oldPosition.mediaItem ?: return

            when (reason) {
                DISCONTINUITY_REASON_SEEK,
                DISCONTINUITY_REASON_AUTO_TRANSITION,
                -> {
                    if (newPosition.mediaItem == null || oldMediaItem == newPosition.mediaItem) {
                        return
                    }

                    val updatedPosition =
                        oldPosition.positionMs.takeIf { reason == DISCONTINUITY_REASON_SEEK }
                            ?: C.TIME_UNSET
                    mediaSession?.player?.replaceMediaItem(
                        oldPosition.mediaItemIndex,
                        oldMediaItem.copy(positionMs = updatedPosition),
                    )
                    serviceScope.launch {
                        mediaRepository.updateMediumPosition(
                            uri = oldMediaItem.mediaId,
                            position = updatedPosition,
                        )
                    }
                }

                DISCONTINUITY_REASON_REMOVE -> {
                    serviceScope.launch {
                        val durationMs = oldMediaItem.mediaMetadata.durationMs
                        val isAtEnd =
                            durationMs != null && oldPosition.positionMs >= durationMs - 1000
                        mediaRepository.updateMediumPosition(
                            uri = oldMediaItem.mediaId,
                            position = if (isAtEnd) C.TIME_UNSET else oldPosition.positionMs,
                        )
                    }
                }

                else -> return
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            super.onTracksChanged(tracks)
            serviceScope.launch {
                mediaSession?.player?.currentTracks?.let(block = ::handleUnsupportedTracks)
            }
            if (!isMediaItemReady && tracks.groups.isNotEmpty()) {
                isMediaItemReady = true

                val player = mediaSession?.player ?: return
                val pending = pendingAudioSelection
                pendingAudioSelection = null
                if (pending != null && pending.first == player.currentMediaItem?.mediaId) {
                    val audioIndex = player.currentMediaItem?.mediaMetadata?.externalAudio.orEmpty().indexOf(
                        pending.second,
                    )
                    val trackIndex = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                        .indexOfFirst { it.mediaTrackGroup.externalAudioIndex == audioIndex }
                    if (audioIndex >= 0 && trackIndex >= 0) {
                        player.switchTrack(
                            C.TRACK_TYPE_AUDIO,
                            trackIndex = trackIndex,
                        )
                    }
                }
                if (!playerPreferences.rememberSelections) return
                mediaSession?.player?.mediaMetadata?.audioTrackIndex?.takeIf {
                    pending == null
                }?.let {
                    mediaSession?.player?.switchTrack(
                        C.TRACK_TYPE_AUDIO,
                        trackIndex = it,
                    )
                }
                mediaSession?.player?.mediaMetadata?.subtitleTrackIndex?.let {
                    mediaSession?.player?.switchTrack(
                        C.TRACK_TYPE_TEXT,
                        trackIndex = it,
                    )
                }
            }
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            super.onTrackSelectionParametersChanged(parameters)
            val player = mediaSession?.player ?: return
            val currentMediaItem = player.currentMediaItem ?: return

            val audioTrackIndex = player.getManuallySelectedTrackIndex(C.TRACK_TYPE_AUDIO)
            val subtitleTrackIndex = player.getManuallySelectedTrackIndex(C.TRACK_TYPE_TEXT)

            if (audioTrackIndex != null) {
                serviceScope.launch {
                    mediaRepository.updateMediumAudioTrack(
                        uri = currentMediaItem.mediaId,
                        audioTrackIndex = audioTrackIndex,
                    )
                }
            }

            if (subtitleTrackIndex != null) {
                serviceScope.launch {
                    mediaRepository.updateMediumSubtitleTrack(
                        uri = currentMediaItem.mediaId,
                        subtitleTrackIndex = subtitleTrackIndex,
                    )
                }
            }

            player.replaceMediaItem(
                player.currentMediaItemIndex,
                currentMediaItem.copy(
                    audioTrackIndex = audioTrackIndex,
                    subtitleTrackIndex = subtitleTrackIndex,
                ),
            )
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            super.onPlaybackStateChanged(playbackState)

            val player = mediaSession?.player
            val shouldResetTrackSelectionParameters = playbackState == Player.STATE_ENDED ||
                (
                    playbackState == Player.STATE_IDLE &&
                        player?.mediaItemCount == 0
                    )
            if (shouldResetTrackSelectionParameters) {
                mediaSession?.player?.trackSelectionParameters = TrackSelectionParameters.DEFAULT
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!error.isDecoderFailure) {
                decoderRecoveryManager.onNonDecoderError()
                return
            }

            val trackType = error.decoderTrackType() ?: run {
                decoderRecoveryManager.onNonDecoderError()
                return
            }
            handleDecoderFailure(trackType = trackType)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            super.onPlayWhenReadyChanged(
                playWhenReady,
                reason,
            )

            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                if (mediaSession?.player?.repeatMode != Player.REPEAT_MODE_OFF) {
                    mediaSession?.player?.seekTo(0)
                    mediaSession?.player?.play()
                    return
                }
                mediaSession?.run {
                    player.clearMediaItems()
                    player.stop()
                }
                stopSelf()
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            // Consecutive items can reuse the renderer without another first-frame callback.
            if (player.playbackState != Player.STATE_READY ||
                !events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                )
            ) {
                return
            }
            val currentMediaItem = player.currentMediaItem ?: return
            val duration = player.duration.validDurationOrNull()
            // Update the media metadata duration so that it will be used later in position discontinuity handling
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                currentMediaItem.copy(durationMs = duration ?: 0),
            )

            serviceScope.launch {
                mediaRepository.updateMediumLastPlayedTime(
                    uri = currentMediaItem.mediaId,
                    lastPlayedTime = System.currentTimeMillis(),
                    duration = duration,
                )
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            super.onIsPlayingChanged(isPlaying)
            mediaSession?.run {
                serviceScope.launch {
                    mediaRepository.updateMediumPosition(
                        uri = player.currentMediaItem?.mediaId ?: return@launch,
                        position = player.currentPosition,
                    )
                }
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            super.onRepeatModeChanged(repeatMode)
            serviceScope.launch {
                preferencesRepository.updatePlayerPreferences {
                    it.copy(
                        loopMode = when (repeatMode) {
                            Player.REPEAT_MODE_OFF -> LoopMode.OFF
                            Player.REPEAT_MODE_ONE -> LoopMode.ONE
                            Player.REPEAT_MODE_ALL -> LoopMode.ALL
                            else -> LoopMode.OFF
                        },
                    )
                }
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            super.onAudioSessionIdChanged(audioSessionId)
            if (!playerPreferences.enableVolumeBoost) return
            if (audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
            if (currentVolumeGain > 0) {
                setEnhancerTargetGain(gain = currentVolumeGain)
            }
        }
    }

    private fun setEnhancerTargetGain(gain: Int) {
        val targetGain = if (playerPreferences.enableVolumeBoost) {
            gain.coerceIn(
                minimumValue = 0,
                maximumValue = KodiAudioProcessor.MAX_GAIN_MILLIBELS,
            )
        } else {
            0
        }
        kodiAudioProcessor.gainMillibels = targetGain
        currentVolumeGain = kodiAudioProcessor.gainMillibels
    }

    private val mediaSessionCallback = object : MediaSession.Callback {
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> = Futures.immediateFuture(
            MediaSession.ConnectionResult.accept(
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    .buildUpon()
                    .addSessionCommands(customCommands)
                    .build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            ),
        )

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = serviceScope.future(Dispatchers.Default) {
            val updatedMediaItems = updatedMediaItemsWithMetadata(mediaItems = mediaItems)
            return@future MediaSession.MediaItemsWithStartPosition(
                updatedMediaItems,
                startIndex,
                startPositionMs,
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = serviceScope.future(Dispatchers.Default) {
            val updatedMediaItems = updatedMediaItemsWithMetadata(mediaItems = mediaItems)
            return@future updatedMediaItems.toMutableList()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> = serviceScope.future {
            val command = CustomCommands.fromSessionCommand(sessionCommand = customCommand)
                ?: return@future SessionResult(SessionError.ERROR_BAD_VALUE)

            when (command) {
                CustomCommands.ADD_SUBTITLE_TRACK -> {
                    val subtitleUri = args.getString(CustomCommands.SUBTITLE_TRACK_URI_KEY)?.toUri()
                        ?: return@future SessionResult(SessionError.ERROR_BAD_VALUE)

                    val newSubConfiguration = uriToSubtitleConfiguration(
                        uri = subtitleUri,
                        subtitleEncoding = playerPreferences.subtitleTextEncoding,
                    )
                    mediaSession?.player?.let { player ->
                        val currentMediaItem = player.currentMediaItem ?: return@let
                        val textTracks = player.currentTracks.groups.filter {
                            it.type == C.TRACK_TYPE_TEXT && it.isSupported
                        }

                        mediaRepository.updateMediumPosition(
                            uri = currentMediaItem.mediaId,
                            position = player.currentPosition,
                        )
                        mediaRepository.updateMediumSubtitleTrack(
                            uri = currentMediaItem.mediaId,
                            subtitleTrackIndex = textTracks.size,
                        )
                        mediaRepository.addExternalSubtitleToMedium(
                            uri = currentMediaItem.mediaId,
                            subtitleUri = subtitleUri,
                        )
                        player.addAdditionalSubtitleConfiguration(subtitle = newSubConfiguration)
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.ADD_AUDIO_TRACK -> {
                    val uri = args.getString(CustomCommands.AUDIO_TRACK_URI_KEY)?.toUri()
                        ?.takeIf {
                            it.scheme == ContentResolver.SCHEME_CONTENT ||
                                it.scheme == ContentResolver.SCHEME_FILE
                        }
                        ?: return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                    val player = session.player
                    val mediaItem = player.currentMediaItem
                        ?: return@future SessionResult(SessionError.ERROR_INVALID_STATE)
                    val hasAudio = withContext(Dispatchers.IO) {
                        runCatching {
                            contentResolver.openFileDescriptor(
                                uri,
                                "r",
                            )?.use { descriptor ->
                                MediaInfoBuilder().from(
                                    descriptor = descriptor,
                                ).build()?.let { info ->
                                    try {
                                        info.audioStreams.isNotEmpty()
                                    } finally {
                                        info.release()
                                    }
                                }
                            } == true
                        }.getOrDefault(defaultValue = false)
                    }
                    if (!hasAudio) return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                    if (player.currentMediaItem?.mediaId != mediaItem.mediaId) {
                        return@future SessionResult(SessionError.ERROR_INVALID_STATE)
                    }
                    mediaRepository.addExternalAudioToMedium(
                        mediaItem.mediaId,
                        audioUri = uri,
                    )
                    val currentItem =
                        player.currentMediaItem?.takeIf { it.mediaId == mediaItem.mediaId }
                            ?: return@future SessionResult(SessionError.ERROR_INVALID_STATE)
                    val audio = (currentItem.mediaMetadata.externalAudio + uri).distinct()
                    pendingAudioSelection = currentItem.mediaId to uri
                    val updatedItem = currentItem.withExternalAudio(
                        uris = audio,
                    ).copy(positionMs = player.currentPosition)
                    val index = player.currentMediaItemIndex
                    player.addMediaItem(
                        index + 1,
                        updatedItem,
                    )
                    player.seekTo(
                        index + 1,
                        player.currentPosition,
                    )
                    player.removeMediaItem(index)
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.SET_SKIP_SILENCE_ENABLED -> {
                    val enabled = args.getBoolean(CustomCommands.SKIP_SILENCE_ENABLED_KEY)
                    mediaSession?.player?.playerSpecificSkipSilenceEnabled = enabled
                    mediaSession?.sessionExtras = Bundle(mediaSession?.sessionExtras ?: Bundle.EMPTY).apply {
                        putBoolean(
                            CustomCommands.SKIP_SILENCE_ENABLED_KEY,
                            enabled,
                        )
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.GET_SKIP_SILENCE_ENABLED -> {
                    val enabled = mediaSession?.player?.playerSpecificSkipSilenceEnabled ?: false
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putBoolean(
                                CustomCommands.SKIP_SILENCE_ENABLED_KEY,
                                enabled,
                            )
                        },
                    )
                }

                CustomCommands.SET_IS_SCRUBBING_MODE_ENABLED -> {
                    val enabled = args.getBoolean(CustomCommands.IS_SCRUBBING_MODE_ENABLED_KEY)
                    mediaSession?.player?.setIsScrubbingModeEnabled(enabled = enabled)
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.IS_LOUDNESS_GAIN_SUPPORTED -> {
                    val isSupported = playerPreferences.enableVolumeBoost
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putBoolean(
                                CustomCommands.IS_LOUDNESS_GAIN_SUPPORTED_KEY,
                                isSupported,
                            )
                        },
                    )
                }

                CustomCommands.SET_LOUDNESS_GAIN -> {
                    val gain = args.getInt(
                        CustomCommands.LOUDNESS_GAIN_KEY,
                        0,
                    )
                    setEnhancerTargetGain(gain = gain)
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.GET_LOUDNESS_GAIN -> {
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putInt(
                                CustomCommands.LOUDNESS_GAIN_KEY,
                                currentVolumeGain,
                            )
                        },
                    )
                }

                CustomCommands.SET_VIDEO_DECODER_MODE -> {
                    val mode = args.decoderMode(CustomCommands.VIDEO_DECODER_MODE_KEY)
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    decoderRecoveryManager.onUserSelection(
                        DecoderTrackType.VIDEO,
                        mode = mode,
                    )
                    selectDecoder(
                        DecoderTrackType.VIDEO,
                        mode = mode,
                    )
                    serviceScope.launch {
                        handleUnsupportedTrack(
                            player.currentTracks,
                            DecoderTrackType.VIDEO,
                        )
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.SET_AUDIO_DECODER_MODE -> {
                    val mode = args.decoderMode(CustomCommands.AUDIO_DECODER_MODE_KEY)
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    decoderRecoveryManager.onUserSelection(
                        DecoderTrackType.AUDIO,
                        mode = mode,
                    )
                    selectDecoder(
                        DecoderTrackType.AUDIO,
                        mode = mode,
                    )
                    serviceScope.launch {
                        handleUnsupportedTrack(
                            player.currentTracks,
                            DecoderTrackType.AUDIO,
                        )
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.TRY_DECODER_FALLBACK -> {
                    val retry = decoderRecoveryManager.confirmFallback()
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    if (!retryDecoderWith(retry = retry)) {
                        decoderRecoveryManager.onNonDecoderError()
                        return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.GET_SUBTITLE_DELAY -> {
                    val subtitleDelay =
                        mediaSession?.player?.playerSpecificSubtitleDelayMilliseconds ?: 0
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putLong(
                                CustomCommands.SUBTITLE_DELAY_KEY,
                                subtitleDelay,
                            )
                        },
                    )
                }

                CustomCommands.SET_SUBTITLE_DELAY -> {
                    val subtitleDelay = args.getLong(CustomCommands.SUBTITLE_DELAY_KEY)
                    mediaSession?.player?.playerSpecificSubtitleDelayMilliseconds = subtitleDelay
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.GET_SUBTITLE_SPEED -> {
                    val subtitleSpeed = mediaSession?.player?.playerSpecificSubtitleSpeed ?: 0f
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putFloat(
                                CustomCommands.SUBTITLE_SPEED_KEY,
                                subtitleSpeed,
                            )
                        },
                    )
                }

                CustomCommands.SET_SUBTITLE_SPEED -> {
                    val subtitleSpeed = args.getFloat(CustomCommands.SUBTITLE_SPEED_KEY)
                    mediaSession?.player?.playerSpecificSubtitleSpeed = subtitleSpeed
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.STOP_PLAYER_SESSION -> {
                    savePositionAndStopSession()
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.GET_FRAME_INFO -> {
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        buildFrameInfo(player = player).toBundle(),
                    )
                }

                CustomCommands.SET_FRAME_NAV_MODE -> {
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    val enabled = args.getBoolean(
                        CustomCommands.FRAME_NAV_ENABLED_KEY,
                        false,
                    )
                    videoFrameCapturer.setFrameCacheEnabled(enabled = enabled)
                    if (enabled) {
                        player.isScrubbingModeEnabled = false
                        player.setSeekParameters(SeekParameters.EXACT)
                    } else {
                        player.setSeekParameters(SeekParameters.DEFAULT)
                        stepBackwardHistoryPtsUs.clear()
                    }
                    return@future SessionResult(SessionResult.RESULT_SUCCESS)
                }

                CustomCommands.STEP_FRAME -> {
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    val direction = args.getInt(
                        CustomCommands.FRAME_STEP_DIRECTION_KEY,
                        1,
                    )
                    val info = stepFrame(
                        player = player,
                        direction = direction,
                    )
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        info.toBundle(),
                    )
                }

                CustomCommands.CAPTURE_FRAME -> {
                    val player = mediaSession?.player as? ExoPlayer
                        ?: return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                    val pngCompression = args.getInt(
                        CustomCommands.SCREENSHOT_PNG_COMPRESSION_KEY,
                        playerPreferences.screenshotPngCompression,
                    )
                    val enqueueResult = enqueueCurrentFrameCapture(
                        player = player,
                        pngCompressionLevel = pngCompression,
                    )
                    return@future SessionResult(
                        SessionResult.RESULT_SUCCESS,
                        Bundle().apply {
                            putBoolean(
                                CustomCommands.CAPTURE_ACCEPTED_KEY,
                                enqueueResult.accepted,
                            )
                            putLong(
                                CustomCommands.CAPTURE_REQUEST_ID_KEY,
                                enqueueResult.requestId,
                            )
                            putInt(
                                CustomCommands.CAPTURE_PENDING_COUNT_KEY,
                                enqueueResult.pendingCount,
                            )
                            putString(
                                CustomCommands.CAPTURE_ERROR_MESSAGE_KEY,
                                enqueueResult.errorMessage,
                            )
                        },
                    )
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onCreate() {
        super.onCreate()
        kodiAudioProcessor.smartAudioEnabled = playerPreferences.enableSmartAudioProcessing
        kodiAudioProcessor.centerMixLevelDb = playerPreferences.centerMixLevelDb
        audioOutputRouteDetector = AudioOutputRouteDetector(
            context = applicationContext,
            onRouteChanged = { routeMode ->
                kodiAudioProcessor.routeMode = routeMode
            },
        ).also { it.start() }

        serviceScope.launch {
            preferencesRepository.playerPreferences.collect { prefs ->
                kodiAudioProcessor.smartAudioEnabled = prefs.enableSmartAudioProcessing
                kodiAudioProcessor.centerMixLevelDb = prefs.centerMixLevelDb
                if (!prefs.enableVolumeBoost && currentVolumeGain != 0) {
                    setEnhancerTargetGain(gain = 0)
                }
            }
        }

        decoderManager = DecoderManager()
        videoFrameCapturer = VideoFrameCapturer(
            context = applicationContext,
            dataSourceFactory = dataSourceFactory,
        )
        dataSourceFactory.onHttpFilenameResolved = { uriString, resolvedTitle ->
            applyResolvedRemoteTitle(
                uriString = uriString,
                resolvedTitle = resolvedTitle,
            )
        }
        val renderersFactory = object : NextRenderersFactory(
            context = applicationContext,
        ) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(kodiAudioProcessor))
                    .build()
            }

            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                val defaultFactory = super.getCodecAdapterFactory()
                return MediaCodecAdapter.Factory { configuration ->
                    if (playerPreferences.dv7Fallback &&
                        MimeTypes.VIDEO_DOLBY_VISION == configuration.format.sampleMimeType
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            configuration.mediaFormat.removeKey(MediaFormat.KEY_PROFILE)
                        } else {
                            configuration.mediaFormat.setInteger(
                                MediaFormat.KEY_PROFILE,
                                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            configuration.mediaFormat.removeKey(
                                MediaFormat.KEY_COLOR_TRANSFER_REQUEST,
                            )
                        }
                    }
                    defaultFactory.createAdapter(configuration)
                }
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) {
                val customSelector = MediaCodecSelector {
                        mimeType,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    ->
                    if (playerPreferences.dv7Fallback &&
                        MimeTypes.VIDEO_DOLBY_VISION == mimeType
                    ) {
                        MediaCodecUtil.getDecoderInfos(
                            MimeTypes.VIDEO_H265,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder,
                        )
                    } else {
                        mediaCodecSelector.getDecoderInfos(
                            mimeType,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder,
                        )
                    }
                }
                super.buildVideoRenderers(
                    context,
                    extensionRendererMode,
                    customSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    allowedVideoJoiningTimeMs,
                    out,
                )
            }
        }.setDecoderManager(decoderManager = decoderManager)

        trackSelector = DefaultTrackSelector(applicationContext).apply {
            setParameters(
                buildUponParameters()
                    .setTunnelingEnabled(playerPreferences.enableTunneledPlayback)
                    .setPreferredAudioLanguage(playerPreferences.preferredAudioLanguage)
                    .setPreferredTextLanguage(playerPreferences.preferredSubtitleLanguage),
            )
        }

        val player = ExoPlayer.Builder(applicationContext)
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(
                ExternalAudioMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        applicationContext,
                    ).setDataSourceFactory(dataSourceFactory),
                ),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                playerPreferences.requireAudioFocus,
            )
            .setHandleAudioBecomingNoisy(playerPreferences.pauseOnHeadsetDisconnect)
            .build()
            .also {
                it.setPlaybackSpeed(playerPreferences.defaultPlaybackSpeed)
                it.addListener(playbackStateListener)
                it.pauseAtEndOfMediaItems = !playerPreferences.autoplay
                it.repeatMode = when (playerPreferences.loopMode) {
                    LoopMode.OFF -> Player.REPEAT_MODE_OFF
                    LoopMode.ONE -> Player.REPEAT_MODE_ONE
                    LoopMode.ALL -> Player.REPEAT_MODE_ALL
                }
            }

        decoderManager.attach(player = player)
        player.addAnalyticsListener(decoderAnalyticsListener)
        player.setVideoFrameMetadataListener(videoFrameMetadataListener)

        try {
            mediaSession = MediaSession.Builder(
                this,
                player,
            ).apply {
                setSessionActivity(
                    PendingIntent.getActivity(
                        this@PlayerService,
                        0,
                        Intent(
                            this@PlayerService,
                            PlayerActivity::class.java,
                        ),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                setCallback(mediaSessionCallback)
                setCustomLayout(
                    listOf(
                        CommandButton.Builder(ICON_UNDEFINED)
                            .setCustomIconResId(coreUiR.drawable.ic_close)
                            .setDisplayName(getString(coreUiR.string.stop_player_session))
                            .setSessionCommand(CustomCommands.STOP_PLAYER_SESSION.sessionCommand)
                            .setEnabled(true)
                            .build(),
                    ),
                )
            }.build()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player ?: return
        if (!player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            serviceScope.launch { savePositionAndStopSession() }
        }
    }

    private suspend fun savePositionAndStopSession() {
        mediaSession?.run {
            player.currentMediaItem?.let { mediaItem ->
                mediaRepository.updateMediumPosition(
                    uri = mediaItem.mediaId,
                    position = player.currentPosition,
                )
            }
            player.clearMediaItems()
            player.stop()
        }
        screenshotCaptureQueue.awaitIdle()
        if ((mediaSession?.player?.mediaItemCount ?: 0) == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        artworkLoadJob?.cancel()
        resolveTitleJob?.cancel()
        activeScreenshotToast?.cancel()
        activeScreenshotToast = null
        screenshotCaptureQueue.cancel()
        resetFrameTracking()
        if (::videoFrameCapturer.isInitialized) {
            videoFrameCapturer.release()
        }
        dataSourceFactory.onHttpFilenameResolved = null
        audioOutputRouteDetector?.stop()
        audioOutputRouteDetector = null
        mediaSession?.run {
            player.clearMediaItems()
            player.stop()
            player.removeListener(playbackStateListener)
            (player as? ExoPlayer)?.clearVideoFrameMetadataListener(videoFrameMetadataListener)
            decoderManager.detach()
            player.release()
            release()
            mediaSession = null
        }
        subtitleCacheDir.deleteFiles()
        // Drop the network connection before the scope dies, so a share isn't held open for the
        // lifetime of the process after playback ends.
        runBlocking { dataSourceFactory.release() }
        serviceScope.cancel()
    }

    private fun resetFrameTracking() {
        lastRenderedFramePtsUs = C.TIME_UNSET
        measuredFrameDurationUs = 0L
        currentVideoFormat = null
        pendingStepFrameDeferred.getAndSet(null)?.cancel()
        stepBackwardHistoryPtsUs.clear()
        if (::videoFrameCapturer.isInitialized) {
            videoFrameCapturer.clearFrameCache()
        }
    }

    private fun buildFrameInfo(player: ExoPlayer): FrameInfo {
        val format = currentVideoFormat ?: player.videoFormat
        val positionUs = lastRenderedFramePtsUs.takeIf { it != C.TIME_UNSET }
            ?: (player.currentPosition.coerceAtLeast(minimumValue = 0L) * 1_000L)
        val durationMs = player.duration.validDurationOrNull() ?: 0L
        val fps = format?.frameRate?.takeIf { it > 1f && it.isFinite() }
            ?: measuredFrameDurationUs
                .takeIf { it in 4_000L..200_000L }
                ?.let { 1_000_000f / it.toFloat() }
            ?: 0f
        val width = format?.width?.takeIf { it > 0 } ?: player.videoSize.width
        val height = format?.height?.takeIf { it > 0 } ?: player.videoSize.height
        val isHdr = ColorInfo.isTransferHdr(format?.colorInfo)
        return FrameInfo(
            positionUs = positionUs,
            durationMs = durationMs,
            frameRate = fps,
            width = width,
            height = height,
            isHdr = isHdr,
        )
    }

    private suspend fun stepFrame(player: ExoPlayer, direction: Int): FrameInfo {
        if (player.isPlaying) {
            player.pause()
        }
        player.isScrubbingModeEnabled = false
        player.setSeekParameters(SeekParameters.EXACT)

        val currentPtsUs = lastRenderedFramePtsUs.takeIf { it != C.TIME_UNSET }
            ?: (player.currentPosition.coerceAtLeast(minimumValue = 0L) * 1_000L)
        val format = currentVideoFormat ?: player.videoFormat
        val fps = format?.frameRate ?: 0f
        val frameDurUs = FrameStepperMath.frameDurationUs(
            frameRate = fps,
            measuredFrameDurationUs = measuredFrameDurationUs,
        )
        val durationMs = player.duration.validDurationOrNull() ?: 0L

        if (direction >= 0) {
            if (stepBackwardHistoryPtsUs.lastOrNull() != currentPtsUs) {
                if (stepBackwardHistoryPtsUs.size >= MAX_FRAME_STEP_HISTORY) {
                    stepBackwardHistoryPtsUs.removeFirst()
                }
                stepBackwardHistoryPtsUs.addLast(currentPtsUs)
            }
            val targetMs = FrameStepperMath.computeStepForwardTargetMs(
                currentPtsUs = currentPtsUs,
                durationMs = durationMs,
            )
            val renderedPts = seekAndAwaitRenderedFrame(
                player = player,
                targetMs = targetMs,
            )
            if (renderedPts != null && renderedPts <= currentPtsUs) {
                val retryMs = (targetMs + (frameDurUs / 1_000L).coerceAtLeast(16L))
                    .let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
                seekAndAwaitRenderedFrame(
                    player = player,
                    targetMs = retryMs,
                )
            }
        } else {
            val rememberedPrevPts = stepBackwardHistoryPtsUs
                .lastOrNull()
                ?.takeIf { it < currentPtsUs }
                ?.also { stepBackwardHistoryPtsUs.removeLast() }

            val targetMs = if (rememberedPrevPts != null) {
                (rememberedPrevPts / 1_000L).coerceAtLeast(minimumValue = 0L)
            } else {
                FrameStepperMath.computeStepBackwardTargetMs(
                    currentPtsUs = currentPtsUs,
                    frameDurationUs = frameDurUs,
                )
            }
            val renderedPts = seekAndAwaitRenderedFrame(
                player = player,
                targetMs = targetMs,
            )
            if (renderedPts != null && renderedPts >= currentPtsUs && currentPtsUs > 0L) {
                val retryMs = FrameStepperMath.computeStepBackwardTargetMs(
                    currentPtsUs = currentPtsUs,
                    frameDurationUs = frameDurUs,
                    extraStepsBack = 1,
                )
                seekAndAwaitRenderedFrame(
                    player = player,
                    targetMs = retryMs,
                )
            }
        }
        return buildFrameInfo(player = player)
    }

    private suspend fun seekAndAwaitRenderedFrame(player: ExoPlayer, targetMs: Long): Long? {
        val deferred = CompletableDeferred<Long>()
        pendingStepFrameDeferred.getAndSet(deferred)?.cancel()
        player.seekTo(targetMs.coerceAtLeast(minimumValue = 0L))
        return withTimeoutOrNull(timeMillis = FRAME_STEP_TIMEOUT_MS) {
            deferred.await()
        }.also {
            pendingStepFrameDeferred.compareAndSet(
                deferred,
                null,
            )
        }
    }

    private fun enqueueCurrentFrameCapture(
        player: ExoPlayer,
        pngCompressionLevel: Int,
    ): ScreenshotEnqueueResult {
        val mediaItem = player.currentMediaItem ?: return ScreenshotEnqueueResult(
            accepted = false,
            pendingCount = screenshotCaptureQueue.currentState().pendingCount,
            errorMessage = "No active video",
        )
        val ptsUs = lastRenderedFramePtsUs.takeIf { it != C.TIME_UNSET }
            ?: (player.currentPosition.coerceAtLeast(minimumValue = 0L) * 1_000L)
        val positionMs = (ptsUs / 1_000L).coerceAtLeast(minimumValue = 0L)
        val videoFmt = currentVideoFormat ?: player.videoFormat
        val colorInfo = videoFmt?.colorInfo
        val isHdr = ColorInfo.isTransferHdr(colorInfo)
        val title = mediaItem.mediaMetadata.title?.toString().orEmpty().ifBlank {
            getFilenameFromUri(uri = mediaItem.localConfiguration?.uri ?: Uri.EMPTY)
        }
        return screenshotCaptureQueue.enqueue(
            payload = PendingCaptureRequest(
                mediaItem = mediaItem,
                positionMs = positionMs,
                title = title,
                isHdr = isHdr,
                hdrStaticInfo = colorInfo?.hdrStaticInfo?.copyOf(),
                pngCompressionLevel = pngCompressionLevel,
                dv7Fallback = playerPreferences.dv7Fallback,
                sampleMimeType = videoFmt?.sampleMimeType,
                codecs = videoFmt?.codecs,
            ),
        )
    }

    private fun publishScreenshotQueueState(state: ScreenshotQueueState) {
        val session = mediaSession ?: return
        session.sessionExtras = Bundle(session.sessionExtras).apply {
            putInt(
                CustomCommands.SCREENSHOT_PENDING_COUNT_KEY,
                state.pendingCount,
            )
            putLong(
                CustomCommands.SCREENSHOT_LAST_COMPLETED_ID_KEY,
                state.lastCompletedId,
            )
            putBoolean(
                CustomCommands.SCREENSHOT_LAST_SUCCESS_KEY,
                state.lastSuccess,
            )
            putString(
                CustomCommands.SCREENSHOT_LAST_ERROR_MESSAGE_KEY,
                state.lastErrorMessage,
            )
        }
    }

    private fun showScreenshotCompletionToast(result: FrameCaptureResult) {
        val message = if (result.success) {
            getString(
                coreUiR.string.screenshot_saved,
                result.formatLabel ?: result.fileName.orEmpty(),
            )
        } else {
            val detail = result.errorMessage?.takeIf { it.isNotBlank() } ?: "Unknown error"
            getString(
                coreUiR.string.screenshot_failed,
                detail,
            )
        }
        runCatching {
            activeScreenshotToast?.cancel()
            val toast = Toast.makeText(
                applicationContext,
                message,
                if (result.success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
            )
            activeScreenshotToast = toast
            toast.show()
        }
    }

    private class PendingCaptureRequest(
        val mediaItem: MediaItem,
        val positionMs: Long,
        val title: String,
        val isHdr: Boolean,
        val hdrStaticInfo: ByteArray?,
        val pngCompressionLevel: Int,
        val dv7Fallback: Boolean,
        val sampleMimeType: String?,
        val codecs: String?,
    )

    private fun Long.validDurationOrNull(): Long? = takeIf { it != C.TIME_UNSET && it >= 0 }

    private suspend fun updatedMediaItemsWithMetadata(
        mediaItems: List<MediaItem>,
    ): List<MediaItem> = supervisorScope {
        mediaItems.map { mediaItem ->
            async {
                val uri = mediaItem.mediaId.toUri()
                val isNetwork = mediaItem.isNetworkMediaItem()

                val video = if (isNetwork) {
                    null
                } else {
                    mediaRepository.getVideoByUri(
                        uri = mediaItem.mediaId,
                    )
                }
                val videoState = mediaRepository.getVideoState(uri = mediaItem.mediaId)

                val externalSubs = videoState?.externalSubs ?: emptyList()
                val savedAudio = videoState?.externalAudio.orEmpty()
                val externalAudio = withContext(Dispatchers.IO) {
                    savedAudio.filter { uri ->
                        runCatching {
                            contentResolver.openAssetFileDescriptor(
                                uri,
                                "r",
                            )?.use { true } == true
                        }
                            .getOrDefault(defaultValue = false)
                    }
                }
                val localSubs = if (!isNetwork) {
                    (videoState?.path ?: getPath(uri = uri))?.let {
                        File(it).getLocalSubtitles(
                            context = this@PlayerService,
                            excludeSubsList = externalSubs,
                        )
                    } ?: emptyList()
                } else {
                    emptyList()
                }

                val existingSubConfigurations =
                    mediaItem.localConfiguration?.subtitleConfigurations ?: emptyList()
                val subConfigurations = (localSubs + externalSubs).map { subtitleUri ->
                    uriToSubtitleConfiguration(
                        uri = subtitleUri,
                        subtitleEncoding = playerPreferences.subtitleTextEncoding,
                    )
                }

                // Local items get a placeholder now and their real artwork in the background;
                // network items have no thumbnail to extract, so keep any supplied artwork.
                val artworkUri = if (isNetwork) {
                    mediaItem.mediaMetadata.artworkUri ?: getDefaultArtworkUri()
                } else {
                    getDefaultArtworkUri()
                }

                val explicitTitle =
                    mediaItem.mediaMetadata.title?.toString()?.takeIf(predicate = String::isNotBlank)
                if (explicitTitle != null) {
                    explicitTitleMediaIds.add(mediaItem.mediaId)
                } else {
                    explicitTitleMediaIds.remove(mediaItem.mediaId)
                }
                val title =
                    explicitTitle ?: video?.nameWithExtension
                        ?: videoState?.title?.takeIf(predicate = String::isNotBlank)
                        ?: getFilenameFromUri(uri = uri)
                val positionMs = mediaItem.mediaMetadata.positionMs ?: videoState?.position
                val videoScaleX = mediaItem.mediaMetadata.videoZoomX ?: videoState?.videoScale
                val videoScaleY = mediaItem.mediaMetadata.videoZoomY ?: videoState?.videoScaleY
                val audioTrackIndex =
                    mediaItem.mediaMetadata.audioTrackIndex ?: videoState?.audioTrackIndex
                val subtitleTrackIndex =
                    mediaItem.mediaMetadata.subtitleTrackIndex ?: videoState?.subtitleTrackIndex
                val subtitleDelay =
                    mediaItem.mediaMetadata.subtitleDelayMilliseconds
                        ?: videoState?.subtitleDelayMilliseconds
                val subtitleSpeed =
                    mediaItem.mediaMetadata.subtitleSpeed ?: videoState?.subtitleSpeed

                mediaItem.buildUpon().apply {
                    setSubtitleConfigurations(existingSubConfigurations + subConfigurations)
                    setMediaMetadata(
                        MediaMetadata.Builder().apply {
                            setTitle(title)
                            setArtworkUri(artworkUri)
                            setExtras(
                                positionMs = positionMs,
                                videoScaleX = videoScaleX,
                                videoScaleY = videoScaleY,
                                audioTrackIndex = audioTrackIndex.takeIf {
                                    externalAudio == savedAudio
                                },
                                subtitleTrackIndex = subtitleTrackIndex,
                                subtitleDelayMilliseconds = subtitleDelay,
                                subtitleSpeed = subtitleSpeed,
                                videoDecoderMode = mediaItem.mediaMetadata.videoDecoderMode,
                                audioDecoderMode = mediaItem.mediaMetadata.audioDecoderMode,
                            )
                        }.build(),
                    )
                }.build().withExternalAudio(uris = externalAudio)
            }
        }.awaitAll()
    }

    private fun publishDecoderState() {
        val session = mediaSession ?: return
        val recoveryState = decoderRecoveryManager.state
        session.sessionExtras = Bundle(session.sessionExtras).apply {
            putString(
                CustomCommands.VIDEO_DECODER_MODE_KEY,
                decoderManager.activeVideoMode?.name,
            )
            putString(
                CustomCommands.AUDIO_DECODER_MODE_KEY,
                decoderManager.activeAudioMode?.name,
            )
            putString(
                CustomCommands.REQUESTED_VIDEO_DECODER_MODE_KEY,
                decoderManager.videoMode.name,
            )
            putString(
                CustomCommands.REQUESTED_AUDIO_DECODER_MODE_KEY,
                decoderManager.audioMode.name,
            )
            putString(
                CustomCommands.DECODER_RECOVERY_STATUS_KEY,
                recoveryState.status.name,
            )
            putString(
                CustomCommands.DECODER_RECOVERY_TRACK_TYPE_KEY,
                recoveryState.trackType?.name,
            )
            putString(
                CustomCommands.UNSUPPORTED_DECODER_MODE_KEY,
                recoveryState.unsupportedMode?.name,
            )
        }
    }

    private fun retryDecoderWith(retry: DecoderRetry): Boolean {
        val player = mediaSession?.player as? ExoPlayer ?: return false
        val shouldPrepare = player.playerError != null
        selectDecoder(
            retry.trackType,
            retry.mode,
        )
        if (shouldPrepare && player.mediaItemCount > 0) {
            player.prepare()
        }
        return true
    }

    private fun handleUnsupportedTracks(tracks: Tracks) {
        handleUnsupportedTrack(
            tracks = tracks,
            DecoderTrackType.VIDEO,
        )
        handleUnsupportedTrack(
            tracks = tracks,
            DecoderTrackType.AUDIO,
        )
    }

    private fun handleUnsupportedTrack(tracks: Tracks, trackType: DecoderTrackType) {
        val mediaTrackType = trackType.mediaTrackType
        val groups = tracks.groups.filter { it.type == mediaTrackType }
        val hasTrack =
            groups.isNotEmpty() || trackSelector.unmappedTrackCount(trackType = mediaTrackType) > 0
        if (!hasTrack || groups.any { it.isSupported(true) }) return

        handleDecoderFailure(trackType = trackType)
    }

    private fun handleDecoderFailure(trackType: DecoderTrackType) {
        val mode = when (trackType) {
            DecoderTrackType.VIDEO -> decoderManager.videoMode
            DecoderTrackType.AUDIO -> decoderManager.audioMode
        }
        val retry = decoderRecoveryManager.onDecoderFailure(
            trackType = trackType,
            mode = mode,
        )
        publishDecoderState()
        if (retry == null) return
        serviceScope.launch {
            if (!retryDecoderWith(retry = retry)) decoderRecoveryManager.onNonDecoderError()
        }
    }

    private fun selectDecoder(trackType: DecoderTrackType, mode: DecoderMode) {
        when (trackType) {
            DecoderTrackType.VIDEO -> decoderManager.selectVideoDecoder(mode = mode)
            DecoderTrackType.AUDIO -> decoderManager.selectAudioDecoder(mode = mode)
        }
        val player = mediaSession?.player
        val mediaItem = player?.currentMediaItem
        if (mediaItem != null) {
            val updatedItem = when (trackType) {
                DecoderTrackType.VIDEO -> mediaItem.copy(videoDecoderMode = mode)
                DecoderTrackType.AUDIO -> mediaItem.copy(audioDecoderMode = mode)
            }
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                updatedItem,
            )
        }
        publishDecoderState()
    }

    private fun restoreDecoderChoices(mediaItem: MediaItem?) {
        val videoMode = mediaItem?.mediaMetadata?.videoDecoderMode ?: DecoderMode.AUTO
        val audioMode = mediaItem?.mediaMetadata?.audioDecoderMode ?: DecoderMode.AUTO
        decoderRecoveryManager.onUserSelection(
            DecoderTrackType.VIDEO,
            mode = videoMode,
        )
        decoderRecoveryManager.onUserSelection(
            DecoderTrackType.AUDIO,
            mode = audioMode,
        )
        selectDecoder(
            DecoderTrackType.VIDEO,
            mode = videoMode,
        )
        selectDecoder(
            DecoderTrackType.AUDIO,
            mode = audioMode,
        )
    }

    private fun DefaultTrackSelector.unmappedTrackCount(trackType: Int): Int {
        val trackGroups = currentMappedTrackInfo?.unmappedTrackGroups ?: return 0
        return (0 until trackGroups.length).count { index -> trackGroups[index].type == trackType }
    }

    private fun PlaybackException.decoderTrackType(): DecoderTrackType? {
        val playbackError = this as? ExoPlaybackException ?: return null
        val formatTrackType = MimeTypes.getTrackType(playbackError.rendererFormat?.sampleMimeType)
        val mediaTrackType = formatTrackType.takeIf {
            it == C.TRACK_TYPE_VIDEO || it == C.TRACK_TYPE_AUDIO
        } ?: trackSelector.currentMappedTrackInfo
            ?.takeIf { playbackError.rendererIndex in 0 until it.rendererCount }
            ?.getRendererType(playbackError.rendererIndex)

        return when (mediaTrackType) {
            C.TRACK_TYPE_VIDEO -> DecoderTrackType.VIDEO
            C.TRACK_TYPE_AUDIO -> DecoderTrackType.AUDIO
            else -> null
        }
    }

    private fun getDefaultArtworkUri(): Uri = Uri.Builder().apply {
        val defaultArtwork = R.drawable.artwork_default
        scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        authority(resources.getResourcePackageName(defaultArtwork))
        appendPath(resources.getResourceTypeName(defaultArtwork))
        appendPath(resources.getResourceEntryName(defaultArtwork))
    }.build()

    private fun loadArtworkForCurrentMediaItem() {
        artworkLoadJob?.cancel()
        artworkLoadJob = serviceScope.launch(Dispatchers.Main) {
            val player = mediaSession?.player ?: return@launch
            val currentMediaItem = player.currentMediaItem ?: return@launch
            if (currentMediaItem.mediaMetadata.artworkData != null) return@launch

            val artworkUri = loadArtworkForMediaItem(mediaItem = currentMediaItem)
                ?: getDefaultArtworkUri()

            val updatedPlayer = mediaSession?.player ?: return@launch
            val updatedMediaItem = updatedPlayer.currentMediaItem ?: return@launch
            if (updatedMediaItem.mediaId != currentMediaItem.mediaId) return@launch

            updatedPlayer.replaceMediaItem(
                updatedPlayer.currentMediaItemIndex,
                updatedMediaItem.withArtwork(uri = artworkUri),
            )
        }
    }
    private suspend fun loadArtworkForMediaItem(mediaItem: MediaItem): Uri? = withContext(Dispatchers.IO) {
        val defaultArtwork = getDefaultArtworkUri()
        val uri = mediaItem.mediaMetadata.artworkUri
            ?.takeUnless { it == defaultArtwork }
            ?: if (mediaItem.isNetworkMediaItem()) {
                return@withContext null
            } else {
                mediaItem.mediaId.toUri()
            }
        return@withContext try {
            val request = ImageRequest.Builder(context = this@PlayerService)
                .data(data = uri)
                .size(
                    width = 512,
                    height = 512,
                )
                .build()
            imageLoader.execute(request = request)
            val diskCache = imageLoader.diskCache ?: return@withContext null
            return@withContext diskCache.openSnapshot(uri.toString())?.use { snapshot ->
                snapshot.data.toFile().toUri()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveRemoteTitleForCurrentMediaItem() {
        resolveTitleJob?.cancel()
        val player = mediaSession?.player ?: return
        val currentMediaItem = player.currentMediaItem ?: return
        val uriString = currentMediaItem.mediaId
        if (!isProbeableHttpUrl(uriString = uriString)) return
        if (uriString in explicitTitleMediaIds) return
        if (resolvedRemoteTitles.containsKey(uriString)) return

        val currentTitle = currentMediaItem.mediaMetadata.title?.toString().orEmpty()
        if (currentTitle.hasKnownMediaExtension()) return

        resolveTitleJob = serviceScope.launch(Dispatchers.IO) {
            val resolvedTitle = resolveHttpStreamFilename(url = uriString) ?: return@launch
            applyResolvedRemoteTitle(
                uriString = uriString,
                resolvedTitle = resolvedTitle,
            )
        }
    }

    private fun applyResolvedRemoteTitle(uriString: String, resolvedTitle: String) {
        val cleanedTitle = resolvedTitle.trim()
        if (cleanedTitle.isEmpty()) return
        if (uriString in explicitTitleMediaIds) return
        if (resolvedRemoteTitles.put(
                uriString,
                cleanedTitle,
            ) == cleanedTitle
        ) {
            return
        }

        serviceScope.launch(Dispatchers.Main) {
            val player = mediaSession?.player ?: return@launch
            var matchedMediaItem = false
            for (index in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(index)
                if (item.mediaId == uriString) {
                    matchedMediaItem = true
                    if (item.mediaMetadata.title?.toString() != cleanedTitle) {
                        player.replaceMediaItem(
                            index,
                            item.withTitle(title = cleanedTitle),
                        )
                    }
                }
            }
            if (!matchedMediaItem) return@launch
            mediaRepository.updateMediumTitle(
                uri = uriString,
                title = cleanedTitle,
            )
        }
    }

    private fun MediaItem.isNetworkMediaItem(): Boolean {
        val uri = localConfiguration?.uri ?: return false
        return uri.scheme?.lowercase() in REMOTE_SCHEMES || NetworkUri.isNetworkUri(uri = uri)
    }

    private fun MediaItem.withArtwork(uri: Uri): MediaItem = buildUpon()
        .setMediaMetadata(
            mediaMetadata.buildUpon()
                .setArtworkUri(uri)
                .build(),
        )
        .build()

    private fun MediaItem.withTitle(title: String): MediaItem = buildUpon()
        .setMediaMetadata(
            mediaMetadata.buildUpon()
                .setTitle(title)
                .build(),
        )
        .build()
}

internal val PlaybackException.isDecoderFailure: Boolean
    get() = when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        -> true

        else -> false
    }

private val DecoderTrackType.mediaTrackType: Int
    get() = when (this) {
        DecoderTrackType.VIDEO -> C.TRACK_TYPE_VIDEO
        DecoderTrackType.AUDIO -> C.TRACK_TYPE_AUDIO
    }

private const val DECODER_LOG_TAG = "Decoder"
private const val FRAME_STEP_TIMEOUT_MS = 2_500L
private const val MAX_FRAME_STEP_HISTORY = 60

@get:UnstableApi
@set:UnstableApi
private var Player.playerSpecificSkipSilenceEnabled: Boolean
    @OptIn(UnstableApi::class)
    get() = when (this) {
        is ExoPlayer -> this.skipSilenceEnabled
        else -> false
    }
    set(value) {
        when (this) {
            is ExoPlayer -> this.skipSilenceEnabled = value
        }
    }

@get:UnstableApi
@set:UnstableApi
private var Player.playerSpecificSubtitleDelayMilliseconds: Long
    @OptIn(UnstableApi::class)
    get() = when (this) {
        is ExoPlayer -> this.subtitleDelayMilliseconds
        else -> 0L
    }
    set(value) {
        when (this) {
            is ExoPlayer -> this.subtitleDelayMilliseconds = value
        }
    }

@get:UnstableApi
@set:UnstableApi
private var Player.playerSpecificSubtitleSpeed: Float
    @OptIn(UnstableApi::class)
    get() = when (this) {
        is ExoPlayer -> this.subtitleSpeed
        else -> 0f
    }
    set(value) {
        when (this) {
            is ExoPlayer -> this.subtitleSpeed = value
        }
    }

/** Schemes Media3 streams over the network itself, as opposed to reading from local storage. */
private val REMOTE_SCHEMES = setOf(
    "http",
    "https",
    "rtsp",
)

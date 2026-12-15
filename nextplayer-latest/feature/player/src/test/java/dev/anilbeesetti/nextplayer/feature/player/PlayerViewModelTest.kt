package dev.anilbeesetti.nextplayer.feature.player

import androidx.lifecycle.viewModelScope
import dev.anilbeesetti.nextplayer.core.data.repository.fake.FakeMediaRepository
import dev.anilbeesetti.nextplayer.core.data.repository.fake.FakePreferencesRepository
import dev.anilbeesetti.nextplayer.core.domain.GetSortedPlaylistUseCase
import dev.anilbeesetti.nextplayer.core.domain.GetSortedVideosUseCase
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderServiceState
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotQueueState
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val preferences = FakePreferencesRepository()
    private lateinit var viewModel: PlayerViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher = dispatcher)
        val mediaRepository = FakeMediaRepository()
        viewModel = PlayerViewModel(
            mediaRepository = mediaRepository,
            preferencesRepository = preferences,
            getSortedPlaylistUseCase = GetSortedPlaylistUseCase(
                getSortedVideosUseCase = GetSortedVideosUseCase(
                    mediaRepository = mediaRepository,
                    preferencesRepository = preferences,
                    defaultDispatcher = dispatcher,
                ),
                preferencesRepository = preferences,
                context = RuntimeEnvironment.getApplication(),
                defaultDispatcher = dispatcher,
            ),
            output = PlayerViewModel.Output(
                navigateUp = {},
                selectSubtitle = {},
                selectAudio = {},
                playInBackground = {},
                setVideoDecoderMode = {},
                setAudioDecoderMode = {},
                tryDecoderFallback = {},
            ),
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `preference and decoder updates preserve paused playback without a state subscriber`() = runTest(context = dispatcher) {
        viewModel.onAction(PlayerAction.UpdatePlayWhenReady(playWhenReady = false))
        assertFalse(viewModel.state.value.playWhenReady)
        val decoderState = DecoderServiceState(videoMode = DecoderMode.SOFTWARE)
        viewModel.onAction(PlayerAction.UpdateDecoderServiceState(state = decoderState))

        preferences.updatePlayerPreferences { it.copy(playerBrightness = 0.4f) }
        runCurrent()

        assertFalse(viewModel.state.value.playWhenReady)
        assertEquals(
            0.4f,
            viewModel.state.value.playerPreferences.playerBrightness,
        )
        assertEquals(
            decoderState,
            viewModel.state.value.decoderServiceState,
        )

        viewModel.onAction(PlayerAction.UpdatePlayWhenReady(playWhenReady = true))
        assertTrue(viewModel.state.value.playWhenReady)
        assertEquals(
            0.4f,
            viewModel.state.value.playerPreferences.playerBrightness,
        )
    }

    @Test
    fun `queued toggles use latest preferences and preserve playback state`() = runTest(context = dispatcher) {
        preferences.updatePlayerPreferences { it.copy(showRemainingTime = false) }
        viewModel.onAction(PlayerAction.UpdatePlayWhenReady(playWhenReady = false))
        viewModel.onAction(action = PlayerAction.ToggleTimeDisplay)
        viewModel.onAction(PlayerAction.UpdatePlayerBrightness(value = 0.7f))
        viewModel.onAction(action = PlayerAction.ToggleTimeDisplay)
        runCurrent()

        assertFalse(viewModel.state.value.playerPreferences.showRemainingTime)
        assertEquals(
            0.7f,
            viewModel.state.value.playerPreferences.playerBrightness,
        )
        assertFalse(viewModel.state.value.playWhenReady)

        viewModel.onAction(action = PlayerAction.ToggleTimeDisplay)
        runCurrent()
        assertTrue(viewModel.state.value.playerPreferences.showRemainingTime)
    }

    @Test
    fun `in-player zoom and audio controls sync directly with preferences repository`() = runTest(context = dispatcher) {
        viewModel.onAction(PlayerAction.SetEnablePanGesture(enabled = true))
        viewModel.onAction(PlayerAction.SetIndependentAxisZoom(enabled = false))
        viewModel.onAction(PlayerAction.SetEnableVolumeBoost(enabled = true))
        viewModel.onAction(PlayerAction.UpdateCenterMixLevel(levelDb = 12))
        runCurrent()

        assertTrue(preferences.playerPreferences.value.enablePanGesture)
        assertFalse(preferences.playerPreferences.value.independentAxisZoom)
        assertTrue(preferences.playerPreferences.value.enableVolumeBoost)
        assertEquals(
            12,
            preferences.playerPreferences.value.centerMixLevelDb,
        )
        assertTrue(viewModel.state.value.playerPreferences.enablePanGesture)
        assertFalse(viewModel.state.value.playerPreferences.independentAxisZoom)
        assertTrue(viewModel.state.value.playerPreferences.enableVolumeBoost)
        assertEquals(
            12,
            viewModel.state.value.playerPreferences.centerMixLevelDb,
        )

        viewModel.onAction(PlayerAction.UpdateCenterMixLevel(levelDb = 99))
        runCurrent()
        assertEquals(
            30,
            preferences.playerPreferences.value.centerMixLevelDb,
        )

        viewModel.onAction(PlayerAction.UpdateCenterMixLevel(levelDb = 0))
        viewModel.onAction(PlayerAction.SetSubtitlePinToVideo(enabled = false))
        runCurrent()
        assertEquals(
            0,
            preferences.playerPreferences.value.centerMixLevelDb,
        )
        assertFalse(preferences.playerPreferences.value.subtitlePinToVideo)
        assertFalse(viewModel.state.value.playerPreferences.subtitlePinToVideo)

        viewModel.onAction(PlayerAction.SetSubtitlePinToVideo(enabled = true))
        viewModel.onAction(PlayerAction.UpdateScreenshotPngCompression(level = 9))
        runCurrent()
        assertTrue(preferences.playerPreferences.value.subtitlePinToVideo)
        assertTrue(viewModel.state.value.playerPreferences.subtitlePinToVideo)
        assertEquals(
            9,
            preferences.playerPreferences.value.screenshotPngCompression,
        )

        viewModel.onAction(PlayerAction.UpdateScreenshotPngCompression(level = 42))
        runCurrent()
        assertEquals(
            9,
            preferences.playerPreferences.value.screenshotPngCompression,
        )

        viewModel.onAction(PlayerAction.UpdateScreenshotPngCompression(level = -5))
        runCurrent()
        assertEquals(
            0,
            preferences.playerPreferences.value.screenshotPngCompression,
        )

        val queueState = ScreenshotQueueState(
            pendingCount = 2,
            lastCompletedId = 3L,
            lastSuccess = true,
        )
        viewModel.onAction(PlayerAction.UpdateScreenshotQueueState(state = queueState))
        assertEquals(
            queueState,
            viewModel.state.value.screenshotQueueState,
        )
    }
}

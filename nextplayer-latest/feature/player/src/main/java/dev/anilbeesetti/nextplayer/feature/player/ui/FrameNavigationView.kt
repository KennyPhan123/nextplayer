package dev.anilbeesetti.nextplayer.feature.player.ui

import android.os.Build
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.feature.player.screenshot.FrameInfo
import dev.anilbeesetti.nextplayer.feature.player.screenshot.ScreenshotFormat
import dev.anilbeesetti.nextplayer.feature.player.service.captureOriginalFrame
import dev.anilbeesetti.nextplayer.feature.player.service.getFrameInfo
import dev.anilbeesetti.nextplayer.feature.player.service.setFrameNavMode
import dev.anilbeesetti.nextplayer.feature.player.service.stepFrame
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
fun BoxScope.FrameNavigationView(
    show: Boolean,
    player: Player,
    selectedFormat: ScreenshotFormat,
    onFormatChanged: (ScreenshotFormat) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()

    var frameInfo by remember { mutableStateOf(value = FrameInfo()) }
    var isPlaying by remember { mutableStateOf(value = player.isPlaying) }
    var isStepping by remember { mutableStateOf(value = false) }
    var isCapturing by remember { mutableStateOf(value = false) }
    var isScrubbing by remember { mutableStateOf(value = false) }
    var sliderFraction by remember { mutableFloatStateOf(value = 0f) }

    DisposableEffect(
        key1 = show,
        key2 = player,
    ) {
        val controller = player as? MediaController
        val wasPlayingInitially = player.isPlaying
        if (show) {
            if (wasPlayingInitially) {
                player.pause()
            }
            isPlaying = false
            scope.launch {
                controller?.setFrameNavMode(enabled = true)
                if (controller != null) {
                    frameInfo = controller.getFrameInfo()
                }
            }
        }
        onDispose {
            if (show) {
                scope.launch {
                    controller?.setFrameNavMode(enabled = false)
                }
                if (wasPlayingInitially) {
                    player.play()
                }
            }
        }
    }

    LaunchedEffect(
        key1 = show,
        key2 = player,
    ) {
        if (!show) return@LaunchedEffect
        val controller = player as? MediaController
        while (true) {
            isPlaying = player.isPlaying
            if (!isScrubbing && !isStepping && controller != null) {
                frameInfo = controller.getFrameInfo()
            }
            delay(timeMillis = if (isPlaying) 120L else 350L)
        }
    }

    val durationMs = frameInfo.durationMs.takeIf { it > 0L }
        ?: player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        ?: 0L
    val currentPositionMs = (frameInfo.positionUs / 1_000L).coerceAtLeast(minimumValue = 0L)
    val sliderValue = if (isScrubbing) {
        sliderFraction
    } else if (durationMs > 0L) {
        (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f,
        )
    } else {
        0f
    }

    AnimatedVisibility(
        modifier = modifier
            .align(alignment = Alignment.BottomCenter)
            .padding(paddingValues = safePadding)
            .padding(
                horizontal = 16.dp,
                vertical = 12.dp,
            ),
        visible = show,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(
                    horizontal = 16.dp,
                    vertical = 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.frame_navigation),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (frameInfo.width > 0 && frameInfo.height > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                val dynamicRangeTag = if (frameInfo.isHdr) "HDR" else "SDR"
                                val resolutionBadge =
                                    "${frameInfo.width}x${frameInfo.height} · $dynamicRangeTag"
                                Text(
                                    text = resolutionBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(
                                        horizontal = 8.dp,
                                        vertical = 2.dp,
                                    ),
                                )
                            }
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close_frame_navigation),
                        )
                    }
                }

                val supportsHdrCapture = frameInfo.isHdr &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                if (supportsHdrCapture) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(state = rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HdrFormatChip(
                            label = stringResource(R.string.screenshot_format_hdr_png),
                            selected = selectedFormat == ScreenshotFormat.LOSSLESS_HDR_PNG,
                            onClick = { onFormatChanged(ScreenshotFormat.LOSSLESS_HDR_PNG) },
                        )
                        HdrFormatChip(
                            label = stringResource(R.string.screenshot_format_ultra_hdr),
                            selected = selectedFormat == ScreenshotFormat.ULTRA_HDR,
                            onClick = { onFormatChanged(ScreenshotFormat.ULTRA_HDR) },
                        )
                        HdrFormatChip(
                            label = stringResource(R.string.screenshot_format_sdr_png),
                            selected = selectedFormat == ScreenshotFormat.LOSSLESS_SDR_PNG,
                            onClick = { onFormatChanged(ScreenshotFormat.LOSSLESS_SDR_PNG) },
                        )
                    }
                }

                if (durationMs > 0L) {
                    Slider(
                        value = sliderValue,
                        onValueChange = { value ->
                            isScrubbing = true
                            sliderFraction = value
                            val targetMs = (value * durationMs).toLong()
                            player.seekTo(targetMs)
                        },
                        onValueChangeFinished = {
                            val targetMs = (sliderFraction * durationMs).toLong()
                            player.seekTo(targetMs)
                            isScrubbing = false
                            scope.launch {
                                delay(timeMillis = 120L)
                                (player as? MediaController)?.let { controller ->
                                    frameInfo = controller.getFrameInfo()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val frameText = if (frameInfo.totalFrames > 0) {
                            stringResource(
                                R.string.frame_counter_with_total,
                                frameInfo.currentFrame,
                                frameInfo.totalFrames,
                            )
                        } else {
                            stringResource(
                                R.string.frame_counter,
                                frameInfo.currentFrame,
                            )
                        }
                        Text(
                            text = frameText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        val fpsSuffix = frameInfo.frameRate
                            .takeIf { it > 1f }
                            ?.let { fps ->
                                val formatted = String.format(
                                    Locale.US,
                                    "%.2f",
                                    fps,
                                )
                                " · $formatted fps"
                            }
                            .orEmpty()
                        Text(
                            text = "${frameInfo.formattedTimestamp}$fpsSuffix",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalIconButton(
                            enabled = !isStepping && !isCapturing,
                            onClick = {
                                val controller = player as? MediaController
                                    ?: return@FilledTonalIconButton
                                scope.launch {
                                    isStepping = true
                                    try {
                                        frameInfo = controller.stepFrame(direction = -1)
                                        isPlaying = player.isPlaying
                                    } finally {
                                        isStepping = false
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = stringResource(R.string.previous_frame),
                            )
                        }

                        FilledTonalIconButton(
                            enabled = !isStepping && !isCapturing,
                            onClick = {
                                if (player.isPlaying) {
                                    player.pause()
                                    isPlaying = false
                                } else {
                                    player.play()
                                    isPlaying = true
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (isPlaying) {
                                    Icons.Rounded.Pause
                                } else {
                                    Icons.Rounded.PlayArrow
                                },
                                contentDescription = stringResource(R.string.play_pause),
                            )
                        }

                        FilledTonalIconButton(
                            enabled = !isStepping && !isCapturing,
                            onClick = {
                                val controller = player as? MediaController
                                    ?: return@FilledTonalIconButton
                                scope.launch {
                                    isStepping = true
                                    try {
                                        frameInfo = controller.stepFrame(direction = 1)
                                        isPlaying = player.isPlaying
                                    } finally {
                                        isStepping = false
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = stringResource(R.string.next_frame),
                            )
                        }

                        FilledIconButton(
                            enabled = !isStepping && !isCapturing,
                            onClick = {
                                val controller = player as? MediaController
                                    ?: return@FilledIconButton
                                scope.launch {
                                    isCapturing = true
                                    try {
                                        val result = controller.captureOriginalFrame(
                                            format = selectedFormat,
                                        )
                                        val message = if (result.success) {
                                            context.getString(
                                                R.string.screenshot_saved,
                                                result.formatLabel ?: result.fileName.orEmpty(),
                                            )
                                        } else {
                                            context.getString(
                                                R.string.screenshot_failed,
                                                result.errorMessage.orEmpty(),
                                            )
                                        }
                                        Toast.makeText(
                                            context,
                                            message,
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    } finally {
                                        isCapturing = false
                                    }
                                }
                            },
                        ) {
                            if (isCapturing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoCamera,
                                    contentDescription = stringResource(
                                        R.string.capture_screenshot,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HdrFormatChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        },
    )
}

package dev.anilbeesetti.nextplayer.feature.player.state

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.DisposableEffectResult
import androidx.compose.runtime.DisposableEffectScope
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat.getSystemService

@Composable
fun rememberVolumeState(
    showVolumePanelIfHeadsetIsOn: Boolean,
): VolumeState {
    val context = LocalContext.current
    val volumeState = remember(
        context,
        showVolumePanelIfHeadsetIsOn,
    ) {
        VolumeState(
            context = context,
            showVolumePanelIfHeadsetIsOn = showVolumePanelIfHeadsetIsOn,
        )
    }
    DisposableEffect(key1 = volumeState) {
        volumeState.handleLifecycle(disposableEffectScope = this)
    }
    return volumeState
}

@Stable
class VolumeState(
    private val context: Context,
    private val showVolumePanelIfHeadsetIsOn: Boolean,
) {
    private val audioManager = getSystemService(
        context,
        AudioManager::class.java,
    )!!

    private val systemMaxVolume: Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    val maxVolume: Int = systemMaxVolume

    val maxVolumePercentage: Int = MAX_VOLUME_PERCENTAGE

    var currentVolume: Int by mutableIntStateOf(audioManager.currentStreamVolume)
        private set

    var volumePercentage: Int by mutableIntStateOf(value = calculateVolumePercentage())
        private set

    fun syncWithSystem() {
        val systemVolume = audioManager.currentStreamVolume
        if (systemVolume != currentVolume) {
            currentVolume = systemVolume
            volumePercentage = calculateVolumePercentage()
        }
    }

    fun updateVolumePercentage(percentage: Int) {
        val clampedPercentage = percentage.coerceIn(
            minimumValue = 0,
            maximumValue = MAX_VOLUME_PERCENTAGE,
        )
        val targetVolume = (clampedPercentage * systemMaxVolume) / MAX_VOLUME_PERCENTAGE

        setVolume(volume = targetVolume)
    }

    fun increaseVolume(showVolumePanel: Boolean = false) {
        setVolume(
            volume = currentVolume + 1,
            showVolumePanel = showVolumePanel,
        )
    }

    fun decreaseVolume(showVolumePanel: Boolean = false) {
        setVolume(
            volume = currentVolume - 1,
            showVolumePanel = showVolumePanel,
        )
    }

    fun handleLifecycle(disposableEffectScope: DisposableEffectScope): DisposableEffectResult =
        with(receiver = disposableEffectScope) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == VOLUME_CHANGED_ACTION) {
                        currentVolume = audioManager.currentStreamVolume
                        volumePercentage = calculateVolumePercentage()
                    }
                }
            }

            context.registerReceiver(
                receiver,
                IntentFilter(VOLUME_CHANGED_ACTION),
            )

            onDispose { context.unregisterReceiver(receiver) }
        }

    private fun setVolume(volume: Int, showVolumePanel: Boolean = false) {
        val clampedVolume = volume.coerceIn(
            minimumValue = 0,
            maximumValue = systemMaxVolume,
        )
        currentVolume = clampedVolume
        volumePercentage = calculateVolumePercentage()

        setSystemVolume(
            volume = clampedVolume,
            showVolumePanel = showVolumePanel,
        )
    }

    private fun setSystemVolume(volume: Int, showVolumePanel: Boolean) {
        val shouldShowUi =
            showVolumePanel || (showVolumePanelIfHeadsetIsOn && audioManager.isHeadsetOn)
        audioManager.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            volume.coerceIn(
                minimumValue = 0,
                maximumValue = systemMaxVolume,
            ),
            if (shouldShowUi) AudioManager.FLAG_SHOW_UI else 0,
        )
    }

    private fun calculateVolumePercentage(): Int =
        (currentVolume.toFloat() / systemMaxVolume * MAX_VOLUME_PERCENTAGE).toInt()

    private val AudioManager.currentStreamVolume: Int
        get() = getStreamVolume(AudioManager.STREAM_MUSIC)

    private val AudioManager.isHeadsetOn: Boolean
        get() = getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        device.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    )
        }

    companion object {
        private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        private const val MAX_VOLUME_PERCENTAGE = 100
    }
}

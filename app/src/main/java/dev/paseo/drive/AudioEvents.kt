package dev.paseo.drive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/** Device topology is conservative. Some route switches leave the device list unchanged. */
internal class AudioEvents(
    private val context: Context,
    private val manager: AudioManager,
    private val main: Handler,
    private val attributes: AudioAttributes,
    private val interrupted: (String) -> Unit
) {
    private var devices = connected()
    private var route = output()
    private fun connected() = manager.getDevices(
        AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS
    ).map { it.id }.toSet()
    private fun output() = if (Build.VERSION.SDK_INT >= 33)
        manager.getAudioDevicesForAttributes(attributes).map { it.id }.toSet()
    else emptySet()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = checkRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = checkRoute()
    }
    private val modeListener = AudioManager.OnModeChangedListener {
        if (it != AudioManager.MODE_NORMAL) interrupted("Audio is in use.")
    }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) interrupted("Audio route changed.")
        }
    }

    init {
        manager.registerAudioDeviceCallback(callback, main)
        manager.addOnModeChangedListener(context.mainExecutor, modeListener)
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(noisy, filter)
    }

    fun checkRoute() {
        val current = connected()
        val next = output()
        val changed = current != devices || next != route
        devices = current
        route = next
        if (changed) interrupted("Audio route changed.")
    }

    fun close() {
        manager.unregisterAudioDeviceCallback(callback)
        manager.removeOnModeChangedListener(modeListener)
        context.unregisterReceiver(noisy)
    }
}

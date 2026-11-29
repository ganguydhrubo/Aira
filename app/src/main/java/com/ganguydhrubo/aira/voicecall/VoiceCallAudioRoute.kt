package com.ganguydhrubo.aira.voicecall

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The sound output device of a voice call. Speaker plays out loud; Earpiece/Wired/Bluetooth are all "private listening devices" (the sound does not play out loud). */
enum class RouteDevice { Speaker, Earpiece, Wired, Bluetooth }

/**
 * Hands-free route decision, a pure function, testable in all combinations.
 *
 * Policy, three states of [speakerRequested]:
 * - `true` (the user wants hands-free): use the speaker if present, and if absent fall back to the best private device.
 * - `false` (the user turned hands-free off): the best private device - wired > Bluetooth > earpiece, and only when there is no private device does the speaker stay (tablet form).
 * - `null` (not chosen yet, automatic): wired > Bluetooth > speaker - a plugged-in headset is almost always one the user just connected, so it takes over directly;
 *   nobody holds the phone to the ear to hear the assistant, so the automatic state skips the earpiece.
 * The decision itself does not depend on the SDK: [sdkInt] only splits at the landing layer (API 31+ setCommunicationDevice, below that the speakerphone switch),
 * and the parameter is kept in the signature so call sites do not have to write another split.
 */
fun chooseRoute(available: List<RouteDevice>, sdkInt: Int, speakerRequested: Boolean?): RouteDevice {
    val set = available.toSet()
    if (speakerRequested == true && RouteDevice.Speaker in set) return RouteDevice.Speaker
    when {
        RouteDevice.Wired in set -> return RouteDevice.Wired
        RouteDevice.Bluetooth in set -> return RouteDevice.Bluetooth
    }
    return when {
        speakerRequested == false && RouteDevice.Earpiece in set -> RouteDevice.Earpiece
        RouteDevice.Speaker in set -> RouteDevice.Speaker
        RouteDevice.Earpiece in set -> RouteDevice.Earpiece
        else -> RouteDevice.Speaker
    }
}

/**
 * Call hands-free routing: lands the decision of [chooseRoute] on the system audio.
 *
 * - API 31+: setCommunicationDevice selects precisely; on hang-up clearCommunicationDevice restores the default.
 * - API 29-30: the speakerphone switch (the choice of private device is done automatically by the system by connection state); on hang-up the switch state before the call is restored.
 * - The selected state always reads the system's actual communication device ([route] reflects only the system reading, and does not book its own intent).
 * - AudioDeviceCallback hot plug: when devices are added or removed, the decision is made again and applied.
 *
 * Assembly order: first let the call audio implementation enter MODE_IN_COMMUNICATION ([VoiceCallAudio.requestCallAudio]), then [begin];
 * on hang-up first [end] to restore the route, then abandonCallAudio to leave the mode. This class does not touch the audio mode and focus (that is VoiceCallAudio's territory).
 */
// isSpeakerphoneOn/isWiredHeadsetOn/isBluetoothScoOn are deprecated, but they are the only landing path for API 29-30, and 31+ does not go through here
@Suppress("DEPRECATION")
class VoiceCallAudioRoute(context: Context) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)

    private val _route = MutableStateFlow(RouteDevice.Speaker)
    /** The sound output device currently in effect, read from the system's actual state, not "the state we hope for". */
    val route: StateFlow<RouteDevice> = _route

    private val lock = Any()
    private var active = false
    private var speakerRequested: Boolean? = null // Not chosen: automatic - a plugged-in headset takes over, otherwise out loud (see chooseRoute)
    private var legacySpeakerBefore = false

    private val hotPlug = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    /** Call start: takes over the route and registers the hot-plug listener. Can be called repeatedly (idempotent); [speaker] is given only by the hands-free switch on the UI. */
    fun begin(speaker: Boolean? = null) {
        synchronized(lock) {
            if (!active) {
                active = true
                legacySpeakerBefore = manager.isSpeakerphoneOn
                manager.registerAudioDeviceCallback(hotPlug, null)
            }
            speakerRequested = speaker
        }
        refresh()
    }

    /** The hands-free switch: requests playing out loud or going back to a private device. */
    fun setSpeakerRequested(requested: Boolean) {
        synchronized(lock) { speakerRequested = requested }
        refresh()
    }

    /** Hang-up: restores the route from before the call and removes the hot-plug listener. Can be called repeatedly (idempotent). */
    fun end() {
        synchronized(lock) {
            if (!active) return
            active = false
            manager.unregisterAudioDeviceCallback(hotPlug)
            runCatching {
                if (Build.VERSION.SDK_INT >= 31) {
                    manager.clearCommunicationDevice()
                } else {
                    manager.isSpeakerphoneOn = legacySpeakerBefore
                }
            }
        }
    }

    /** After a hot plug or an external route change: decide again, apply, and refresh the system's actual selected state into [route]. */
    private fun refresh() {
        val decision = synchronized(lock) {
            if (!active) return
            val available = availableDevices()
            available to chooseRoute(available, Build.VERSION.SDK_INT, speakerRequested)
        }
        applyLocked(desired = decision.second, available = decision.first)
    }

    private fun applyLocked(desired: RouteDevice, available: List<RouteDevice>) {
        if (Build.VERSION.SDK_INT >= 31) {
            val current = manager.communicationDevice
            if (routeOf(current) != desired) {
                val target = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { routeOf(it) == desired }
                if (target == null || !manager.setCommunicationDevice(target)) {
                    // The target device was just unplugged / the system refused the selection: stay on the system default, and read the selected state as it is
                }
            }
        } else {
            val wantSpeaker = desired == RouteDevice.Speaker
            if (manager.isSpeakerphoneOn != wantSpeaker) {
                runCatching { manager.isSpeakerphoneOn = wantSpeaker }
            }
        }
        _route.value = readSystemRoute(available)
    }

    /** The communication device the system currently has; when none can be read, the default is derived from the available set (the earpiece if present, otherwise the speaker). */
    private fun readSystemRoute(available: List<RouteDevice>): RouteDevice {
        if (Build.VERSION.SDK_INT >= 31) {
            routeOf(manager.communicationDevice)?.let { return it }
            return if (RouteDevice.Earpiece in available) RouteDevice.Earpiece else RouteDevice.Speaker
        }
        return when {
            manager.isSpeakerphoneOn -> RouteDevice.Speaker
            manager.isWiredHeadsetOn -> RouteDevice.Wired
            manager.isBluetoothScoOn -> RouteDevice.Bluetooth
            RouteDevice.Earpiece in available -> RouteDevice.Earpiece
            else -> RouteDevice.Speaker
        }
    }

    private fun availableDevices(): List<RouteDevice> =
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { routeOf(it) }.distinct()

    private companion object {
        fun routeOf(device: AudioDeviceInfo?): RouteDevice? = when (device?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteDevice.Speaker
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteDevice.Earpiece
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            -> RouteDevice.Wired
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> RouteDevice.Bluetooth
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            -> RouteDevice.Wired
            else -> null
        }
    }
}

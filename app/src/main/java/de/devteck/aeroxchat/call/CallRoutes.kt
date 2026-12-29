package de.devteck.aeroxchat.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

enum class CallRoute(val label: String) { EARPIECE("Hörer"), SPEAKER("Lautsprecher"), WIRED("Kopfhörer"), BLUETOOTH("Bluetooth") }

/** Wohin der Ton geht, und wer sonst noch Ton abspielen darf. Nur auf dem Hauptthread benutzen. */
internal class CallRoutes(context: Context, private val onChange: (CallRoute, List<CallRoute>) -> Unit, private val onHeld: (Boolean) -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var active = false
    private var route = CallRoute.EARPIECE
    private var known = emptyList<CallRoute>()

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener({
            // Ein normaler Telefonanruf unterbricht das Gespräch, danach geht es weiter.
            if (it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onHeld(true)
            if (it == AudioManager.AUDIOFOCUS_GAIN) onHeld(false)
        }, main)
        .build()

    private val watcher = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = refresh()
    }

    fun start() {
        if (active) return
        active = true
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        known = options()
        choose(listOf(CallRoute.BLUETOOTH, CallRoute.WIRED, CallRoute.EARPIECE).firstOrNull { it in known } ?: CallRoute.SPEAKER)
        audio.registerAudioDeviceCallback(watcher, main)
    }

    fun stop() {
        if (!active) return
        active = false
        audio.unregisterAudioDeviceCallback(watcher)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice()
            else @Suppress("DEPRECATION") {
                audio.isSpeakerphoneOn = false
                audio.stopBluetoothSco()
                audio.isBluetoothScoOn = false
            }
        } catch (_: Exception) {}
        audio.mode = AudioManager.MODE_NORMAL
        audio.abandonAudioFocusRequest(focus)
    }

    private fun refresh() {
        if (!active) return
        val now = options()
        val new = now.firstOrNull { it !in known && (it == CallRoute.BLUETOOTH || it == CallRoute.WIRED) }
        known = now
        // Neu verbunden: dorthin wechseln. Weg: zurück ans Ohr.
        if (new != null) choose(new) else if (route !in now) choose(if (CallRoute.EARPIECE in now) CallRoute.EARPIECE else CallRoute.SPEAKER) else onChange(route, known)
    }

    private fun devices(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.availableCommunicationDevices else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    private fun kind(d: AudioDeviceInfo): CallRoute? = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> CallRoute.EARPIECE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> CallRoute.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> CallRoute.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */, 23 /* TYPE_HEARING_AID */ -> CallRoute.BLUETOOTH
        else -> null
    }

    private fun options(): List<CallRoute> {
        val all = devices().mapNotNull(::kind).distinct()
        // Mit eingestecktem Kabel ist der Hörer nicht wählbar.
        return CallRoute.entries.filter { it in all && !(it == CallRoute.EARPIECE && CallRoute.WIRED in all) }.ifEmpty { listOf(CallRoute.SPEAKER) }
    }

    fun choose(to: CallRoute) {
        if (!active) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                devices().firstOrNull { kind(it) == to }?.let { audio.setCommunicationDevice(it) }
            } else @Suppress("DEPRECATION") {
                if (to == CallRoute.BLUETOOTH) {
                    audio.startBluetoothSco()
                    audio.isBluetoothScoOn = true
                } else if (route == CallRoute.BLUETOOTH) {
                    audio.isBluetoothScoOn = false
                    audio.stopBluetoothSco()
                }
                audio.isSpeakerphoneOn = to == CallRoute.SPEAKER
            }
        } catch (_: Exception) {}
        route = to
        onChange(route, known)
    }
}

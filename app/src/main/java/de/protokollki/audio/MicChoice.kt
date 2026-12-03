package de.protokollki.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.util.Log
import de.protokollki.data.ComfortSettings
import de.protokollki.data.MicPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ein angeschlossenes Mikrofon. */
data class MicDevice(val id: Int, val kind: MicPreference, val name: String)

/**
 * Auswahl des Mikrofons (eingebaut, Kabel/USB, Bluetooth-Headset) über [AudioRecord.setPreferredDevice].
 * Bluetooth-Headsets liefern Ton nur über die Sprechverbindung (SCO); sie wird für die Dauer der Aufnahme
 * eingeschaltet. Ist das gewünschte Gerät nicht da, nimmt Android das Standard-Mikrofon – die Aufnahme
 * scheitert nie an der Auswahl. [routed] zeigt, welches Mikrofon tatsächlich aufnimmt.
 */
object MicChoice {
    private const val TAG = "MicChoice"

    private val _routed = MutableStateFlow<MicDevice?>(null)
    /** Tatsächlich genutztes Mikrofon der laufenden Aufnahme (null = unbekannt/keine Aufnahme). */
    val routed: StateFlow<MicDevice?> = _routed.asStateFlow()

    @Volatile private var scoStarted = false
    @Volatile private var commDeviceSet = false

    fun kindOf(type: Int): MicPreference? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicPreference.BUILTIN
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> MicPreference.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> MicPreference.BLUETOOTH
        else -> if (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) MicPreference.BLUETOOTH else null
    }

    /** Angeschlossene Mikrofone, je Art höchstens eins (das erste, das Android meldet). */
    fun available(context: Context): List<MicDevice> {
        val am = context.getSystemService(AudioManager::class.java) ?: return emptyList()
        return runCatching {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d ->
                val kind = kindOf(d.type) ?: return@mapNotNull null
                MicDevice(d.id, kind, d.productName?.toString().orEmpty().trim())
            }.distinctBy { it.kind }
        }.getOrDefault(emptyList())
    }

    private fun findDevice(am: AudioManager, kind: MicPreference): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { kindOf(it.type) == kind }

    /** Vor der Aufnahme: Bluetooth-Sprechverbindung einschalten, falls ein Headset gewünscht ist. */
    @Suppress("DEPRECATION")
    fun beginRouting(context: Context) {
        if (ComfortSettings.state.value.mic != MicPreference.BLUETOOTH) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val dev = findDevice(am, MicPreference.BLUETOOTH) ?: return
            if (Build.VERSION.SDK_INT >= 31) {
                val comm = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.productName == dev.productName
                }
                if (comm != null) commDeviceSet = am.setCommunicationDevice(comm)
            } else {
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
                scoStarted = true
            }
        }.onFailure { Log.w(TAG, "Bluetooth-Mikrofon nicht verfügbar", it) }
    }

    /** Für jeden geöffneten [AudioRecord]: gewünschtes Mikrofon setzen (ohne Wirkung bei „Automatisch“). */
    fun applyTo(context: Context?, record: AudioRecord) {
        val pref = ComfortSettings.state.value.mic
        if (pref == MicPreference.AUTO || context == null) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val dev = findDevice(am, pref)
            if (dev != null) record.setPreferredDevice(dev)
            else Log.i(TAG, "Gewünschtes Mikrofon ($pref) nicht angeschlossen – Standard")
        }
    }

    /** Nach dem Start: tatsächlich genutztes Mikrofon merken (Anzeige im Aufnahmebildschirm). */
    fun noteRouted(record: AudioRecord) {
        _routed.value = runCatching {
            record.routedDevice?.let { d -> kindOf(d.type)?.let { MicDevice(d.id, it, d.productName?.toString().orEmpty().trim()) } }
        }.getOrNull()
    }

    /** Nach der Aufnahme: Sprechverbindung wieder lösen. */
    @Suppress("DEPRECATION")
    fun endRouting(context: Context?) {
        _routed.value = null
        val am = context?.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            if (commDeviceSet && Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            if (scoStarted) {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
        }
        commDeviceSet = false
        scoStarted = false
    }
}

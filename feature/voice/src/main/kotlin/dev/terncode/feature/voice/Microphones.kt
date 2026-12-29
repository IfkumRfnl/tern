// The order of microphones and how one is preferred follow T3 Code apps/mobile/src/lib/microphonePriority.ts and
// patches/expo-audio (RecordingInputRoute.kt) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** From where sound comes. [key] is what is kept on the disk. */
enum class MicrophoneKind(val key: String, val title: String, val says: String) {
    Wired("wired", "Other wired", "Headsets and USB microphones not listed here"),
    Bluetooth("bluetooth", "Other Bluetooth", "Earbuds, headsets and cars not listed here"),
    BuiltIn("builtIn", "Built-in microphone", "The microphone on this phone"),
}

/** A microphone by its [name], or with none all of its [kind] that have no line of their own. */
@Immutable
data class Microphone(val kind: MicrophoneKind, val name: String = "") {
    val title: String get() = name.ifEmpty { kind.title }
}

/** Which microphone is taken: the first of the list that is there. */
object Microphones {
    /** Every kind has its line; what is read may be old or cut. */
    fun order(all: List<Microphone>): List<Microphone> {
        val out = all.filter { it.name.isEmpty() || it.kind != MicrophoneKind.BuiltIn }.distinct().toMutableList()
        for (kind in MicrophoneKind.entries) if (out.none { it.kind == kind && it.name.isEmpty() }) {
            val next = out.indexOfFirst { it.kind > kind }
            out.add(if (next < 0) out.size else next, Microphone(kind))
        }
        return out
    }

    /** A microphone with a name that was never seen gets its line right before the others of its kind. */
    fun remembered(order: List<Microphone>, connected: List<Microphone>): List<Microphone> {
        val out = order(order).toMutableList()
        for (m in connected) if (m.name.isNotEmpty() && m.kind != MicrophoneKind.BuiltIn && m !in out) out.add(out.indexOf(Microphone(m.kind)), m)
        return out
    }

    /** The place in [connected] of the one to take, or -1. A line of a kind means only those without their own. */
    fun preferred(order: List<Microphone>, connected: List<Microphone>): Int {
        val lines = order(order)
        for (line in lines) {
            val at = connected.indexOfFirst { it.kind == line.kind && if (line.name.isEmpty()) it !in lines || it.name.isEmpty() else it.name == line.name }
            if (at >= 0) return at
        }
        return -1
    }

    fun encode(all: List<Microphone>): String = all.joinToString("\n") { if (it.name.isEmpty()) it.kind.key else "${it.kind.key}:${it.name}" }

    fun decode(text: String): List<Microphone> = order(text.split('\n').mapNotNull { line ->
        val kind = MicrophoneKind.entries.firstOrNull { it.key == line.substringBefore(':') } ?: return@mapNotNull null
        Microphone(kind, line.substringAfter(':', ""))
    })

    internal fun of(device: AudioDeviceInfo): Microphone? {
        val kind = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> return Microphone(MicrophoneKind.BuiltIn)
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_LINE_ANALOG -> MicrophoneKind.Wired
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> MicrophoneKind.Bluetooth
            else -> return null
        }
        // Android gives a device without a name the phone's own.
        val name = device.productName?.toString().orEmpty().replace('\n', ' ').trim()
        return Microphone(kind, if (name == Build.MODEL) "" else name)
    }
}

/** Takes the microphone the user prefers for one recording. On the thread that records: a headset needs a moment. */
internal class MicrophoneRoute(private val manager: AudioManager, private val order: List<Microphone>, private val seen: (List<Microphone>) -> Unit) {
    private var mode: Int? = null

    /** Android may still take another one, when it cannot reach this. */
    fun take(record: AudioRecord) {
        val devices = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d -> Microphones.of(d)?.let { d to it } }
        val connected = devices.map { it.second }
        if (connected.any { it.name.isNotEmpty() }) seen(connected)
        // Nothing to choose from: the phone's own choice stands.
        if (connected.distinct().size < 2) return
        val device = devices.getOrNull(Microphones.preferred(order, connected))?.first ?: return
        if (Build.VERSION.SDK_INT >= 31 && (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)) speakTo(device)
        record.preferredDevice = device
    }

    /** A headset's microphone comes with its sound: Android pairs them. */
    @RequiresApi(31)
    private fun speakTo(device: AudioDeviceInfo) {
        val out = manager.availableCommunicationDevices.firstOrNull { it.isSink && it.type == device.type && it.productName == device.productName } ?: return
        val ready = CountDownLatch(1)
        val listener = AudioManager.OnCommunicationDeviceChangedListener { if (it?.id == out.id) ready.countDown() }
        manager.addOnCommunicationDeviceChangedListener({ it.run() }, listener)
        try {
            mode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (manager.setCommunicationDevice(out) && manager.communicationDevice?.id != out.id) ready.await(HEADSET_MS, TimeUnit.MILLISECONDS)
        } catch (_: RuntimeException) {
            release()
        } finally {
            manager.removeOnCommunicationDeviceChangedListener(listener)
        }
    }

    fun release() {
        val before = mode ?: return
        mode = null
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
        manager.mode = before
    }

    private companion object {
        const val HEADSET_MS = 2_500L
    }
}

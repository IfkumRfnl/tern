// The stream and its input are those of packages/client-runtime/src/device/stream.ts of T3 Code at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.devices

import android.graphics.BitmapFactory
import android.view.Surface
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.SideEvents
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

enum class Phase { Begin, Move, End }

/** A device's screen, live, and what the user does on it. Only while somebody looks: [show] with a surface, [hide]. Main thread. */
@Stable
class DeviceStream(private val calls: MachineCalls, val device: Device) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Of the picture that is shown upright. */
    var aspect by mutableStateOf(if (device.ios) 9f / 19.5f else 9f / 20f)
        private set

    /** How the raw picture is turned to stand upright, in degrees. */
    var turned by mutableStateOf(0f)
        private set
    var isLive by mutableStateOf(false)
        private set
    var hasInput by mutableStateOf(false)
        private set
    var words by mutableStateOf("Connecting…")
        private set

    /** It does not go on by itself. */
    var isOver by mutableStateOf(false)
        private set

    /** A still, until the first moving one. */
    var still by mutableStateOf<ImageBitmap?>(null)
        private set
    private val isSim = device.ios || device.only
    private var surface: Surface? = null
    private var decoder: Decoder? = null
    private var jobs = ArrayList<Job>()

    @Volatile
    private var socket: MachineSocket? = null
    private var isAdmitted = false
    private var orientation = "portrait"
    private var raw = 0 to 0
    private val vendor get() = "api/device-hub/vendor/" + if (isSim) "serve-sim" else "serve-emu"
    private val query get() = mapOf("hostId" to device.host)

    fun show(on: Surface) {
        rest()
        surface = on
        isOver = false
        isLive = false
        words = "Connecting…"
        if (isSim) {
            jobs += scope.launch { simVideo() }
            jobs += scope.launch { simInput() }
        } else jobs += scope.launch { emulator() }
    }

    fun again() {
        surface?.let(::show)
    }

    fun hide() {
        rest()
        surface = null
    }

    private fun rest() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        socket?.close()
        socket = null
        decoder?.close()
        decoder = null
        hasInput = false
        isAdmitted = false
        isLive = false
    }

    private fun decoder(ask: () -> Unit): Decoder? {
        val on = surface ?: return null
        return Decoder(on, { w, h -> scope.launch { sized(w, h) } }, ask, { why -> scope.launch { stop(why) } }).also { decoder = it }
    }

    /** The surface stays: it can be tried again. */
    private fun stop(why: String) {
        rest()
        words = why
        isOver = true
    }

    private fun sized(w: Int, h: Int) {
        raw = w to h
        isLive = true
        still = null
        shape()
    }

    private fun shape() {
        val (w, h) = raw
        if (w <= 0 || h <= 0) return
        val sideways = orientation == "landscape_left" || orientation == "landscape_right"
        // A simulator gives its raw picture, also when it is turned.
        turned = if (device.ios && w <= h) when (orientation) {
            "landscape_left" -> 90f
            "landscape_right" -> -90f
            "portrait_upside_down" -> 180f
            else -> 0f
        } else 0f
        aspect = if (device.ios && sideways) maxOf(w, h).toFloat() / minOf(w, h) else if (device.ios) minOf(w, h).toFloat() / maxOf(w, h) else w.toFloat() / h
    }

    // Android

    private suspend fun emulator() {
        var failures = 0
        while (true) {
            if (locked()) return stop(WEBRTC)
            val over = CompletableDeferred<Int>()
            var opened = false
            val d = decoder { socket?.send("""{"type":"reset-video","ack":false}""") } ?: return
            val s = calls.socket("/$vendor/ws", query + mapOf("device" to device.id, "frame-meta" to "1"), object : SideEvents {
                override fun opened() {
                    opened = true
                    scope.launch { hasInput = true }
                }

                override fun text(text: String) {
                    val json = runCatching { Json.parseToJsonElement(text) }.getOrNull()
                    if (json.text("type") == "video-session") d.reset()
                }

                override fun bytes(bytes: ByteArray) {
                    val p = Semu.packet(bytes)
                    if (p.isKey) Annex.setup(p.bytes)?.let { if (isOther(it) || !d.isReady) d.start(it) }
                    if (!d.isReady && !p.isKey) socket?.send("""{"type":"reset-video","ack":false}""") else d.put(p)
                }

                private var last: Setup? = null

                private fun isOther(s: Setup) = last.let { it == null || !it.sps.contentEquals(s.sps) || !it.pps.contentEquals(s.pps) }.also { last = s }

                override fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) {
                    over.complete(code)
                }
            })
            if (s != null) {
                socket = s
                over.await()
                socket = null
            }
            d.close()
            hasInput = false
            isLive = false
            if (opened) failures = 0 else failures++
            if (failures > 5) return stop("The device cannot be watched now.")
            words = "Connecting…"
            if (s == null) calls.online.first { it }
            delay(1_000)
        }
    }

    /** Streams of cloud simulators come another way, which this app does not have. */
    private suspend fun locked(): Boolean {
        val v = (calls.http("$vendor/api?device=${enc(device.id)}&hostId=${enc(device.host)}", null, 5_000) as? dev.terncode.calls.Answer.Given)?.value ?: return false
        return (v["streamSettings"] ?: v["stream"]).text("transport") == "webrtc"
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // iOS

    private suspend fun simVideo() {
        var failures = 0
        while (true) {
            val avcc = Avcc()
            var lengths = 4
            var ended: String? = null
            // Only a stream that begins anew has a key frame for sure.
            val behind = java.util.concurrent.atomic.AtomicBoolean()
            val d = decoder { behind.set(true) } ?: return
            val status = calls.stream("/$vendor/helper/${enc(device.id)}/stream.avcc", query) { bytes, count ->
                if (behind.get()) return@stream false
                val parts = avcc.push(bytes, count) ?: return@stream false
                for (p in parts) when (p.kind) {
                    Avcc.DESCRIPTION -> {
                        lengths = Annex.lengthBytes(p.bytes)
                        Annex.ofDescription(p.bytes)?.let(d::start)
                    }
                    Avcc.KEY, Avcc.DELTA -> Annex.ofLengths(p.bytes, lengths)?.let { d.put(Packet(it, p.kind == Avcc.KEY, -1)) }
                    Avcc.SEED -> seed(p.bytes)
                    Avcc.END -> ended = runCatching { Json.parseToJsonElement(String(p.bytes)) }.getOrNull().text("reason") ?: "ended"
                }
                true
            }
            d.close()
            val was = isLive
            isLive = false
            ended?.let { return stop("The device's lease has ended: $it") }
            if (status == 409) return stop(WEBRTC)
            failures = if (was) 0 else failures + 1
            if (failures > 5) return stop("The device cannot be watched now.")
            words = "Connecting…"
            if (status == 0) calls.online.first { it }
            delay(1_000)
        }
    }

    private fun seed(jpeg: ByteArray) {
        val picture = runCatching { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) }.getOrNull() ?: return
        scope.launch {
            if (isLive) return@launch
            raw = picture.width to picture.height
            shape()
            still = picture.asImageBitmap()
        }
    }

    private suspend fun simInput() {
        while (true) {
            // Its helper takes no input before the screen is captured, and only this begins that for sure.
            if (!device.only) calls.stream("/$vendor/helper/${enc(device.id)}/stream.mjpeg", query, 2_000) { _, _ -> false }
            val over = CompletableDeferred<Pair<Int, String>>()
            isAdmitted = false
            val s = calls.socket("/$vendor/helper/ws", query + mapOf("device" to device.id), object : SideEvents {
                override fun bytes(bytes: ByteArray) {
                    if (bytes.isEmpty()) return
                    when (bytes[0].toInt() and 0xff) {
                        0x83 -> scope.launch {
                            isAdmitted = true
                            hasInput = true
                        }
                        0x82 -> runCatching { Json.parseToJsonElement(String(bytes, 1, bytes.size - 1)) }.getOrNull()?.let { c -> scope.launch { screen(c) } }
                    }
                }

                override fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) {
                    over.complete(code to reason)
                }
            })
            if (s != null) {
                socket = s
                val (code, reason) = over.await()
                socket = null
                hasInput = false
                if (code == 4001) return stop("The device's lease has ended: ${reason.ifEmpty { "ended" }}")
            } else calls.online.first { it }
            delay(1_000)
        }
    }

    private fun screen(c: JsonElement) {
        hasInput = isAdmitted && c.text("inputUnavailable") != "true"
        c.text("orientation")?.let { orientation = it }
        val w = (c["width"] as? JsonPrimitive)?.doubleOrNull
        val h = (c["height"] as? JsonPrimitive)?.doubleOrNull
        if (w != null && h != null && raw == 0 to 0) raw = w.toInt() to h.toInt()
        shape()
    }

    // Input

    private fun sim(tag: Int, body: JsonElement) {
        val json = body.toString().toByteArray()
        val out = ByteArray(json.size + 1)
        out[0] = tag.toByte()
        json.copyInto(out, 1)
        if (hasInput) socket?.send(out, 0, out.size)
    }

    /** [x] and [y] from 0 to 1, in the picture as it stands. */
    fun touch(phase: Phase, x: Float, y: Float) {
        if (!hasInput) return
        if (isSim) {
            val (rx, ry) = if (device.ios && raw.first <= raw.second) Turn.raw(orientation, x, y) else x to y
            sim(0x03, buildJsonObject {
                put("type", phase.name.lowercase())
                put("x", rx)
                put("y", ry)
            })
        } else socket?.send(buildJsonObject {
            put("type", "touch")
            put("action", when (phase) { Phase.Begin -> "down"; Phase.Move -> "move"; Phase.End -> "up" })
            put("x", x)
            put("y", y)
        }.toString())
    }

    private var homeAt = 0L

    fun home() {
        val now = System.nanoTime() / 1_000_000
        val twice = now - homeAt < 400
        homeAt = if (twice) 0 else now
        if (twice) recents() else if (isSim) button("home") else plain("home")
    }

    fun recents() = if (isSim) button("app_switcher") else plain("recents")

    fun back() = if (isSim) button("back") else plain("back")

    fun power() = if (isSim) button("lock") else plain("power")

    private fun button(name: String) = sim(0x04, buildJsonObject { put("button", name) })

    private fun plain(type: String) {
        if (hasInput) socket?.send(buildJsonObject { put("type", type) }.toString())
    }

    /** Android only: a simulator takes keys, not words. */
    fun type(text: String) {
        if (!hasInput || isSim) return
        for (part in Turn.parts(text, 300).take(64)) socket?.send(buildJsonObject {
            put("type", "text")
            put("text", part)
        }.toString())
    }

    /** Android's key codes. */
    fun key(code: Int) {
        if (!isSim && hasInput) socket?.send(buildJsonObject {
            put("type", "key")
            put("keycode", code)
        }.toString())
    }

    fun rotate() {
        if (!device.ios) return
        val all = listOf("portrait", "landscape_left", "portrait_upside_down", "landscape_right")
        sim(0x07, buildJsonObject { put("orientation", all[(all.indexOf(orientation) + 1) % all.size]) })
    }

    override fun close() {
        hide()
        scope.cancel()
    }

    private companion object {
        const val WEBRTC = "This device streams only by WebRTC, which this app does not have. T3 on a computer shows it."
    }
}

internal object Turn {
    /** Where in the raw picture a touch on the upright one is. */
    fun raw(orientation: String, x: Float, y: Float): Pair<Float, Float> = when (orientation) {
        "landscape_left" -> y to 1 - x
        "landscape_right" -> 1 - y to x
        "portrait_upside_down" -> 1 - x to 1 - y
        else -> x to y
    }

    /** Of at most [most] bytes each, no character in two. */
    fun parts(text: String, most: Int): List<String> {
        val out = ArrayList<String>()
        val now = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            val n = if (c <= 0x7f) 1 else if (c <= 0x7ff) 2 else if (c <= 0xffff) 3 else 4
            if (bytes + n > most) {
                out += now.toString()
                now.clear()
                bytes = 0
            }
            now.appendCodePoint(c)
            bytes += n
            i += Character.charCount(c)
        }
        if (now.isNotEmpty()) out += now.toString()
        return out
    }
}

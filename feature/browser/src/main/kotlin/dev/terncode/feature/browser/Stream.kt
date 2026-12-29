package dev.terncode.feature.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.SideEvents
import dev.terncode.calls.Told
import dev.terncode.calls.asText
import dev.terncode.calls.double
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One tab of the machine's browser. [streams]: it can be watched from here. */
@Immutable
data class Tab(val id: String, val url: String, val title: String, val state: String, val about: String, val streams: Boolean, val canGoBack: Boolean, val canGoForward: Boolean, val zoom: Double, val scheme: String, val size: String = "") {
    val shown: String get() = title.ifEmpty { url.ifEmpty { "New tab" } }

    companion object {
        fun of(s: JsonElement): Tab {
            val n = s["navStatus"]
            return Tab(
                s.words("tabId"), n.words("url"), n.words("title"), n.words("_tag"), n.words("description"), s.text("runtime") == "server" || s.flag("headless"), s.flag("canGoBack"), s.flag("canGoForward"),
                s.double("zoomFactor") ?: 1.0, s.words("colorScheme").ifEmpty { "system" },
                if (s["viewport"].text("_tag") == "freeform") PageSize.Desktop.id else s["viewport"].words("presetId"),
            )
        }
    }
}

/** A server that runs on the machine. */
@Immutable
data class LocalServer(val url: String, val port: Int, val process: String, val pid: Int?, val own: Boolean)

/** The browser of a thread on its machine: tabs, and servers that run there. Main thread. */
@Stable
class TabsModel(val calls: MachineCalls, val threadId: String, private val tell: (String) -> Unit, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    val tabs = mutableStateListOf<Tab>()
    var servers by mutableStateOf<List<LocalServer>>(emptyList())
        private set
    var isKnown by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        scope.launch {
            calls.follow("subscribePreviewEvents").collect { t ->
                when (t) {
                    Told.Began -> list()
                    is Told.Value -> take(t.value)
                    is Told.Refused -> {
                        isKnown = true
                        tell(t.words)
                    }
                    else -> Unit
                }
            }
        }
        scope.launch {
            calls.follow("subscribeDiscoveredLocalServers").collect { t ->
                if (t is Told.Value) servers = (t.value.list("servers").ifEmpty { (t.value as? kotlinx.serialization.json.JsonArray).orEmpty() }).map { s ->
                    LocalServer(s.words("url"), s.int("port"), s.words("processName"), if (s["pid"] is JsonNull || s["pid"] == null) null else s.int("pid"), s["agent"].text("threadId") == threadId || s["terminal"].text("threadId") == threadId)
                }.sortedWith(compareBy({ !it.own }, { it.port }))
            }
        }
        list()
    }

    private fun list() {
        scope.launch {
            val answer = calls.ask("preview.list", buildJsonObject { put("threadId", threadId) })
            val json = answer.value
            isKnown = true
            if (json == null) return@launch answer.trouble(calls.name)?.let(tell).let { }
            tabs.clear()
            tabs.addAll(json.list("sessions").map { Tab.of(it) })
        }
    }

    private fun take(event: JsonElement) {
        if (event.text("threadId") != threadId) return
        val id = event.words("tabId")
        val at = tabs.indexOfFirst { it.id == id }
        when (event.text("type")) {
            "closed" -> if (at >= 0) tabs.removeAt(at)
            "opened", "navigated", "resized" -> event["snapshot"]?.let { s -> if (at >= 0) tabs[at] = Tab.of(s) else tabs.add(Tab.of(s)) }
            "failed" -> if (at >= 0) tabs[at] = tabs[at].copy(url = event.words("url"), title = event.words("title"), state = "LoadFailed", about = event.words("description"))
        }
    }

    fun open(url: String, then: (Tab) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val answer = calls.ask("preview.open", buildJsonObject {
                put("threadId", threadId)
                if (url.isNotBlank()) put("url", addressOf(url))
                put("runtime", "server")
            }, 60_000)
            busy = false
            if (answer is Answer.Given) then(Tab.of(answer.value)) else answer.trouble(calls.name)?.let(tell)
        }
    }

    fun close(t: Tab) = ask("preview.close") {
        put("threadId", threadId)
        put("tabId", t.id)
    }

    fun adjust(t: Tab, body: JsonObjectBuilder.() -> Unit) = ask("preview.adjust") {
        put("threadId", threadId)
        put("tabId", t.id)
        body()
    }

    /** [size] null: as large as there is room. */
    fun resize(t: Tab, size: PageSize?) = ask("preview.resize") {
        put("threadId", threadId)
        put("tabId", t.id)
        putJsonObject("viewport") {
            put("_tag", if (size == null) "fill" else if (size == PageSize.Desktop) "freeform" else "preset")
            size?.let {
                if (it != PageSize.Desktop) put("presetId", it.id)
                put("width", it.width)
                put("height", it.height)
            }
        }
    }

    fun stop(s: LocalServer) = ask("preview.stopLocalServer") {
        put("pid", s.pid ?: return@ask)
        put("port", s.port)
    }

    private fun ask(method: String, body: JsonObjectBuilder.() -> Unit) {
        scope.launch { calls.ask(method, buildJsonObject(body)).trouble(calls.name)?.let(tell) }
    }

    override fun close() = scope.cancel()
}

enum class Control { You, Agent, Other, Nobody, ReadOnly }

@Immutable
data class PageDialog(val type: String, val message: String, val start: String, val challenge: String?)

@Immutable
data class SelectMenu(val id: String, val options: List<Pair<String, Boolean>>, val now: Int)

/** One tab as it is seen. Main thread, but for the pictures. */
@Stable
class StreamModel(internal val calls: MachineCalls, internal val threadId: String, val tabId: String, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val decoder = Dispatchers.Default.limitedParallelism(1)
    var status by mutableStateOf("Connecting…")
        private set
    var trouble by mutableStateOf("")
        private set
    var command by mutableStateOf("")
        private set
    var control by mutableStateOf(Control.Nobody)
        private set
    var dialog by mutableStateOf<PageDialog?>(null)
        private set
    var select by mutableStateOf<SelectMenu?>(null)
        private set
    /** The page's file picker waits on the one in control (T3 `PreviewStreamFileChooser`). */
    var chooser by mutableStateOf<Chooser?>(null)
        private set

    /** A file the page downloaded, offered to the one in control. */
    var offered by mutableStateOf<Offered?>(null)
    var isGone by mutableStateOf(false)
        private set

    /** A tap landed in a field. */
    internal var editable: (Boolean) -> Unit = {}
    internal var pointer: (Float, Float) -> Unit = { _, _ -> }
    internal var clipboard: (String) -> Unit = {}

    /** The page's size in its own pixels. */
    internal var width = 0f
    internal var height = 0f

    /** The last picture; the one before may still be drawn. */
    internal var frame: Bitmap? = null
        private set
    internal var painted: () -> Unit = {}
    private var waiting: ByteArray? = null
    private var isDecoding = false
    private var socket: MachineSocket? = null
    private var running: Job? = null
    private var maxWidth = 0
    private var maxHeight = 0

    internal fun size(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == maxWidth && h == maxHeight)) return
        maxWidth = w
        maxHeight = h
        if (running == null) start()
    }

    /** Somebody looks. */
    fun woken() {
        if (running == null && maxWidth > 0) start()
    }

    /** Nobody looks: nothing comes. */
    fun rest() {
        running?.cancel()
        running = null
        socket?.close()
        socket = null
        status = "Connecting…"
    }

    fun start() {
        running?.cancel()
        socket?.close()
        trouble = ""
        command = ""
        running = scope.launch {
            var failures = 0
            while (true) {
                status = "Connecting…"
                val over = kotlinx.coroutines.CompletableDeferred<Triple<Int, String, Boolean>>()
                var opened = false
                val acks = java.util.concurrent.atomic.AtomicInteger()
                var mine: MachineSocket? = null
                val s = calls.socket("/api/preview-stream/ws", mapOf("threadId" to threadId, "tabId" to tabId, "maxWidth" to maxWidth.toString(), "maxHeight" to maxHeight.toString()), object : SideEvents {
                    override fun opened() {
                        opened = true
                    }

                    override fun bytes(bytes: ByteArray) {
                        // A picture that comes before the socket is known here is told of as soon as it is.
                        synchronized(acks) { mine?.send(ACK) ?: acks.incrementAndGet() }
                        picture(bytes)
                    }

                    override fun text(text: String) {
                        val json = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return
                        scope.launch { take(json) }
                    }

                    override fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) {
                        over.complete(Triple(code, reason, opened))
                    }
                })
                if (s == null) {
                    status = "${calls.name} is not there"
                    calls.online.first { it }
                    delay(1_000)
                    continue
                }
                synchronized(acks) {
                    mine = s
                    repeat(acks.getAndSet(0)) { s.send(ACK) }
                }
                socket = s
                val (code, reason, was) = over.await()
                socket = null
                control = Control.Nobody
                dialog = null
                select = null
                chooser = null
                when {
                    code == 4404 -> {
                        isGone = true
                        return@launch
                    }
                    code == 4503 -> {
                        val json = runCatching { Json.parseToJsonElement(reason) }.getOrNull()
                        trouble = if (json.text("need") == "libraries") "The machine misses libraries its browser needs. Run this once on it:" else "The machine does not let its browser run in a sandbox. Run this once on it:"
                        command = json.text("command") ?: "sudo npx t3 browser setup"
                        return@launch
                    }
                    was -> failures = 0
                    else -> failures++
                }
                if (failures > 5) {
                    trouble = "The browser on ${calls.name} cannot be watched now."
                    return@launch
                }
                delay(minOf(500L shl failures, 10_000))
            }
        }
    }

    private fun picture(jpeg: ByteArray) {
        synchronized(this) {
            if (isDecoding) {
                waiting = jpeg
                return
            }
            isDecoding = true
        }
        scope.launch(decoder) {
            var next: ByteArray? = jpeg
            while (next != null) {
                val bitmap = BitmapFactory.decodeByteArray(next, 0, next.size)
                if (bitmap != null) launch(scope.coroutineContext.minusKey(Job)) {
                    frame = bitmap
                    status = ""
                    painted()
                }
                next = synchronized(this@StreamModel) {
                    waiting.also {
                        waiting = null
                        if (it == null) isDecoding = false
                    }
                }
            }
        }
    }

    private fun take(m: JsonElement) {
        when (m.text("type")) {
            "viewport" -> {
                width = m.double("width")?.toFloat() ?: 0f
                height = m.double("height")?.toFloat() ?: 0f
                painted()
            }
            "control" -> {
                control = if (!m.flag("canOperate")) Control.ReadOnly else when (m.text("controller")) {
                    "you" -> Control.You
                    "agent" -> Control.Agent
                    "another-viewer" -> Control.Other
                    else -> Control.Nobody
                }
                val d = m["dialog"] as? JsonObject
                dialog = d?.let { PageDialog(it.words("type"), it.words("message"), it.words("defaultValue"), it.text("authChallengeId")) }
            }
            "probe" -> editable(m.flag("editable"))
            "pointer" -> pointer(m.double("x")?.toFloat() ?: 0f, m.double("y")?.toFloat() ?: 0f)
            "clipboard" -> clipboard(m.words("text"))
            "selectMenu" -> select = SelectMenu(m.words("id"), m.list("options").map { it.words("label") to !it.flag("disabled") }, m.int("selectedIndex"))
            "selectMenuClosed" -> if (select?.id == m.text("id")) select = null
            "fileChooser" -> m.text("id")?.let { chooser = Chooser(it, m.flag("multiple"), m.words("accept")) }
            "fileChooserClosed" -> if (chooser?.id == m.text("id")) chooser = null
            "download" -> m.text("id")?.let { offered = Offered(it, m.words("fileName").ifEmpty { "download" }, m.long("sizeBytes") ?: 0) }
        }
    }

    internal fun send(type: String, body: JsonObjectBuilder.() -> Unit = {}): Boolean {
        if (control == Control.ReadOnly || (type != "takeControl" && control != Control.You)) return false
        return socket?.send(buildJsonObject {
            put("type", type)
            body()
        }.toString()) == true
    }

    fun takeControl() = send("takeControl")
    fun release() = send("releaseControl")

    internal fun mouse(action: String, x: Float, y: Float, down: Boolean, clicks: Int = 1) = send("mouse") {
        put("action", action)
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("button", if (action == "move" && !down) "none" else "left")
        put("buttons", if (down) 1 else 0)
        put("clickCount", clicks)
        put("modifiers", 0)
    }

    internal fun tap(x: Float, y: Float) {
        send("probe") {
            put("x", x.toDouble())
            put("y", y.toDouble())
        }
        mouse("move", x, y, down = false, clicks = 0)
        mouse("down", x, y, down = true)
        mouse("up", x, y, down = false)
    }

    internal fun wheel(x: Float, y: Float, dx: Float, dy: Float) = send("wheel") {
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("deltaX", dx.toDouble())
        put("deltaY", dy.toDouble())
        put("modifiers", 0)
    }

    internal fun type(text: String) = send("text") { put("text", text) }

    internal fun key(key: String, code: String, number: Int, text: String? = null) {
        for (action in listOf("down", "up")) send("key") {
            put("action", action)
            put("key", key)
            put("code", code)
            put("keyCode", number)
            if (text != null && action == "down") put("text", text)
            put("modifiers", 0)
        }
    }

    fun navigate(url: String) = send("navigate") { put("url", addressOf(url)) }
    fun history(by: Int) = send("history") { put("delta", by) }
    fun reload(hard: Boolean) = send("reload") { if (hard) put("ignoreCache", true) }
    fun pick(m: SelectMenu, index: Int) = send("selectMenu") {
        put("id", m.id)
        put("index", index)
    }

    fun answer(d: PageDialog, accept: Boolean, text: String = "", user: String = "", password: String = "") = send("dialog") {
        put("accept", accept)
        if (d.type == "prompt" && accept) put("promptText", text)
        if (d.challenge != null) {
            put("authChallengeId", d.challenge)
            put("username", user)
            put("password", password)
        }
    }

    override fun close() {
        scope.cancel()
        socket?.close()
    }
}

/** The page as pictures. One finger scrolls it, two zoom what is seen here, a tap is a click. */
@SuppressLint("ViewConstructor")
internal class StreamView(context: Context, private val model: StreamModel) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC3B82F6.toInt() }
    private val place = Matrix()
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var agentX = -1f
    private var agentY = -1f
    private var wantsKeyboard = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Page of the machine's browser"
        model.painted = { invalidate() }
        model.pointer = { x, y ->
            agentX = x
            agentY = y
            invalidate()
        }
        model.editable = { if (it && wantsKeyboard) showKeyboard() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = model.size(w, h)

    /** How the page's pixels become this view's. */
    private fun scale(): Float = if (model.width <= 0) 1f else width / model.width * zoom
    private fun left() = panX
    private fun top(): Float = if (model.height * scale() < height) 0f else panY

    private fun keep() {
        val s = scale()
        panX = panX.coerceIn(minOf(0f, width - model.width * s), 0f)
        panY = panY.coerceIn(minOf(0f, height - model.height * s), 0f)
    }

    override fun onDraw(canvas: Canvas) {
        val b = model.frame ?: return
        if (model.width <= 0) return
        canvas.clipRect(0, 0, width, height)
        val s = scale()
        place.setScale(model.width * s / b.width, model.height * s / b.height)
        place.postTranslate(left(), top())
        canvas.drawBitmap(b, place, paint)
        if (agentX >= 0 && model.control == Control.Agent) canvas.drawCircle(left() + agentX * s, top() + agentY * s, 6 * resources.displayMetrics.density, dot)
    }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val before = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 6f)
            val f = zoom / before
            panX = d.focusX - (d.focusX - panX) * f
            panY = d.focusY - (d.focusY - panY) * f
            keep()
            invalidate()
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (model.width <= 0) return true
            wantsKeyboard = true
            model.tap((e.x - left()) / scale(), (e.y - top()) / scale())
            performClick()
            return true
        }

        override fun onScroll(first: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaler.isInProgress) return true
            val s = scale()
            // What is zoomed here moves first; the rest scrolls the page.
            val x0 = panX
            val y0 = panY
            panX -= dx
            panY -= dy
            keep()
            val restX = dx - (x0 - panX)
            val restY = dy - (y0 - panY)
            if (abs(restX) > 0.5f || abs(restY) > 0.5f) model.wheel((e.x - left()) / s, (e.y - top()) / s, restX / s, restY / s)
            invalidate()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (text.toString() == "\n") enter() else model.type(text.toString())
                return true
            }

            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                repeat(minOf(before, 50)) { model.key("Backspace", "Backspace", 8) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event)
                return true
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                enter()
                return true
            }
        }
    }

    private fun enter() = model.key("Enter", "Enter", 13, "\r")

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> enter()
            KeyEvent.KEYCODE_DEL -> model.key("Backspace", "Backspace", 8)
            KeyEvent.KEYCODE_FORWARD_DEL -> model.key("Delete", "Delete", 46)
            KeyEvent.KEYCODE_TAB -> model.key("Tab", "Tab", 9)
            KeyEvent.KEYCODE_ESCAPE -> model.key("Escape", "Escape", 27)
            KeyEvent.KEYCODE_DPAD_LEFT -> model.key("ArrowLeft", "ArrowLeft", 37)
            KeyEvent.KEYCODE_DPAD_UP -> model.key("ArrowUp", "ArrowUp", 38)
            KeyEvent.KEYCODE_DPAD_RIGHT -> model.key("ArrowRight", "ArrowRight", 39)
            KeyEvent.KEYCODE_DPAD_DOWN -> model.key("ArrowDown", "ArrowDown", 40)
            else -> {
                val c = event.unicodeChar
                if (keyCode == KeyEvent.KEYCODE_BACK || c <= 0) return super.onKeyDown(keyCode, event)
                model.type(String(Character.toChars(c)))
            }
        }
        return true
    }
}

private const val ACK = """{"type":"ack"}"""

/** T3's own presets, one of each kind. */
enum class PageSize(val id: String, val label: String, val width: Int, val height: Int) {
    Phone("pixel-7", "Phone, 412 × 915", 412, 915),
    Tablet("ipad-mini", "Tablet, 768 × 1024", 768, 1024),
    Desktop("laptop", "Desktop", 1440, 900),
}

package dev.terncode.testing

import dev.terncode.testing.EnvironmentFault as Fault
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.session.Handle
import dev.terncode.testing.session.SessionUnderTest
import dev.terncode.testing.session.ThreadAnswer
import dev.terncode.testing.session.ThreadWatcher
import dev.terncode.testing.session.ValueSink
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class Poisoned : RuntimeException()

/** A toy's thread: the values it saw and a hash of them. [isOwn]: only the outbox wants it. */
internal class ToySession(private val environment: ToyEnvironment, val threadId: String, val isOwn: Boolean, private val watcher: ThreadWatcher) : SessionUnderTest {
    private val ports = environment.ports
    private val fault = environment.fault
    private val values = ArrayList<String>()
    private val rows = ToyRows()
    private var hash = 0L
    private var cursor = 0L
    private var held: ArrayList<String>? = null
    private var stream: Handle? = null
    private var generation = 0
    private var fromSnapshot = false
    private var error: String? = null
    private var saving: Handle? = null
    private var isLoaded = false
    private var failures = 0
    private var pages = 0
    private var poison: String? = null
    var isClosed = false

    fun load() = ports.cache.load(threadId) { text ->
        if (!isClosed || fault == Fault.LateCache) {
            val mayRestore = values.isEmpty() || fault == Fault.CacheOverwrites
            if (text != null && mayRestore) restore(text)
            val isFirst = !isLoaded
            isLoaded = true
            tell()
            if (environment.isConnected && (isFirst && stream == null)) subscribe()
        }
    }

    private fun restore(text: String) {
        reset()
        text.lines().drop(1).forEach(::take)
        cursor = text.lines().first().toLong()
    }

    private fun text() = (listOf(cursor.toString()) + values).joinToString("\n")

    fun subscribe() {
        if (!isLoaded && fault != Fault.CacheOverwrites) return
        if (fault == Fault.StopsAsking && isOwn && failures > 5) return
        unsubscribe()
        held = ArrayList()
        val mine = ++generation
        val sink = object : ValueSink {
            override fun received(values: List<String>) {
                if (mine == generation && !isClosed || fault == Fault.LateValue) this@ToySession.received(values)
            }

            override fun failed(message: String) {
                if (mine == generation && !isClosed || fault == Fault.LateFailure) refused(message, isBarred = false)
            }

            override fun unauthorized(message: String) {
                if (mine == generation && !isClosed) refused(message, isBarred = true)
            }

            override fun receivedWithPoison(values: List<String>, at: Int) {
                poison = values[at]
                if (mine == generation && !isClosed) this@ToySession.received(values)
            }
        }
        stream = ports.server.subscribe(threadId, cursor.takeIf { values.isNotEmpty() && !fromSnapshot }, sink)
    }

    private fun unsubscribe() {
        stream?.cancel()
        stream = null
        generation++
        held = null
    }

    fun connected() {
        if (fault != Fault.WaitOutlivesSocket || failures == 0) return subscribe()
        ports.clock.after(wait()) { if (!isClosed && environment.isConnected && stream == null) subscribe() }
    }

    fun disconnected() {
        unsubscribe()
        if (fault != Fault.PagesOnceEver) pages = 0
        if (fault != Fault.WaitOutlivesSocket) failures = 0
    }

    /** What it showed says nothing about what just happened. */
    fun lookAgain() {
        ports.clock.after(0) { if (!isClosed && environment.isConnected) subscribe() }
    }

    private fun refused(message: String, isBarred: Boolean) {
        error = if (fault == Fault.BusyIsNewer) NEWER else message
        again()
        if (!isBarred) ports.server.thread(threadId) { answer ->
            if (answer == ThreadAnswer.Missing && !isClosed && fault != Fault.IgnoresMissing) environment.gone(threadId)
            else if (answer != ThreadAnswer.Missing && !isClosed) environment.failed(threadId, isBarred = false)
        }
        if (isBarred) environment.failed(threadId, isBarred = fault != Fault.BarredIsFailure)
    }

    private fun wait(): Long = when (fault) {
        Fault.AsksFast, Fault.SameWaits -> 1_000
        else -> minOf(1_000L shl minOf(failures, 6), 60_000L)
    }

    private fun again() {
        unsubscribe()
        val delay = wait()
        failures++
        if (fault == Fault.AsksOnce && failures > 2) return
        val mine = generation
        ports.clock.after(delay) { if ((!isClosed && mine == generation || fault == Fault.LateFailure) && environment.isConnected && stream == null) subscribe() }
    }

    private fun received(batch: List<String>) {
        for (value in batch) if (isBroken(value)) {
            val good = batch.takeWhile { !isBroken(it) }
            if (good.isNotEmpty() && fault != Fault.SkipsFailed) deliver(good)
            if (fault == Fault.SkipsFailed) return deliver(batch.filter { !isBroken(it) })
            return broken(value)
        }
        deliver(batch)
    }

    private fun broken(value: String) {
        if (fault == Fault.SavesCursorOfFailed) sequenceIn(value)?.let { cursor = it }
        val isSnapshot = "\"kind\":\"snapshot\"" in value
        if (isSnapshot) error = if (fault == Fault.SaysWhatFailed) "Unexpected JSON token at offset 12" else NEWER
        if (isSnapshot && fault == Fault.ForgetsShown) reset()
        fromSnapshot = true
        again()
        if (isSnapshot) tell()
        if (isSnapshot) environment.failed(threadId, isBarred = false)
    }

    private fun deliver(batch: List<String>) {
        val waiting = held
        val end = batch.indexOfFirst { RawJson.kind(it) == "synchronized" }
        if (waiting != null && end < 0) {
            waiting += batch
            if (fault == Fault.SavesHeld) ports.cache.save(threadId, (listOf("${sequenceIn(batch.last()) ?: cursor}") + values).joinToString("\n"))
            return
        }
        held = null
        commit(waiting.orEmpty() + batch.filter { RawJson.kind(it) != "synchronized" }, isLookUp = waiting != null)
    }

    private fun commit(batch: List<String>, isLookUp: Boolean) {
        if (fault == Fault.SavesCursorFirst && batch.isNotEmpty()) sequenceIn(batch.last())?.let { next ->
            if (next > cursor) ports.cache.save(threadId, (listOf("$next") + values).joinToString("\n"))
        }
        val before = text()
        try {
            batch.forEach(::take)
        } catch (_: Poisoned) {
            return rollBack(before)
        }
        if (fault != Fault.ErrorStays) error = null
        failures = 0
        saving?.cancel()
        saving = ports.clock.after(500) { save() }
        if (isLookUp) fromSnapshot = false
        environment.tell(threadId, facts(), isLookUp)
        tell()
        pageBack()
    }

    private fun rollBack(before: String) {
        val past = cursor
        if (fault != Fault.HalfApplied) restore(before)
        if (fault == Fault.SavesPastFailed) ports.cache.save(threadId, text().replaceBefore('\n', "$past"))
        if (fault != Fault.ResumesAfterFailed) fromSnapshot = true
        if (fault == Fault.FailedIsSkipped) { cursor = past; return }
        again()
    }

    private fun facts() = ThreadFacts(rows.messages.toSet(), rows.requests.toSet(), rows.isComplete || fault == Fault.FirstWindowIsAll, rows.oldestAt)

    /** The window does not reach back as far as the outbox must look: at most five pages on one connection. */
    private fun pageBack() {
        val most = when (fault) {
            Fault.NoPages -> 0
            Fault.OnePage -> 1
            Fault.PagesWithoutEnd -> 1_000
            else -> 5
        }
        val isNeeded = environment.rules?.mustLookBack(threadId) == true || fault == Fault.PagesAlways
        if (rows.isComplete || pages >= most || !isNeeded || isClosed) return
        pages++
        val mine = generation
        ports.server.history(threadId, rows.cursor) { page ->
            if (page != null && mine == generation && !isClosed) {
                rows.page(RawJson.parse(page))
                if (fault != Fault.PageIsNoLookUp) environment.tell(threadId, facts(), isLookUp = false)
                pageBack()
            }
        }
    }

    private fun take(value: String) {
        val sequence = RawJson.sequence(value)
        if (sequence == null) reset() else if (sequence <= cursor) return
        cursor = sequence ?: RawJson.snapshotSequence(value)!!
        if (value == poison) {
            poison = null
            throw Poisoned()
        }
        values += value
        hash = hash * 31 + value.hashCode()
        rows.take(RawJson.parse(value))
    }

    private fun reset() {
        values.clear()
        hash = 0
        rows.clear()
    }

    private fun tell() {
        if (isClosed && fault == null) return
        try {
            watcher.changed()
        } catch (failed: RuntimeException) {
            when (fault) {
                Fault.WatcherIsStreamError -> { fromSnapshot = true; again() }
                Fault.WatcherStopsCommit -> throw failed
                else -> Unit
            }
        }
    }

    private fun save() {
        saving = null
        if (isClosed && fault != Fault.SavesLate || values.isEmpty()) return
        ports.cache.save(threadId, text())
    }

    /** What was committed is saved, and from here on nothing arrives. */
    fun end() {
        if (isClosed) return
        if (fault != Fault.SavesLate) { saving?.cancel(); if (saving != null) save() }
        if (fault != Fault.LateValue && fault != Fault.LateFailure) unsubscribe() else stream?.cancel()
        isClosed = true
    }

    override fun close() = environment.closedByUser(this)

    override fun cursor() = cursor

    override fun view() = JsonObject(mapOf("hash" to JsonPrimitive(hash))).toString()

    override fun error() = error

    override fun loadEarlier() = ports.server.history(threadId) { page ->
        if (page != null && (!isClosed || fault == Fault.LateHistory)) { hash = hash * 31 + page.hashCode(); changedAside() }
    }

    override fun reconcilePendingWork() = ports.server.turnItem(threadId, "item") { item ->
        if (item != null && (!isClosed || fault == Fault.LateTurnItem)) { hash = hash * 31 + item.hashCode(); changedAside() }
    }

    private fun changedAside() {
        try { watcher.changed() } catch (_: RuntimeException) { }
        ports.cache.save(threadId, text())
    }

    private companion object {
        const val NEWER = "This thread uses a newer protocol."
    }
}

/** What a toy knows of a thread's rows, messages and requests. */
internal class ToyRows {
    val messages = HashSet<String>()
    val requests = HashSet<String>()
    var isComplete = true
        private set
    var oldestAt: Long? = null
        private set
    var cursor: String? = null
        private set

    fun clear() {
        messages.clear()
        requests.clear()
        isComplete = true
        oldestAt = null
        cursor = null
    }

    fun take(value: JsonObject) {
        (value["projection"] as? JsonObject)?.let { snapshot(value, it) }
        val event = value["event"] as? JsonObject ?: return
        val payload = event["payload"] as? JsonObject ?: return
        val id = payload.text("id") ?: return
        when (event.text("type")) {
            "message.updated" -> messages += id
            "runtime-request.updated" -> if (payload.text("status") == "pending") requests += id else requests -= id
        }
    }

    private fun snapshot(value: JsonObject, projection: JsonObject) {
        for (message in projection["messages"] as? JsonArray ?: JsonArray(emptyList())) message.jsonObject.text("id")?.let { messages += it }
        rows(projection["visibleTurnItems"])
        paging(value, "historyCursor")
    }

    fun page(page: JsonObject) {
        rows(page["items"])
        paging(page, "nextCursor")
    }

    private fun paging(value: JsonObject, name: String) {
        cursor = value.text(name)
        isComplete = value.text("hasMoreHistory") != "true"
    }

    private fun rows(list: Any?) {
        val items = (list as? JsonArray).orEmpty().mapNotNull { it.jsonObject["item"] as? JsonObject }
        items.mapNotNull { it.text("messageId") }.forEach { messages += it }
        items.firstOrNull()?.text("startedAt")?.let { oldestAt = Instant.parse(it).toEpochMilli() }
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
}

private fun sequenceIn(value: String): Long? = Regex("\"sequence\":(\\d+)").find(value)?.groupValues?.get(1)?.toLong()

private fun isBroken(value: String): Boolean = try {
    val parsed = RawJson.parse(value)
    val isSnapshot = parsed["kind"]?.jsonPrimitive?.content == "snapshot"
    "\"ordinal\":\"first\"" in value || RawJson.kind(value).isEmpty() || isSnapshot && (parsed["projection"] as? JsonObject)?.get("thread") !is JsonObject
} catch (_: RuntimeException) {
    true
}

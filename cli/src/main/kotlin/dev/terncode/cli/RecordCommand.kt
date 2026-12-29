package dev.terncode.cli

import java.net.URLEncoder
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A scripted scenario on a fresh thread, recorded from the first frame of each socket. */
class Recording(private val context: Context, val recorder: Recorder, private val projectId: String) {
    private var sockets = 0
    val threadId = newId("thread")

    /** A socket with config and shell subscribed first, as the official client does. */
    suspend fun socket(ambient: Boolean = false, recorded: Boolean = true): RpcSocket {
        val socket = context.connect(if (recorded) recorder.tap(sockets++) else WireTap { _, _ -> })
        if (ambient) {
            socket.call(Payloads.CONFIG, Payloads.config)
            socket.call(Payloads.SHELL, Payloads.shell())
        }
        return socket
    }

    suspend fun create(socket: RpcSocket, title: String): ThreadFollower {
        socket.dispatch(Payloads.createThread(threadId, projectId, title))
        return ThreadFollower(socket, threadId).also { it.until { live } }
    }

    suspend fun send(socket: RpcSocket, prompt: String, mode: String = "start_immediately", target: String? = null) =
        socket.dispatch(Payloads.send(threadId, "Please go on. $prompt", Payloads.mode(mode, target)))

    fun http(path: String): HttpBody = context.environment.getText(path).also { recorder.http(path, it) }
}

object RecordCommand : Command {
    override val name = "record"
    override val usage = "<scenario...|all>   writes fixtures/sessions/<scenario>.jsonl"

    private val scenarios: Map<String, suspend Recording.() -> Unit> = linkedMapOf(
        "short" to { oneRun("[tern:echo]", "Short thread", ambient = true) },
        "stream-tools" to { oneRun("[tern:tour delay=40]", "Streaming run with tools") },
        "approval" to { answered("[tern:approval]") { s, id -> s.dispatch(Payloads.approve(threadId, id, "accept")) } },
        "question" to { answered("[tern:question]") { s, id -> s.dispatch(Payloads.answer(threadId, id, mapOf("direction" to "South"))) } },
        "failed" to { oneRun("[tern:fail]", "Failed run") },
        "interrupt" to { interrupted() },
        "queue-steer" to { queueAndSteer() },
        "resume-small" to { resume("[tern:stream bytes=600 delay=5]") },
        "resume-large" to { resume("[tern:many count=60 delay=1]") },
        "paging" to { paging() },
        "reopen" to { reopen() },
        "fork" to { fork() },
        "rollback" to { rollback() },
        "delete" to { delete() },
        "shell" to { shellChanges() },
    )

    override suspend fun run(context: Context, args: Args): Int {
        val names = if (args.at(0, "scenario") == "all") scenarios.keys else args.positional
        val probe = context.connect()
        val shell = probe.shellSnapshot()
        probe.close()
        val project = (shell.getValue("projects") as JsonArray).map { it.jsonObject }.first { it.text("title") == "harbour" }
        var failed = 0
        for (name in names) {
            val body = scenarios[name] ?: throw UsageException("unknown scenario $name")
            context.recorder("sessions/$name.jsonl").use { recorder ->
                recorder.note("session", mapOf("scenario" to JsonPrimitive(name), "server" to JsonPrimitive(context.environment.descriptor().text("serverVersion")), "protocol" to JsonPrimitive(PROTOCOL)))
                try {
                    Recording(context, recorder, checkNotNull(project.text("id"))).body()
                    println("$name ok")
                } catch (e: Exception) {
                    failed++
                    recorder.note("failed: ${e.message}")
                    println("$name FAILED ${e.javaClass.simpleName} ${e.message}")
                }
            }
        }
        return if (failed == 0) 0 else 1
    }

    private suspend fun Recording.oneRun(prompt: String, title: String, ambient: Boolean = false) {
        val socket = socket(ambient)
        val thread = create(socket, title)
        send(socket, prompt)
        thread.ended(1)
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.answered(prompt: String, answer: suspend Recording.(RpcSocket, String) -> Unit) {
        val socket = socket()
        val thread = create(socket, "Request to the user")
        send(socket, prompt)
        val (requestId, _) = thread.pending()
        delay(300)
        answer(socket, requestId)
        thread.ended(1)
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.interrupted() {
        val socket = socket()
        val thread = create(socket, "Stopped run")
        send(socket, "[tern:hold ms=30000]")
        thread.until { runs.isNotEmpty() }
        delay(1500)
        socket.dispatch(Payloads.interrupt(threadId, thread.runs.keys.last()))
        thread.ended(1)
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.queueAndSteer() {
        val socket = socket()
        val thread = create(socket, "Queue and steer")
        send(socket, "[tern:hold ms=2500]")
        thread.until { runs.isNotEmpty() }
        delay(800)
        send(socket, "[tern:echo]", "queue_after_active")
        thread.until { runs.size >= 2 }
        send(socket, "[tern:echo seed=3]", "steer_active", thread.runs.keys.first())
        thread.ended(2)
        settleAndClose(socket, thread)
    }

    /** Leaves at a cursor, lets runs pass unseen, then resumes on a second socket. */
    private suspend fun Recording.resume(prompt: String) {
        val first = socket()
        val thread = create(first, "Resume")
        send(first, "[tern:echo]")
        thread.ended(1)
        val cursor = thread.cursor
        settleAndClose(first, thread)
        recorder.note("left at cursor", mapOf("cursor" to JsonPrimitive(cursor)))
        val other = socket(recorded = false)
        val watcher = ThreadFollower(other, threadId)
        send(other, prompt)
        watcher.ended(2)
        settleAndClose(other, watcher)
        val again = socket()
        val resumed = ThreadFollower(again, threadId, after = cursor)
        resumed.until { live }
        recorder.note("resumed", mapOf("kinds" to JsonPrimitive(resumed.kinds.toString())))
        settleAndClose(again, resumed)
    }

    private suspend fun Recording.paging() {
        val socket = socket(recorded = false)
        val thread = create(socket, "Long thread with paging")
        // Over 10 user turns so the window pages, and one run with over 150 work items so work is deferred.
        val prompts = List(6) { "[tern:echo seed=${it + 1}]" } + "[tern:many count=210 delay=1]" + List(6) { "[tern:echo seed=${it + 20}]" }
        prompts.forEachIndexed { i, prompt ->
            send(socket, prompt)
            thread.ended(i + 1)
        }
        settleAndClose(socket, thread)
        val fresh = socket()
        val follower = ThreadFollower(fresh, threadId)
        follower.until { live }
        val first = http("/api/orchestration/threads/$threadId/bounded")
        val cursor = Json.parseToJsonElement(first.text).jsonObject.text("historyCursor")
        if (cursor != null) http("/api/orchestration/threads/$threadId/history?compactIds=1&cursor=" + URLEncoder.encode(cursor, "UTF-8"))
        http("/api/orchestration/threads/$threadId/bounded?compactIds=1&compactTurnItems=1")
        http("/api/orchestration/shell")
        settleAndClose(fresh, follower)
    }

    /** Only the reopening is recorded: one snapshot that holds plans, requests and most item types. */
    private suspend fun Recording.reopen() {
        val socket = socket(recorded = false)
        val thread = create(socket, "Reopened")
        send(socket, "[tern:tour delay=2]")
        thread.ended(1)
        send(socket, "[tern:approval delay=2]")
        socket.dispatch(Payloads.approve(threadId, thread.pending().first, "decline"))
        thread.ended(2)
        send(socket, "[tern:question delay=2]")
        socket.dispatch(Payloads.answer(threadId, thread.pending().first, mapOf("direction" to "Stay")))
        thread.ended(3)
        send(socket, "[tern:approval delay=2]")
        thread.pending()
        settleAndClose(socket, thread)
        val fresh = socket()
        val follower = ThreadFollower(fresh, threadId)
        follower.until { live }
        settleAndClose(fresh, follower)
    }

    private suspend fun Recording.fork() {
        val socket = socket()
        val thread = create(socket, "Fork source")
        send(socket, "[tern:echo]")
        thread.ended(1)
        val target = newId("thread")
        socket.dispatch(Payloads.simple("thread.fork", threadId) {
            put("createdBy", "user"); put("creationSource", "mobile"); put("sourceThreadId", threadId); put("targetThreadId", target)
            put("sourcePoint", buildJsonObject { put("type", "run"); put("runId", thread.runs.keys.first()) })
        })
        val forked = ThreadFollower(socket, target)
        forked.until { live }
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.rollback() {
        val socket = socket()
        val thread = create(socket, "Rolled back")
        send(socket, "[tern:edit]")
        thread.ended(1)
        send(socket, "[tern:edit seed=4]")
        thread.ended(2)
        val projection = socket.request("orchestration.getThreadProjection", buildJsonObject { put("threadId", threadId) })!!.jsonObject
        val checkpoint = (projection.getValue("checkpoints") as JsonArray).first().jsonObject
        socket.dispatch(Payloads.simple("checkpoint.rollback", threadId) {
            put("restoreFiles", false); put("scopeId", checkpoint.text("scopeId")); put("checkpointId", checkpoint.text("id"))
        })
        delay(3000)
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.delete() {
        val socket = socket()
        val thread = create(socket, "Deleted")
        send(socket, "[tern:echo]")
        thread.ended(1)
        socket.dispatch(Payloads.simple("thread.delete", threadId))
        delay(1500)
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.shellChanges() {
        val socket = socket(ambient = true)
        val thread = create(socket, "Shell changes")
        send(socket, "[tern:echo]")
        thread.ended(1)
        for (type in listOf("thread.pin", "thread.unpin", "thread.mark-unread", "thread.settle", "thread.unsettle", "thread.archive", "thread.unarchive")) {
            runCatching { socket.dispatch(Payloads.simple(type, threadId) { if (type == "thread.unsettle") put("reason", "user") }) }.onFailure { recorder.note("$type refused: ${it.message}") }
            delay(250)
        }
        runCatching { socket.dispatch(Payloads.simple("thread.snooze", threadId) { put("snoozedUntil", "2030-01-01T00:00:00.000Z") }) }
            .onFailure { recorder.note("thread.snooze refused: ${it.message}") }
        settleAndClose(socket, thread)
    }

    private suspend fun Recording.settleAndClose(socket: RpcSocket, thread: ThreadFollower) {
        delay(600)
        thread.close()
        delay(200)
        socket.close()
    }
}

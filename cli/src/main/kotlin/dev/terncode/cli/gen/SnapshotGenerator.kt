package dev.terncode.cli.gen

import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A thread snapshot as the server sends it to a client with the official flags: local items only in the visible
 * rows, bodies blanked where a message carries them, ids in a table. Key order follows the recordings. The same
 * shape and seed give the same bytes. `tools/oracle` decodes the result with T3's own codec.
 */
class SnapshotGenerator(private val shape: ThreadShape) {
    private val random = Random(shape.seed)
    private val text = SynthText(random)
    private val thread = "thread-${uuid()}"
    private val native = "tern-${random.nextInt(10_000, 99_999)}-${random.nextLong(1L shl 40).toString(36)}-1"
    private val providerThread = "provider-thread:provider:acpRegistry:native-thread:pending%3A${enc(run(1))}"
    private val messages = ArrayList<JsonObject>()
    private val nodes = ArrayList<JsonObject>()
    private val rows = ArrayList<JsonObject>()
    private var clock = 1_790_000_000_000L

    fun generate(): JsonObject {
        val plan = (1..shape.runs).map { ArrayList<String>() }
        val user = minOf(shape.counts["user_message"] ?: 0, shape.runs)
        val closing = minOf(shape.counts["checkpoint"] ?: 0, shape.runs)
        val middle = shape.counts.filterKeys { it != "user_message" && it != "checkpoint" }.flatMap { (type, n) -> List(n) { type } }.shuffled(random)
        for (r in 0 until user) plan[r].add("user_message")
        middle.forEach { plan[random.nextInt(plan.size)].add(it) }
        for (r in 0 until closing) plan[r].add("checkpoint")
        plan.forEachIndexed { index, types -> types.forEachIndexed { i, type -> row(index + 1, i + 1, type) } }
        val projection = projection()
        val ids = ArrayList<String>()
        val interned = IdInterner(ids).container(projection)
        return buildJsonObject {
            put("kind", "snapshot"); put("snapshotSequence", 100_000 + rows.size); put("projection", interned)
            put("historyCursor", JsonNull); put("hasMoreHistory", false); put("latestLocalTurnOrdinal", shape.runs * 1_000_000L + 999)
            put("turnItemsOmitLocalVisible", true); put("ids", JsonArray(ids.map(::JsonPrimitive)))
        }
    }

    private fun row(run: Int, index: Int, type: String) {
        val id = "turn-item:provider:acpRegistry:native-item:provider-instance%3AternFake%3A$native%3Aturn%3A$run%3A$type%3A$index"
        val node = "node:$id"
        val at = tick()
        val done = tick()
        if (type != "user_message" && type != "checkpoint") nodes.add(node(node, run, type, at, done))
        rows.add(buildJsonObject {
            put("position", rows.size); put("visibility", "local"); put("sourceThreadId", thread); put("sourceItemId", id)
            putJsonObject("item") {
                put("id", id); put("threadId", thread); put("runId", run(run)); put("nodeId", node); put("providerThreadId", providerThread)
                put("providerTurnId", "provider-turn:$native:$run")
                putJsonObject("nativeItemRef") { put("driver", "acpRegistry"); put("nativeId", "$native:turn:$run:$type:$index"); put("strength", "weak") }
                put("parentItemId", JsonNull); put("ordinal", run * 1_000_000L + index); put("status", "completed")
                put("title", if (type in TITLED) JsonPrimitive(text.sentence(4)) else JsonNull)
                put("startedAt", at); put("completedAt", done); put("updatedAt", done)
                if (type == "user_message") { put("createdBy", "user"); put("creationSource", "mobile") }
                put("type", type)
                body(type, run, index, node, done)
            }
        })
    }

    private fun JsonObjectBuilder.body(type: String, run: Int, index: Int, node: String, at: String) {
        when (type) {
            "user_message" -> { put("messageId", message(run, index, node, "user", text.markdown(shape.userText.draw(random)), at)); put("inputIntent", "turn_start"); omittedText(); putJsonArray("attachments") {} }
            "assistant_message" -> { put("messageId", message(run, index, node, "assistant", text.markdown(shape.assistantText.draw(random)), at)); omittedText(); put("streaming", false) }
            "reasoning" -> { put("text", text.plain(shape.reasoningText.draw(random))); put("streaming", false) }
            "command_execution" -> { put("input", text.command(shape.commandInput.draw(random))); put("outputOmitted", true); put("exitCode", if (random.nextInt(12) == 0) 1 else 0) }
            "file_change" -> { put("fileName", "src/step${random.nextInt(400)}.ts"); put("additions", random.nextInt(60)); put("deletions", random.nextInt(40)); put("diffStr", text.diff(shape.diff.draw(random))) }
            "dynamic_tool" -> { put("toolName", "Read src/step${random.nextInt(400)}.ts"); putJsonObject("input") { put("path", "src/step${random.nextInt(400)}.ts") }; put("outputOmitted", true) }
            "file_search" -> { put("pattern", text.sentence(1).dropLast(1)); putJsonArray("results") { repeat(random.nextInt(6)) { add(buildJsonObject { put("fileName", "src/step$it.ts"); put("line", 1 + random.nextInt(200)); put("preview", text.sentence(6)) }) } } }
            "web_search" -> { putJsonArray("patterns") { add(text.sentence(3)) }; putJsonArray("results") { add(buildJsonObject { put("title", text.sentence(4)); put("url", "https://tides.example.invalid/${random.nextInt(999)}") }) } }
            "todo_list" -> { put("planId", "plan:$run:$index"); putJsonArray("steps") { repeat(5) { add(buildJsonObject { put("id", "step-$it"); put("text", text.sentence(5)); put("status", "completed") }) } } }
            "checkpoint" -> { put("checkpointId", checkpoint(run)); put("scopeId", SCOPE + thread); putJsonArray("files") { files(run) } }
        }
    }

    private fun JsonObjectBuilder.omittedText() { put("text", ""); put("textOmitted", true) }

    private fun message(run: Int, index: Int, node: String, role: String, body: String, at: String): String {
        val id = if (role == "user") "msg-${uuid()}" else "message:provider:acpRegistry:native-item:provider-instance%3AternFake%3A$native%3Aturn%3A$run%3Aassistant%3A$index"
        messages.add(buildJsonObject {
            put("createdBy", if (role == "user") "user" else "agent"); put("creationSource", if (role == "user") "mobile" else "provider")
            put("id", id); put("threadId", thread); put("runId", run(run)); put("nodeId", node); put("role", role); put("text", body)
            putJsonArray("attachments") {}; put("streaming", false); put("createdAt", at); put("updatedAt", at)
        })
        return id
    }

    private fun node(id: String, run: Int, kind: String, at: String, done: String) = buildJsonObject {
        put("id", id); put("threadId", thread); put("runId", run(run)); put("parentNodeId", root(run)); put("rootNodeId", root(run))
        put("kind", if (kind == "assistant_message" || kind == "reasoning") kind else "tool_call"); put("status", "completed"); put("countsForRun", false)
        put("providerThreadId", providerThread); put("providerTurnId", "provider-turn:$native:$run"); put("nativeItemRef", JsonNull)
        put("runtimeRequestId", JsonNull); put("checkpointScopeId", JsonNull); put("startedAt", at); put("completedAt", done)
    }

    private fun projection() = buildJsonObject {
        val at = tick()
        putJsonObject("thread") {
            put("createdBy", "user"); put("creationSource", "mobile"); put("id", thread); put("projectId", "project-${uuid()}"); put("title", "Synthetic ${shape.name}")
            put("providerInstanceId", "ternFake"); put("modelSelection", MODEL); put("runtimeMode", "full-access"); put("interactionMode", "default")
            put("branch", JsonNull); put("worktreePath", JsonNull); putJsonArray("pullRequests") {}; put("activeProviderThreadId", providerThread)
            putJsonObject("lineage") { put("parentThreadId", JsonNull); put("relationshipToParent", JsonNull); put("rootThreadId", thread) }
            put("forkedFrom", JsonNull); put("createdAt", at); put("updatedAt", at)
            for (k in listOf("archivedAt", "settledOverride", "settledAt", "snoozedUntil", "snoozedAt", "lastVisitedAt", "deletedAt")) put(k, JsonNull)
        }
        putJsonArray("runs") { eachRun { add(runRecord(it, at)) } }
        putJsonArray("attempts") {}
        put("nodes", JsonArray(nodes))
        for (k in listOf("subagents", "providerSessions", "providerThreads", "providerTurns", "runtimeRequests")) putJsonArray(k) {}
        put("messages", JsonArray(messages))
        for (k in listOf("plans", "turnItems", "checkpointScopes")) putJsonArray(k) {}
        putJsonArray("checkpoints") { eachRun { add(checkpointRecord(it, at)) } }
        for (k in listOf("contextHandoffs", "contextTransfers")) putJsonArray(k) {}
        put("visibleTurnItems", JsonArray(rows))
        put("updatedAt", at)
    }

    private fun runRecord(run: Int, at: String) = buildJsonObject {
        put("id", run(run)); put("threadId", thread); put("ordinal", run); put("providerInstanceId", "ternFake"); put("modelSelection", MODEL)
        put("providerThreadId", providerThread); put("userMessageId", "msg-run-$run"); put("rootNodeId", root(run)); put("activeAttemptId", "run-attempt:$run")
        put("status", "completed"); put("queuePosition", JsonNull); put("requestedAt", at); put("startedAt", at); put("completedAt", at)
        put("checkpointId", checkpoint(run)); put("contextHandoffId", JsonNull)
    }

    private fun checkpointRecord(run: Int, at: String) = buildJsonObject {
        put("id", checkpoint(run)); put("threadId", thread); put("scopeId", SCOPE + thread); put("runId", run(run)); put("nodeId", root(run))
        put("parentCheckpointId", if (run > 1) JsonPrimitive(checkpoint(run - 1)) else JsonNull); put("ordinalWithinScope", run); put("appRunOrdinal", run)
        put("ref", "refs/t3/orchestration-v2/checkpoints/c3ludGhldGlj/ordinal/$run"); put("status", "ready"); putJsonArray("files") { files(run) }; put("capturedAt", at)
    }

    private fun JsonArrayBuilder.files(run: Int) = repeat(run % 5) {
        add(buildJsonObject { put("path", "src/step${run * 7 + it}.ts"); put("kind", "modified"); put("additions", 3 + it); put("deletions", it) })
    }

    private fun eachRun(block: (Int) -> Unit) { for (r in 1..shape.runs) block(r) }
    private fun run(n: Int) = "run:thread:$thread:ordinal:$n"
    private fun root(n: Int) = "node:run:${enc(run(n))}:root"
    private fun checkpoint(n: Int) = "checkpoint:scope:checkpoint-scope%3Athread%3A$thread%3Aname%3Aroot:name:$n"
    private fun enc(s: String) = s.replace(":", "%3A")
    private fun uuid() = List(4) { (random.nextInt() and 0xffff).toString(16).padStart(4, '0') }.joinToString("-")
    private fun tick(): String { clock += 37 + random.nextInt(4000); return java.time.Instant.ofEpochMilli(clock).let { if (it.nano == 0) it.toString().replace("Z", ".000Z") else it.toString() } }

    private companion object {
        const val SCOPE = "checkpoint-scope:thread:"
        val MODEL = buildJsonObject { put("instanceId", "ternFake"); put("model", "tern-fast") }
        val TITLED = setOf("command_execution", "file_change", "dynamic_tool", "file_search", "web_search")
    }
}

// Ported from T3 Code packages/contracts/src/orchestrationV2IdTable.ts at 58a4e59 (MIT, see NOTICE).
/** Replaces record-level ids by indexes into [ids]. */
class IdInterner(private val ids: MutableList<String>) {
    private val index = HashMap<String, Int>()

    fun container(value: JsonObject) = JsonObject(value.mapValues { (_, v) ->
        when (v) {
            is JsonArray -> JsonArray(v.map { if (it is JsonObject) record(it) else it })
            is JsonObject -> record(v)
            else -> v
        }
    })

    private fun record(record: JsonObject): JsonObject = JsonObject(record.mapValues { (key, v) ->
        when {
            v is JsonPrimitive && v !is JsonNull && (key == "id" || key.endsWith("Id")) -> ref(v)
            v is JsonArray && key.endsWith("Ids") -> JsonArray(v.map { if (it is JsonPrimitive && it !is JsonNull) ref(it) else it })
            v is JsonObject && key == "item" -> record(v)
            else -> v
        }
    })

    private fun ref(v: JsonPrimitive) = JsonPrimitive(index.getOrPut(v.content) { ids.add(v.content); ids.size - 1 })
}

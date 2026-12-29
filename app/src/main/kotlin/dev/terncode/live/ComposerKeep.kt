package dev.terncode.live

import dev.terncode.feature.composer.model.KeptAnswer
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.inbox.model.ThreadKey
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * What a thread's composer holds beside its words, as T3's composer drafts keep it (apps/mobile/src/state/use-composer-drafts.ts):
 * the context chips that go with the next message, the model picked for the thread, and answers put in and not sent yet. One small file per thread, read the first
 * time the thread is asked for in a process, so nothing of it is on the start path. Written off the main thread.
 */
internal class ComposerKeep(private val folder: File, private val isGone: (environmentId: String) -> Boolean = { false }) {
    data class Kept(val contexts: List<ContextPiece> = emptyList(), val model: ModelSelection? = null, val answers: Map<String, Map<String, KeptAnswer>> = emptyMap())

    private val memory = ConcurrentHashMap<String, Kept>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "tern-composer-keep").apply { isDaemon = true } }

    operator fun get(key: ThreadKey): Kept = if (isGone(key.environmentId)) Kept() else memory.computeIfAbsent(name(key)) { read(it) }

    fun contexts(key: ThreadKey, pieces: List<ContextPiece>) = change(key) { it.copy(contexts = pieces) }

    fun model(key: ThreadKey, model: ModelSelection?) = change(key) { it.copy(model = model) }

    /** What stands in the card of [requestId]; none: nothing any more. An answer with a key in it is in memory only. */
    fun answers(key: ThreadKey, requestId: String, answers: Map<String, KeptAnswer>) = change(key) { k ->
        val rest = k.answers - requestId
        k.copy(answers = if (answers.isEmpty()) rest else (rest.entries.toList().takeLast(MOST_REQUESTS - 1).associate { it.toPair() } + (requestId to answers)))
    }

    /** A machine that is gone takes its threads' with it. */
    @Synchronized
    fun forget(environmentId: String) {
        val prefix = "$environmentId/"
        for (k in memory.keys.filter { it.startsWith(prefix) }) memory.remove(k)
        writer.execute { folder.listFiles().orEmpty().filter { f -> readKey(f)?.startsWith(prefix) == true }.forEach(File::delete) }
    }

    /** Returns when everything asked for before is on the disk. */
    fun flush() {
        writer.submit { }.get()
    }

    @Synchronized
    private fun change(key: ThreadKey, f: (Kept) -> Kept) {
        if (isGone(key.environmentId)) return
        val name = name(key)
        val before = get(key)
        val next = f(before)
        if (next == before) return
        memory[name] = next
        writer.execute { if (memory[name] === next) write(name, next) }
    }

    private fun name(key: ThreadKey) = Drafts.key(key.environmentId, key.threadId)

    private fun file(name: String) = WholeFile(File(folder, hashOf(name)))

    private fun read(name: String): Kept = file(name).read { data ->
        check(data.readInt() == VERSION)
        check(data.text() == name)
        decode(Json.parseToJsonElement(data.text()).jsonObject)
    } ?: Kept()

    private fun readKey(f: File): String? = if (f.name.endsWith(".new")) null else WholeFile(f).read { data ->
        check(data.readInt() == VERSION)
        data.text()
    }

    private fun write(name: String, kept: Kept) {
        if (kept == Kept()) return file(name).delete()
        file(name).write { data ->
            data.writeInt(VERSION)
            data.text(name)
            data.text(encode(kept).toString())
        }
    }

    companion object {
        private const val VERSION = 1
        private const val MOST_REQUESTS = 20

        fun encode(kept: Kept): JsonObject = buildJsonObject {
            put("contexts", buildJsonArray {
                for (p in kept.contexts) add(buildJsonObject {
                    put("id", p.id)
                    put("label", p.label)
                    put("record", p.record)
                    if (p.inline) put("inline", true)
                })
            })
            kept.model?.let { put("model", Selections.json(it)) }
            val answers = kept.answers.mapValues { (_, all) -> all.filterValues { !it.isPrivate } }.filterValues { it.isNotEmpty() }
            if (answers.isNotEmpty()) putJsonObject("answers") {
                for ((request, all) in answers) putJsonObject(request) { for ((question, a) in all) put(question, encode(a)) }
            }
        }

        private fun encode(a: KeptAnswer): JsonObject = buildJsonObject {
            put("question", a.question)
            put("selected", buildJsonArray { a.selected.forEach { add(JsonPrimitive(it)) } })
            a.custom?.let { put("custom", it) }
            put("own", a.own)
        }

        private fun answer(e: JsonElement): KeptAnswer? {
            val o = e as? JsonObject ?: return null
            fun words(name: String) = (o[name] as? JsonPrimitive)?.contentOrNull
            return KeptAnswer(words("question") ?: return null, (o["selected"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }, words("custom"), words("own") == "true")
        }

        fun decode(json: JsonObject): Kept {
            val contexts = (json["contexts"] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val inline = (o["inline"] as? JsonPrimitive)?.contentOrNull == "true"
                ContextPiece(id, (o["label"] as? JsonPrimitive)?.contentOrNull.orEmpty(), o["record"] as? JsonObject ?: return@mapNotNull null, inline)
            }
            val answers = (json["answers"] as? JsonObject).orEmpty().mapValues { (_, all) -> (all as? JsonObject).orEmpty().mapNotNull { (id, a) -> answer(a)?.let { id to it } }.toMap() }
            return Kept(contexts, Selections.of(json["model"]), answers)
        }
    }
}

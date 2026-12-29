package dev.terncode.cli.spike

import dev.terncode.connect.origin
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.HttpUrl

/** Progress without secrets: which steps are done, when re-checks are due, what was agreed to. */
class SpikeState(private val file: Path, private val temp: Path, private val now: () -> Long) {
    val outcomes = LinkedHashMap<String, Outcome>()
    val due = LinkedHashMap<String, Long>()

    /** Not before this time: a service that asked to wait, under [holdKey], or a locked sign-in. */
    val hold = LinkedHashMap<String, Long>()
    val agreed = LinkedHashSet<String>()

    /** Steps that failed and were left as they are: the result keeps saying failed. */
    val left = LinkedHashSet<String>()

    /** How many requests were started that can leave something behind at a service. Counted before they are sent. */
    var sent = 0
    var run: String = Instant.ofEpochMilli(now()).toString().take(16).replace(Regex("[^0-9]"), "")

    /** Only when the file is known not to be there. A file that cannot be looked at is [VaultUnreadable]. */
    val isNew: Boolean = Files.notExists(file)
    private var gone = false

    init {
        if (!isNew) read()
    }

    /** False when the file is no longer there; nothing is written again then. */
    fun reload(): Boolean {
        gone = Files.notExists(file)
        if (!gone) read()
        return !gone
    }

    private fun read() = try {
        val json = Json.parseToJsonElement(Files.readString(file)).jsonObject
        fun times(key: String) = json.getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.long }
        fun words(key: String) = json.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        run = json.getValue("run").jsonPrimitive.content.also { require(it.matches(Regex("[0-9]{1,20}"))) }
        sent = json.getValue("sent").jsonPrimitive.int
        outcomes.apply { clear() }.putAll(json.getValue("outcomes").jsonObject.mapValues { Outcome.valueOf(it.value.jsonPrimitive.content) })
        due.apply { clear() }.putAll(times("due"))
        hold.apply { clear() }.putAll(times("hold"))
        agreed.apply { clear() }.addAll(words("agreed"))
        left.apply { clear() }.addAll(words("left"))
    } catch (_: Exception) {
        throw VaultUnreadable()
    }

    fun save() {
        if (gone) return
        fun words(list: Set<String>) = JsonArray(list.map(::JsonPrimitive))
        fun times(map: Map<String, Long>) = JsonObject(map.mapValues { JsonPrimitive(it.value) })
        SpikeFiles.replace(file, temp, buildJsonObject {
            put("run", run)
            put("sent", sent)
            put("outcomes", JsonObject(outcomes.mapValues { JsonPrimitive(it.value.name) }))
            put("due", times(due))
            put("hold", times(hold))
            put("agreed", words(agreed))
            put("left", words(left))
        }.toString().toByteArray())
    }

    fun remember(name: String, minutes: Long) {
        due[name] = now() + minutes * 60_000
        save()
    }

    companion object {
        /** The progress file is not encrypted: an address is in it as a hash only. */
        fun holdKey(url: HttpUrl): String =
            MessageDigest.getInstance("SHA-256").digest(url.origin().toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

package dev.terncode.cli.spike

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.SafeName
import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

enum class Outcome { PASSED, FAILED, BLOCKED, PENDING, SKIPPED }

/** Salted per run, so a value can be compared within one result file and nowhere else. */
class Hasher(salt: Secret) {
    private val key = SecretKeySpec(salt.reveal().toByteArray(), "HmacSHA256")
    fun of(value: String): String = Mac.getInstance("HmacSHA256").run { init(key); doFinal(value.toByteArray()) }.take(6).joinToString("") { "%02x".format(it) }

    companion object {
        fun newSalt() = Secret(Base64.getUrlEncoder().encodeToString(ByteArray(24).also(SecureRandom()::nextBytes)))
    }
}

/** What one step found. Every way in takes a number, a flag, a name of known shape, or makes a hash. */
class Entry(val step: String, private val hasher: Hasher) {
    private val values = LinkedHashMap<String, JsonElement>()
    private val times = LinkedHashMap<String, JsonElement>()

    fun ms(what: String, value: Long) { times[key(what)] = JsonPrimitive(value) }
    fun number(what: String, value: Long) { values[key(what)] = JsonPrimitive(value) }
    fun flag(what: String, value: Boolean) { values[key(what)] = JsonPrimitive(value) }
    fun name(what: String, value: String) { values[key(what)] = JsonPrimitive(SafeName.code(value)) }
    fun names(what: String, value: List<String>) { values[key(what)] = JsonArray(value.map { JsonPrimitive(SafeName.code(it)) }) }
    fun scopes(value: List<String>) { values["scopes"] = JsonArray(value.map { JsonPrimitive(SafeName.scope(it)) }) }
    fun claims(value: List<String>) { values["claims"] = JsonArray(value.map { JsonPrimitive(SafeName.claim(it)) }) }
    fun hash(what: String, value: String) { values["${key(what)}_hash"] = JsonPrimitive(hasher.of(value)) }
    fun serverVersion(value: String) { if (value.matches(Regex("[0-9A-Za-z.+-]{1,40}"))) values["server_version"] = JsonPrimitive(value) }

    fun failure(f: ConnectFailure) {
        name("failed_at", key(f.step))
        f.status?.let { number("status", it.toLong()) }
        name("code", f.code)
        f.reason?.let { name("reason", it) }
        f.trace?.let { hash("trace", it) }
        f.retryAfterSeconds?.let { number("retry_after_s", it.toLong()) }
    }

    fun json(outcome: Outcome, at: Instant): JsonObject = buildJsonObject {
        put("step", step); put("outcome", outcome.name.lowercase()); put("at", at.toString())
        values.forEach { (k, v) -> put(k, v) }
        if (times.isNotEmpty()) put("ms", JsonObject(times))
    }

    private fun key(text: String) = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
}

/** `evidence/S2` or `evidence/S3`: one file per run, written after every step, the only thing agents read. */
class ResultFile(private val dir: Path, private val spike: String, private val run: String, private val ledger: SecretLedger) {
    val file: Path = dir.resolve("result-$run.json")

    fun append(entry: JsonObject) {
        val before = if (!Files.notExists(file)) Json.parseToJsonElement(Files.readString(file)).jsonObject.getValue("steps").jsonArray else JsonArray(emptyList())
        val text = PRETTY.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("spike", spike); put("run", run); put("client", "tern-cli 0.0.1")
            put("note", "Hashes are salted per run. No tokens, codes, email, names or addresses.")
            put("steps", JsonArray(before + entry))
        })
        check(!ledger.leaksIn(text)) { "a secret was about to be written to the result file" }
        SpikeFiles.replace(file, dir.resolve("result-$run.tmp"), (text + "\n").toByteArray())
    }

    private companion object { val PRETTY = Json { prettyPrint = true } }
}

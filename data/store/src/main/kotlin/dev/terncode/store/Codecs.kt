package dev.terncode.store

import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.ShellProject
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellOrigin
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

object CacheSchema {
    /** Of the file. Raise it with every change of Cache.sq. */
    const val VERSION = 1L

    /** Of the rows and windows in it. Raise it when the decoders could read old ones wrongly. */
    const val CODEC = 1L
}

/**
 * Text that is large and repeats itself, as a window of a thread does. Android cannot read a row over 2 MB, and a window
 * written out in full can be larger than that (docs/spikes/S1.md "Snapshot sizes").
 */
internal object Blob {
    private const val MAX_TEXT = 64 * 1024 * 1024

    fun of(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_SPEED, true)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(bytes.size / 6 + 64)
            val buffer = ByteArray(16 * 1024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Throws [DataFormatException] for anything that is not whole. */
    fun text(blob: ByteArray): String {
        val inflater = Inflater(true)
        try {
            inflater.setInput(blob)
            val out = ByteArrayOutputStream(blob.size * 6)
            val buffer = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) throw DataFormatException("cut off")
                if (out.size() + n > MAX_TEXT) throw DataFormatException("too large")
                out.write(buffer, 0, n)
            }
            return out.toString(Charsets.UTF_8)
        } finally {
            inflater.end()
        }
    }
}

/** The row of `shell_cursor` that goes with the rows of a machine. */
internal object ShellHead {
    fun encode(shell: CachedShell): String = buildJsonObject {
        put("snapshotSequence", shell.data.sequence)
        shell.data.olderSettled?.let { put("olderSettled", it.text) }
        shell.origin?.let { origin ->
            put("snapshotAt", origin.snapshotAt)
            put("serverVersion", origin.identity.serverVersion)
            put("databaseMigration", origin.identity.databaseMigration)
            put("omitIdleSubagents", origin.identity.omitIdleSubagents)
            put("omitOlderSettled", origin.identity.omitOlderSettled)
        }
    }.toString()

    /** Throws if anything is not as [encode] writes it. */
    fun decode(head: String, projects: List<String>, threads: List<String>): CachedShell {
        val json = Json.parseToJsonElement(head).jsonObject
        val text = StringBuilder(threads.sumOf { it.length + 1 } + projects.sumOf { it.length + 1 } + 128)
        text.append("{\"snapshotSequence\":").append(checkNotNull(json.getValue("snapshotSequence").jsonPrimitive.longOrNull))
        json["olderSettled"]?.let { text.append(",\"olderSettled\":").append(it.jsonPrimitive.content) }
        threads.joinTo(text, ",", ",\"threads\":[", "]")
        projects.joinTo(text, ",", ",\"projects\":[", "]}")
        val shell = CachedShell.decode(text.toString(), origin(json))
        // The decoder leaves out what it cannot read; a cursor that goes on from fewer rows would never bring them back.
        check(shell.data.threads.size == threads.size && shell.data.projects.size == projects.size) { "a row that cannot be read" }
        return shell
    }

    private fun origin(json: JsonObject): ShellOrigin? {
        val at = json["snapshotAt"]?.jsonPrimitive?.longOrNull ?: return null
        fun flag(key: String) = checkNotNull(json.getValue(key).jsonPrimitive.booleanOrNull)
        val identity = ShellIdentity(
            json.getValue("serverVersion").jsonPrimitive.content,
            json["databaseMigration"]?.jsonPrimitive?.contentOrNull,
            flag("omitIdleSubagents"),
            flag("omitOlderSettled"),
        )
        return ShellOrigin(identity, at)
    }

    fun encode(project: ShellProject): String = JSON.encodeToString(ShellProject.serializer(), project)

    @OptIn(ExperimentalSerializationApi::class)
    private val JSON = Json(ProtocolJson.plain) { explicitNulls = false }
}

internal object LaunchCodec {
    const val KEY = "launch_state"

    fun encode(screen: LaunchScreen): String = buildJsonObject {
        put("screen", screen.screen)
        put("env", screen.environmentId)
        put("thread", screen.threadId)
    }.toString()

    fun decode(text: String): LaunchScreen? = runCatching {
        val json = Json.parseToJsonElement(text).jsonObject
        LaunchScreen(json.getValue("screen").jsonPrimitive.content, json["env"]?.jsonPrimitive?.contentOrNull, json["thread"]?.jsonPrimitive?.contentOrNull)
    }.getOrNull()
}

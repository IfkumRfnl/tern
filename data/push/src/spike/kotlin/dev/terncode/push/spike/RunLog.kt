package dev.terncode.push.spike

import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What the sender did. No endpoint, host, key or content in here: it is evidence. */
@Serializable
sealed interface SendRecord {
    val part: String

    @Serializable
    @SerialName("start")
    data class Start(override val part: String, val at: Long) : SendRecord

    /** Written before the request. Without a matching [Result] the outcome is unknown. */
    @Serializable
    @SerialName("try")
    data class Try(override val part: String, val index: Int, val key: String, val at: Long, val bytes: Int) : SendRecord

    @Serializable
    @SerialName("result")
    data class Result(
        override val part: String, val index: Int, val status: Int, val httpMs: Long, val error: String? = null,
    ) : SendRecord

    @Serializable
    @SerialName("skip")
    data class Skip(override val part: String, val index: Int, val reason: String) : SendRecord
}

/** Append-only, one JSON object per line. A line cut off by a crash is ignored. */
class RunLog(private val file: Path) {
    fun read(): List<SendRecord> {
        if (!file.exists()) return emptyList()
        return file.readText().lines().filter { it.isNotBlank() }.mapNotNull {
            try { JSON.decodeFromString(SendRecord.serializer(), it) } catch (_: SerializationException) { null }
        }
    }

    fun add(record: SendRecord) {
        file.toAbsolutePath().parent.createDirectories()
        val torn = file.exists() && file.readText().let { it.isNotEmpty() && !it.endsWith('\n') }
        val line = (if (torn) "\n" else "") + JSON.encodeToString(SendRecord.serializer(), record) + "\n"
        file.writeText(line, Charsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.DSYNC)
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}

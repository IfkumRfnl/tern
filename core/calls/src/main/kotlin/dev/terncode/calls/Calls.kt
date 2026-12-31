package dev.terncode.calls

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File

/** What came of a question. */
sealed interface Answer {
    class Given(val value: JsonElement) : Answer

    /** The machine's own no, in its words. */
    class Refused(val words: String, val tag: String? = null, val error: JsonObject? = null) : Answer

    /** No answer: the machine is not there, or it took too long. Whether it was done is not known. */
    data object None : Answer
}

/** What a stream brings. */
sealed interface Told {
    class Value(val value: JsonElement) : Told

    /** It has started, or started again: what follows is from the beginning. */
    data object Began : Told

    /** The machine ended it by itself. Nothing follows. */
    data object Ended : Told

    /** The machine's own no. Nothing follows. */
    class Refused(val words: String, val tag: String? = null, val error: JsonObject? = null) : Told

    /** The connection is gone. A subscription begins anew when the machine is back; of anything else nothing follows. */
    data object Lost : Told
}

/** Of a socket. Not on the main thread. */
interface SideEvents {
    fun opened() = Unit
    fun text(text: String) = Unit
    fun bytes(bytes: ByteArray) = Unit

    /** Once, whatever ended it. [status] is that of a refused opening, else 0; [headers] are then the answer's. */
    fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) = Unit
}

interface MachineSocket {
    fun send(text: String): Boolean
    fun send(bytes: ByteArray, from: Int, count: Int): Boolean

    /** Bytes that wait to go out. */
    val queued: Long
    fun close()
}

/** One machine, as a feature sees it. */
interface MachineCalls {
    val environmentId: String
    val name: String
    val online: StateFlow<Boolean>

    /** The machine's configuration as it says it: `providers`, `settings`, `environment`, `usageLimitSources`, `hostPressure`… Empty until it is known. */
    val config: StateFlow<JsonObject>

    /** T3 `commandPermissions`: what this phone's session there may do. What a limited pairing may not do is hidden. */
    val grants: StateFlow<Grants> get() = ALL_GRANTS

    /** Waits a moment for a machine that is just being reached. */
    suspend fun ask(method: String, payload: JsonObject = NOTHING, millis: Long = ANSWER_MILLIS): Answer

    /** [again]: a subscription, which begins anew after every loss; else something that runs once. */
    fun follow(method: String, payload: JsonObject = NOTHING, again: Boolean = true): Flow<Told>

    /** A question that the machine takes over HTTP: [path] without a slash before it. [payload] null: a GET. */
    suspend fun http(path: String, payload: JsonObject?, millis: Long = ANSWER_MILLIS): Answer

    /** Bytes that the machine takes over HTTP, such as a recording. */
    suspend fun upload(path: String, file: File, type: String, headers: Map<String, String> = emptyMap(), millis: Long = UPLOAD_MILLIS): Answer

    /** A small file of the machine's, a picture or a page, named as `assets.createUrl` names them, into [into]. False when it did not come whole. */
    suspend fun fetch(resource: JsonObject, into: File): Boolean

    /** One of any size, to be played or kept: nothing is asked before it is opened. */
    fun file(resource: JsonObject): RemoteFile = RemoteFile.None

    /** A socket of its own to [path] (with a slash before it), open when [SideEvents.opened] comes. Null when the machine is not there. */
    suspend fun socket(path: String, query: Map<String, String>, events: SideEvents): MachineSocket? = null

    /**
     * Bytes of [path] (with a slash before it) as they come, for [millis] or for as long as they do; until [received] is false.
     * Gives the status of the answer, or 0 when there was none. [received] is not called on the main thread.
     */
    suspend fun stream(path: String, query: Map<String, String>, millis: Long = Long.MAX_VALUE, received: (ByteArray, Int) -> Boolean): Int = 0

    companion object {
        val NOTHING = JsonObject(emptyMap())
        const val ANSWER_MILLIS = 20_000L

        /** A hundred megabytes over a slow line. A line that is gone ends it much sooner. */
        const val UPLOAD_MILLIS = 1_800_000L
    }
}

val Answer.value: JsonElement? get() = (this as? Answer.Given)?.value

/** What to tell the user when it was not [Answer.Given]. */
fun Answer.trouble(machine: String): String? = when (this) {
    is Answer.Given -> null
    is Answer.Refused -> words
    Answer.None -> "$machine did not answer"
}

package dev.terncode.net

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.RemoteFile
import dev.terncode.calls.SideEvents
import dev.terncode.sync.Cancellable
import kotlinx.serialization.json.JsonElement
import java.io.File

/** What goes along with a question over HTTP. */
sealed interface HttpBody {
    class Json(val text: String) : HttpBody

    class Bytes(val file: File, val type: String, val headers: Map<String, String>) : HttpBody
}

sealed interface FileAnswer {
    /** Whoever gets it ends it. */
    class Coming(val path: String, val part: RemoteFile.Part) : FileAnswer

    data object Refused : FileAnswer

    /** Nobody answered, or not now. */
    data object Failed : FileAnswer
}

/** Any question and any stream over the socket. Called on the sync thread, and answers on it. */
interface SocketCalls {
    fun call(method: String, payload: String, millis: Long, done: (Answer) -> Unit): Cancellable

    /** Over HTTP, at the route in use. [body] null: a GET. */
    fun http(path: String, body: HttpBody?, millis: Long, done: (Answer) -> Unit): Cancellable

    /** Another socket, with a ticket in its query. Null: there is no way to the machine. */
    fun open(path: String, query: Map<String, String>, events: SideEvents): MachineSocket?

    /** Bytes as they come, until [received] is false; [done] with the status, 0 when there was none. With a ticket in the query. */
    fun stream(path: String, query: Map<String, String>, received: (ByteArray, Int) -> Boolean, done: (Int) -> Unit): Cancellable

    /** [resource] as `assets.createUrl` takes it. The file is whole when the answer is true. For what is small ([MachineHttp.ASSET]). */
    fun fetch(resource: String, into: File, done: (Boolean) -> Unit): Cancellable

    /** One of any size as it comes, from byte [from] on. [path]: where it was the last time ([FileAnswer.Coming.path]); asked for anew when it is not there any more. */
    fun read(resource: String, path: String?, from: Long, done: (FileAnswer) -> Unit): Cancellable

    /** Null: there is no socket. When the socket goes nothing is told: whoever asks watches the machine. [ended] with [Answer.Given]: by itself. */
    fun run(method: String, payload: String, received: (List<JsonElement>, () -> Unit) -> Unit, ended: (Answer) -> Unit): Cancellable?
}

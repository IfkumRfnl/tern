package dev.terncode.push.spike

import dev.terncode.push.PushAddress
import dev.terncode.push.PushEnvelope
import dev.terncode.push.PushKind
import dev.terncode.push.WebPush
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class Reply(val status: Int = 0, val retryAfterSeconds: Long? = null, val error: String? = null)

enum class Outcome { DONE, STOPPED, CAP }

/** One POST, no redirects, no retries, nothing but the ciphertext and the standard web push headers. */
class HttpTransport {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(15)).build()

    fun send(address: PushAddress, body: ByteArray): Reply = try {
        val request = HttpRequest.newBuilder(URI(address.endpoint)).timeout(Duration.ofSeconds(20))
            .header("Content-Encoding", "aes128gcm").header("Content-Type", "application/octet-stream")
            .header("TTL", "43200").header("Urgency", "high")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.discarding())
        Reply(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null)?.toLongOrNull())
    } catch (e: IOException) {
        Reply(error = e.javaClass.simpleName) // the message could name the address
    }
}

/** Sends one part on its schedule. Each planned push is tried once or skipped, and never twice, however often this runs. */
class Sender(
    private val address: PushAddress,
    private val run: String,
    private val log: RunLog,
    private val ledger: Ledger,
    private val time: Time,
    private val transport: (PushAddress, ByteArray) -> Reply,
    private val print: (String) -> Unit,
) {
    private var waitUntil = 0L

    fun run(part: Part): Outcome {
        val records = log.read().filter { it.part == part.id }
        val done = records.mapNotNullTo(HashSet()) {
            when (it) { is SendRecord.Try -> it.index; is SendRecord.Skip -> it.index; else -> null }
        }
        val start = records.firstNotNullOfOrNull { it as? SendRecord.Start }?.at
            ?: time.now().also { log.add(SendRecord.Start(part.id, it)) }
        val open = Schedule.of(part, run).filter { it.index !in done }
        val todo = if (part == Part.TEST) open.take(1) else open
        print("${part.id}: ${todo.size} of ${part.count} to send, ${ledger.left()} left under the daily cap")
        for (push in todo) {
            val outcome = one(part, push, if (part == Part.TEST) time.now() else start + push.offsetMs)
            if (outcome != Outcome.DONE) return outcome
        }
        return Outcome.DONE
    }

    private fun one(part: Part, push: Planned, due: Long): Outcome {
        val skip = when {
            due < waitUntil -> "server-asked-to-wait"
            time.now() > due + LATE_MS -> "pc-was-not-running"
            else -> null
        }
        if (skip != null) {
            log.add(SendRecord.Skip(part.id, push.index, skip))
            return Outcome.DONE
        }
        time.sleepUntil(due)
        if (!ledger.spend()) {
            print("daily cap reached, not sending")
            return Outcome.CAP
        }
        return react(part, push, post(part, push))
    }

    private fun post(part: Part, push: Planned): Reply {
        val key = PushEnvelope.eventKey("s5", run, PushKind.TEST, "${part.id}/${push.index}")
        val detail = if (push.fillerChars == 0) null else "s".repeat(push.fillerChars)
        val at = time.now()
        val body = WebPush.encrypt(PushEnvelope(key, "s5", run, PushKind.TEST, at, detail = detail).encode(), address.target)
        log.add(SendRecord.Try(part.id, push.index, key, at, body.size))
        val reply = transport(address, body)
        log.add(SendRecord.Result(part.id, push.index, reply.status, time.now() - at, reply.error))
        print("${part.id} ${push.index + 1}/${part.count}: ${reply.error ?: reply.status} (${body.size} bytes)")
        return reply
    }

    private fun react(part: Part, push: Planned, reply: Reply): Outcome {
        if (reply.status in 200..299 || reply.error != null) return Outcome.DONE
        if (reply.status == 429 || reply.status >= 500) {
            waitUntil = time.now() + (reply.retryAfterSeconds ?: 900).coerceIn(60, 3600) * 1000
            print("the server asks to wait; pushes due in between are skipped")
            return Outcome.DONE
        }
        print("${part.id} ${push.index + 1}: the server refuses (${reply.status}), stopping")
        return Outcome.STOPPED
    }

    private companion object {
        const val LATE_MS = 60_000L
    }
}

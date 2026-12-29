package dev.terncode.push

import dev.terncode.push.PushRejected.Reason
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

@Serializable(PushKindSerializer::class)
enum class PushKind(val wire: String) {
    APPROVAL("approval"), QUESTION("question"), COMPLETED("completed"), FAILED("failed"), LIMIT("limit"),
    RESOLVED("resolved"), HEARTBEAT("heartbeat"), GOING_DOWN("goingDown"), PAIR_AGAIN("pairAgain"), TEST("test"),

    /** Sent by a newer bridge. Not shown. */
    UNKNOWN("unknown"),
}

internal object PushKindSerializer : KSerializer<PushKind> {
    override val descriptor = PrimitiveSerialDescriptor("PushKind", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: PushKind) = encoder.encodeString(value.wire)
    override fun deserialize(decoder: Decoder): PushKind {
        val wire = decoder.decodeString()
        return PushKind.entries.firstOrNull { it.wire == wire } ?: PushKind.UNKNOWN
    }
}

/** What is inside the encryption (plan 4.5.2). [at] is the sender's clock, in milliseconds. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PushEnvelope(
    @EncodeDefault val v: Int,
    val key: String,
    val env: String,
    val thread: String,
    val kind: PushKind,
    val at: Long,
    val title: String? = null,
    val detail: String? = null,
    /** True only when [detail] is the entire command or change. Allow may be offered only then. */
    val whole: Boolean = false,
) {
    constructor(
        key: String, env: String, thread: String, kind: PushKind, at: Long,
        title: String? = null, detail: String? = null, whole: Boolean = false,
    ) : this(VERSION, key, env, thread, kind, at, title, detail, whole)

    fun encode(): ByteArray = JSON.encodeToString(serializer(), this).encodeToByteArray()

    /** Cuts the detail, then the title, until it fits one push. A cut detail is never [whole]. */
    fun fit(limit: Int = WebPush.MAX_PLAINTEXT): PushEnvelope {
        if (encode().size <= limit) return this
        val cut = copy(whole = false)
        detail?.let { text -> longest(text, limit) { cut.copy(detail = it) }?.let { return it } }
        val bare = if (detail == null) cut else cut.copy(detail = "")
        title?.let { text -> longest(text, limit) { bare.copy(title = it) }?.let { return it } }
        throw PushRejected(Reason.SIZE)
    }

    private fun longest(text: String, limit: Int, make: (String) -> PushEnvelope): PushEnvelope? {
        fun at(n: Int) = make(text.take(if (n > 0 && text[n - 1].isHighSurrogate()) n - 1 else n))
        var best = at(0).takeIf { it.encode().size <= limit } ?: return null
        var low = 0
        var high = text.length
        while (low < high) {
            val middle = (low + high + 1) / 2
            val candidate = at(middle)
            if (candidate.encode().size <= limit) { best = candidate; low = middle } else high = middle - 1
        }
        return best
    }

    companion object {
        const val VERSION = 1
        private val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }

        @Serializable
        private class Probe(val v: Int)

        fun parse(plain: ByteArray): PushEnvelope = try {
            val text = plain.decodeToString(throwOnInvalidSequence = true)
            if (JSON.decodeFromString(Probe.serializer(), text).v != VERSION) throw PushRejected(Reason.VERSION)
            JSON.decodeFromString(serializer(), text).also { if (it.key.isEmpty()) throw PushRejected(Reason.ENVELOPE) }
        } catch (_: SerializationException) {
            throw PushRejected(Reason.ENVELOPE)
        } catch (_: CharacterCodingException) {
            throw PushRejected(Reason.ENVELOPE)
        }

        /** The same on every bridge. [ref] is the request id or the sequence. Parts carry their length, so none can run over. */
        fun eventKey(env: String, thread: String, kind: PushKind, ref: String): String {
            val text = listOf(env, thread, kind.wire, ref).joinToString("") { "${it.length}:$it" }
            val hash = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash.copyOf(16))
        }
    }
}

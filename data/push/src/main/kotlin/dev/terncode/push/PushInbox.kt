package dev.terncode.push

/** Persistence of the event keys already shown, oldest first. */
interface SeenStore {
    fun load(): List<String>
    fun save(keys: List<String>)
}

/** Event keys already shown. Bounded, first in first out, so a wrong clock on any machine cannot affect it. */
class SeenEvents(private val store: SeenStore, private val capacity: Int = 512) {
    private val keys by lazy(LazyThreadSafetyMode.NONE) { LinkedHashSet(store.load()) }

    fun contains(key: String): Boolean = key in keys

    fun add(key: String) {
        if (!keys.add(key)) return
        while (keys.size > capacity) keys.remove(keys.first())
        store.save(keys.toList())
    }
}

sealed interface PushResult {
    class Accepted(val envelope: PushEnvelope) : PushResult
    class Duplicate(val envelope: PushEnvelope) : PushResult
    class Refused(val reason: PushRejected.Reason) : PushResult
}

/** Encrypted body in, each event out at most once. */
class PushInbox(private val key: ReceiverKey, private val auth: ByteArray, private val seen: SeenEvents) {
    /** Pushes that could not be read since this object was made. */
    var refused = 0
        private set

    /**
     * [show] runs before the event is remembered: if the process dies between the two, the event is shown again
     * (the same notification, replaced) and never lost.
     */
    @Synchronized
    fun accept(body: ByteArray, show: (PushEnvelope) -> Unit): PushResult {
        val envelope = try {
            PushEnvelope.parse(WebPush.decrypt(body, key, auth))
        } catch (e: PushRejected) {
            refused++
            return PushResult.Refused(e.reason)
        }
        if (seen.contains(envelope.key)) return PushResult.Duplicate(envelope)
        show(envelope)
        seen.add(envelope.key)
        return PushResult.Accepted(envelope)
    }
}

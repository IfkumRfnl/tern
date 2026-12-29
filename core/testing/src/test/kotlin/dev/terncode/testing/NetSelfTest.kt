package dev.terncode.testing

import dev.terncode.testing.net.Asked
import dev.terncode.testing.net.FrameLimitFactory
import dev.terncode.testing.net.FrameLimitSuite
import dev.terncode.testing.net.FrameLimitUnderTest
import dev.terncode.testing.net.ItemLookUpSuite
import dev.terncode.testing.net.ItemLookUpsFactory
import dev.terncode.testing.net.ItemLookUpsUnderTest
import dev.terncode.testing.net.MachineScript
import dev.terncode.testing.net.PairedMachineFactory
import dev.terncode.testing.net.PairedMachineUnderTest
import dev.terncode.testing.net.RefusalWireSuite
import dev.terncode.testing.net.Renewal
import dev.terncode.testing.net.RepliesUnderTest
import dev.terncode.testing.net.T3Refusals
import dev.terncode.testing.net.TokenSuite
import dev.terncode.testing.outbox.Refusal
import dev.terncode.testing.outbox.Reply
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlin.reflect.KClass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private var replies = RepliesUnderTest { null }
private var paired = PairedMachineFactory { _, _, _ -> error("no machine") }
private var frames = FrameLimitFactory { error("no socket") }
private var items = ItemLookUpsFactory { error("no socket") }

/** The suites for data/net against small toys that are right and toys that are wrong. */
class NetSelfTest {
    internal class Refusals : RefusalWireSuite({ replies.of(it) })

    internal class Tokens : TokenSuite({ machine, token, isDue -> paired.start(machine, token, isDue) })

    internal class Frames : FrameLimitSuite({ frames.open() })

    internal class Items : ItemLookUpSuite({ items.open() })

    private fun <F : Enum<F>> check(suite: KClass<*>, rule: String, faults: List<F>, use: (F?) -> Unit) = checkToys(suite, rule, faults, use)

    @Test
    fun `refusals on the wire`() = check(Refusals::class, "011.2", ToyReplies.Fault.entries) { replies = ToyReplies(it) }

    @Test
    fun tokens() = check(Tokens::class, "011.5", ToyMachine.Fault.entries) { fault -> paired = PairedMachineFactory { machine, token, isDue -> ToyMachine(machine, token, isDue, fault) } }

    @Test
    fun `frame limits`() {
        check(Frames::class, "011.12", ToyFrames.Fault.entries - ToyFrames.Fault.NotWrittenDown) { fault -> frames = FrameLimitFactory { ToyFrames(fault, limitsBefore = true) } }
        check(Frames::class, "011.12", listOf(ToyFrames.Fault.NotWrittenDown)) { fault -> frames = FrameLimitFactory { ToyFrames(fault, limitsBefore = false) } }
    }

    @Test
    fun `item look-ups`() = check(Items::class, "011.14", ToyItems.Fault.entries) { fault -> items = ItemLookUpsFactory { ToyItems(fault) } }
}

/** [use] null: the right toy, which must pass; every fault must fail, and there are three or more. */
internal fun <F : Enum<F>> checkToys(suite: KClass<*>, rule: String, faults: List<F>, use: (F?) -> Unit) {
    use(null)
    val right = run(suite).also { report("Toy", suite, it) }
    assertTrue(right.failures.isEmpty(), right.failures.entries.joinToString("\n") { "${it.key}: ${it.value}" })
    val passed = faults.filter { fault ->
        use(fault)
        val outcome = run(suite)
        println("$rule $fault: ${suite.simpleName} ${outcome.failures.size} of ${outcome.passed + outcome.failures.size}")
        outcome.failures.entries.firstOrNull()?.let { println("    ${it.key}: ${it.value.message.orEmpty().lineSequence().joinToString(" ").take(160)}") }
        outcome.failures.isEmpty()
    }
    assertTrue(passed.isEmpty(), "these pass: $passed")
}

internal class ToyReplies(private val fault: Fault?) : RepliesUnderTest {
    enum class Fault { TextDecides, AnyDepth, EveryTypedIsFinal, NeverFinal, PreviousIsBefore, InterruptIsAnswer, AuthorizationIsAmbiguous, UnknownIsBefore, AnyError }

    override fun of(exit: String): Reply? {
        val json = Json.parseToJsonElement(exit).jsonObject
        if (json.text("_tag") == "Success") return Reply.Accepted((json["value"]?.jsonObject?.get("sequence") as? JsonPrimitive)?.longOrNull ?: 0)
        val causes = (json["cause"] as JsonArray).map { it.jsonObject }
        val isTyped = if (fault == Fault.InterruptIsAnswer) causes.any { it.text("_tag") == "Fail" } else causes.isNotEmpty() && causes.all { it.text("_tag") == "Fail" }
        if (!isTyped) return null
        val error = causes.first { it.text("_tag") == "Fail" }["error"] as JsonObject
        return Reply.Refused(error.text("message").orEmpty(), kind(error))
    }

    private fun kind(error: JsonObject): Refusal {
        if (fault == Fault.EveryTypedIsFinal) return Refusal.BeforeAnything
        if (fault == Fault.NeverFinal) return Refusal.Ambiguous
        if (fault == Fault.TextDecides && "previously rejected" in error.text("message").orEmpty()) return Refusal.PreviouslyRejected
        if (error.text("_tag") == "EnvironmentAuthorizationError") return if (fault == Fault.AuthorizationIsAmbiguous) Refusal.Ambiguous else Refusal.BeforeAnything
        if (error.text("_tag") != "OrchestrationV2DispatchCommandError" && fault != Fault.AnyError) return Refusal.Ambiguous
        val cause = error["cause"] as? JsonObject
        val known = T3Refusals.ALL.firstOrNull { !it.isItself && names(cause).contains(it.tag) && it.kind != Refusal.Ambiguous }?.kind
        if (known == Refusal.PreviouslyRejected && fault == Fault.PreviousIsBefore) return Refusal.BeforeAnything
        val isDispatch = cause?.text("name") == "OrchestratorDispatchError"
        return known ?: if (fault == Fault.UnknownIsBefore && cause != null && !isDispatch) Refusal.BeforeAnything else Refusal.Ambiguous
    }

    private fun names(cause: JsonObject?): List<String> {
        val name = listOfNotNull(cause?.text("name"))
        val inner = cause?.get("cause") as? JsonObject
        return if (fault == Fault.AnyDepth && inner != null) name + names(inner) else name
    }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

/** A session and its shelf in memory. */
internal class ToyMachine(private val machine: MachineScript, token: String, private var isDue: Boolean, private val fault: Fault?) : PairedMachineUnderTest {
    enum class Fault { OverwritesNew, DeletesNew, KnowsOnlyOld, NotTold, ShelfErrorIsNotPaired, NeverDeletes, DoesNotKeepRenewed, UnavailableIsRevoked, AsksWithDead }

    private var shelf: String? = token
    private var known: String? = token
    private var shelfFails = false
    private var isOver = false
    private var asksAgain = false

    @Synchronized
    private fun read(): String? = if (shelfFails) error("the shelf fails") else shelf

    @Synchronized
    private fun replace(used: String, next: String?, isForced: Boolean) {
        if (shelf == used || isForced) shelf = next
    }

    override fun held() = read()

    override fun shelfFails(isFailing: Boolean) { shelfFails = isFailing }

    override fun pair(token: String) {
        synchronized(this) { shelf = token }
        isDue = false
        if (fault != Fault.NotTold) asksAgain = isOver
        if (fault != Fault.KnowsOnlyOld) known = token
    }

    override fun asksByItself(): String? {
        if (!asksAgain) return null
        asksAgain = false
        return (ask() as? Asked.Ticket)?.token
    }

    override fun ask(): Asked {
        var token = try {
            if (fault == Fault.KnowsOnlyOld) known else read()
        } catch (_: IllegalStateException) {
            return if (fault == Fault.ShelfErrorIsNotPaired) Asked.NotPaired else Asked.Failed
        } ?: return if (fault == Fault.AsksWithDead && known != null) Asked.NotPaired.also { machine.ticket(known!!) } else Asked.NotPaired
        if (isDue) when (val renewal = machine.renew(token)) {
            is Renewal.Renewed -> {
                if (fault != Fault.DoesNotKeepRenewed) replace(token, renewal.token, isForced = fault == Fault.OverwritesNew)
                isDue = false
                token = read() ?: return Asked.Failed
            }
            Renewal.Revoked -> return over(token)
            Renewal.Unavailable -> return if (fault == Fault.UnavailableIsRevoked) over(token) else Asked.Failed
        }
        return if (machine.ticket(token)) Asked.Ticket(token) else over(token)
    }

    private fun over(used: String): Asked {
        if (fault != Fault.NeverDeletes) replace(used, null, isForced = fault == Fault.DeletesNew)
        isOver = true
        return if (read() == null || fault == Fault.NeverDeletes) Asked.NotPaired else Asked.Failed
    }

    override fun close() = Unit
}

/** Reads frames as a socket would. */
internal class ToyFrames(private val fault: Fault?, limitsBefore: Boolean) : FrameLimitUnderTest {
    enum class Fault { NoLimit, OnlyWholeFrames, OnlyOnTheWire, InflatesFirst, HandsOnFirst, CountsAll, LimitIsTooLow, NotParts, GoesOn, NotWrittenDown }

    override val limit = 100_000
    override val limitsBeforeInflating = limitsBefore
    private val taken = ArrayList<Int>()
    private var message = ByteArrayOutputStream()
    private var parts = StringBuilder()
    private var isCompressed = false
    private var ended = false
    private var most = 0L
    private var total = 0L

    override fun documentation() = if (fault == Fault.NotWrittenDown) "Nothing." else "OkHttp inflates a message before we see it: the limit is applied after inflating."

    override fun send(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size && !ended) at = frame(bytes, at)
    }

    private fun frame(bytes: ByteArray, at: Int): Int {
        val head = bytes[at].toInt() and 0xff
        val short = bytes[at + 1].toInt() and 0x7f
        val size = when (short) { 126 -> 2; 127 -> 8; else -> 0 }
        val length = if (size == 0) short else (0 until size).fold(0) { all, i -> (all shl 8) or (bytes[at + 2 + i].toInt() and 0xff) }
        val from = at + 2 + size
        if (head and 0x40 != 0) isCompressed = true
        message.write(bytes, from, length)
        if (length > allowed() || fault != Fault.OnlyWholeFrames && message.size() > allowed()) end()
        if (head and 0x80 != 0 && !ended) whole()
        return from + length
    }

    private fun allowed() = if (fault == Fault.NoLimit) Int.MAX_VALUE else if (fault == Fault.LimitIsTooLow) limit / 2 else limit

    private fun whole() {
        val bytes = message.toByteArray()
        message = ByteArrayOutputStream()
        val text = if (isCompressed) inflate(bytes) else bytes
        isCompressed = false
        if (text != null && !ended) taken(String(text))
    }

    private fun inflate(bytes: ByteArray): ByteArray? {
        val inflater = Inflater(true).apply { setInput(bytes + byteArrayOf(0, 0, -1, -1)) }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val count = inflater.inflate(buffer)
            if (count == 0) break
            out.write(buffer, 0, count)
            most = maxOf(most, out.size().toLong())
            if (fault != Fault.OnlyOnTheWire && fault != Fault.InflatesFirst && out.size() > allowed()) return null.also { end() }
        }
        if (fault == Fault.InflatesFirst && out.size() > allowed()) return null.also { end() }
        return out.toByteArray()
    }

    private fun taken(text: String) {
        if (text.startsWith("\u001e")) {
            parts.append(text.drop(1))
        } else {
            val whole = parts.toString() + text
            parts = StringBuilder()
            total += whole.length
            if (whole.length > allowed() && fault != Fault.NotParts && fault != Fault.OnlyWholeFrames && fault != Fault.OnlyOnTheWire) return end()
            if (fault == Fault.CountsAll && total > allowed()) return end()
            taken += whole.length
        }
    }

    private fun end() {
        if (fault == Fault.HandsOnFirst) taken += limit + 1
        if (fault == Fault.GoesOn) message = ByteArrayOutputStream() else ended = true
    }

    override fun received() = taken.toList()

    override fun isEnded() = ended

    override fun mostHeld() = most

    override fun close() = Unit
}

/** A map of requests. */
internal class ToyItems(private val fault: Fault?) : ItemLookUpsUnderTest {
    enum class Fault { StaysAfterTimeOut, StaysAfterAnswer, AnsweredTwice, NeverTimesOut, ClearsAll, LateIsBelieved }

    private val map = LinkedHashMap<String, (String?) -> Unit>()
    private val done = HashSet<String>()

    override fun ask(itemId: String, done: (String?) -> Unit) { map[itemId] = done }

    override fun timeOut() {
        if (fault == Fault.NeverTimesOut) return
        for ((id, tell) in map.toMap()) if (done.add(id)) tell(null)
        if (fault != Fault.StaysAfterTimeOut && fault != Fault.LateIsBelieved) map.clear()
    }

    override fun answer(itemId: String) {
        val tell = if (fault == Fault.StaysAfterAnswer) map[itemId] else map.remove(itemId)
        if (fault == Fault.ClearsAll) map.clear()
        val isNew = done.add(itemId)
        if (tell != null && (isNew || fault == Fault.LateIsBelieved || fault == Fault.AnsweredTwice)) tell(itemId)
        if (tell != null && fault == Fault.AnsweredTwice) tell(itemId)
    }

    override fun waiting() = map.size

    override fun settle() = Unit

    override fun close() = Unit
}

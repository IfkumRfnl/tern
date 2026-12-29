package dev.terncode.testing.net

import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** What comes of asking for a ticket. */
sealed interface Asked {
    /** With [token]. */
    data class Ticket(val token: String) : Asked

    data object NotPaired : Asked

    /** May pass. */
    data object Failed : Asked
}

sealed interface Renewal {
    data class Renewed(val token: String) : Renewal

    /** The machine's own word (T3 `auth_invalid`): this pairing is over. */
    data object Revoked : Renewal

    /** 503. */
    data object Unavailable : Renewal
}

/** The machine as it answers; called on whatever thread serves a request. */
class MachineScript {
    /** Tokens that get a ticket; the others get T3's `auth_invalid`. */
    val good: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    @Volatile
    var renewal: (token: String) -> Renewal = { Renewal.Revoked }

    /** Happens while the machine answers. */
    @Volatile
    var meanwhile: () -> Unit = { }
    val tickets: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    fun ticket(token: String): Boolean {
        tickets += token
        meanwhile()
        return token in good
    }

    fun renew(token: String): Renewal {
        meanwhile()
        return renewal(token)
    }
}

/** One machine the phone is paired with, its shelf of tokens and the session that runs for it. */
interface PairedMachineUnderTest : AutoCloseable {
    /** The token on the shelf; null when there is none. */
    fun held(): String?

    /** The running session asks for a ticket, renewing its token first when that is due. Blocks. */
    fun ask(): Asked

    /** The user pairs again and the machine gives [token]: as the pairing screen does it, with the session still running. */
    fun pair(token: String)

    /** The running session asks the machine for a ticket by itself, within a few seconds: with which token. Null: it does not. */
    fun asksByItself(): String?

    /** Reading or writing the shelf throws. */
    fun shelfFails(isFailing: Boolean)
}

fun interface PairedMachineFactory {
    /** Paired with [token]. [isDue]: it must be renewed before it is used. */
    fun start(machine: MachineScript, token: String, isDue: Boolean): PairedMachineUnderTest
}

/** Decision 011.5, and what 011.11 means for the session: for a subclass in data/net. */
@Timeout(60)
abstract class TokenSuite(private val factory: PairedMachineFactory) {
    private val script = MachineScript()

    private fun paired(isDue: Boolean = false, test: (PairedMachineUnderTest) -> Unit) {
        script.good += OLD
        factory.start(script, OLD, isDue).use(test)
    }

    /** The user pairs again while the machine answers; the first answer only. Pairing may have to wait for that answer. */
    private fun PairedMachineUnderTest.pairsMeanwhile(): () -> Unit {
        var started: Thread? = null
        script.meanwhile = {
            script.meanwhile = { }
            script.good += NEW
            started = thread { pair(NEW) }.also { it.join(300) }
        }
        return { checkNotNull(started) { "the machine was not asked" }.join(20_000) }
    }

    private fun PairedMachineUnderTest.assertNew(where: String) {
        assertEquals(NEW, held(), "$where, the shelf")
        assertEquals(Asked.Ticket(NEW), ask(), "$where, the next ticket")
        assertEquals(NEW, held(), "$where, the shelf after that")
    }

    @Test
    fun `a renewal that comes back late does not overwrite a new pairing`() = paired(isDue = true) { machine ->
        script.renewal = { Renewal.Renewed(RENEWED) }
        script.good += RENEWED
        val done = machine.pairsMeanwhile()
        machine.ask()
        done()
        machine.assertNew("renewed")
    }

    @Test
    fun `a renewal that is refused does not delete a new pairing`() = paired(isDue = true) { machine ->
        val done = machine.pairsMeanwhile()
        machine.ask()
        done()
        machine.assertNew("refused")
    }

    @Test
    fun `a ticket that is refused does not delete a new pairing`() = paired { machine ->
        script.good -= OLD
        val done = machine.pairsMeanwhile()
        machine.ask()
        done()
        machine.assertNew("refused")
    }

    @Test
    fun `a refusal of a token that is not on the shelf any more says nothing about the one that is`() = paired { machine ->
        assertEquals(Asked.Ticket(OLD), machine.ask())
        script.good -= OLD
        script.good += NEW
        machine.pair(NEW)
        machine.assertNew("the old one is over")
    }

    @Test
    fun `a refused token that is on the shelf is deleted, and not sent again`() = paired { machine ->
        script.good -= OLD
        assertEquals(Asked.NotPaired, machine.ask())
        assertNull(machine.held())
        val asked = script.tickets.size
        assertEquals(Asked.NotPaired, machine.ask())
        assertEquals(asked, script.tickets.size)
    }

    @Test
    fun `a renewed token takes the place of the one that was used`() = paired(isDue = true) { machine ->
        script.renewal = { Renewal.Renewed(RENEWED) }
        script.good += RENEWED
        assertEquals(Asked.Ticket(RENEWED), machine.ask())
        assertEquals(RENEWED, machine.held())
    }

    @Test
    fun `a machine that is not well deletes nothing`() = paired(isDue = true) { machine ->
        script.renewal = { Renewal.Unavailable }
        machine.ask()
        assertEquals(OLD, machine.held())
    }

    @Test
    fun `a session that was told that it is not paired hears of the new pairing`() = paired { machine ->
        script.good -= OLD
        assertEquals(Asked.NotPaired, machine.ask())
        script.good += NEW
        machine.pair(NEW)
        assertEquals(NEW, machine.asksByItself(), "nobody else will ask")
        machine.assertNew("after it was told")
    }

    @Test
    fun `a session that is well uses the new pairing from then on`() = paired { machine ->
        assertEquals(Asked.Ticket(OLD), machine.ask())
        script.good += NEW
        machine.pair(NEW)
        machine.assertNew("both are good")
    }

    @Test
    fun `a shelf that cannot be read is not a shelf without a token`() = paired { machine ->
        machine.shelfFails(true)
        assertTrue(machine.ask() != Asked.NotPaired)
        machine.shelfFails(false)
        assertEquals(OLD, machine.held())
        assertEquals(Asked.Ticket(OLD), machine.ask())
    }

    private companion object {
        const val OLD = "token-old"
        const val NEW = "token-new"
        const val RENEWED = "token-renewed"
    }
}

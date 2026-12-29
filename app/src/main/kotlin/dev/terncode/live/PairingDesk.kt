package dev.terncode.live

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.PairingLink
import dev.terncode.design.text.PlainText
import dev.terncode.feature.account.PairingState
import dev.terncode.net.KnownRoute
import dev.terncode.net.NetEngine
import dev.terncode.net.Pairing
import dev.terncode.net.Routes
import dev.terncode.net.TokenShelf
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.MachineRecord
import dev.terncode.store.UserStore
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.Request

/** The Keystore did not give a key. Nothing was sent. */
internal class KeysLost : RuntimeException("keys", null, false, false)

/** What pairing needs of the backend. [paired]: the machine's record is stored. */
internal class DeskPorts(
    val engine: () -> NetEngine,
    val policy: Hosts,
    val user: () -> UserStore,
    val shelf: (UserStore) -> TokenShelf,
    val keys: BackendKeys,
    val io: (() -> Unit) -> Boolean,
    val paired: (EnvironmentRecord) -> Unit,
    val problem: (String, Throwable) -> Unit,
)

/**
 * Pairing in two steps. First the machine is asked who it is, without the code, and the user sees where the code would go;
 * then, when the user says so, the code is spent, with that very machine and no other.
 */
internal class PairingDesk(private val ports: DeskPorts) {
    /** [id]: who answered there. */
    class Found(val link: PairingLink, val id: String, val label: String)

    val state = MutableStateFlow<PairingState>(PairingState.Ready)
    private val round = AtomicInteger()

    @Volatile
    private var found: Found? = null

    /** Main thread, returns at once. */
    fun look(input: String) = work { mine ->
        val f = lookNow(input)
        // Whoever left the screen has not agreed to anything.
        if (mine == round.get()) {
            found = f
            val known = ports.user().environments().any { it.id == f.id }
            state.value = PairingState.Confirm(f.label, addressOf(f.link.base), f.link.base.isHttps, known)
        }
    }

    fun confirm() {
        val f = found ?: return
        found = null
        work { mine ->
            val label = pairNow(f)
            if (mine == round.get()) state.value = PairingState.Paired(label)
        }
    }

    /** Back to the field, or the screen is left: the code is forgotten. */
    fun reset() {
        round.incrementAndGet()
        found = null
        state.value = PairingState.Ready
    }

    fun resetKeys() = work { mine ->
        ports.keys.reset()
        if (mine == round.get()) state.value = PairingState.Ready
    }

    private fun work(task: (Int) -> Unit) {
        val mine = round.incrementAndGet()
        state.value = PairingState.Working
        val isTaken = ports.io {
            try {
                task(mine)
            } catch (e: Exception) {
                if (mine == round.get()) state.value = PairingState.Failed(pairingWords(e), e is KeysLost)
            }
        }
        if (!isTaken) state.value = PairingState.Failed("Pairing did not work.")
    }

    /** Blocking. Nothing is asked of an address that is not allowed, not even who it is. Nothing of the code is sent. */
    fun lookNow(input: String): Found {
        val link = ports.policy.link(input)
        val json = descriptor(link.base)
        val id = json.word("environmentId").ifEmpty { throw ConnectFailure(STEP, null, ConnectFailure.NOT_THE_SERVICE) }
        return Found(link, id, shown(json.word("label")))
    }

    /** As [Pairing] asks it; there the same is asked once more before the code goes. */
    private fun descriptor(base: HttpUrl): JsonObject {
        val url = requireNotNull(base.resolve(DESCRIPTOR))
        try {
            return ports.engine().call(Request.Builder().url(url).build(), TimeUnit.SECONDS.toMillis(SECONDS)).execute().use { answer ->
                if (!answer.isSuccessful) throw ConnectFailure(STEP, answer.code, "no_error_code")
                val source = answer.body.source()
                if (source.request(MOST + 1)) throw ConnectFailure(STEP, answer.code, ConnectFailure.NOT_THE_SERVICE, "too_large")
                runCatching { Json.parseToJsonElement(source.readUtf8()) }.getOrNull() as? JsonObject ?: throw ConnectFailure(STEP, answer.code, ConnectFailure.NOT_THE_SERVICE)
            }
        } catch (e: IOException) {
            throw ConnectFailure.network(STEP, e)
        }
    }

    private fun JsonObject.word(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    /** Blocking. The keys are there before the code is spent. */
    fun pairNow(found: Found): String {
        if (!ports.policy.allows(found.link.base)) throw HostRefused()
        val store = ports.user()
        checkKeys()
        val paired = Pairing(ports.engine(), ports.shelf(store), ports.keys.proof()).pair(found.link, expected = found.id)
        val record = checkNotNull(store.changeEnvironment(found.id) { known, count -> merged(known, found, MachineRecord(serverVersion = paired.descriptor.serverVersion), count.toLong()) })
        ports.paired(record)
        return record.label
    }

    private fun checkKeys() = try {
        ports.keys.proof().publicKey
        ports.keys.storage()
        Unit
    } catch (e: Exception) {
        ports.problem("the keys", e)
        throw KeysLost()
    }

    companion object {
        private const val STEP = "descriptor"
        private const val DESCRIPTOR = "/.well-known/t3/environment"
        private const val SECONDS = 10L
        private const val MOST = 1L shl 20
        private const val LONGEST = 60

        /** What the other end calls itself, as plain letters on one line: it is not trusted yet. */
        fun shown(label: String): String {
            val plain = StringBuilder()
            label.codePoints().forEach { if (PlainText.isPlain(it)) plain.appendCodePoint(it) }
            return plain.toString().trim().take(LONGEST).ifEmpty { "T3 Code" }
        }

        fun addressOf(base: HttpUrl): String = base.toString().trimEnd('/')

        /** A machine that is paired again keeps what is known of it, and gains an address. */
        fun merged(known: EnvironmentRecord?, found: Found, machine: MachineRecord, tint: Long): EnvironmentRecord {
            val new = KnownRoute(found.link.base.toString())
            val routes = listOf(new) + Routes.decode(known?.routesJson ?: "[]").filter { it.source != new.source || it.address != new.address }
            return EnvironmentRecord(found.id, found.label, Routes.encode(routes), known?.tint ?: tint, true, machine.copy(json = known?.descriptor?.json, lastOkRoute = known?.descriptor?.lastOkRoute), System.currentTimeMillis())
        }
    }
}

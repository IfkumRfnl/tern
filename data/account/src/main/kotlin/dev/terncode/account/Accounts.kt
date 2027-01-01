package dev.terncode.account

import dev.terncode.connect.ClerkClient
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.Secret
import java.io.IOException

/**
 * What survives the process. Encrypted by whoever implements it; each call has happened when it returns and may throw
 * [IOException].
 */
interface AccountVault {
    /** Null for nothing. Keys: `device`, `client`, `session`, `email`, `relay` and `machine:<environmentId>`. */
    fun read(accountId: String, key: String): Secret?

    fun write(accountId: String, key: String, value: Secret?)

    /** Every account that has anything. */
    fun accounts(): List<String>

    /** Everything of the account, in one step. */
    fun erase(accountId: String)
}

/** [http] obeys "come back later" over a restart only if its holds are kept by whoever makes it. */
class AccountPorts(
    val config: ConnectConfig,
    val http: ConnectHttp,
    val proofs: DpopProofs,
    val vault: AccountVault,
    val deviceId: String,
    val nowMillis: () -> Long,
    val newId: () -> String,
    /** How long T3 Connect may say nothing before the machine itself is asked for the next token. */
    internal val relayPatienceMillis: Long = 5_000,
    /** The relay's connection is opened while the sign-in service is still asked. */
    internal val opensAhead: Boolean = true,
) {
    private val live = LinkedHashMap<String, T3Account>()

    /** One object for each account, whoever asks: they share its tokens. */
    internal fun account(id: String): T3Account = synchronized(live) { live.getOrPut(id) { T3Account(id, this) } }

    internal fun accounts(): List<T3Account> = synchronized(live) { live.values.filter { !it.isSignedOut } }
}

/** Where things are in the vault. The session is written last: an account without one was never finished. */
internal object Keys {
    const val DEVICE = "device"
    const val CLIENT = "client"
    const val SESSION = "session"
    const val EMAIL = "email"
    const val RELAY = "relay"

    fun machine(environmentId: String) = "machine:$environmentId"
}

/** The accounts of this phone, read once. Thread-safe, off the main thread. */
class Accounts(private val ports: AccountPorts) {
    private var isRead = false

    /** What a process that died in a sign-in left behind goes here, before another sign-in can begin; it was never an account. */
    @Synchronized
    private fun read() {
        if (isRead) return
        val (whole, half) = ports.vault.accounts().partition(::isWhole)
        half.forEach(ports.vault::erase)
        whole.forEach(ports::account)
        isRead = true
    }

    /** Those that are signed in. */
    fun all(): List<T3Account> {
        read()
        return ports.accounts()
    }

    /** Those that are known without reading anything. */
    fun known(): List<T3Account> = ports.accounts()

    fun flow(): SignInFlow {
        read()
        return SignInFlow(ports)
    }

    /** What was kept cannot be opened any more. True when somebody was signed in. */
    fun forget(): Boolean {
        val all = ports.accounts()
        all.forEach { it.over() }
        return all.isNotEmpty()
    }

    private fun isWhole(id: String) = listOf(Keys.DEVICE, Keys.CLIENT, Keys.SESSION).all { ports.vault.read(id, it) != null }
}

/** A client for the sign-in service that keeps its device token where [keep] puts it, before it is used again. */
internal fun AccountPorts.clerk(device: Secret?, clientId: () -> String?, onClientId: (String) -> Unit, keep: (Secret) -> Unit): ClerkClient {
    http.policy.allow(config.clerkUrl)
    return ClerkClient(http, config, device, clientId, onClientId, keep)
}

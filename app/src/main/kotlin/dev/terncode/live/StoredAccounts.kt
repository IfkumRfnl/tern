package dev.terncode.live

import dev.terncode.account.AccountVault
import dev.terncode.connect.Secret
import dev.terncode.store.SecretVault
import dev.terncode.store.UserStore
import java.io.IOException

/** Accounts in the user file: every value sealed under `account:<id>:<key>`. What went wrong is said by its kind only. */
internal class StoredAccounts(private val store: UserStore, private val vault: SecretVault) : AccountVault {
    override fun read(accountId: String, key: String): Secret? = told { vault.get(name(accountId, key))?.let(::Secret) }

    override fun write(accountId: String, key: String, value: Secret?): Unit = told {
        val name = name(accountId, key)
        if (value == null) vault.delete(name) else vault.put(name, value.reveal())
    }

    override fun accounts(): List<String> = told { store.secretKeys(PREFIX).map { it.removePrefix(PREFIX).substringBefore(':') }.distinct() }

    override fun erase(accountId: String): Unit = told { store.deleteSecrets(name(accountId, "")) }

    private fun name(accountId: String, key: String): String {
        require(ID.matches(accountId)) { "not an account's id" }
        return "$PREFIX$accountId:$key"
    }

    private inline fun <T> told(work: () -> T): T = try {
        work()
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException(e.javaClass.name)
    }

    companion object {
        const val PREFIX = "account:"
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}

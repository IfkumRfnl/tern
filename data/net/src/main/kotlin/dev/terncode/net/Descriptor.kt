// Ported from T3 Code packages/client-runtime/src/state/shell.ts (shellIdentity, descriptorShellIdentity) and
// rpc/session.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.protocol.json.JsonScan
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.Machine
import dev.terncode.sync.ServerConfig
import dev.terncode.sync.ServerTraits
import dev.terncode.sync.shell.ShellIdentity
import kotlinx.serialization.json.JsonObject

/** `/.well-known/t3/environment`. A server that names no protocol speaks the first one. */
class MachineDescriptor internal constructor(json: JsonObject) {
    val environmentId: String = requireNotNull(json.text("environmentId")?.ifEmpty { null }) { "a descriptor without its machine" }
    val label: String = json.text("label").orEmpty()
    val protocol: Int = json.number("orchestrationProtocolVersion")?.toInt() ?: 1
    val serverVersion: String = json.text("serverVersion").orEmpty()
    internal val renews: Boolean get() = capabilities.flag("accessTokenRenewal") == true
    internal val renewsConnect: Boolean get() = capabilities.flag("connectSessionRenewal") == true
    private val databaseMigration = json.number("databaseMigration")?.toString()
    private val capabilities = json["capabilities"] as? JsonObject ?: JsonObject(emptyMap())

    internal val machine: Machine get() = Machine(environmentId, protocol, shellIdentity())

    /** Null when only the configuration names the flags. */
    private fun shellIdentity(): ShellIdentity? {
        val families = capabilities.flag("shellThreadFamilies") ?: return null
        return identityOf(serverVersion, databaseMigration, families, capabilities.flag("shellOlderSettled") == true)
    }
}

private fun identityOf(version: String, migration: String?, families: Boolean, olderSettled: Boolean) =
    ShellIdentity(version, migration, omitIdleSubagents = families, omitOlderSettled = olderSettled && families)

/** The configuration is large and the sync core needs six members of it: they are found without building a tree. */
internal object Configuration {
    /** Throws for text that is no JSON object. */
    fun read(text: String): ConfigurationValue {
        var isSnapshot = false
        var config = -1
        JsonScan.forEachField(text, 0) { ks, ke, vs, ve ->
            if (JsonScan.regionEquals(text, ks, ke, "type")) isSnapshot = JsonScan.plainString(text, vs, ve) == "snapshot"
            if (JsonScan.regionEquals(text, ks, ke, "config")) config = vs
            true
        }
        return ConfigurationValue(if (isSnapshot && config >= 0) Reader(text).read(config) else null, text)
    }

    private class Reader(private val text: String) {
        private var environmentId: String? = null
        private var version = ""
        private var migration: String? = null
        private var families = false
        private var olderSettled = false
        private var paged = false
        private var serverTime: String? = null

        fun read(at: Int): ServerConfig {
            JsonScan.forEachField(text, at) { ks, ke, vs, ve ->
                when (text.substring(ks, ke)) {
                    "environment" -> environment(vs)
                    "shellThreadFamilies" -> families = isTrue(vs, ve)
                    "shellOlderSettled" -> olderSettled = isTrue(vs, ve)
                    "threadSnapshotPagination" -> paged = isTrue(vs, ve)
                    "serverTime" -> serverTime = JsonScan.plainString(text, vs, ve)
                }
                true
            }
            val id = requireNotNull(environmentId) { "a configuration without its machine" }
            return ServerConfig(id, ServerTraits(identityOf(version, migration, families, olderSettled), paged), text, serverTime)
        }

        private fun environment(at: Int) = JsonScan.forEachField(text, at) { ks, ke, vs, ve ->
            when (text.substring(ks, ke)) {
                "environmentId" -> environmentId = JsonScan.plainString(text, vs, ve)
                "serverVersion" -> version = JsonScan.plainString(text, vs, ve).orEmpty()
                "databaseMigration" -> migration = text.substring(vs, ve).takeIf { it != "null" }
            }
            true
        }

        private fun isTrue(from: Int, to: Int) = text.regionMatches(from, "true", 0, 4) && to - from == 4
    }
}

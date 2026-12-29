package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.composer.sync.ServerCatalog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A provider's slash commands and skills for one folder, as T3 sends them on demand (`server.refreshProviders` with the
 * folder): the configuration leaves them out, since this client asks for `providerCatalogsOnDemand`
 * (client-runtime providerSkills.ts at a721f863). Asked when a composer opens there, again after five minutes, and once
 * more a little later while the machine is still scanning.
 */
internal class WorkspaceCatalogs(private val calls: (String) -> dev.terncode.calls.MachineCalls) {
    /** [models]: the folder's own models, where its project's provider configuration has some; null for the machine's. */
    class Lists(val commands: List<SlashCommand>, val skills: List<Skill>, val checkedAt: Long, val isPending: Boolean, val models: JsonArray? = null)

    private val held = ConcurrentHashMap<String, Lists>()
    private val asking = ConcurrentHashMap.newKeySet<String>()
    private val watchers = CopyOnWriteArrayList<() -> Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What is known for the folder, or null; asks the machine when that is old or missing. */
    fun of(environmentId: String, instanceId: String, cwd: String?): Lists? {
        if (cwd.isNullOrEmpty() || instanceId.isEmpty()) return null
        val key = "$environmentId\u0000$instanceId\u0000$cwd"
        val now = held[key]
        if (now == null || now.isPending || System.currentTimeMillis() - now.checkedAt >= FRESH) ask(key, environmentId, instanceId, cwd)
        return now
    }

    /** The machine is taken off the phone. */
    fun forget(environmentId: String) {
        held.keys.removeAll { it.startsWith("$environmentId\u0000") }
    }

    fun observe(watcher: () -> Unit): AutoCloseable {
        watchers += watcher
        return AutoCloseable { watchers -= watcher }
    }

    private fun ask(key: String, environmentId: String, instanceId: String, cwd: String) {
        if (!asking.add(key)) return
        scope.launch {
            try {
                repeat(TRIES) { attempt ->
                    val answer = calls(environmentId).ask("server.refreshProviders", buildJsonObject {
                        put("instanceId", instanceId)
                        put("cwd", cwd)
                    }, ANSWER)
                    val lists = (answer as? Answer.Given)?.value?.let { listsOf(it, instanceId, cwd) }
                    if (lists != null) {
                        held[key] = lists
                        watchers.forEach { it() }
                        if (!lists.isPending) return@launch
                    }
                    delay(PAUSE * (attempt + 1))
                }
            } finally {
                asking.remove(key)
            }
        }
    }

    private fun listsOf(value: kotlinx.serialization.json.JsonElement, instanceId: String, cwd: String): Lists? {
        val provider = ((value as? JsonObject)?.get("providers") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { (it["instanceId"] as? JsonPrimitive)?.contentOrNull == instanceId } ?: return null
        val snapshot = (provider["workspaceSnapshots"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { (it["cwd"] as? JsonPrimitive)?.contentOrNull == cwd } ?: return null
        // When it was asked, not when the machine looked: an old look of the machine's is not asked for again and again.
        val at = System.currentTimeMillis()
        val pending = (snapshot["slashCommandsPending"] as? JsonPrimitive)?.contentOrNull == "true"
        return Lists(ServerCatalog.commandsOf(snapshot["slashCommands"]), ServerCatalog.skillsOf(snapshot["skills"]), at, pending, snapshot["models"] as? JsonArray)
    }

    private companion object {
        /** T3's PROVIDER_WORKSPACE_SNAPSHOT_TTL_MS. */
        const val FRESH = 5 * 60_000L
        const val TRIES = 4
        const val PAUSE = 3_000L
        const val ANSWER = 60_000L
    }
}

package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.value
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class Branch(val name: String, val current: Boolean, val isDefault: Boolean, val worktree: String?, val remote: Boolean)

/** What is known of a project's folder. [isRepo] false: there is nothing to branch from. */
internal class Checkout(val isRepo: Boolean, val branches: List<Branch>) {
    val local: List<Branch> get() = branches.filter { !it.remote }
    val current: Branch? get() = branches.firstOrNull { it.current }

    /** Where a new worktree starts when nobody says otherwise. */
    val base: Branch? get() = local.firstOrNull { it.isDefault } ?: current ?: branches.firstOrNull { it.isDefault } ?: branches.firstOrNull()
}

/** The branches of the projects' folders, asked for when a project is looked at. [changed] on any thread. */
internal class Checkouts(private val backend: Backend, private val changed: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val known = ConcurrentHashMap<String, Checkout>()
    private val asked = ConcurrentHashMap<String, Long>()

    operator fun get(environmentId: String, folder: String): Checkout? = known["$environmentId/$folder"]

    /** Again only after a while: a switch of projects to and fro asks for nothing. */
    fun look(environmentId: String, folder: String) {
        if (folder.isEmpty()) return
        val key = "$environmentId/$folder"
        val now = System.currentTimeMillis()
        if (now - (asked.put(key, now) ?: 0) < FRESH) {
            asked[key] = now
            return
        }
        scope.launch {
            val answer = backend.calls(environmentId).ask("vcs.listRefs", buildJsonObject {
                put("cwd", folder)
                put("limit", MOST)
            }).value
            if (answer == null) {
                asked.remove(key)
                return@launch
            }
            known[key] = Checkout(answer.maybe("isRepo") == true, answer.list("refs").mapNotNull { r ->
                Branch(r.text("name") ?: return@mapNotNull null, r.flag("current"), r.flag("isDefault"), r.text("worktreePath"), r.flag("isRemote"))
            })
            changed()
        }
    }

    private companion object {
        const val FRESH = 20_000L
        const val MOST = 100
    }
}

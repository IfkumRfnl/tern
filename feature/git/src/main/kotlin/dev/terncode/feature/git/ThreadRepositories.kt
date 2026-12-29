// The repositories beside a thread's folder, after T3 Code packages/client-runtime/src/state/threadRepositories.ts
// (threadRepositorySections, pinnableThreadRepositories, addableTaskFolderRepositories) and apps/mobile/src/features/threads/
// git/ThreadRepositoryRows.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.git

import androidx.compose.runtime.mutableStateMapOf

/** [path]: where it is worked in, which is what tells it from others. [isPinned]: the user put it there, and can take it away. */
data class Beside(val name: String, val path: String, val isPinned: Boolean = false)

/** [shown]: with rows of their own. [others]: what can be added. */
internal class Repositories(val shown: List<Beside>, val others: List<Beside>)

internal object ThreadRepositories {
    /** So many have a row before the rest are folded away. */
    const val VISIBLE = 4

    /** Pins live as long as the app does, as T3's: by thread, in the order they were made. */
    private val pins = mutableStateMapOf<String, List<Beside>>()

    fun pinned(thread: String): List<Beside> = pins[thread].orEmpty()

    fun pin(thread: String, b: Beside) {
        val now = pinned(thread)
        if (now.none { same(it.path, b.path) }) pins[thread] = now + b.copy(isPinned = true)
    }

    fun unpin(thread: String, b: Beside) {
        pins[thread] = pinned(thread).filter { !same(it.path, b.path) }
    }

    /**
     * Of a thread that works in the project's own folder ([reaches]) or in one worktree: what it pinned, then what it changed,
     * and the project's other repositories to pin. Never its own [folder], which has this page.
     */
    fun of(folder: String, known: List<Beside>, pinned: List<Beside>, changed: List<Beside>, reaches: Boolean): Repositories {
        val shown = ArrayList<Beside>()
        for (b in (if (reaches) pinned else emptyList()) + changed) if (!same(b.path, folder) && shown.none { same(it.path, b.path) }) shown += b
        return Repositories(shown, if (!reaches) emptyList() else known.filter { k -> !same(k.path, folder) && shown.none { same(it.path, k.path) } })
    }

    fun same(a: String, b: String) = a.replace('\\', '/').trimEnd('/').equals(b.replace('\\', '/').trimEnd('/'), ignoreCase = ':' in a)
}

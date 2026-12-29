// Follows T3 Code apps/mobile/src/features/threads/ThreadHeader.tsx ("Open in Devin") at 678a906e (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.design.overlay.Overlays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The thread's folder opened in an editor on its machine, when the machine has that editor (T3 `shell.openInEditor`). */
internal object EditorOpen {
    const val DEVIN = "devin"

    /** Null unless the machine lists the editor and the thread has a folder. */
    fun opener(calls: MachineCalls?, cwd: String, editor: String, scope: CoroutineScope, overlays: () -> Overlays?): (() -> Unit)? {
        if (calls == null || cwd.isEmpty()) return null
        if (editor !in calls.config.value.texts("availableEditors")) return null
        return {
            scope.launch {
                val answer = calls.ask("shell.openInEditor", buildJsonObject { put("cwd", cwd); put("editor", editor) })
                answer.trouble(calls.name)?.let { overlays()?.toast("Open in Devin: $it") }
            }
        }
    }
}

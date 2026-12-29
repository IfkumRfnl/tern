// Follows T3 Code apps/mobile/src/features/threads/ThreadSideChatsRow.tsx (Delete side chat) and ThreadGuestShareBar.tsx
// (Stop sharing) at 678a906e (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.live.order
import kotlinx.coroutines.launch

/** What the rows above a thread's composer do on its machine. */
internal object ThreadBesides {
    fun deleteSideChat(app: AppModel, environmentId: String, threadId: String) {
        val backend = app.phone?.backend ?: return
        app.scope.launch { backend.calls(environmentId).order("thread.delete", threadId)?.let { app.overlays?.toast("Could not delete side chat: $it") } }
    }

    /** A Codex template's "Use template": its prompt at the end of the draft (T3 handleUseArtifactTemplate). */
    fun useTemplate(composer: dev.terncode.feature.composer.ComposerControl?, prompt: String) {
        val text = composer?.text ?: return
        val next = dev.terncode.feature.thread.model.ArtifactTemplates.append(text.text.toString(), prompt)
        if (next != text.text.toString()) text.set(next)
    }

    fun stopGuestShare(app: AppModel, environmentId: String, threadId: String) {
        val backend = app.phone?.backend ?: return
        app.scope.launch { backend.calls(environmentId).order("thread.guest-share.close", threadId)?.let { app.overlays?.toast("Could not stop sharing: $it") } }
    }
}

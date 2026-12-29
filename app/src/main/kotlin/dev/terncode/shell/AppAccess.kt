// Ported from T3 Code apps/mobile/src/features/projects/suggestAppAccess.ts (suggestAppAccessForRemote) and
// packages/client-runtime/src/sourceControlClients.ts (appSignInTargetForRemote) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.design.page.confirm
import dev.terncode.feature.pulls.AppSignIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** After a clone: when the machine is signed in through GitHub's app and that does not reach the repository, offers to install it there. */
internal object AppAccess {
    private val GITHUB = Regex("^(?:https?://(?:[^@/]+@)?|ssh://(?:[^@/]+@)?|git://|[^@/\\s]+@)github\\.com(?::\\d+)?[/:]([^/\\s]+/[^/\\s]+?)(?:\\.git)?/?$", RegexOption.IGNORE_CASE)

    /** `owner/name` as written; null for a repository that is not on github.com, the one host with such an app. */
    fun repositoryOf(remote: String): String? = GITHUB.find(remote.trim())?.groupValues?.get(1)

    fun suggest(app: AppModel, context: Context, calls: MachineCalls, remote: String) {
        val repository = repositoryOf(remote) ?: return
        app.scope.launch {
            val answer = calls.ask("sourceControl.appAccess", buildJsonObject {
                put("provider", "github")
                put("host", AppSignIn.HOST)
                put("repository", repository)
            })
            if (answer.value?.text("status") != "not-covered") return@launch
            app.overlays?.confirm(
                "Give ${AppSignIn.NAME} access to ${repository.substringBefore('/')}",
                "It isn't installed there, so GitHub requests for $repository use your own login and its lower rate limit.", "Install", danger = false,
            ) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppSignIn.INSTALL)).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    app.overlays?.toast("Nothing on this phone opens that")
                }
            }
        }
    }
}

package dev.terncode.feature.pulls

// After T3 Code apps/mobile/src/features/pull-requests/SourceControlAppAccessNotice.tsx and
// packages/source-control-github/src/shared/definition.ts (APP_SIGN_IN) at origin/main 678a906e.

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The host's app the server can sign in with, as T3's `appSignIn`: only GitHub has one. */
object AppSignIn {
    const val NAME = "T3 Code for GitHub"
    const val HOST = "github.com"
    const val INSTALL = "https://github.com/apps/t3-code-for-github/installations/new"

    /** Whether to ask at all: a GitHub pull request on github.com, with the server signed in through the app there. */
    fun applies(provider: String?, host: String, signIn: String?): Boolean =
        provider == "github" && host.ifEmpty { HOST }.lowercase() == HOST && !signIn.isNullOrBlank()
}

/** Says when the server's app cannot reach this repository, so its requests fall back to the user's own login. */
@Composable
internal fun AppAccessNotice(theme: Theme, model: PullModel, p: Pull, host: PullHost) {
    val notCovered by produceState(false, model.key) {
        val signIn = model.calls.config.value.at("settings").at("sourceControlHosts").at("github").at("signIns").text(AppSignIn.HOST)
        if (!AppSignIn.applies(p.json.text("provider"), model.key.host, signIn)) return@produceState
        val answer = model.calls.ask(
            "sourceControl.appAccess",
            buildJsonObject { put("provider", "github"); put("host", AppSignIn.HOST); put("repository", model.key.repository) },
            15_000,
        )
        value = answer.value?.text("status") == "not-covered"
    }
    if (!notCovered) return
    val owner = model.key.repository.substringBefore('/')
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.raised, radius = Radius.card).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(4.dp)) {
        Text("${AppSignIn.NAME} isn't installed on $owner, so requests here use your own GitHub login and its lower rate limit.", Type.bodyM, theme.text.secondary)
        Text("Install on $owner", Type.labelM, theme.text.primary, Modifier.clickable(role = Role.Button) { host.link(AppSignIn.INSTALL) })
    }
}

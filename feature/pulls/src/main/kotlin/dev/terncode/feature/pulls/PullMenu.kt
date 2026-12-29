package dev.terncode.feature.pulls

// Items of the page's menu: after T3 Code apps/mobile/src/features/pull-requests/PullRequestRouteScreen.tsx,
// usePullRequestMaintainerEdits.ts and pullRequestActions.ts (origin/main 678a906e).

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.here
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.put

/** T3's "Open on GitHub": the host by its name. */
internal val Pull.openOn: String
    get() = "Open on " + when (json.text("provider")) {
        "github" -> "GitHub"
        "gitlab" -> "GitLab"
        "bitbucket" -> "Bitbucket"
        "azure-devops" -> "Azure DevOps"
        else -> "the host"
    }

/** The title alone, or the text alone: a change of one does not put back the other (T3 PullRequestEditScreen). */
internal fun editItems(model: PullModel, p: Pull, overlays: Overlays, host: PullHost, add: (String, IconShape?, () -> Unit) -> Unit) {
    if (!p.canEdit) return
    add("Edit the title", Icons.Pencil) { overlays.write(model, host.avatars, Writing("Edit title", "Title", "Save", "title", p.title, long = false, most = 1024, may = model.may { it.canEdit }) { t, then -> model.editTitle(t, then) }) }
    add("Edit the description", Icons.Pencil) { overlays.write(model, host.avatars, Writing("Edit description", "Description", "Save", "text", p.raw, mayBeEmpty = true, may = model.may { it.canEdit }) { t, then -> model.editText(t, then) }) }
}

/** Share…, and "Allow edits from maintainers" where the host and the viewer may change it. */
internal fun moreItems(model: PullModel, p: Pull, overlays: Overlays, host: PullHost, add: (String, IconShape?, () -> Unit) -> Unit) {
    add("Share…", Icons.Share) { host.share(p.url) }
    if (p.can("merge") && p.queue == null && p.mergeMethods.size > 1 && model.stacking.blocks(p) == null) add("Merge with another method…", Icons.Merged) { merge(model, p, overlays, pick = true) }
    val may = p.json.at("capabilities").at("edit").flag("maintainerEdits") && p.json.at("viewerPermissions").maybe("maintainerEdits") != false
    if (!may || !p.mayWrite) return
    val on = p.json.flag("maintainerCanModify")
    add(if (on) "Allow edits from maintainers: on" else "Allow edits from maintainers: off", Icons.Pencil) {
        model.order("pullRequests.update") { put("maintainerCanModify", !on) }
    }
}

/** The changes, brought to [path] once its page is read (T3 "View file diff", a guide's file): a hidden test file shows too. */
internal fun openFile(model: PullModel, host: PullHost, path: String) {
    model.fileAnchor = java.security.MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    host.changes()
}

/** Opened from a list row's "Request review" (T3 usePullRequestListActions): the picker opens once the pull request is read. */
@Composable
fun ReviewersOnce(model: PullModel, overlays: Overlays) {
    var asked by remember(model) { mutableStateOf(false) }
    val p = model.pull.here
    LaunchedEffect(p != null) {
        if (p == null || asked) return@LaunchedEffect
        asked = true
        if (p.canRequest) askReviewers(model, overlays, p) else model.tell("Reviews cannot be requested here")
    }
}

/** T3's `changeRequestChecksUrl`: GitHub's checks tab; other hosts have none, and their page is opened. */
internal val Pull.checksUrl: String?
    get() = url.takeIf { it.startsWith("https://") }?.let { if (json.text("provider") == "github") it.trimEnd('/') + "/checks" else it }

/** The address from what the page was opened with, while the host has not said it; null for a host whose addresses are not known. */
internal fun addressOf(k: PullKey): String? {
    val host = k.host.lowercase().ifEmpty { "github.com" }
    val names = host.substringBefore(':').split('.')
    val path = when {
        host == "github.com" || host.endsWith(".ghe.com") || "github" in names -> "pull"
        "gitlab" in names -> "-/merge_requests"
        host == "bitbucket.org" -> "pull-requests"
        host == "codeberg.org" || "forgejo" in names || "gitea" in names -> "pulls"
        else -> return null
    }
    return "https://$host/${k.repository}/$path/${k.number}"
}

/** The menu while the pull request is not read or could not be: its link is still good (T3 #85f883902). */
internal fun unreadMenu(model: PullModel, overlays: Overlays, host: PullHost) {
    val url = model.first.summary?.text("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: addressOf(model.key)
    val all = buildList<Choice<() -> Unit>> {
        if (url != null) {
            add(Choice({ host.link(url) }, providerLabel(url), icon = Icons.Globe))
            add(Choice({ host.copy(url) }, "Copy link", icon = Icons.Link))
            add(Choice({ host.share(url) }, "Share…", icon = Icons.Share))
        }
        add(Choice({ model.load(fresh = true) }, "Refresh", icon = Icons.Refresh))
    }
    overlays.choose("#${model.key.number}", all, find = false) { it() }
}

/** The app with the addresses of this pull request's text made whole. */
@Composable
internal fun pageHost(given: PullHost, p: Pull?): PullHost {
    val provider = p?.provider.orEmpty()
    val url = p?.url.orEmpty()
    return remember(given, provider, url) { if (url.isEmpty()) given else PageHost(given, PageLinks(provider, url)) }
}

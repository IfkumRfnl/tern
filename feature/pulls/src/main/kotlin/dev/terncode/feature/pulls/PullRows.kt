package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.ago

/** What the list's rows need of the app: the link handed on, copied, or opened at the host. */
interface PullRowHost {
    fun open(key: PullKey)
    fun share(url: String)
    fun copy(url: String)
    fun browse(url: String)

    /** What was typed names a pull request that can be read here, and it was opened. */
    fun find(typed: String): Boolean = false

    /** Pictures of the authors; null where none load. */
    val avatars: PullAvatars? get() = null

    /** The pull request with its reviewers' picker open. */
    fun reviewers(key: PullKey) = open(key)
}

/**
 * T3's menu of a row (apps/mobile/src/features/pull-requests/usePullRequestListActions.ts at 2fe9f932, MIT, see NOTICE):
 * open it, ask for a review, ready or draft, close or reopen, and its link. A change of state is confirmed first.
 */
internal fun rowMenu(r: PullRow, model: PullsModel, overlays: Overlays, host: PullRowHost) {
    val terms = Terms.of(r.url)
    val open = r.state == PullState.Open || r.state == PullState.Draft
    val all = buildList {
        add(Choice("open", "Open ${terms.singular}", icon = Icons.PullRequest))
        if (open) {
            add(Choice("request-review", "Request review", icon = Icons.User))
            add(if (r.state == PullState.Draft) Choice("ready", "Mark ready for review", icon = Icons.Check) else Choice("draft", "Convert to draft", icon = Icons.Pencil))
            add(Choice("close", "Close ${terms.singular}", icon = Icons.Close, danger = true))
        }
        if (r.state == PullState.Closed) add(Choice("reopen", "Reopen ${terms.singular}", icon = Icons.Refresh))
        if (r.url.isNotEmpty()) {
            add(Choice("share", "Share…", icon = Icons.Share))
            add(Choice("copy", "Copy link", icon = Icons.Link))
            add(Choice("provider", providerLabel(r.url), icon = Icons.Globe))
        }
    }
    overlays.choose("#${r.key.number} · ${r.title}", all, find = false) { what ->
        when (what) {
            "open" -> host.open(r.key)
            "request-review" -> host.reviewers(r.key)
            "share" -> host.share(r.url)
            "copy" -> host.copy(r.url)
            "provider" -> host.browse(r.url)
            else -> {
                val label = all.first { it.value == what }.title
                overlays.confirm("$label?", "#${r.key.number} · ${r.title}", label, danger = what == "close") { model.act(r, what) { overlays.toast(it) } }
            }
        }
    }
}

/** `openOnProviderLabel`. */
internal fun providerLabel(url: String): String {
    val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
    return when {
        host == "github.com" || host.endsWith(".ghe.com") -> "Open on GitHub"
        host == "gitlab.com" || "/-/merge_requests/" in url -> "Open on GitLab"
        host == "codeberg.org" -> "Open on Codeberg"
        host == "bitbucket.org" -> "Open on Bitbucket"
        else -> "Open in browser"
    }
}

/** T3's row (PullRequestListRow.tsx at bd8b92385): whose and where, the title, then its labels and how it stands. */
@Composable
internal fun PullLine(theme: Theme, r: PullRow, onHold: (() -> Unit)? = null, avatars: PullAvatars? = null, onClick: () -> Unit) {
    val stack = r.stack.replace(" of ", "/")
    val spoken = listOfNotNull(
        r.title, "${r.key.repository} ${r.key.number}", r.state.words, "by ${r.author}".takeIf { r.author.isNotEmpty() }, "Private".takeIf { r.isPrivate }, "Conflicts".takeIf { r.conflicts && r.state == PullState.Open },
        "Asks you".takeIf { r.asksYou }, "Checks ${r.checks.name.lowercase()}".takeIf { r.checks != ChecksState.None }, "stack ${r.stack}".takeIf { r.stack.isNotEmpty() },
        r.review.replace('-', ' ').takeIf { it == "approved" || it == "changes requested" }, r.labels.joinToString().ifEmpty { null },
    ).joinToString(". ")
    Row(
        Modifier.tap(theme, onLongClick = onHold, onClick = onClick).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).clearAndSetSemantics { contentDescription = spoken },
        Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (r.state == PullState.Merged) Icons.Merged else Icons.PullRequest, stateInk(theme, r.state), size = 20.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                PullAvatar(theme, avatars, r.author, r.avatar, 16.dp)
                Text("${r.key.repository} #${r.key.number}", Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
                if (r.isPrivate) Text("Private", Type.labelS, theme.text.tertiary, maxLines = 1)
                if (stack.isNotEmpty()) {
                    Icon(Icons.Layers, theme.text.tertiary, size = 12.dp)
                    Text(stack, Type.labelS, theme.text.tertiary, maxLines = 1)
                }
                Text(ago(r.updatedAt), Type.labelS, theme.text.tertiary, maxLines = 1)
            }
            Text(r.title, Type.bodyM, theme.text.primary, maxLines = 2)
            Row(Modifier.defaultMinSize(minHeight = 20.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    if (r.asksYou) Text("Asks you", Type.labelS, theme.accent.text, maxLines = 1)
                    if (r.conflicts && r.state == PullState.Open) Text("Conflicts", Type.labelS, theme.status.warning, maxLines = 1)
                    r.labels.take(2).forEachIndexed { i, name -> RowLabel(theme, name, r.inks.getOrNull(i).orEmpty(), Modifier.weight(1f, fill = false)) }
                    if (r.labels.size > 2) Text("+${r.labels.size - 2}", Type.labelS, theme.text.tertiary, maxLines = 1)
                }
                Checks(theme, r.checks)
                if (r.review == "approved") Icon(Icons.User, theme.status.success, size = 14.dp)
                if (r.review == "changes-requested") Icon(Icons.User, theme.status.warning, size = 14.dp)
                if (r.added + r.removed > 0) {
                    Text("+${r.added}", Type.labelS, theme.status.success, maxLines = 1)
                    Text("−${r.removed}", Type.labelS, theme.status.dangerText, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun RowLabel(theme: Theme, name: String, hex: String, modifier: Modifier) {
    val ink = colourOf(hex)?.let { Color(it) }
    Row(modifier.widthIn(max = 160.dp).surface(ink?.copy(alpha = 0.125f) ?: theme.bg.inset, radius = 6.dp).padding(horizontal = 6.dp, vertical = 2.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        if (ink != null) Spacer(Modifier.size(5.dp).drawBehind { drawCircle(ink) })
        Text(name, Type.labelS, theme.text.secondary, maxLines = 1)
    }
}

/** A sign and not only a colour: what passes and what fails are told apart without it. */
@Composable
private fun Checks(theme: Theme, c: ChecksState) = when (c) {
    ChecksState.None -> Unit
    ChecksState.Passing -> Icon(Icons.Check, theme.status.success, size = 14.dp)
    ChecksState.Failing -> Icon(Icons.Close, theme.status.danger, size = 14.dp)
    ChecksState.Pending -> Icon(Icons.Clock, theme.status.warning, size = 14.dp)
}

internal fun stateInk(theme: Theme, s: PullState) = when (s) {
    PullState.Open -> theme.status.success
    PullState.Draft -> theme.text.tertiary
    PullState.Merged -> theme.status.merged
    PullState.Closed -> theme.status.dangerText
}

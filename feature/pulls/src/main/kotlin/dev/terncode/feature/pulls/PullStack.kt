package dev.terncode.feature.pulls

// Merging a stack: after T3 Code packages/client-runtime/src/pullRequestStack.ts and
// apps/mobile/src/features/pull-requests/PullRequestMergeControls.tsx (origin/main 678a906e).

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The stack a pull request is in, as its host said it last in this session. Main thread. */
@Stable
class PullStack {
    class Layer(val number: Int, val open: Boolean, val draft: Boolean, val merged: Boolean, val headSha: String?)

    /** The stack's own number, or null in none. */
    var number by mutableStateOf<Int?>(null)
        private set
    var base by mutableStateOf("")
        private set
    var layers by mutableStateOf<List<Layer>>(emptyList())
        private set

    /** The host answered after the last look: only then may a merge go by it (T3 `isFresh`). */
    var isFresh by mutableStateOf(false)
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Asks for `pullRequests.stack`; the layers for the page, or null when it could not be read. */
    internal suspend fun read(model: PullModel): List<StackLayer>? {
        isFresh = false
        val answer = model.ask("pullRequests.stack")
        val json = answer.value
        hasFailed = json == null
        if (json == null) return null
        take(json)
        return json.list("layers").map { l -> StackLayer(l.int("number"), l.words("title"), stateOf(l), l.int("number") == model.key.number) }
    }

    /** The host's answer: null or none when the pull request is in no stack. */
    internal fun take(json: JsonElement) {
        isFresh = true
        val there = json !is JsonNull && json.list("layers").isNotEmpty()
        number = if (there) json.int("number").takeIf { it > 0 } else null
        base = json.words("base")
        layers = if (!there) emptyList() else json.list("layers").map { l ->
            Layer(l.int("number"), l.text("state") == "open", l.flag("isDraft"), l.text("state") == "merged", l.text("headSha"))
        }
    }

    /** What a merge through [at] lands, bottom first, and why it may not ([MergeScope.reason]). */
    fun scope(at: Int): MergeScope {
        val position = layers.indexOfFirst { it.number == at }
        val landing = layers.take(position + 1).filter { !it.merged }
        val heads = landing.mapNotNull { l -> l.headSha?.let { l.number to it } }
        val reason = when {
            position < 0 -> "This pull request is no longer in the stack. Refresh it."
            !layers[position].open || landing.isEmpty() -> "There are no open layers to merge through this pull request."
            landing.any { !it.open } -> "Reopen the closed layers before merging this stack."
            landing.any { it.draft } -> "Mark every layer being merged ready for review."
            heads.size != landing.size -> "Refresh the stack to load its latest revisions before merging."
            else -> null
        }
        return MergeScope(landing.map { it.number }, heads, reason)
    }

    /** Why [p] cannot be merged now because of its stack, or null. A server that merges stacks merges one alone only once its host said there is none. */
    fun blocks(p: Pull): String? {
        val acts = p.mergesStacks
        val number = number
        return when {
            number != null && !acts -> "This environment can display stacks but cannot merge them."
            number != null && !isFresh -> "Refresh the stack before merging."
            number != null -> scope(p.key.number).reason
            !acts || isFresh -> null
            hasFailed -> "Couldn't check stack membership. Refresh before merging."
            else -> "Checking stack membership…"
        }
    }
}

class MergeScope(val layers: List<Int>, val heads: List<Pair<Int, String>>, val reason: String?)

/** The host merges stacks (T3 `supportsStackActions`). */
internal val Pull.mergesStacks: Boolean get() = hasStacks && json.at("capabilities").flag("stackActions")

/** The merge button; under it what keeps it from merging. */
@Composable
internal fun MergeButton(theme: Theme, model: PullModel, p: Pull, overlays: Overlays, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(4.dp)) {
    val stack = model.stacking
    // What the button itself says instead, such as its place in the merge queue; then there is no reason under it.
    val status = p.mergeStatus()
    val reason = if (status == null) stack.blocks(p) else null
    val n = if (stack.number != null) stack.scope(p.key.number).layers.size else 1
    val name = mergeMethodOf(model, p)?.let(::mergeName) ?: "Merge"
    Button(theme, status ?: if (n > 1) "$name stack ($n)" else name, Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !model.busy && status == null && reason == null) { merge(model, p, overlays) }
    reason?.let { Text(it, Type.labelS, theme.text.tertiary, maxLines = 2) }
}

/** T3 `resolveMergeMethod`: the project's setting, the method used last, squash, else the first the host allows. */
internal fun mergeMethodOf(model: PullModel, p: Pull): String? {
    val methods = p.mergeMethods
    val settings = model.calls.config.value.at("settings")
    val project = settings.at("projectSettingsOverrides").at(model.key.projectId).text("pullRequestMergeMethod") ?: settings.text("pullRequestMergeMethod")
    return listOfNotNull(project, MergeMethods.last, "squash").firstOrNull { it in methods } ?: methods.firstOrNull()
}

/** The method merged with last (T3 `preferences.pullRequestMergeMethod`); [keep] writes it down. */
object MergeMethods {
    @Volatile
    var last: String? = null

    @Volatile
    var keep: (String) -> Unit = {}

    internal fun used(method: String) {
        if (method == last) return
        last = method
        keep(method)
    }
}

/** [pick]: the user chooses the method, else the resolved one goes. */
internal fun merge(model: PullModel, p: Pull, overlays: Overlays, pick: Boolean = false) {
    val warnings = listOfNotNull(
        p.checks.count { it.tone == CheckTone.Failed }.takeIf { it > 0 }?.let { if (it == 1) "1 check failed." else "$it checks failed." },
        p.checks.count { it.tone == CheckTone.Running }.takeIf { it > 0 }?.let { "Checks still run." },
        if (p.behindBy > 0) "The branch is behind ${p.base}." else null,
    ).joinToString(" ")
    val stack = model.stacking
    val number = stack.number
    fun sure(method: String) {
        MergeMethods.used(method)
        // The host refuses when the head on this screen is no longer the last one.
        if (number == null) return overlays.confirm("${mergeName(method)}?", "\"${p.title}\" goes into ${p.base}. $warnings".trim(), "Merge", danger = warnings.isNotEmpty()) { model.merge(method, p.headSha) }
        val scope = stack.scope(p.key.number)
        val n = scope.layers.size
        val title = if (n > 1) "Merge $n stack layers?" else "${mergeName(method)}?"
        val about = "Merge ${scope.layers.joinToString(" → ") { "#$it" }} into ${stack.base} using ${mergeName(method).lowercase()}. Layers above #${p.key.number} stay open. $warnings".trim()
        overlays.confirm(title, about, "Merge", danger = warnings.isNotEmpty()) {
            model.merge(method, p.headSha) {
                put("stackNumber", number)
                put("expectedStackHeads", heads(scope))
            }
        }
    }
    val method = mergeMethodOf(model, p) ?: return
    if (!pick || p.mergeMethods.size == 1) sure(method) else overlays.choose("Merge", p.mergeMethods.map { Choice(it, mergeName(it), selected = it == method) }) { sure(it) }
}

/** T3 `stackAutoMerge`: a request on this layer covers the open layers below it too. */
private fun autoMergesStack(model: PullModel, p: Pull) = model.stacking.number != null && p.mergesStacks && p.json.at("capabilities").flag("stackAutoMerge")

/** Merging by itself: turned on, turned off, or out of the host's merge queue; null where it cannot be changed now. */
internal fun autoMergeItem(model: PullModel, p: Pull, overlays: Overlays): Choice<() -> Unit>? {
    val stack = model.stacking
    if (p.can("disable-auto-merge")) {
        val name = if (p.queue != null) "Remove from queue" else "Disable auto-merge"
        return Choice({
            overlays.confirm("$name?", "The host stops merging this ${Terms.of(p.url).singular} by itself.", name) {
                model.action("disable-auto-merge", "") { if (p.queue == null && autoMergesStack(model, p)) stack.number?.let { put("stackNumber", it) } }
            }
        }, name, icon = Icons.Clock)
    }
    val whole = autoMergesStack(model, p)
    val may = if (stack.number == null) stack.blocks(p) == null else whole && stack.isFresh && stack.scope(p.key.number).reason == null
    if (!p.can("enable-auto-merge") || !may) return null
    return Choice({
        val now = mergeMethodOf(model, p)
        overlays.choose("Enable auto-merge", p.mergeMethods.map { Choice(it, mergeName(it), "When its requirements are met. This may be at once.", selected = it == now) }) { m ->
            MergeMethods.used(m)
            model.action("enable-auto-merge", "Auto-merge pending") {
                put("mergeMethod", m)
                p.headSha?.let { put("expectedHeadSha", it) }
                if (whole) stack.number?.let {
                    put("stackNumber", it)
                    put("expectedStackHeads", heads(stack.scope(p.key.number)))
                }
            }
        }
    }, "Enable auto-merge", icon = Icons.Clock)
}

private fun heads(scope: MergeScope) = JsonArray(scope.heads.map { (layer, sha) -> buildJsonObject { put("number", layer); put("headSha", sha) } })

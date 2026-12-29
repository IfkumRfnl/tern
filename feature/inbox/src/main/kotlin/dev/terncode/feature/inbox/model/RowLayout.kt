// Ported from T3 Code packages/client-runtime/src/threadRowLayout.ts (resolveSidebarRowLayout, resolveSidebarRowLines,
// moveSidebarRowToken, storedSidebarRowLayout, MOBILE_DEFAULT_STORED_LAYOUT), packages/shared/src/sidebarRowLayout.ts and
// state/threadGroups.ts (threadGroupRowLayout) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/** What a thread row can show. [forms]: the looks it can take, the usual one first. */
enum class RowItem(val wire: String, val label: String, val forms: List<String> = emptyList()) {
    Title("title", "Thread title", listOf("truncate", "wrap")),
    ProjectIcon("projectIcon", "Project icon"),
    ProjectName("projectName", "Project name"),
    Environment("environment", "Environment", listOf("wide", "compact")),
    Branch("branch", "Branch", listOf("wide", "compact")),

    /** Kept where another client put it; this list knows no terminals and shows none. */
    Terminals("terminals", "Running terminals"),
    PullRequest("pullRequest", "Pull request"),
    Issues("issues", "Linked issues"),
    Agents("agents", "Provider"),
    Subagents("subagents", "Running subagents"),
    Time("time", "Time and status"),
    Spacer("spacer", "Spacer"),
}

enum class RowLineAt(val wire: String, val label: String) { Top("top", "Top line"), Middle("middle", "Middle line"), Bottom("bottom", "Bottom line"), Hidden("hidden", "Hidden") }

@Immutable
data class RowToken(val item: RowItem, val form: String? = null) {
    val wire: String get() = if (form == null) item.wire else "${item.wire}:$form"

    companion object {
        fun of(wire: String): RowToken? {
            val item = RowItem.entries.firstOrNull { it.wire == wire.substringBefore(':') } ?: return null
            return RowToken(item, item.forms.firstOrNull { it == wire.substringAfter(':', "") } ?: item.forms.firstOrNull())
        }
    }
}

/** The items of a thread row on its lines. [sameHeight]: empty lines keep their place, so all rows are as high. */
@Immutable
data class RowLayout(val lines: Map<RowLineAt, List<RowToken>>, val sameHeight: Boolean) {
    operator fun get(at: RowLineAt): List<RowToken> = lines[at].orEmpty()

    /** The line that has the title. */
    val title: RowLineAt = SHOWN.firstOrNull { line -> this[line].any { it.item == RowItem.Title } } ?: RowLineAt.Top

    fun hides(item: RowItem): Boolean = this[RowLineAt.Hidden].any { it.item == item }

    /**
     * What each line of a row holds, null where it folds away. A line with nothing but the provider and spacers folds, and
     * its provider joins the title's line. [keep]: a line that stays anyway, for an error or a request.
     */
    fun resolve(keep: RowLineAt?, has: (RowToken) -> Boolean): Map<RowLineAt, List<RowToken>?> {
        val folded = listOf(RowLineAt.Middle, RowLineAt.Bottom).filter { line ->
            line != title && line != keep && !(sameHeight && this[line].isNotEmpty()) && this[line].none { it.item != RowItem.Agents && it.item != RowItem.Spacer && has(it) }
        }
        val agents = folded.flatMap { line -> this[line].filter { it.item == RowItem.Agents } }
        return SHOWN.associateWith { line -> if (line in folded) null else if (line == title) this[line] + agents else this[line] }
    }

    /** [token] of [from] to [to], at [index]; a spacer that is hidden is gone, and the title cannot be hidden. */
    fun move(from: RowLineAt, at: Int, to: RowLineAt, index: Int = Int.MAX_VALUE): RowLayout {
        val token = this[from].getOrNull(at) ?: return this
        if (token.item == RowItem.Title && to == RowLineAt.Hidden) return this
        val next = lines.toMutableMap()
        next[from] = this[from].filterIndexed { i, _ -> i != at }
        if (token.item != RowItem.Spacer || to != RowLineAt.Hidden) next[to] = next[to].orEmpty().toMutableList().apply { add(index.coerceIn(0, size), token) }
        return copy(lines = next)
    }

    /** [move] as a drag ends: before the item that stands at [before] of [to] now, or at the end of that line. */
    fun drop(from: RowLineAt, at: Int, to: RowLineAt, before: Int?): RowLayout =
        move(from, at, to, if (before == null) Int.MAX_VALUE else if (from == to && before > at) before - 1 else before)

    fun form(line: RowLineAt, at: Int, form: String): RowLayout =
        copy(lines = lines + (line to this[line].mapIndexed { i, t -> if (i == at && form in t.item.forms) t.copy(form = form) else t }))

    fun withSpacer(line: RowLineAt = RowLineAt.Bottom): RowLayout = copy(lines = lines + (line to this[line] + RowToken(RowItem.Spacer)))

    /** As T3 stores it; `{}` for the usual one, so that a later default still reaches it. */
    fun json(): JsonObject = if (this == DEFAULT) JsonObject(emptyMap()) else buildJsonObject {
        for (line in RowLineAt.entries) put(line.wire, JsonArray(this@RowLayout[line].map { JsonPrimitive(it.wire) }))
        put("keep", JsonArray(if (sameHeight) listOf(JsonPrimitive("middle"), JsonPrimitive("bottom")) else emptyList()))
    }

    companion object {
        private val SHOWN = listOf(RowLineAt.Top, RowLineAt.Middle, RowLineAt.Bottom)
        private val USUAL = mapOf(
            RowLineAt.Top to listOf("projectIcon", "title:wrap", "time"),
            RowLineAt.Middle to emptyList(),
            RowLineAt.Bottom to listOf("environment:wide", "spacer", "pullRequest", "agents"),
            RowLineAt.Hidden to listOf("projectName", "branch:wide", "terminals", "subagents", "issues"),
        )
        val DEFAULT: RowLayout = of(null)

        /** What was [stored], here or by an agent on a machine; what it leaves out stands where it usually does. */
        fun of(stored: JsonElement?): RowLayout {
            val o = stored as? JsonObject
            fun words(name: String) = (o?.get(name) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val own = RowLineAt.entries.associateWith { words(it.wire) }
            val isOwn = own.values.any { it.isNotEmpty() }
            val out = RowLineAt.entries.associateWithTo(LinkedHashMap()) { ArrayList<RowToken>() }
            val placed = HashSet<RowItem>()
            fun place(line: RowLineAt, t: RowToken) {
                if (t.item == RowItem.Spacer) {
                    if (line != RowLineAt.Hidden) out.getValue(line) += t
                } else if (placed.add(t.item)) {
                    // Every row needs its title.
                    out.getValue(if (t.item == RowItem.Title && line == RowLineAt.Hidden) RowLineAt.Middle else line) += t
                }
            }
            for ((line, all) in if (isOwn) own else USUAL) all.mapNotNull(RowToken::of).forEach { place(line, it) }
            for ((line, all) in USUAL) all.mapNotNull(RowToken::of).forEach { if (it.item != RowItem.Spacer) place(line, it) }
            // T3 mobile's usual rows are of one height, with the room of a second title line under every short title; here they fit
            // their words, so that more threads are on the screen. The setting has T3's.
            return RowLayout(out, isOwn && words("keep").any { it == "middle" || it == "bottom" })
        }

        /** T3 `threadGroupRowLayout`: a grouped row shows what differs in its group, and subagents unless the user hides them. */
        fun grouped(diff: GroupDiff, usual: RowLayout): RowLayout {
            val top = listOfNotNull(RowItem.ProjectIcon.takeIf { diff.project }, RowItem.Title, RowItem.PullRequest.takeIf { diff.pull })
            val detail = listOfNotNull(RowItem.Environment.takeIf { diff.environment }, RowItem.Subagents.takeIf { !usual.hides(it) }, RowItem.Agents.takeIf { diff.model })
            val shown = top + detail
            // T3 cuts a grouped title to one line. Here it wraps as everywhere: the group's threads are told apart by its end.
            val tokens = { all: List<RowItem> -> all.map { RowToken(it, if (it == RowItem.Title) "wrap" else it.forms.firstOrNull()) } }
            return RowLayout(
                mapOf(
                    RowLineAt.Top to tokens(if (diff.twoLines) top else shown), RowLineAt.Bottom to tokens(if (diff.twoLines) detail else emptyList()),
                    RowLineAt.Hidden to tokens(RowItem.entries.filter { it !in shown && it != RowItem.Spacer }),
                ),
                sameHeight = false,
            )
        }

        /**
         * T3 `newestAgentSidebarRowLayout`: the newest layout an agent set on a machine after [localSetAt], when this phone's
         * was last changed. Times are the machines' ISO words, which sort as they are.
         */
        fun newest(sets: List<Pair<String, JsonElement?>>, localSetAt: String): Pair<String, JsonElement?>? = sets.filter { it.first > localSetAt }.maxByOrNull { it.first }
    }
}

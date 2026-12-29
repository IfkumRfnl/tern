// The archive's tag filter follows T3 Code packages/client-runtime/src/state/archivedThreads.ts and threadTagFilter.ts
// (hiddenThreadTagsAtom, hiddenThreadKeys, visibilityParentKey) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.settings

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Archived threads hidden by the machine's tag filter, as its list hides them. Pure. */
internal object ArchiveTags {
    /** The ids of [threads] (one machine's archive page) that are hidden: by their own tags, or by their parent's. */
    fun hidden(threads: List<JsonElement>, hide: JsonElement?, tags: JsonElement?): Set<String> {
        if ((hide as? JsonPrimitive)?.booleanOrNull != true) return emptySet()
        val hiddenTags = (tags as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }.filter { it.isNotEmpty() }.toSet()
        if (hiddenTags.isEmpty()) return emptySet()
        val byId = threads.associateBy { it.words("id") }
        val known = HashMap<String, Boolean>()
        fun isHidden(id: String): Boolean {
            known[id]?.let { return it }
            val t = byId[id] ?: return false
            // A subagent, side chat or workflow step takes its visibility from its parent (T3 `visibilityParentKey`).
            val lineage = t.at("lineage")
            val listed = lineage == null || lineage.text("relationshipToParent") != "subagent" && !lineage.flag("sideChat") && !lineage.flag("workflowStep")
            val parent = lineage.text("parentThreadId")?.takeIf { !listed && it in byId }
            // Seeded before the parent is followed, so that a malformed cycle ends visible.
            known[id] = false
            val hidden = if (parent != null) isHidden(parent) else (t.at("tags") as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content?.trim() in hiddenTags }
            known[id] = hidden
            return hidden
        }
        return byId.keys.filterTo(HashSet(), ::isHidden)
    }
}

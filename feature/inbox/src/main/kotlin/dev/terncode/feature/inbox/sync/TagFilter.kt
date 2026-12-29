// Ported from T3 Code packages/client-runtime/src/state/threadTagFilter.ts (hiddenThreadKeys, visibilityParentKey) and
// state/server.ts (hiddenThreadTagsAtom) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** The threads of one machine and the tags it hides: null while its filter is off. */
class TagFiltered(val environmentId: String, val threads: Collection<ShellThread>, val hiddenTags: List<String>?)

/** Threads the user hid on another client by their tags (the machine's setting `hideTaggedThreads`). Pure. */
object TagFilter {
    /** T3 `hiddenThreadTagsAtom`: null unless the filter is on and names a tag. Tags are trimmed, as T3 writes them. */
    fun hiddenTags(hide: JsonElement?, tags: JsonElement?): List<String>? {
        if ((hide as? JsonPrimitive)?.booleanOrNull != true) return null
        val list = (tags as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }.filter { it.isNotEmpty() }
        return list.ifEmpty { null }
    }

    /** T3 `visibilityParentKey`: the thread a subagent, side chat or delegated task takes its visibility from. */
    fun parentOf(environmentId: String, t: ShellThread): ThreadKey? {
        val lineage = t.lineage
        val parent = lineage?.parentThreadId
        val listed = lineage == null || lineage.relationshipToParent != "subagent" && !lineage.sideChat && !lineage.workflowStep
        if (!listed && parent != null) return ThreadKey(environmentId, parent)
        return ShellRows.delegatedFrom(t)
    }

    /**
     * T3 `hiddenThreadKeys`: children follow their parent; while any machine hides tags, a child whose parent is not
     * loaded stays hidden. [alreadyHidden] and [loadedElsewhere] are of live threads, for a partial list.
     */
    fun hidden(
        environments: List<TagFiltered>,
        alreadyHidden: Set<ThreadKey> = emptySet(),
        loadedElsewhere: Set<ThreadKey> = emptySet(),
        hidingAnywhere: Boolean = environments.any { it.hiddenTags != null },
    ): Set<ThreadKey> {
        if (alreadyHidden.isEmpty() && !hidingAnywhere) return emptySet()
        val byKey = HashMap<ThreadKey, Pair<ShellThread, TagFiltered>>()
        for (e in environments) for (t in e.threads) byKey[ThreadKey(e.environmentId, t.id)] = t to e
        val known = HashMap<ThreadKey, Boolean>()
        fun isHidden(key: ThreadKey): Boolean {
            if (key in alreadyHidden) return true
            known[key]?.let { return it }
            val (thread, environment) = byKey[key] ?: return false
            val parent = parentOf(environment.environmentId, thread)
            val follows = parent != null && (parent in byKey || parent in alreadyHidden)
            val hidden = when {
                parent != null && !follows && parent in loadedElsewhere -> false
                parent != null && !follows && hidingAnywhere -> true
                !follows -> environment.hiddenTags?.any { it in thread.tags } == true
                else -> {
                    // Seeded before the parent is followed, so that a malformed cycle ends visible.
                    known[key] = false
                    isHidden(checkNotNull(parent))
                }
            }
            known[key] = hidden
            return hidden
        }
        return byKey.keys.filterTo(HashSet(), ::isHidden)
    }
}

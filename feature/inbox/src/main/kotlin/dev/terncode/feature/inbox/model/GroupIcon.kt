// After T3 Code packages/contracts/src/orchestrationV2.ts (ThreadGroup, ProjectIconOverride, sameThreadGroup) and
// packages/client-runtime/src/state/threadGroups.ts (threadGroupName) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable
import dev.terncode.design.project.ProjectMark
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class GroupIconKind(val wire: String, val field: String) { Lucide("lucide", "name"), Emoji("emoji", "emoji"), Monogram("monogram", "text") }

/** The picture before a group's name: [value] is a lucide name, an emoji or two letters; [color] a T3 colour name, empty for an emoji. */
@Immutable
data class GroupIcon(val kind: GroupIconKind, val value: String, val color: String = "") {
    /** Into [dev.terncode.design.project.ProjectColors]; null where the group takes no tint. */
    val tint: Int? get() = if (kind == GroupIconKind.Emoji) null else ProjectMark.colorIndex(color)

    fun json(): JsonObject = buildJsonObject {
        put("kind", kind.wire)
        put(kind.field, value)
        if (kind != GroupIconKind.Emoji) put("color", color)
    }

    /** For the store: one field. */
    fun code(): String = "${kind.wire}:$color:$value"

    companion object {
        const val COLOR = "blue"

        fun of(json: JsonElement?): GroupIcon? {
            val o = json as? JsonObject ?: return null
            fun text(name: String) = (o[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val kind = GroupIconKind.entries.firstOrNull { it.wire == text("kind") } ?: return null
            return GroupIcon(kind, text(kind.field) ?: return null, if (kind == GroupIconKind.Emoji) "" else text("color") ?: return null)
        }

        fun decode(code: String?): GroupIcon? {
            val parts = code?.split(':', limit = 3)?.takeIf { it.size == 3 && it[2].isNotEmpty() } ?: return null
            return GroupIcon(GroupIconKind.entries.firstOrNull { it.wire == parts[0] } ?: return null, parts[2], parts[1])
        }
    }
}

/** What T3 takes as a group's name of what was typed; null when nothing is left. */
fun groupNameOf(raw: String): String? {
    val name = raw.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(MOST_NAME)
    return name.let { if (it.lastOrNull()?.isSurrogate() == true && !endsWhole(it)) it.dropLast(1) else it }.trim().ifEmpty { null }
}

/** Not cut in the middle of a pair. */
private fun endsWhole(s: String) = s.last().isLowSurrogate() && s.length > 1 && s[s.length - 2].isHighSurrogate()

private const val MOST_NAME = 80

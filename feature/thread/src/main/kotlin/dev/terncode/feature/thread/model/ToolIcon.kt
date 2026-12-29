// Which icon a tool call has follows T3 Code packages/client-runtime/src/work-log/toolPresentation.ts and
// apps/mobile/src/features/threads/thread-work-log.tsx (`toolIcon ?? toolSource.icon ?? serverIcon`, the group's icon)
// at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Tools.text
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.JsonObject

/**
 * The picture that stands for a tool instead of the glyph of its kind. Only what the machine itself gives is one: a
 * picture on the web is not, the phone calls on no site that an agent has been to.
 */
sealed interface ToolIcon {
    /** Written into the item as `data:` addresses. */
    data class Inline(val light: String, val dark: String) : ToolIcon

    /** An app of the machine's, by its id or, without one, its name. */
    data class App(val id: String, val name: String) : ToolIcon

    /** An MCP server, by its name in small letters; the machine knows its icon (`mcpGateway.serverIcons`). */
    data class Server(val name: String) : ToolIcon
}

/** [own]: the call's; [source]: that of what the tool belongs to, [key]. */
internal class ToolIcons(val own: ToolIcon?, val source: ToolIcon?, val key: String?) {
    companion object {
        val NONE = ToolIcons(null, null, null)
        private const val LONGEST = 64 shl 10
        private const val MCP = "mcp:"

        fun of(item: TurnItem): ToolIcons {
            if (item.toolIcon == null && item.toolSource == null) return NONE
            val source = parsed(item.toolSource)
            val key = source?.text("key")
            // T3's own tools say in words what they are.
            val isT3 = item is DynamicToolItem && (T3Tools.wordsOf(item.toolName.orEmpty(), null) ?: T3Tools.wordsOf(item.title, null)) != null
            if (isT3) return NONE
            val server = key?.takeIf { it.startsWith(MCP) && it.length > MCP.length }?.let { ToolIcon.Server(it.substring(MCP.length).lowercase()) }
            return ToolIcons(iconOf(parsed(item.toolIcon)), iconOf(source?.get("icon") as? JsonObject) ?: server, key)
        }

        /** T3's icon of a group: of the first source among its calls, else of the last call that has one. */
        fun ofGroup(steps: List<Step>): ToolIcon? {
            val first = steps.firstOrNull { it.icons.key != null }?.icons ?: return steps.lastOrNull { it.icons.own != null }?.icons?.own
            return steps.firstNotNullOfOrNull { s -> s.icons.own.takeIf { s.icons.key == first.key } } ?: first.source
        }

        private fun parsed(raw: RawJson?): JsonObject? = if (raw == null || raw.text.length > LONGEST) null else runCatching { raw.parse() as? JsonObject }.getOrNull()

        private fun iconOf(icon: JsonObject?): ToolIcon? = when (icon?.text("_tag")) {
            "website" -> inline(icon.text("faviconUrl"), icon.text("faviconUrlDark"))
            "themed-logo" -> inline(icon.text("logoUrl"), icon.text("logoUrlDark"))
            "native-app" -> (icon["app"] as? JsonObject).let { app ->
                val id = app?.text("appId").orEmpty()
                val name = app?.text("displayName").orEmpty()
                if (id.isBlank() && name.isBlank()) null else ToolIcon.App(id, name)
            }
            else -> null
        }

        private fun inline(light: String?, dark: String?): ToolIcon? {
            val day = light?.takeIf(::isInline)
            val night = dark?.takeIf(::isInline)
            return ToolIcon.Inline(day ?: night ?: return null, night ?: day ?: return null)
        }

        private fun isInline(address: String) = address.startsWith("data:image/", ignoreCase = true)
    }
}

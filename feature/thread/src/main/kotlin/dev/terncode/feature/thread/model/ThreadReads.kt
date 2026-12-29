// Follows T3 Code packages/client-runtime/src/work-log/itemDetail.ts (threadReadTarget) and
// apps/mobile/src/features/threads/thread-work-log.tsx (ThreadReadWorkLogLink) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The thread a `t3_thread_read` call read, to open from its step: [href] is a `t3-thread://` link. */
data class ThreadRead(val href: String, val title: String?)

object ThreadReads {
    fun of(item: TurnItem): ThreadRead? {
        if (item !is DynamicToolItem || item.toolName?.let(T3Tools::nameOf) != "t3_thread_read") return null
        val input = item.input?.let { runCatching { it.parse() }.getOrNull() } as? JsonObject
        val args = input?.get("args") as? JsonObject ?: input
        val returned = item.output?.let { runCatching { it.parse() }.getOrNull() }?.let(::threadIn)
        val id = args.text("threadId")?.trim()?.ifEmpty { null } ?: returned.text("threadId") ?: return null
        val env = args.text("environmentId")?.trim()?.ifEmpty { null }
        val title = returned?.takeIf { it.text("threadId") == id }.text("title")
        return ThreadRead(if (env != null) "t3-thread://v2/$env/$id" else "t3-thread://v1/$id", title)
    }

    /** The `thread` of the answer, as it came or inside `structuredContent`. */
    private fun threadIn(e: JsonElement): JsonObject? {
        val o = e as? JsonObject ?: return null
        return o["thread"] as? JsonObject ?: (o["structuredContent"] as? JsonObject)?.get("thread") as? JsonObject
    }

    private fun JsonObject?.text(name: String): String? = (this?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

// T3 Code apps/mobile/src/state/pending-new-tasks-model.ts at 2fe9f9329 (MIT, see NOTICE): a queued creation is listed
// under "Unsent" while it waits; one that is being sent is not.
package dev.terncode.live

import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.outbox.OutboxStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A new thread whose `thread.create` waits in its machine's outbox, which keeps it on the disk; [messageId] is its first message. */
internal data class OutboxLaunch(val key: ThreadKey, val messageId: String, val text: String, val projectId: String)

/**
 * The machine's creations with their first message, for as long as the outbox has both: also one the line was lost under, which
 * may have arrived and is nowhere else until the machine is back. Not those whose thread [isListed]. Sync thread.
 */
internal fun outboxLaunchesOf(machine: Machine, environmentId: String, isListed: (ThreadKey) -> Boolean): List<OutboxLaunch> = machine.commandsByThread().mapNotNull { (threadId, items) ->
    val create = SentCommands.creation(items)?.takeIf { it.status != OutboxStatus.Confirmed } ?: return@mapNotNull null
    val first = items.firstOrNull { SentCommands.isMessage(it) && it.status != OutboxStatus.Confirmed } ?: return@mapNotNull null
    if (isListed(ThreadKey(environmentId, threadId))) return@mapNotNull null
    val projectId = runCatching { Json.parseToJsonElement(create.command.payload).jsonObject["projectId"]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
    OutboxLaunch(ThreadKey(environmentId, threadId), checkNotNull(first.command.messageId), SentCommands.head(first)?.text.orEmpty(), projectId)
}

package dev.terncode.feature.composer.sync

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.util.Optional

/** The connection to [machine], as far as it decides what is said about a command. [isLong]: an uncertain message has been looked for long enough. */
class SendWeather(val isOnline: Boolean, val machine: String = "", val isLong: (messageId: String) -> Boolean = { false })

/** The commands of one thread that are on their way, in the words of the composer (decisions 008 and 011). Pure; any thread. */
object SentCommands {
    /** What a command was, read from its payload. */
    class Head(val type: String, val requestId: String?, val text: String?, val decision: String? = null, val runId: String? = null, val attachments: List<Attachment> = emptyList(), val mode: SendMode = SendMode.Start)

    /** A payload never changes, so it is read once: by whoever hears of it, and not again by the main thread. */
    private val heads = object : LinkedHashMap<OutboxCommand, Optional<Head>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<OutboxCommand, Optional<Head>>) = size > KEPT
    }

    /** For the tests: told on the thread that reads a payload. */
    @Volatile
    var reading: () -> Unit = {}

    /** Null for one that cannot be read. */
    fun head(item: OutboxItem): Head? {
        synchronized(heads) { heads[item.command] }?.let { return it.orElse(null) }
        reading()
        val head = read(item.command.payload)
        synchronized(heads) { heads[item.command] = Optional.ofNullable(head) }
        return head
    }

    private fun read(payload: String): Head? = runCatching {
        val json: JsonElement = ServerCatalog.parse(payload)
        Head(json.text("type") ?: return null, json.text("requestId"), json.text("text"), json.text("decision"), json.text("runId"), attachments(json.member("attachments")), mode(json))
    }.getOrNull()

    /** How the message was meant to be sent, as [Payloads] wrote it. */
    private fun mode(json: JsonElement): SendMode = when {
        json.member("dispatchMode")?.text("type") == "queue_after_active" -> SendMode.Queue
        json.text("deliveryIntent") == "steer" -> SendMode.Steer
        json.text("deliveryIntent") == "restart" -> SendMode.Restart
        else -> SendMode.Start
    }

    private fun attachments(json: JsonElement?): List<Attachment> = (json as? JsonArray).orEmpty().mapNotNull { a ->
        val id = a.text("id") ?: return@mapNotNull null
        val isOnItsWay = id.startsWith(Payloads.ON_ITS_WAY)
        Attachment(id.removePrefix(Payloads.ON_ITS_WAY), if (a.text("type") == "image") AttachmentKind.Image else AttachmentKind.File, a.text("name").orEmpty(), mime = a.text("mimeType").orEmpty(), size = a.member("sizeBytes")?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: 0, remoteId = id.takeUnless { isOnItsWay })
    }

    /** Before they are shown, on the thread that heard of them. */
    fun read(items: List<OutboxItem>): List<OutboxItem> = items.onEach(::head)

    fun isMessage(item: OutboxItem): Boolean = item.command.messageId != null

    /** The command that makes the thread, if it is still on its way: its first message waits for it. */
    fun creation(items: List<OutboxItem>): OutboxItem? = items.firstOrNull { !isMessage(it) && head(it)?.type == "thread.create" }

    /** The messages, oldest first. One whose thread could not be made says what happened to that. */
    fun messages(items: List<OutboxItem>, weather: SendWeather, interactionMode: String): List<OutgoingMessage> {
        // One in doubt is looked up or made again by itself, and nothing of the message has left: it waits as any other.
        val stopped = creation(items)?.takeIf { it.status in STOPPED && stateOf(it, weather) !in setOf(SendState.Unknown, SendState.Retrying) }
        return items.filter(::isMessage).mapNotNull { item ->
            val says = if (item.status == OutboxStatus.Queued && stopped != null) stopped else item
            val state = stateOf(says, weather) ?: return@mapNotNull null
            OutgoingMessage(
                checkNotNull(item.command.messageId), Draft(head(item)?.text.orEmpty()), head(item)?.attachments.orEmpty(), state = state, interactionMode = interactionMode, mode = head(item)?.mode ?: SendMode.Start,
                note = when (state) {
                    SendState.Refused -> says.refusal.orEmpty()
                    SendState.Waiting -> weather.machine
                    else -> ""
                },
                canEdit = says.canDiscard && !says.mayHaveArrived,
            )
        }
    }

    /** Null: there is nothing to show any more. */
    fun stateOf(item: OutboxItem, weather: SendWeather): SendState? = when (item.status) {
        OutboxStatus.Queued -> if (weather.isOnline) SendState.Sending else SendState.Waiting
        OutboxStatus.InFlight -> SendState.Sending
        OutboxStatus.Acked -> SendState.Sent
        OutboxStatus.Confirmed -> null
        OutboxStatus.Unknown -> uncertain(item, weather)
        OutboxStatus.Rejected -> if (mayDrop(item)) SendState.Unfindable else SendState.Refused
        OutboxStatus.NotDelivered -> if (mayDrop(item)) SendState.Unfindable else SendState.NotDelivered
        OutboxStatus.NotSent -> SendState.NotSent
        OutboxStatus.Unreadable -> SendState.Unreadable
        // Of answers only.
        OutboxStatus.AnsweredElsewhere -> null
    }

    private fun mayDrop(item: OutboxItem) = item.canDiscard && item.mayHaveArrived

    private fun uncertain(item: OutboxItem, weather: SendWeather): SendState = when {
        item.canDiscard -> SendState.Unfindable
        !weather.isOnline -> SendState.Unknown
        weather.isLong(item.command.messageId ?: item.command.commandId) -> SendState.Unproven
        else -> SendState.Retrying
    }

    private val STOPPED = setOf(OutboxStatus.Unknown, OutboxStatus.Rejected, OutboxStatus.NotDelivered, OutboxStatus.NotSent)

    /** What became of the answer to [requestId]: the last one that was given. */
    fun answered(items: List<OutboxItem>, requestId: String, isOnline: Boolean = true): AnswerState =
        answerTo(items, requestId)?.let { stateOf(it, isOnline) } ?: AnswerState.Open

    fun answerTo(items: List<OutboxItem>, requestId: String): OutboxItem? = items.lastOrNull { head(it)?.requestId == requestId }

    private fun stateOf(item: OutboxItem, isOnline: Boolean): AnswerState = when (item.status) {
        OutboxStatus.Queued -> if (isOnline) AnswerState.Sending else AnswerState.Waiting
        OutboxStatus.InFlight -> AnswerState.Sending
        OutboxStatus.Acked, OutboxStatus.Confirmed -> AnswerState.Sent
        OutboxStatus.Unknown -> AnswerState.Unknown
        OutboxStatus.NotSent -> AnswerState.NotSent
        // Known not to have arrived, once the thread was looked up: it can be given again. Until then nothing is offered.
        OutboxStatus.NotDelivered -> if (item.canDiscard) AnswerState.NotDelivered else AnswerState.Unknown
        OutboxStatus.Rejected -> if (item.canDiscard) AnswerState.Open else AnswerState.Unknown
        OutboxStatus.Unreadable -> AnswerState.Unknown
        // The request waits no longer; whoever answered, nothing is asked of the user.
        OutboxStatus.AnsweredElsewhere -> AnswerState.Sent
    }

    /**
     * Answers and other commands that have ended badly: told once, and dropped as soon as they can be. Messages stay until
     * the user acts, and so does the making of a thread, which its first message speaks for.
     */
    fun isOver(item: OutboxItem): Boolean = !isMessage(item) && head(item)?.type != "thread.create" && when (item.status) {
        OutboxStatus.Rejected, OutboxStatus.AnsweredElsewhere -> true
        // An answer that was not sent in time is shown on its card and can be given again.
        OutboxStatus.NotSent, OutboxStatus.NotDelivered -> head(item)?.requestId == null
        else -> false
    }

    private const val KEPT = 256
}

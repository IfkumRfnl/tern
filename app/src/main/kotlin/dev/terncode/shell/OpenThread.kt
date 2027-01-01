package dev.terncode.shell

import android.content.Context
import dev.terncode.feature.composer.ComposerStart
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.sendLine
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.render.McpModel
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.ThreadStart
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.SendLine
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.live.LiveComposer
import dev.terncode.live.LiveThread
import dev.terncode.live.Phone
import dev.terncode.nav.Destination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A thread on the stack with its composer: an activity that is made anew draws from it. Main thread. */
internal class OpenThread(source: ThreadSource, val composer: ThreadComposer, internal val live: LiveThread?) {
    val model = ThreadModel(WithComposer(source, composer))

    /** Apps that tools brought along, by their item. The oldest goes when there are too many. */
    val apps = object : LinkedHashMap<String, McpModel>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, McpModel>): Boolean = (size > MOST_APPS).also { if (it) eldest.value.close() }
    }

    /** Gone along with to another machine, if it moves. */
    var follows = true

    /** The screen is in front, or not. */
    fun active(on: Boolean) {
        live?.active(on)
    }

    fun close() {
        apps.values.forEach { it.close() }
        apps.clear()
        model.close()
        live?.close()
        composer.close()
    }

    companion object {
        private const val MOST_APPS = 3

        fun of(app: AppModel, context: Context, at: Destination.Thread): OpenThread {
            val phone = app.phone ?: return OpenThread(ThreadStart.source(context, at.environmentId, at.threadId), ThreadComposer(at.threadId, ComposerStart.newThread().composer), null)
            return of(phone, ThreadKey(at.environmentId, at.threadId))
        }

        private fun of(phone: Phone, key: ThreadKey): OpenThread {
            val isNew = phone.backend.sends(key).isNew
            val thread = LiveThread(phone.backend, key, phone.tails(key), isNew)
            // A side chat started by `/side` opens as a fork does.
            val composer = LiveComposer(phone.backend, key).also { it.opened = { to -> thread.forked(to) } }
            thread.follow(composer.state)
            return OpenThread(thread, ThreadComposer(key.threadId, composer), thread)
        }
    }
}

/** The thread with the messages its composer has sent. */
private class WithComposer(private val source: ThreadSource, private val composer: ThreadComposer) : ThreadSource by source {
    override val outgoing: StateFlow<List<Outgoing>> get() = composer.outgoing

    override fun dispatch(action: ThreadAction) {
        when (action) {
            is ThreadAction.RetrySend -> composer.dispatch(ComposerAction.Retry(action.messageId))
            is ThreadAction.TakeBack -> composer.dispatch(ComposerAction.TakeBack(action.messageId))
            is ThreadAction.Discard -> composer.dispatch(ComposerAction.Discard(action.messageId))
            else -> source.dispatch(action)
        }
    }
}

/** The composer of one thread, and what it has sent in the words of the thread's screen. [base] is made up in the bench build's labs. */
internal class ThreadComposer(private val id: String, private val base: ComposerSource) : ComposerSource {
    private val flow = MutableStateFlow(mine(base.state.value))
    private val sent = MutableStateFlow(marks(flow.value))
    override val state: StateFlow<ComposerState> get() = flow
    val outgoing: StateFlow<List<Outgoing>> get() = sent

    override fun dispatch(action: ComposerAction) {
        base.dispatch(action)
        take()
    }

    suspend fun follow() {
        base.state.collect { take() }
    }

    fun close() {
        (base as? LiveComposer)?.close()
    }

    private fun take() {
        flow.value = mine(base.state.value)
        sent.value = marks(flow.value)
    }

    private fun mine(s: ComposerState) = s.copy(id = id, isNew = false)

    private fun marks(s: ComposerState): List<Outgoing> = s.outgoing.map { m ->
        Outgoing(m.id, m.draft.text, m.attachments.map { AttachmentMark(it.id, it.name, it.kind == AttachmentKind.Image, AttachmentMark.sentName(m.id, it.name, it.size)) }, lineOf(m), isUploading = m.state == SendState.Sending && m.note.isNotEmpty(), queues = m.mode == SendMode.Queue)
    }

    private fun lineOf(m: OutgoingMessage): SendLine? {
        val line = sendLine(m.state, m.note, m.canEdit) ?: return null
        val tone = when {
            line.bad -> SendTone.Bad
            m.state == SendState.Waiting || m.state == SendState.Retrying || m.state == SendState.Unknown || m.state == SendState.Unproven || m.state == SendState.Unfindable -> SendTone.Warning
            else -> SendTone.Quiet
        }
        val mark = when (m.state) {
            SendState.Sent -> SendMark.Sent
            SendState.Retrying, SendState.Unknown, SendState.Unproven -> SendMark.Retrying
            SendState.NotDelivered, SendState.NotSent, SendState.Refused, SendState.Unfindable, SendState.Unreadable -> SendMark.Failed
            SendState.Sending, SendState.Waiting, SendState.Done -> null
        }
        return SendLine(line.text, tone, mark, line.retry, line.edit, line.discard)
    }
}

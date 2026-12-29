// Which machine a thread can move to follows T3 Code apps/mobile/src/features/threads (ThreadHandoffSheet, HandoffRequestCard,
// useHandoffProject) at a721f863 (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.settings.LinkAccess
import dev.terncode.feature.settings.LinkFlow
import dev.terncode.feature.settings.LinkTarget
import dev.terncode.feature.settings.link
import dev.terncode.live.Backend
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.Drafts
import dev.terncode.nav.Destination
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What was written in [from] and not sent goes to where the thread goes on, unless something is written there (T3 #59951). */
internal fun carryDraft(backend: Backend, from: ThreadKey, to: ThreadKey) {
    val key = Drafts.key(from.environmentId, from.threadId)
    val words = backend.drafts[key].text
    if (words.isBlank() || backend.drafts[Drafts.key(to.environmentId, to.threadId)].text.isNotBlank()) return
    backend.give(to, words)
    backend.drafts.save(key, Draft())
}

/** Has a thread go on on a linked machine. What became of it, the thread itself says. */
internal class MoveThread(private val app: AppModel, private val to: Destination.Thread) {
    private val backend: Backend? get() = app.phone?.backend

    /** [asked]: the agent's request that this answers. */
    fun choose(asked: ThreadCard.Move?) {
        val here = backend?.calls(to.environmentId) ?: return
        app.scope.launch { choose(here, asked) }
    }

    private suspend fun choose(here: MachineCalls, asked: ThreadCard.Move?) {
        val overlays = app.overlays ?: return
        if (waits()) return overlays.toast(WAITS)
        overlays.toast("Asking the linked machines…")
        val answer = here.ask("threadHandoff.options", buildJsonObject { put("threadId", to.threadId) }, MILLIS)
        if (answer !is Answer.Given) return overlays.toast(answer.trouble(here.name) ?: "No answer came")
        val options = answer.value.list("options")
        val choices = options.map { o ->
            val id = o.words("environmentId")
            Choice(o as JsonElement?, o.words("label"), o.text("reason") ?: if (id == asked?.environmentId) "The agent suggests it" else "With its code, also what is not committed", Icons.Laptop)
        } + Choice<JsonElement?>(null, "Link another machine", "And move the thread there", Icons.Link)
        overlays.choose("Move to another machine", choices) { o ->
            when {
                o == null -> link(here, options.mapTo(HashSet()) { it.words("environmentId") }, asked)
                !o.flag("projectSelectionRequired") && o.text("reason") != null -> overlays.toast(o.words("reason"))
                else -> overlays.confirm("Move it to ${o.words("label")}?", "Its conversation and its code go, also what is not committed. This copy can only be read then.", "Move", danger = false) { project(here, o.words("environmentId"), o.words("label"), o, asked) }
            }
        }
    }

    /** A link is made first, with a code that this phone creates there. Nothing moves over a read-only one. */
    private fun link(here: MachineCalls, linked: Set<String>, asked: ThreadCard.Move?) {
        val overlays = app.overlays ?: return
        val backend = backend ?: return
        val flow = LinkFlow(backend::allCalls, backend::addressesOf, overlays)
        flow.choose(here, linked) { target: LinkTarget ->
            flow.access(target, null) { access, code ->
                link(here, target, access, code) ?: null.also { app.scope.launch { choose(here, asked) } }
            }
        }
    }

    /** [option]: what the machine here said of that one. */
    private fun project(here: MachineCalls, environmentId: String, label: String, option: JsonElement, asked: ThreadCard.Move?) {
        val suggested = asked?.projectId?.takeIf { it.isNotEmpty() && asked.environmentId == environmentId }
        if (suggested != null || !option.flag("projectSelectionRequired")) return go(here, environmentId, label, suggested, asked)
        val overlays = app.overlays ?: return
        val there = backend?.projectList?.value.orEmpty().filter { it.environmentId == environmentId }
        val said = option.list("projectChoices").map { o -> Choice(o.words("id"), o.words("title"), o.words("workspaceRoot"), Icons.Folder, mark = there.firstOrNull { it.id == o.words("id") }?.mark) }
        val known = there.filter { !it.archived && said.none { c -> c.value == it.id } }.map { Choice(it.id, it.title, it.folder, Icons.Folder, mark = it.mark) }
        val add = if (backend?.machine(environmentId) != null) listOf(Choice("", "Add the project there", "And choose it then", Icons.Plus)) else emptyList()
        val all = said + known + add
        if (all.isEmpty()) return overlays.toast(option.text("reason") ?: "No project is there for it")
        overlays.choose("Project on $label", all) { id ->
            if (id.isEmpty()) app.stack.push(ProjectsFeature.add(environmentId)) else go(here, environmentId, label, id, asked)
        }
    }

    private fun go(here: MachineCalls, environmentId: String, label: String, projectId: String?, asked: ThreadCard.Move?) {
        val overlays = app.overlays ?: return
        app.scope.launch {
            // Choosing took a while.
            if (waits()) return@launch overlays.toast(WAITS)
            overlays.toast("Moving to $label…")
            val answer = here.ask("threadHandoff.start", buildJsonObject {
                put("threadId", to.threadId)
                put("environmentId", environmentId)
                projectId?.let { put("projectId", it) }
                asked?.let { put("turnItemId", it.id) }
            }, LONG)
            answer.trouble(here.name)?.let { return@launch overlays.toast(it) }
            val moved = answer.value
            // Who moved it has it there as their own, where this phone is connected; else the thread itself offers that.
            if (moved.text("state") == "departed") backend?.let { carryDraft(it, ThreadKey(to.environmentId, to.threadId), ThreadKey(environmentId, moved.words("threadId"))) }
            if (moved.text("state") == "departed") backend?.calls(environmentId)?.takeIf { it.online.value }?.ask("threadHandoff.adopt", buildJsonObject { put("threadId", moved.words("threadId")) })
        }
    }

    /** What is in the outbox is only on this phone, and a thread that has moved takes nothing. */
    private suspend fun waits(): Boolean = outbox()

    private suspend fun outbox(): Boolean = suspendCancellableCoroutine { on ->
        val backend = backend ?: return@suspendCancellableCoroutine on.resume(false)
        backend.on(to.environmentId, { on.resume(false) }) { m -> on.resume(m.commands(to.threadId).any { SentCommands.head(it)?.type == "message.dispatch" }) }
    }

    private companion object {
        const val WAITS = "A message of yours waits here to be sent. Move the thread once it has gone."

        /** Every linked machine is asked. */
        const val MILLIS = 60_000L

        /** All of its code is sent. */
        const val LONG = 900_000L
    }
}

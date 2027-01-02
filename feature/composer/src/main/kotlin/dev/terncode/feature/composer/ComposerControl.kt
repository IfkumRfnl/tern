package dev.terncode.feature.composer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.feature.composer.field.AttachLimits
import dev.terncode.feature.composer.field.ComposerText
import dev.terncode.feature.composer.field.DraftChips
import dev.terncode.feature.composer.field.FieldText
import dev.terncode.feature.composer.field.KeyPaste
import dev.terncode.feature.composer.field.PastedKeys
import dev.terncode.feature.composer.field.PastedText
import dev.terncode.feature.composer.field.SpokenWords
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.CommandDoes
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.ContextReferences
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.FEEDBACK_WORDS_ONLY
import dev.terncode.feature.composer.model.ForkCommand
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.SecretGiven
import dev.terncode.feature.composer.model.SecretKept
import dev.terncode.feature.composer.model.SendChoice
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.kept
import dev.terncode.feature.composer.model.mentionOf
import dev.terncode.feature.composer.model.redirectMode
import dev.terncode.feature.composer.model.redirected
import dev.terncode.feature.composer.model.sendChoices
import dev.terncode.feature.composer.model.sendMode
import dev.terncode.feature.composer.model.trimMessageText
import dev.terncode.feature.composer.model.wireText
import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.composer.search.Trigger
import dev.terncode.feature.composer.search.TriggerKind
import dev.terncode.feature.composer.search.fileLink
import dev.terncode.feature.composer.search.menuTrigger
import dev.terncode.feature.composer.search.modelMention
import dev.terncode.feature.composer.search.suggestions
import dev.terncode.feature.composer.settings.RunControl
import dev.terncode.sync.outbox.OutboxLimits
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

/** The composer answers a question instead of sending a message, or edits the queued message [edits]. [draft] comes back afterwards. [onAnswer]: false leaves the words where they are. */
internal class AnswerMode(val label: String, val draft: Draft, val onAnswer: (String) -> Boolean, val cancel: String = "Cancel answer", val files: SnapshotStateList<QueuedFile>? = null, val edits: String? = null, val isChanged: (String) -> Boolean = { true }) {
    fun over(draft: Draft) = AnswerMode(label, draft, onAnswer, cancel, files, edits, isChanged)
}

/** A file of a queued message being edited. */
data class QueuedFile(val id: String, val name: String)

/** When a message went out of a field, of whichever screen: a new thread's composer takes over from the one that started it. */
private var sentAt = 0L
private const val JUST_NANOS = 500_000_000L

/** What the composer holds and what its controls do. One per thread on screen. Main thread. */
@Stable
class ComposerControl(
    source: ComposerSource,
    internal val overlays: Overlays,
    internal val host: ComposerHost,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    internal val store = ComposerStore(source)
    internal val run = RunControl(store, overlays)
    internal val editor = FieldText(store.state.thread.draft.text)
    val text: ComposerText get() = editor
    private var mentions: List<Mention> = store.state.thread.draft.mentions
    internal val attachments: List<Attachment> get() = store.state.thread.attachments

    /** Those of the queued message being edited stand in the place of the draft's own. */
    internal val shownFiles: List<Attachment> get() = if (answering?.edits != null) state.thread.editFiles else attachments

    val state: ComposerState get() = store.state

    /** Opens All models; set by the composable that owns the sheet. */
    internal var openModels: () -> Unit = {}
    internal var answering by mutableStateOf<AnswerMode?>(null)
        private set
    /** False while another screen covers the one it is on: back is not for it then. */
    var active by mutableStateOf(true)
    /** A run goes on that can be stopped: with nothing typed, Send is Stop (T3 ThreadComposer `showStopAction`). */
    var stopper by mutableStateOf<Stopper?>(null)
    /** The thread stopped and can go on: with nothing typed, Send has it do so (T3 ThreadComposer `showResumeAction`). */
    var resumer by mutableStateOf<Resumer?>(null)
    internal var focused by mutableStateOf(false)
    internal var focusRound by mutableIntStateOf(0)
        private set

    /** The word whose popover was closed without picking; another word opens it again. */
    private var dismissed by mutableStateOf<Int?>(null)
    internal val canSend: Boolean by derivedStateOf { editor.text.isNotBlank() || (answering == null && (attachments.isNotEmpty() || state.thread.context.isNotEmpty())) }
    internal val trigger: Trigger? by derivedStateOf {
        if (!focused || answering != null || editor.cursor < 0) null else menuTrigger(editor.text, editor.cursor)
    }
    internal val offers: List<Suggestion> by derivedStateOf {
        val t = trigger
        if (t == null || t.start == dismissed) emptyList() else suggestions(t, state)
    }

    /** Why nothing is offered for a `#` word, where that is not because there is nothing (T3 ComposerCommandPopover). */
    internal val offersTrouble: String? by derivedStateOf {
        val t = trigger
        if (t == null || t.kind != TriggerKind.PullRequest || t.start == dismissed || offers.isNotEmpty()) null else state.suggest.hits?.takeIf { it.pullsFor == t.query }?.trouble
    }

    fun focus() {
        focusRound++
    }

    /** What the empty field suggests to say next. */
    internal val suggestion: String? by derivedStateOf { if (answering == null && editor.text.isEmpty()) state.thread.suggestion else null }

    internal fun takeSuggestion() {
        suggestion?.let { editor.set(it) }
    }

    /** Send was tapped while somebody spoke: it goes once the words are there, and not at all if none come (T3 `queueSend`). */
    internal var sendsWhenHeard by mutableStateOf(false)

    /** Send was tapped while a recording was made that goes along as sound: the message goes once this attachment is on the machine. */
    internal var sendsWhenUp by mutableStateOf<String?>(null)
        private set

    /** Keys on their way to the machine: until they are there the message names nothing. */
    private var keeping by mutableIntStateOf(0)

    /** The draft holds a key the user is being asked about: it is not written to the disk meanwhile. */
    private var holdsKey = false

    private var discards = store.state.thread.discards

    /** The last one that was taken. */
    private var took: String? = null

    /** Words come back, from the queue or from a message that was not delivered. They stand before what is being typed, never in its place. */
    internal fun takeGiven() {
        heedDiscard()
        val given = state.thread.given ?: return
        // The draft is written with them, and a key in it must not be: they come once it is out.
        if (given.id == took || holdsKey) return
        took = given.id
        val mode = answering
        val all = given.draft.before(mode?.draft ?: draft())
        if (mode != null) {
            answering = mode.over(all)
        } else {
            mentions = all.mentions
            editor.set(all.text)
        }
        store.send(ComposerAction.SaveDraft(all))
        store.send(ComposerAction.Took(given.id))
        focus()
    }

    /** True if the inbox discarded this draft before the field caught up. A pending tap belongs to that old draft. */
    internal fun heedDiscard(): Boolean {
        if (!state.isNew) return false
        store.refresh()
        if (state.thread.discards == discards) return false
        discards = state.thread.discards
        answering = null
        // Another field may already have started a new draft since the discard.
        val current = state.thread.draft
        mentions = current.mentions
        dismissed = null
        sendsWhenHeard = false
        sendsWhenUp = null
        editor.set(current.text)
        return true
    }

    internal fun saveDraft() {
        heedDiscard()
        if (answering == null && !holdsKey) store.send(ComposerAction.SaveDraft(draft()))
    }

    private fun draft(): Draft = editor.text.toString().let { Draft(it, kept(it, mentions)) }

    /** The field is empty or holds [initial] until the answer is given or given up; the draft waits. */
    internal fun answer(label: String, initial: String, onAnswer: (String) -> Boolean) {
        val draft = answering?.draft ?: draft()
        answering = AnswerMode(label, draft, onAnswer)
        editor.set(initial)
        focus()
    }

    /**
     * A queued message is edited in the field, as T3's composer does ("Editing queued message", Cancel): the draft waits,
     * and [save] hears the new words when they differ. [id]: the message, to which files can be added too.
     */
    fun editQueued(initial: String, files: List<QueuedFile> = emptyList(), id: String? = null, save: (String, List<String>?) -> Unit) {
        val shown = mutableStateListOf<QueuedFile>().apply { addAll(files) }
        // T3 queued-run.edit: the files sent replace all of them, so they go only when one was removed or added.
        fun kept() = if (shown.size != files.size || id != null && state.thread.editFiles.isNotEmpty()) shown.map { it.id } else null
        fun isChanged(typed: String) = trimMessageText(typed) != initial || kept() != null
        answer("Editing queued message", initial) { typed ->
            if (isChanged(typed)) save(trimMessageText(typed), kept())
            true
        }
        answering = answering?.let { AnswerMode(it.label, it.draft, it.onAnswer, "Cancel editing queued message", shown, id, ::isChanged) }
        store.send(ComposerAction.EditQueued(id))
    }

    /** The queued message in the field, while it is edited. */
    val edited: String? get() = answering?.edits

    /**
     * The message being edited waits no more: it started, or was removed on another device. The edit ends there and then.
     * One that changed something goes the way of Save, which says why it came too late and puts the words into the field.
     */
    fun editedLeft() {
        val mode = answering?.takeIf { it.edits != null } ?: return
        val words = editor.text.toString()
        if (words.isBlank() || !mode.isChanged(words)) overlays.toast("That message is no longer queued") else mode.onAnswer(words)
        if (answering === mode) leaveAnswer()
    }

    internal fun leaveAnswer() {
        val mode = answering ?: return
        answering = null
        mentions = mode.draft.mentions
        editor.set(mode.draft.text)
        if (mode.edits != null) store.send(ComposerAction.EditQueued(null))
    }

    /** Where the words stand in the window; set by the field. */
    internal var wordsAt: () -> Offset? = { null }

    /** The field is empty because its words have just gone out. */
    internal val isJustSent: Boolean get() = System.nanoTime() - sentAt < JUST_NANOS

    /** A tap on send. [mode] null follows the run and the user's setting. */
    internal fun send(mode: SendMode? = null) {
        if (heedDiscard()) return
        val words = editor.text.toString()
        answering?.let { a ->
            if (words.isBlank()) return
            if (a.edits != null) {
                if (!mayGo(shownFiles, mustBeUp = true)) return
                if (a.files.orEmpty().size + shownFiles.size > AttachLimits.MOST) return overlays.toast("${AttachLimits.MOST} files at most")
            }
            if (a.onAnswer(words) && answering === a) leaveAnswer()
            return
        }
        if (keeping > 0) return overlays.toast("Saving the secret first")
        if (!canSend) return
        if (words.trim().equals("/${ForkCommand.name}", ignoreCase = true) && !state.isNew && redirected(state) == null && attachments.isEmpty() && state.thread.context.isEmpty()) return fork { editor.set("") }
        if (!fits(words) || !mayGo(attachments) || !host.canSend()) return
        sendsWhenUp = null
        // T3 isUsageLimitsCommand: where the provider has limits the machine offers the command, and the phone shows them.
        if (words.trim().equals("/usage-limits", ignoreCase = true) && attachments.isEmpty() && state.suggest.commands.any { it.name == "usage-limits" } && host.openUsage()) {
            editor.set("")
            store.send(ComposerAction.SaveDraft(Draft()))
            return
        }
        // T3: an approval that waits is answered by what is sent now: with these words as the reason, or declined first.
        val approval = redirected(state)
        if (approval?.offer?.feedback == true) return feedback(approval)
        // The machine would refuse it: a provider the project turned off, or one the organisation does not allow.
        state.models.refused?.let { return overlays.toast(it) }
        val message = OutgoingMessage(
            newId(), draft(), attachments.toList(), if (approval != null) redirectMode(state.activity) else mode ?: sendMode(state.activity),
            interactionMode = state.thread.interactionMode,
        )
        val stood = wordsAt()
        sentAt = System.nanoTime()
        host.leaves()
        // Empty before the message is handed over: a second tap has nothing to send.
        editor.set("")
        mentions = emptyList()
        dismissed = null
        store.send(ComposerAction.SaveDraft(Draft()))
        // A new thread is started by its screen, with the same message.
        if (!state.isNew) store.send(if (approval != null) ComposerAction.Redirect(approval, message) else ComposerAction.Send(message))
        host.sent(message, stood)
        // What went along is in no field any more, also not for a tap that comes before the next frame.
        store.refresh()
    }

    /** The words are the reason of the refusal, and nothing else goes with them. */
    private fun feedback(approval: ApprovalRequest) {
        if (attachments.isNotEmpty() || state.thread.context.isNotEmpty()) return overlays.toast(FEEDBACK_WORDS_ONLY)
        val words = wireText(draft())
        editor.set("")
        mentions = emptyList()
        store.send(ComposerAction.SaveDraft(Draft()))
        store.send(ComposerAction.Answer(approval, RequestAnswer.Decided(Decision.Decline, words)))
    }

    /** What is still on its way goes along: the message waits for it in the outbox, as T3's does. [mustBeUp]: this one cannot wait. */
    private fun mayGo(files: List<Attachment>, mustBeUp: Boolean = false): Boolean {
        val missing = files.firstOrNull { it.problem != null || mustBeUp && it.remoteId == null } ?: return true
        overlays.toast(if (missing.problem == null) "${missing.name} is not uploaded yet" else "${missing.name}: ${missing.problem}. Remove it or try again")
        return false
    }

    /** T3's own limit. Said before the field is emptied, with the numbers. */
    private fun fits(words: String): Boolean {
        val length = wireText(Draft(words, kept(words, mentions))).length
        if (length > OutboxLimits.TEXT) overlays.toast("Too long: %,d characters, and %,d are the most".format(Locale.US, length, OutboxLimits.TEXT))
        return length <= OutboxLimits.TEXT
    }

    internal val hasSendChoices: Boolean get() = answering == null && sendChoices(state.activity).isNotEmpty()

    internal fun sendMenu(at: Rect) {
        if (!canSend || !hasSendChoices) return
        val items = sendChoices(state.activity).map { c -> MenuItem.Action(c.label, c.icon(), c.says) { choose(c) } }
        overlays.openMenu(at, items, MenuPlace(MenuAlign.End, up = true, width = 300.dp))
    }

    private fun choose(c: SendChoice) = when (c) {
        SendChoice.Restart -> send(SendMode.Restart)
        SendChoice.Steer -> send(SendMode.Steer)
        SendChoice.Queue -> send(SendMode.Queue)
    }

    /**
     * What the plus opens. A mention and a command are typed: `@` and `/` open their own lists. The sheet takes the keyboard
     * away; who was writing gets it back, at once when nothing was chosen, else with the file ([attached]).
     */
    internal fun attach() {
        val queued = answering?.edits
        val writing = focused
        writesOn = false
        overlays.attach(
            "Add to message",
            secret = if (answering == null && state.thread.secrets != null) ::addSecret else null,
            left = { if (writing) focus() },
        ) { kind ->
            writesOn = writing
            if (queued == null) host.pick(kind, ::put) else if (!host.pickQueued(queued, kind)) overlays.toast("Files cannot be attached here")
        }
    }

    private var writesOn = false

    /** A file has come into the field. */
    internal fun attached() {
        if (writesOn) focus()
        writesOn = false
    }

    private fun put(a: Attachment) = store.send(ComposerAction.PutAttachment(a))

    internal fun removeAttachment(id: String) = store.send(ComposerAction.RemoveAttachment(id))

    internal fun retryAttachment(id: String) = store.send(ComposerAction.RetryAttachment(id))

    /**
     * [value] where the cursor is, a space before it where a word ends there and one after it, as T3 puts a quote in (handleCiteAssistantText).
     * False: the message would be too long, and nothing changed.
     */
    fun insert(value: String): Boolean {
        val text = editor.text.toString()
        val at = if (editor.cursor in 0..text.length) editor.cursor else text.length
        val put = (if (at > 0 && !text[at - 1].isWhitespace()) " " else "") + value + " "
        val next = text.substring(0, at) + put + text.substring(at)
        if (wireText(Draft(next, kept(next, mentions))).length > OutboxLimits.TEXT) return false
        if (answering != null) leaveAnswer()
        editor.replace(at, at, put)
        focus()
        return true
    }

    /** A chip of the draft: a quote opens T3's quote sheet, where its comment changes or it goes. */
    internal fun openChip(chip: dev.terncode.feature.composer.field.DraftChip) {
        if (!chip.quote) return
        val href = chip.href
        host.openQuote(
            href,
            comment = { words -> rewrite(href) { DraftChips.quoteLink(DraftChips.withComment(href, words)) } },
            remove = { rewrite(href) { "" } },
        )
    }

    /** The chip of [href] in the draft, as [with] makes it; a chip that goes takes the space after it along. False: too long. */
    private fun rewrite(href: String, with: () -> String): Boolean {
        val text = editor.text.toString()
        val chip = DraftChips.of(text).firstOrNull { it.href == href } ?: return true
        val put = with()
        val end = if (put.isEmpty() && chip.end < text.length && text[chip.end] == ' ') chip.end + 1 else chip.end
        val next = text.substring(0, chip.start) + put + text.substring(end)
        if (put.isNotEmpty() && wireText(Draft(next, kept(next, mentions))).length > OutboxLimits.TEXT) return false
        editor.replace(chip.start, end, put)
        return true
    }

    /**
     * A large paste goes in as `pasted-text.txt`, as T3's composer does; one the message cannot hold is refused. False:
     * the field takes it as words.
     */
    internal fun pasted(text: String, exceeds: Boolean): Boolean {
        val queued = answering?.edits
        if ((answering != null && queued == null) || (!exceeds && !PastedText.isLarge(text))) return false
        val files = shownFiles
        val canAttach = files.size < AttachLimits.MOST && PastedText.utf8(text) <= AttachLimits.MOST_FILE
        if (canAttach && host.attachText(PastedText.nextName(files.map { it.name }), text, queued)) return true
        if (!exceeds) return false
        overlays.toast(PastedText.TOO_LARGE)
        return true
    }

    /** T3's `/fork`: the words stay where there is nothing to fork from. */
    private fun fork(done: () -> Unit) = store.send(ComposerAction.ForkLatest { ok ->
        if (!ok) return@ForkLatest overlays.toast("Cannot fork from the last response.")
        done()
        saveDraft()
    })

    /** Words that found no other place, such as an answer to a question that closed: after the draft, in a paragraph of their own (T3 `appendUnsentAnswers`). */
    internal fun append(words: List<String>) {
        if (words.isEmpty()) return
        fun after(text: String) = (listOf(text.trimEnd()).filter { it.isNotEmpty() } + words).joinToString("\n\n")
        val mode = answering
        if (mode != null) {
            answering = mode.over(mode.draft.copy(text = after(mode.draft.text)))
            store.send(ComposerAction.SaveDraft(checkNotNull(answering).draft))
        } else {
            editor.set(after(editor.text.toString()))
            saveDraft()
        }
    }

    /** T3's `:name`: the skill's own instructions take the place of its name, unless the words have changed meanwhile. */
    private fun expand(t: Trigger, skill: Skill) {
        val before = editor.text.toString()
        store.send(ComposerAction.ReadSkill(skill.path.orEmpty()) { words ->
            if (words == null) return@ReadSkill overlays.toast("Couldn't insert skill instructions. Choose a complete, readable local skill file.")
            if (editor.text.toString() != before) return@ReadSkill
            val next = before.substring(0, t.start) + words + "\n" + before.substring(t.end)
            if (wireText(Draft(next, kept(next, mentions))).length > OutboxLimits.TEXT) return@ReadSkill overlays.toast("These skill instructions would make the message too long to send. Shorten the draft or choose a shorter skill.")
            put(t, words + "\n")
        })
    }

    private fun keep(secret: SecretGiven, done: (SecretKept) -> Unit) = store.send(ComposerAction.KeepSecret(secret, done))

    /** T3's `/secret`: a sheet takes the key, and the message only names the file that holds it. */
    private fun addSecret() {
        val room = state.thread.secrets ?: return
        val before = editor.text.toString()
        val at = editor.selection.start
        overlays.addSecret(room, PastedKeys.names(before), ::keep) { reference -> insertAt(if (editor.text.toString() == before) at else editor.text.length, reference) }
    }

    private fun insertAt(at: Int, words: String) {
        val text = editor.text
        val space = if (at > 0 && !text[at - 1].isWhitespace()) " " else ""
        editor.replace(at, at, "$space$words ")
        saveDraft()
    }

    /** A key was pasted into the words: it is offered a place outside the chat first (T3 useSecurePastedKeys.ts). */
    internal fun keysPasted(paste: KeyPaste, now: String) {
        if (holdsKey) return
        // Never saved with the draft, not even for the moment until it is taken out.
        holdsKey = true
        val only = paste.keys.singleOrNull()
        if (only != null && paste.rest.isEmpty() && host.fillSecret(only.value) {
                val text = editor.text.toString()
                val key = now.substring(paste.start, paste.end)
                val at = if (text == now) paste.start else text.indexOf(key)
                if (at >= 0) editor.replace(at, at + key.length, "")
                keyIsOut()
            }) return
        // An answer or an edit has no place that names a secret.
        if (answering != null || state.thread.secrets == null) {
            // From inside the field's own change: nothing else may touch the field now.
            holdsKey = false
            return
        }
        overlays.offerPrivate(paste) { isPrivate ->
            if (isPrivate && editor.text.toString() == now) keepKeys(paste)
            keyIsOut()
        }
    }

    /** The key went elsewhere, or the user wants it in the words: the draft is saved again, and what waited comes. */
    private fun keyIsOut() {
        holdsKey = false
        saveDraft()
        takeGiven()
    }

    private fun keepKeys(paste: KeyPaste) {
        editor.replace(paste.start, paste.end, paste.rest)
        val without = editor.text.toString()
        val taken = PastedKeys.names(without).toHashSet()
        val references = arrayOfNulls<String>(paste.keys.size)
        var left = paste.keys.size
        keeping++
        paste.keys.forEachIndexed { i, key ->
            keep(SecretGiven(key.value)) { kept ->
                kept.file?.let { file -> references[i] = PastedKeys.reference(PastedKeys.unique(key.name, taken).also { taken += it }, file) }
                if (--left > 0) return@keep
                keeping--
                val all = references.filterNotNull()
                val at = if (editor.text.toString() == without) paste.start + paste.rest.length else editor.text.length
                if (all.isNotEmpty()) insertAt(at, all.joinToString(" "))
                if (all.size < paste.keys.size) overlays.toast("Could not save the secret. The key was taken out of your draft: paste it again to retry.")
            }
        }
    }

    /** The microphone: words, or the sound itself where the model hears and the user wants that. It is said once that there is a choice. */
    internal fun listen(d: Dictation) {
        val sound = if (answering == null) host.sound(run.model.key) else null
        if (sound == null || !sound.isOn && !sound.isNew) return d.start(::dictated)
        if (sound.isOn) return sound.start(::recorded)
        sound.told()
        overlays.choose("This model hears", listOf(
            Choice(true, "Start dictation", "What you say becomes text", Icons.Mic),
            Choice(false, "Voice settings", "Raw audio attaches the recording itself", Icons.Gear),
        )) { if (it) d.start(::dictated) else sound.openSettings() }
    }

    /** The kept recording once more. One that was cut off has no message yet: it goes the way a new one would. */
    internal fun retry(d: Dictation) {
        val sound = if (d.state.value.wasCut && answering == null) host.sound(run.model.key)?.takeIf { it.isOn } else null
        if (sound != null) sound.retry(::recorded) else d.retry(::dictated)
    }

    /** The recording is attachment [id]. */
    private fun recorded(id: String) {
        if (sendsWhenHeard) sendsWhenUp = id
        sendsWhenHeard = false
    }

    /** Sends when the recording is in the field: it goes up by itself after that. */
    internal suspend fun sendWhenUp() = snapshotFlow { sendsWhenUp }.collectLatest { id ->
        if (id == null) return@collectLatest
        var wasThere = false
        val up = snapshotFlow { attachments.firstOrNull { it.id == id } }.first { a ->
            if (a != null) wasThere = true
            a != null || wasThere
        }
        sendsWhenUp = null
        if (up != null) send()
    }

    /** What was said, where the cursor is. A range is replaced, but never the whole draft: that is left from copying it. */
    internal fun dictated(words: String) {
        val text = editor.text.toString()
        val range = editor.selection.takeIf { it.collapsed || it.min > 0 || it.max < text.length } ?: TextRange(text.length)
        editor.replace(range.min, range.max, if (range.collapsed) SpokenWords.fitted(words, text.substring(0, range.min), text.substring(range.max)) else words)
        if (sendsWhenHeard) {
            sendsWhenHeard = false
            send()
        }
    }

    internal fun dismissOffers() {
        dismissed = trigger?.start
    }

    /** Enter on a real keyboard, or a tap. */
    internal fun accept(s: Suggestion) {
        val t = trigger ?: return
        when (s) {
            is Suggestion.Command -> when (s.command.does) {
                CommandDoes.Insert -> put(t, "/${s.command.name} ")
                CommandDoes.OpenModels -> put(t, "").also { openModels() }
                CommandDoes.FreshSession -> put(t, "").also { store.send(ComposerAction.FreshSession) }
                CommandDoes.BeCaptain -> put(t, "").also { store.send(ComposerAction.BeCaptain) }
                CommandDoes.AddSecret -> put(t, "").also { addSecret() }
                CommandDoes.Fork -> if (attachments.isEmpty() && state.thread.context.isEmpty()) fork { put(t, "") } else overlays.toast("Remove the attachments first, then fork")
            }
            is Suggestion.SkillOf -> if (t.expands) expand(t, s.skill) else put(t, "$${s.skill.name} ")
            is Suggestion.Path -> mention(t, s.label, s.path, fileLink(s.path))
            is Suggestion.Thread -> mention(t, s.label, "${s.label} (${s.id.take(4)})", s.reference)
            is Suggestion.Pull -> pick(t, s)
            is Suggestion.Project -> mention(t, s.path.replace('\\', '/').trimEnd('/').substringAfterLast('/'), s.path, fileLink(s.path))
            is Suggestion.Machine -> {
                val id = "environment_${s.id}"
                mention(t, s.label, s.label, ContextReferences.reference("environment", id, s.label))
                store.send(ComposerAction.Attach(id, record = ContextReferences.environment(s.id, s.label)))
            }
            is Suggestion.Model -> {
                val key = s.model.key
                mention(t, s.model.shown, "${key.instanceId}/${key.model}", modelMention(key.instanceId, key.model))
            }
        }
    }

    private fun mention(t: Trigger, name: String, longer: String, wire: String) {
        val m = mentionOf(name, longer, wire, kept(editor.text.toString(), mentions))
        mentions = mentions + m
        put(t, m.shown + " ")
    }

    private fun put(t: Trigger, words: String) = editor.replace(t.start, t.end, words)

    /** As T3's: the text names the pull request's context record, which goes with the message. */
    private fun pick(t: Trigger, s: Suggestion.Pull) {
        val id = java.util.UUID.randomUUID().toString()
        val wire = ContextReferences.reference("review-comment", id, "#${s.number}")
        val taken = kept(editor.text.toString(), mentions).any { it.shown == "#${s.number}" }
        val m = Mention(if (taken) "${s.repository}#${s.number}" else "#${s.number}", wire)
        mentions = mentions + m
        put(t, m.shown + " ")
        store.send(ComposerAction.Attach(id, pull = s))
    }

    /** The word to ask the machine about: an `@` word, or a `#` word for pull requests. */
    internal val wanted: ComposerAction.FindMentions?
        get() = trigger?.takeIf { it.kind == TriggerKind.Path || it.kind == TriggerKind.PullRequest }?.let { ComposerAction.FindMentions(it.query, it.kind == TriggerKind.PullRequest) }

    internal fun forget(start: Int?) {
        if (dismissed != null && start != dismissed) dismissed = null
    }
}

private fun SendChoice.icon() = when (this) {
    SendChoice.Restart -> Icons.Refresh
    SendChoice.Steer -> Icons.Steer
    SendChoice.Queue -> Icons.Queue
}

@Composable
fun rememberComposer(source: ComposerSource, overlays: Overlays, host: ComposerHost): ComposerControl {
    val control = remember(source, overlays, host) { ComposerControl(source, overlays, host) }
    LaunchedEffect(control) { control.store.follow() }
    LaunchedEffect(control) { control.sendWhenUp() }
    LaunchedEffect(control) { snapshotFlow { control.state.thread.discards }.collect { control.heedDiscard() } }
    LaunchedEffect(control) { snapshotFlow { control.state.thread.given?.id }.collect { control.takeGiven() } }
    LaunchedEffect(control) {
        snapshotFlow { control.text.text.toString() }.drop(1).collectLatest {
            delay(SAVE_MS)
            control.saveDraft()
        }
    }
    LaunchedEffect(control) { snapshotFlow { control.trigger?.start }.collect { control.forget(it) } }
    LaunchedEffect(control) {
        snapshotFlow { control.wanted }.drop(1).collect { control.store.send(it ?: ComposerAction.FindMentions(null)) }
    }
    DisposableEffect(control) {
        onDispose {
            control.heedDiscard()
            control.leaveAnswer()
            control.saveDraft()
        }
    }
    return control
}

private const val SAVE_MS = 300L

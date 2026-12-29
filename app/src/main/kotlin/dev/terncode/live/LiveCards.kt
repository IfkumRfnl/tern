// Which cards a thread shows follows T3 Code apps/mobile/src/features/threads (SecretRequestCard, FeedbackRequestCard,
// UsageLimitRecoveryCard, ChildThreadApprovals) at 58a4e59 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import dev.terncode.feature.cards.CardAnswer
import dev.terncode.feature.cards.CardsSource
import dev.terncode.feature.cards.MoveState
import dev.terncode.feature.cards.SecretField
import dev.terncode.feature.cards.SecretSource
import dev.terncode.feature.cards.SetupPhase
import dev.terncode.feature.cards.SetupView
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.feature.settings.tools.isT3Server
import dev.terncode.protocol.model.FeedbackRequestItem
import dev.terncode.protocol.model.HandoffRequestItem
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.SystemNoticeItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The cards of one open thread. What the user answers goes straight to the machine: a secret is never stored, and nothing waits for later. */
internal class LiveCards(private val backend: Backend, private val key: ThreadKey) : CardsSource, AutoCloseable {
    private val env = key.environmentId
    private val id = key.threadId
    private val flow = MutableStateFlow<List<ThreadCard>>(emptyList())
    override val cards: StateFlow<List<ThreadCard>> get() = flow

    // Of the sync thread.
    private var thread: List<ThreadCard> = emptyList()
    private var row: ShellThread? = null
    private var failedSetup: ThreadCard? = null

    @Volatile
    private var latest: ThreadState = ThreadState.EMPTY

    /** The thread that goes on in the project's folder in the place of this one. */
    var movedLocally: (ThreadKey) -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var preparing: Job? = null
    private val setups = MutableStateFlow<SetupView?>(null)
    override val setup: StateFlow<SetupView?> get() = setups
    private var preparedOf: String? = null

    /** The agent has the turn and the setup goes on beside it, or its script failed: a line, not a card. */
    @Volatile
    var setupLine: StatusLine? = null
        private set
    private var handedOff = false
    private val putAway = HashSet<String>()
    private var guestsOf: RawJson? = null
    private var guests: List<ThreadCard> = emptyList()
    private val children = ChildApprovals(backend, key, scope, ::publish)

    /** Side chats of the thread, the latest first. */
    @Volatile
    var sideChats: List<ShellThread> = emptyList()
        private set
    var changed: () -> Unit = {}
    private var itemsSeen: Any? = null
    private var stuck: String? = null
    private var movingOf: RawJson? = null
    private var movingIs: ThreadCard.Moving? = null
    private var ticking: Job? = null

    /** How much runs beside the turn. */
    @Volatile
    var background = 0
        private set
    private var isOver = false
    private val open = ArrayList<AutoCloseable>()

    private val watcher = object : MachineWatcher {
        override fun shell(machine: Machine, state: ShellState, change: ShellChange) {
            if (change.everything || change.threads.isNotEmpty()) shellChanged(state)
        }

        override fun catalog(machine: Machine) {
            itemsSeen = null
            publish()
        }
    }

    init {
        backend.on(env, {}) { machine ->
            if (isOver) return@on
            open += machine.watch(watcher)
            shellChanged(machine.shell)
            open += machine.hub.watch(id) { state, _ -> threadChanged(state) }
        }
    }

    private fun shellChanged(state: ShellState) {
        val all = state.data?.threads ?: return
        row = all.firstOrNull { it.id == id }
        background = LiveAgents.tasks(row?.pendingBackgroundTasks).size
        val beside = all.filter { it.lineage?.sideChat == true && it.lineage?.parentThreadId == id && it.archivedAt == null && it.deletedAt == null }.sortedByDescending { it.updatedAt }
        if (beside.size != sideChats.size) {
            sideChats = beside
            changed()
        } else sideChats = beside
        publish()
    }

    private fun threadChanged(state: ThreadState) {
        val data = state.data
        latest = state
        if (data == null || state.status != ThreadStatus.Live) return
        val active = activeRun(data.records.runs)
        if (stuck != null && stuck != active?.id) {
            stuck = null
            publish()
        }
        if (guestsOf !== data.thread.guestShare) {
            guestsOf = data.thread.guestShare
            guests = guestCards(guestsOf.read())
            publish()
        }
        val last = data.records.runs.maxByOrNull { it.ordinal }
        val failed = last?.takeIf { it.status == dev.terncode.protocol.model.RunStatus.Failed && it.workspacePreparation != null }?.let { ThreadCard.Setup(it.id) }
        if (failed != failedSetup) {
            failedSetup = failed
            setupTold(setups.value)
        }
        val isPreparing = active?.status == dev.terncode.protocol.model.RunStatus.Preparing
        if (handedOff == isPreparing) {
            handedOff = !isPreparing
            // A run tried again keeps its id.
            if (isPreparing) {
                preparedOf = null
                if (setups.value?.phase != SetupPhase.Running) setups.value = null
            }
            setupTold(setups.value)
        }
        // T3 shows it until the next message.
        if (last != null && preparedOf != null && last.id != preparedOf && setups.value.let { it != null && it.phase != SetupPhase.Running }) setupTold(null)
        // The setup script may still run when the agent has begun.
        if (preparing == null && active != null && active.id != preparedOf && (isPreparing || active.workspacePreparation != null)) prepare(active.id)
        // How it failed can still be read.
        if (preparing == null && failed != null && failed.id != preparedOf) prepare(failed.id)
        if (itemsSeen === data.rows) return
        itemsSeen = data.rows
        // Only the thread that asked can be answered: not what a fork took over.
        thread = (maxOf(0, data.rows.size - LOOKED_AT) until data.rows.size).map { data.rows[it] }.filter { it.visibility == Visibility.Local }.mapNotNull { cardOf(it.item) }
        publish()
    }

    /** Follows the making of the worktree until it is over. */
    private fun prepare(runId: String) {
        preparing = scope.launch {
            var attempt: String? = null
            var last = -1L
            // Without the word a machine leaves the check of the project out.
            backend.calls(env).follow("subscribeWorktreeSetup", buildJsonObject {
                put("threadId", id)
                put("includeProjectCheck", true)
            }).collect { told ->
                val s = (told as? Told.Value)?.value?.takeIf { it is JsonObject }
                if (s == null) {
                    // The machine has none now, or starts again: what it says next counts, whatever its number. One that is over stays to be read.
                    last = -1
                    backend.on(env, {}) { if (setups.value?.phase == SetupPhase.Running) setupTold(null) }
                    return@collect
                }
                // The numbers count within one attempt.
                val sequence = s.long("sequence") ?: return@collect
                if (s.text("attemptId") == attempt && sequence < last) return@collect
                attempt = s.text("attemptId")
                last = sequence
                val view = SetupLines.view(s)
                backend.on(env, {}) {
                    setupTold(view)
                    if (view.phase != SetupPhase.Running) {
                        preparing?.cancel()
                        preparing = null
                        preparedOf = runId
                    }
                }
            }
        }
    }

    /** Of the sync thread. */
    private fun setupTold(view: SetupView?) {
        val waits = view?.phase == SetupPhase.Running && !handedOff
        setups.value = view?.copy(canCancel = waits, canWorkLocally = waits && WorkLocally.canStart(latest))
        // A run that failed on it has its card.
        val line = if (handedOff && failedSetup == null) view?.let(SetupLines::after) else null
        if (line != setupLine) {
            setupLine = line
            changed()
        }
        publish()
    }

    /** A stop was not heeded for a while. Any thread. */
    fun notStopped(runId: String) = backend.on(env, {}) {
        stuck = runId
        publish()
    }

    private fun publish() {
        // Of the notices of one server the last counts.
        val signIns = thread.filterIsInstance<ThreadCard.SignIn>().associateBy { it.server }.values
        val unasked = if (signIns.isEmpty()) emptySet() else unasked()
        val thread = thread.filter { it !is ThreadCard.SignIn || it in signIns && it.server !in unasked }
        val moving = row?.let(::moving)
        // Nothing is asked for in a copy that can only be read.
        // What the agent asks for comes before a move that waits for the turn to end: else neither ends.
        // A child that asks is the thread's "needs input" bar, as T3 shows it: no card of its own.
        flow.value = if (moving?.closes == true) listOf(moving) else (listOfNotNull(stuck?.let { ThreadCard.Stuck(it) }, (failedSetup as? ThreadCard.Setup)?.copy(hasDetails = setups.value != null)) +
            thread + guests + listOfNotNull(setups.value?.takeIf { !handedOff && it.phase == SetupPhase.Running }?.let { ThreadCard.Preparing("prepare", it) }, moving, row?.let(::limit), row?.let(::adopt)) + children.cards).filter { it.id !in putAway }
    }

    /** The servers whose sign-in the user does not want to be asked for: T3's "Don't ask again" and "Turn off". */
    private fun unasked(): Set<String> {
        val catalog = backend.catalog(env)
        fun names(key: String) = (catalog.setting(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val settings = JsonObject(listOf("mcpServers", "projectSettingsOverrides").mapNotNull { k -> catalog.setting(k)?.let { k to it } }.toMap())
        return names("dismissedMcpSignIns").toSet() + names("disabledAgentMcpServers").filter { !isT3Server(settings, it) }
    }

    /** Any thread. */
    fun putAway(card: ThreadCard) = backend.on(env, {}) {
        putAway += card.id
        publish()
    }

    private fun guestCards(share: JsonElement?): List<ThreadCard> = share.list("messages").filter { it.text("status") == "pending" }.mapNotNull { m ->
        ThreadCard.Guest(m.text("id") ?: return@mapNotNull null, share.words("guestName").ifEmpty { "A guest" }, m.words("text"), m.list("attachments").map { it.words("name") })
    }

    private fun cardOf(item: TurnItem): ThreadCard? = when (item) {
        is SecretRequestItem -> if (item.secretStatus == "pending") secret(item) else null
        is FeedbackRequestItem -> if (item.feedbackStatus == "pending") feedback(item) else null
        is LinkRequestItem -> if (item.linkStatus == "pending") ThreadCard.Link(item.id, "Link ${item.label ?: item.url ?: "a machine"}?", item.reason, item.hint.orEmpty(), item.environmentId.orEmpty(), item.url.orEmpty(), item.requestedAccess.orEmpty()) else null
        is HandoffRequestItem -> if (item.handoffStatus == "pending") ThreadCard.Move(item.id, item.environmentId.orEmpty(), item.label.orEmpty(), item.projectId.orEmpty()) else null
        is SystemNoticeItem -> item.providerThreadId?.let { p -> item.mcpSignIn.read().text("server")?.let { ThreadCard.SignIn(item.id, it, p) } }
        else -> null
    }

    private fun secret(item: SecretRequestItem): ThreadCard {
        val fields = item.fields.read().items.map { f -> SecretField(f.words("name"), f.words("label"), f.words("placeholder"), f.maybe("secret") != false, f.flag("optional")) }
        val one = SecretField("", item.label, item.placeholder ?: "Paste the secret", true)
        val link = SecretWords.link(item.url, item.reason)
        return ThreadCard.Secret(item.id, item.label, item.reason, link, fields.ifEmpty { listOf(one) }, SecretWords.note(item.delivery, fields.isNotEmpty()), if (fields.isEmpty()) sources() else emptyList())
    }

    /** Where a reference can be read from, as the machine is set up. */
    private fun sources(): List<SecretSource> {
        val calls = backend.calls(env)
        val config = calls.config.value
        if (!config.at("featureFlags").flag("secretProviders") || !config.flag("secretRequestReferences") || !calls.grants.value.grants("providers:manage")) return emptyList()
        val all = backend.catalog(env).setting("secretProviders") ?: return emptyList()
        return (all as? kotlinx.serialization.json.JsonObject).orEmpty().mapNotNull { (id, p) ->
            if (p.text("kind") == "one_password") SecretSource(id, p.words("label").ifEmpty { "1Password" }, "op://vault/item/field") else null
        }
    }

    private fun feedback(item: FeedbackRequestItem): ThreadCard {
        val p = item.preview.read()
        val lines = listOf("Kind" to KINDS[p.text("kind")].orEmpty(), "About" to p.words("subject"), "Expected" to p.words("expected"), "Happened" to p.words("actual"), "Did instead" to p.words("workaround"))
        return ThreadCard.Feedback(item.id, lines.filter { it.second.isNotEmpty() }, item.conversationTrace != null)
    }

    /** Read when it changes, not with every publish. */
    private fun moving(t: ShellThread): ThreadCard.Moving? {
        if (t.handoff !== movingOf) {
            movingOf = t.handoff
            movingIs = movingOf(t)
        }
        return movingIs
    }

    private fun movingOf(t: ShellThread): ThreadCard.Moving? {
        val h = t.handoff.read() ?: return null
        val state = when (h.text("state")) {
            "pending" -> MoveState.Pending
            "departing" -> MoveState.Departing
            "departed" -> MoveState.Departed
            "failed" -> MoveState.Failed
            else -> return null
        }
        return ThreadCard.Moving("move:${h.words("handoffId")}:$state", state, h.words("label"), h.words("environmentId"), h.words("threadId"), h.words("lastError"))
    }

    /** It came over a link below full access, and nobody here has taken it over yet. */
    private fun adopt(t: ShellThread): ThreadCard? {
        if (!t.id.startsWith(MOVED) || t.handoff != null || t.linkOrigin == null) return null
        val origin = t.linkOrigin.read() ?: return null
        return if (origin.text("access") != "full-access" && !origin.flag("adopted")) ThreadCard.Adopt("adopt", origin.words("label").ifEmpty { "that machine" }) else null
    }

    private fun limit(t: ShellThread): ThreadCard? {
        val now = System.currentTimeMillis()
        val notice = LimitNotice.of(t, now)
        tick(notice?.nextChange ?: 0, now)
        if (notice == null) return null
        val words = LimitWords.line(notice) { TIME.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
        return ThreadCard.Limit(
            "limit:${t.latestRunId}", t.lastError.orEmpty(), words, notice.canSchedule, notice.resumes, notice.snoozed,
            if (t.lastErrorCode in LimitWords.CHATGPT) "https://chatgpt.com/#settings/Usage" else null, LimitWords.adminRequest(t.lastErrorCode), notice.passed,
        )
    }

    /** The card is another once its time has come. A minute at most at a time: a wait stands still while the phone sleeps. */
    private fun tick(at: Long, now: Long) {
        ticking?.cancel()
        ticking = if (at <= now) null else scope.launch {
            delay(minOf(at - now + 200, 60_000))
            backend.on(env, {}) { publish() }
        }
    }

    private fun RawJson?.read(): JsonElement? = this?.let { runCatching { it.parse() }.getOrNull() }

    override suspend fun answer(card: ThreadCard, answer: CardAnswer): String? {
        val calls = backend.calls(env)
        return when (answer) {
            is CardAnswer.Secret -> calls.ask("secrets.answerRequest", of(card) {
                putJsonObject("answer") {
                    put("type", "save")
                    val one = answer.values[""]
                    if (one != null) put("secret", one) else putJsonObject("values") { answer.values.forEach { (k, v) -> put(k, v) } }
                }
            }).secretTrouble(calls.name)
            is CardAnswer.Reference -> calls.ask("secrets.answerRequest", of(card) {
                putJsonObject("answer") {
                    put("type", "reference")
                    putJsonObject("reference") {
                        put("provider", answer.source)
                        put("reference", answer.reference)
                    }
                }
            }).secretTrouble(calls.name)
            is CardAnswer.Link -> calls.ask("peerLinks.answerRequest", of(card) {
                putJsonObject("answer") {
                    put("type", "link")
                    if (answer.environmentId.isNotEmpty()) {
                        put("environmentId", answer.environmentId)
                        put("label", answer.label)
                    }
                    putJsonArray("urls") { answer.urls.forEach { add(JsonPrimitive(it)) } }
                    put("access", answer.access)
                    put("pairingCode", answer.code)
                }
            }, 60_000).trouble(calls.name)
            is CardAnswer.Linked -> calls.ask("peerLinks.answerRequest", of(card) {
                putJsonObject("answer") {
                    put("type", "use-existing")
                    put("environmentId", answer.environmentId)
                }
            }).trouble(calls.name)
            CardAnswer.Decline -> when (card) {
                is ThreadCard.Secret -> calls.ask("secrets.answerRequest", of(card) { putJsonObject("answer") { put("type", "decline") } }).secretTrouble(calls.name)
                is ThreadCard.Link -> calls.ask("peerLinks.answerRequest", of(card) { putJsonObject("answer") { put("type", "decline") } }).trouble(calls.name)
                is ThreadCard.Preparing -> calls.ask("worktreeSetup.cancel", buildJsonObject { put("threadId", id) }).trouble(calls.name)
                is ThreadCard.Move -> calls.ask("threadHandoff.cancel", of(card) { }).trouble(calls.name)
                is ThreadCard.Feedback -> calls.ask("agentFeedback.answerRequest", of(card) { put("answer", "decline") }).trouble(calls.name)
                is ThreadCard.Guest -> calls.order("thread.guest-message.dismiss", id) { put("guestMessageId", card.id) }
                else -> null
            }
            CardAnswer.Keep -> calls.ask(if (card is ThreadCard.Adopt) "threadHandoff.adopt" else "threadHandoff.cancel", buildJsonObject { put("threadId", id) }).trouble(calls.name)
            CardAnswer.Retry -> calls.order("prepared-run.retry", id) { put("runId", card.id) }
            CardAnswer.WorkLocally -> WorkLocally(calls, key) { to, payload, message -> backend.sends(to).launchOnline(payload, null, "", message) }.start(latest, movedLocally)
            CardAnswer.Later -> null.also { putAway(card) }
            // The machine puts the guest's words in.
            CardAnswer.Pass -> calls.order("message.dispatch", id) {
                put("messageId", "message-${UUID.randomUUID()}")
                put("guestMessageId", card.id)
                put("text", "")
                putJsonArray("attachments") { }
                putJsonObject("dispatchMode") { put("type", "queue_after_active") }
                put("createdBy", "user")
                put("creationSource", "mobile")
            }
            is CardAnswer.Feedback -> calls.ask("agentFeedback.answerRequest", of(card) {
                put("answer", "send")
                put("includeConversation", answer.conversation)
            }).trouble(calls.name)
            is CardAnswer.Resume -> recover { put("autoResume", answer.on) }
            is CardAnswer.Snooze -> recover { put("snooze", answer.on) }
            is CardAnswer.Decide -> children.answer(card, answer)
            CardAnswer.ForceStop -> {
                val value = calls.ask("orchestration.forceStopThread", buildJsonObject {
                    put("threadId", id)
                    put("runId", card.id)
                })
                value.trouble(calls.name) ?: when ((value as Answer.Given).value.text("outcome")) {
                    "releasing" -> "The turn is stopped; the agent is still shutting down"
                    "shared" -> "The turn is stopped; the agent works for ${value.value.list("sharedWithThreadIds").size} other threads and goes on"
                    else -> null
                }
            }
        }
    }

    private fun of(card: ThreadCard, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("threadId", id)
        put("turnItemId", card.id)
        body()
    }

    private suspend fun recover(body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String? {
        val t = row ?: return "The thread is not there"
        return backend.calls(env).order("thread.metadata.update", id) {
            putJsonObject("limitRecovery") {
                put("runId", t.latestRunId.orEmpty())
                put("resetAt", LimitNotice.of(t, System.currentTimeMillis())?.resetAt.orEmpty())
                body()
            }
        }
    }

    /** Only what the machine says of the request itself: an error of the transport could carry what was typed. */
    private fun Answer.secretTrouble(machine: String): String? = when (this) {
        is Answer.Given -> null
        is Answer.Refused -> if (tag == "SecretRequestError" || tag == "EnvironmentAuthorizationError") words else "It could not be answered. Try again"
        Answer.None -> "$machine did not answer"
    }

    override fun close() {
        scope.cancel()
        backend.on(env, {}) {
            isOver = true
            open.forEach(AutoCloseable::close)
            open.clear()
        }
    }

    private companion object {
        /** A request is near the end: the agent waits for it. */
        const val LOOKED_AT = 300
        const val MOVED = "thread:import:"
        val TIME: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        val KINDS = mapOf("bug" to "Bug", "confusing" to "Confusing", "missing_capability" to "Missing capability", "wrong_docs" to "Wrong docs", "other" to "Other")
    }
}

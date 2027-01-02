package dev.terncode.live

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.ContextChip
import dev.terncode.feature.composer.model.DEFAULT_INTERACTION_MODE
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.model.ModelCommand
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SecretKept
import dev.terncode.feature.composer.model.Suggestions
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.newthread.MachineChoice
import dev.terncode.feature.composer.newthread.MachineIcon
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.NewThreadSource
import dev.terncode.feature.composer.newthread.NewThreadState
import dev.terncode.feature.composer.newthread.ProjectChoice
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.newthread.Repositories
import dev.terncode.feature.composer.newthread.ThreadRef
import dev.terncode.feature.composer.sync.ModelRules
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.ThreadKey
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonPrimitive

/**
 * The new thread on the sync core. In the project's folder as it is, it goes through the outbox, also offline. With a worktree
 * or another branch it is T3's own launch request, which needs the machine. Lives as long as the process; main thread except
 * where said.
 */
internal class LiveNewThread(private val backend: Backend, private val addProject: (String) -> Unit = {}, private val noProject: (String) -> Unit = {}) : NewThreadSource {
    private val lock = Any()
    private var picked: ProjectRef? = null
    private var wanted: RunSettings? = null

    /** The project [wanted] was chosen for: in another one, and once it is sent, that project's own model comes first (T3 `stickyModelSelection`). */
    private var wantedIn: ProjectRef? = null
    private var draft = backend.drafts[Drafts.NEW]

    /** How often the draft was thrown away: a field that is open empties itself. */
    private var discards = 0
    private val checkouts = Checkouts(backend) { publish() }

    /** What the user chose for the project that is picked; null: what the machine's settings say. */
    private var worktree: Boolean? = null
    private var base: String? = null
    private var place: GivenPlace? = null

    /** The user's own "Start from remote" and repositories for this project; null: the project's settings and the server's default. */
    private var fromRemote: Boolean? = null
    private var repos: List<String>? = null

    /** A `pr` link's pull request: its worktree is made when the thread is sent. */
    private var pull: GivenPull? = null
    private val folders = RepoFolders(backend) { publish() }
    private var hits: MentionHits? = null
    private val mentions = MentionDesk(backend) { found -> change { hits = found } }
    private val desk = ComposerDesk(backend)
    private val flow = MutableStateFlow(makeState())
    private val composing = MutableStateFlow(makeComposer())
    override val state: StateFlow<NewThreadState> get() = flow
    override val composer: ComposerSource = Composer()

    init {
        backend.inbox.observe(::publish)
        backend.choices.observe(::publish)
        backend.words.observe(::publish)
        backend.attachments.observe(::publish)
        backend.workspaces.observe(::publish)
        backend.contexts.observe(::publish)
        backend.drafts.onDiscard { if (it == Drafts.NEW) discarded() }
        aim()
    }

    /** As T3's (clearComposerDraftContent): the project, the model and the workspace that were chosen for it go with the words. */
    private fun discarded() {
        change {
            draft = Draft()
            discards++
            picked = null
            wanted = null
            wantedIn = null
            forgetChoices()
            backend.captainDraft.arm(false)
        }
        aim()
    }

    /** The files go to the machine of the project. */
    private fun aim() {
        val project = flow.value.project ?: return
        backend.attachments.target(Drafts.NEW, project.environmentId)
        if (backend.inbox.environment(project.environmentId)?.link?.online != true) return
        val root = backend.projectPath(project.environmentId, project.projectId)
        checkouts.look(project.environmentId, root)
        folders.look(project.environmentId, project.projectId, root)
    }

    private fun publish() {
        change { }
        aim()
    }

    private fun change(f: () -> Unit) = synchronized(lock) {
        f()
        flow.value = makeState()
        composing.value = makeComposer()
    }

    private fun makeState(): NewThreadState {
        val inbox = backend.inbox.state.value
        val projects = inbox.projects.map { p -> ProjectChoice(ProjectRef(p.environmentId, p.id), p.name, p.letter, p.avatar, backend.projectPath(p.environmentId, p.id), p.mark, p.group, p.folder) }
        val machines = inbox.environments.map { MachineChoice(it.id, it.name, MachineIcon.Desktop, it.link.online, about(it)) }
        val last = backend.prefs.lastProject.takeIf { backend.prefs.prefs.value.lastProject }
        // T3 8ec75b34e: a picked project that is gone (or not loaded yet) waits for a pick; the draft never moves to another by itself.
        val targets = backend.attachments.newFileTargets()
        val available = if (targets == null) projects else projects.filter { it.ref.environmentId in targets }
        val chosen = if (picked != null) picked?.takeIf { p -> available.any { it.ref == p } }
        else last?.takeIf { p -> available.any { it.ref == p } } ?: firstOpen(available, machines)
        place?.takeIf { it.project == chosen }?.let { p -> return NewThreadState(projects, machines, chosen, worktree = false, base = p.branch, branches = listOf(p.branch)) }
        pull?.takeIf { it.project == chosen }?.let { p -> return NewThreadState(projects, machines, chosen, worktree = true, base = p.head, branches = listOf(p.head), pull = p.number) }
        val checkout = chosen?.let { checkouts[it.environmentId, backend.projectPath(it.environmentId, it.projectId)] }
        val tracked = chosen?.takeIf { folders.tracks(it.environmentId, it.projectId) }?.let { Repositories.select(folders[it.environmentId, it.projectId], repos) }
        val inTree = chosen?.let { worktree ?: backend.catalog(it.environmentId).startsInWorktree(it.projectId) } ?: false
        if (checkout == null || !checkout.isRepo) {
            // A folder that is no repository but tracks some: a worktree takes them, each from its own default branch.
            val many = checkout != null && tracked?.choices?.isNotEmpty() == true
            return NewThreadState(projects, machines, chosen, worktree = many && inTree, isRepo = checkout?.isRepo ?: true, repositories = tracked.takeIf { many })
        }
        val branches = if (inTree) checkout.branches else checkout.local
        val from = base?.takeIf { b -> branches.any { it.name == b } } ?: (if (inTree) checkout.base else checkout.current)?.name.orEmpty()
        val remote = fromRemote ?: (backend.catalog(chosen.environmentId).setting("newWorktreesStartFromOrigin", chosen.projectId) as? JsonPrimitive)?.content.toBoolean()
        return NewThreadState(projects, machines, chosen, inTree, from, branches.map { it.name }, fromRemote = remote, repositories = tracked)
    }

    /** T3 c44c3cf16: a machine that is there and has an agent that can run, before one that is only there. */
    private fun firstOpen(projects: List<ProjectChoice>, machines: List<MachineChoice>): ProjectRef? {
        val there = machines.filter { it.online }.mapTo(HashSet()) { it.id }
        val open = projects.filter { it.ref.environmentId in there }
        return (open.firstOrNull { p -> backend.catalog(p.ref.environmentId).catalog.instances.any { it.ready } } ?: open.firstOrNull() ?: projects.firstOrNull())?.ref
    }

    private fun about(e: InboxEnvironment) = if (e.link.status == LinkStatus.Online) e.link.route else if (e.isOn) "Offline" else "Off"

    private val environmentId: String get() = flow.value.project?.environmentId.orEmpty()

    private fun catalog(): ServerCatalog = backend.catalog(environmentId)

    /** The chosen project's folder: its own commands and skills (WorkspaceCatalogs). */
    private fun newFolder(): String? = flow.value.project?.let { backend.projectPath(it.environmentId, it.projectId) }?.ifEmpty { null }

    private fun newCommands(instanceId: String) = backend.workspaces.of(environmentId, instanceId, newFolder())?.commands ?: catalog().commands(instanceId)

    private fun newSkills(instanceId: String) = backend.workspaces.of(environmentId, instanceId, newFolder())?.skills ?: catalog().skills(instanceId)

    private fun makeComposer(): ComposerState {
        val catalog = catalog()
        val usual = backend.choices.defaults(environmentId, catalog)
        val project = flow.value.project
        val offered = backend.choices.models(environmentId, catalog, ProviderSwitch.Free)
        val defaults = project?.let { ProjectDefaults.run(backend, it.environmentId, it.projectId, usual, offered.hidden) } ?: usual
        val mine = wanted?.takeIf { catalog.catalog[it.model.key] != null && (wantedIn == project || defaults == usual) }
        val run = mine ?: PromptHandoff.run(catalog, defaults) ?: defaults
        return ComposerState(
            Drafts.NEW, isNew = true, run, defaults,
            offered.let {
                val own = catalog.withFolderModels(it.catalog, run.model.instanceId, backend.workspaces.of(environmentId, run.model.instanceId, newFolder())?.models)
                val projectId = flow.value.project?.projectId
                val barred = ModelRules.refusal(catalog.whole, run.model.instanceId, projectId, run.model.model)
                it.copy(catalog = ModelRules.forProject(own, catalog.whole, projectId), refused = SendRefusal.of(backend, environmentId, run, barred), modelRefused = barred != null)
            }.copy(accessDenied = AccessLimits.denied(backend, environmentId, run.model.instanceId, newFolder().orEmpty()) { change { } }),
            suggest = Suggestions(listOf(ModelCommand) + listOfNotNull(CaptainOrders.Command.takeIf { captainsOn() }) + newCommands(run.model.instanceId), newSkills(run.model.instanceId), hits),
            thread = ThreadSide(draft = draft, discards = discards, attachments = backend.attachments[Drafts.NEW], machine = flow.value.machine?.let { "on ${it.name}" }.orEmpty(), given = backend.words.next(Drafts.NEW), captain = captainsOn() && backend.captainDraft.isArmed, context = backend.contexts.chips(ContextDesk.NEW).map { ContextChip(it.id, it.label) }),
        )
    }

    private fun captainsOn() = environmentId.isNotEmpty() && CaptainOrders.isOn(backend.calls(environmentId))

    override fun dispatch(action: NewThreadAction) {
        when (action) {
            is NewThreadAction.PickProject -> {
                change {
                    if (picked != action.ref) forgetChoices()
                    picked = action.ref
                    place = backend.givenPlace?.takeIf { it.project == action.ref }
                    backend.givenPlace = null
                }
                // Opening a link can name a project, but only a pick here authorises moving files.
                if (action.moveFiles && flow.value.projects.any { it.ref == action.ref }) {
                    backend.attachments.target(Drafts.NEW, action.ref.environmentId, picked = true)
                } else if (!action.moveFiles && backend.attachments.newFileTargets()?.contains(action.ref.environmentId) == false) {
                    backend.notice("Choose a project to move the attached files to another machine")
                }
                aim()
                PullStart.wanted?.takeIf { it.project == action.ref }?.let { w ->
                    PullStart.wanted = null
                    PullStart.look(backend, w) { found ->
                        if (found == null) backend.notice("Pull request #${w.number} could not be loaded, so this task starts from your default branch.")
                        else change { if (picked == found.project) pull = found }
                    }
                }
            }
            NewThreadAction.NoProject -> startWithoutProject()
            NewThreadAction.AddProject -> addProject(flow.value.project?.environmentId.orEmpty())
            is NewThreadAction.SetWorktree -> if (action.on && !flow.value.isRepo && flow.value.repositories == null) backend.notice("This project is no git repository") else change {
                worktree = action.on
                base = null
                place = null
                pull = null
            }
            is NewThreadAction.SetBase -> change {
                if (action.branch != place?.branch) place = null
                if (action.branch != pull?.head) pull = null
                base = action.branch
            }
            is NewThreadAction.SetFromRemote -> change { fromRemote = action.on }
            is NewThreadAction.SetRepositories -> {
                flow.value.project?.let { p -> if (action.again) folders.look(p.environmentId, p.projectId, backend.projectPath(p.environmentId, p.projectId), again = true) }
                if (action.paths != null) change { repos = action.paths }
            }
        }
    }

    /** "No project" does not name a new machine. Check before asking one to create a scratch project. */
    private fun startWithoutProject() {
        val state = flow.value
        val targets = backend.attachments.newFileTargets()
        val id = state.project?.environmentId ?: state.machines.firstOrNull { it.online && (targets == null || it.id in targets) }?.id
        when {
            targets != null && (id == null || id !in targets) -> backend.notice("Choose a machine for the attached files first")
            id == null -> backend.notice("No machine is online")
            else -> noProject(id)
        }
    }

    /** The screen is gone without sending: a worktree that was given for it is not for the next one. */
    fun forget() = change {
        place = null
        pull = null
    }

    private fun forgetChoices() {
        worktree = null
        base = null
        place = null
        fromRemote = null
        repos = null
        pull = null
    }

    /** `/captain` alone starts nothing yet: what the captain is to do is still missing. True when that is all there was. */
    fun armed(): Boolean {
        if (!captainsOn() || CaptainOrders.promptOf(draft.text)?.isEmpty() != true || backend.attachments[Drafts.NEW].isNotEmpty()) return false
        change {
            backend.captainDraft.arm(true)
            draft = Draft()
            discards++
        }
        backend.drafts.save(Drafts.NEW, Draft())
        return true
    }

    /** From here on the project is the user's choice: it does not move by itself between the tap and the message. */
    override fun settle(): Boolean {
        val project = flow.value.project ?: return false
        change { picked = ProjectRef(project.environmentId, project.projectId) }
        aim()
        return backend.attachments.canGo(Drafts.NEW, project.environmentId)
    }

    override fun launch(message: OutgoingMessage): ThreadRef {
        val project = checkNotNull(flow.value.project) { "no project" }
        val isOn = CaptainOrders.isOn(backend.calls(project.environmentId))
        val prompt = if (isOn) CaptainOrders.promptOf(message.text) else null
        val isCaptain = isOn && (prompt != null || backend.captainDraft.isArmed)
        val thread = launch(project, if (prompt == null) message else message.copy(draft = message.draft.copy(text = prompt)), isCaptain)
        change { backend.captainDraft.left(message.id, isCaptain) }
        return thread
    }

    private fun launch(project: ProjectRef, message: OutgoingMessage, captain: Boolean): ThreadRef {
        val (named, context) = backend.contexts.takeFor(ContextDesk.NEW, message)
        val run = composing.value.run
        PromptHandoff.model = null
        backend.prefs.began(ProjectRef(project.environmentId, project.projectId))
        val key = ThreadKey(project.environmentId, "thread-${UUID.randomUUID()}")
        val title = message.draft.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.let(::cutTitle) ?: message.attachments.firstOrNull()?.name?.let(::cutTitle) ?: "New thread"
        NewTitles.put(key, title, backend.projectName(project.environmentId, project.projectId))
        workspace(project)?.let { workspace ->
            val files = backend.attachments.take(Drafts.NEW, message.id, message.attachments, key.environmentId, waits = true)
            val sent = named.copy(attachments = files)
            val payload = Payloads.launch("command-${UUID.randomUUID()}", key.threadId, project.projectId, title, run, DEFAULT_INTERACTION_MODE, workspace.second, sent, context, captain)
            val pr = pull?.takeIf { it.project == project && flow.value.worktree }?.url
            backend.sends(key).launchOnline(payload, workspace.first, backend.projectPath(project.environmentId, project.projectId), sent, pr)
            change {
                forgetChoices()
                wantedIn = null
            }
            return ThreadRef(key.environmentId, key.threadId)
        }
        val create = Payloads.createThread(key.threadId, project.projectId, title, run.model, run.access, DEFAULT_INTERACTION_MODE, captain)
        val files = backend.attachments.take(Drafts.NEW, message.id, message.attachments, key.environmentId, waits = true)
        backend.sends(key).launch(create, named.copy(attachments = files), context = context)
        change { wantedIn = null }
        return ThreadRef(key.environmentId, key.threadId)
    }

    /** Null: the folder as it is. First: the branch to switch the folder to before. */
    private fun workspace(project: ProjectRef): Pair<String?, Payloads.Workspace>? {
        place?.takeIf { it.project == project }?.let { return null to Payloads.Workspace.Existing(it.path, it.branch) }
        val folder = backend.projectPath(project.environmentId, project.projectId)
        val state = flow.value
        // The pull request's own worktree replaces this one when it is sent (Sends, PullStart.prepare).
        pull?.takeIf { it.project == project && state.worktree }?.let { return null to Payloads.Workspace.New(it.head, false) }
        // T3: a folder that is no repository starts its worktree from `HEAD`, each repository from its own default.
        if (state.worktree && !state.isRepo && state.repositories != null) return null to Payloads.Workspace.New("HEAD", false, state.repositories?.send)
        val checkout = checkouts[project.environmentId, folder]?.takeIf { it.isRepo } ?: return null
        if (state.worktree) return state.base.ifEmpty { null }?.let { null to Payloads.Workspace.New(it, state.fromRemote, state.repositories?.send) }
        val branch = checkout.branches.firstOrNull { it.name == state.base }?.takeIf { !it.current } ?: return null
        return if (branch.worktree != null && branch.worktree != folder) null to Payloads.Workspace.Existing(branch.worktree, branch.name) else branch.name to Payloads.Workspace.Root(branch.name)
    }

    private inner class Composer : ComposerSource {
        override val state: StateFlow<ComposerState> get() = composing

        override fun dispatch(action: ComposerAction) {
            when (action) {
                is ComposerAction.SetRun -> {
                    backend.choices.recents(environmentId, action.recents)
                    val before = composing.value.run.access
                    change {
                        wanted = action.run
                        wantedIn = flow.value.project
                    }
                    if (action.run.access != before) flow.value.project?.let { AccessLimits.look(backend, it.environmentId, action.run, backend.projectPath(it.environmentId, it.projectId)) }
                }
                is ComposerAction.SaveDefaults -> backend.choices.default(environmentId, action.run)
                is ComposerAction.Favorite -> backend.choices.star(action.key, action.on)
                is ComposerAction.Hide -> backend.choices.hide(environmentId, action.key, action.on)
                is ComposerAction.SaveDraft -> {
                    change { draft = action.draft }
                    backend.drafts.save(Drafts.NEW, action.draft)
                }
                is ComposerAction.Took -> {
                    change { backend.captainDraft.back(action.id) }
                    backend.drafts.whenWritten(Drafts.NEW) { backend.words.drop(action.id) }
                }
                ComposerAction.BeCaptain -> change { backend.captainDraft.arm(true) }
                ComposerAction.StayOrdinary -> change { backend.captainDraft.arm(false) }
                is ComposerAction.FindMentions -> mentions.find(action.query, flow.value.project?.let { MentionPlace(it.environmentId, backend.projectPath(it.environmentId, it.projectId), projectId = it.projectId) }, action.pulls)
                is ComposerAction.Attach -> mentions.attach(action, ContextDesk.NEW)
                is ComposerAction.RemoveAttachment -> backend.attachments.remove(action.id)
                is ComposerAction.RetryAttachment -> backend.attachments.retry(action.id)
                is ComposerAction.RemoveContext -> backend.contexts.remove(ContextDesk.NEW, action.id)
                is ComposerAction.ReadSkill -> desk.skill(environmentId, newFolder(), action.path, action.done)
                // Neither is offered here, as in T3: there is no reply yet, and no thread a secret could be kept for.
                is ComposerAction.ForkLatest -> action.done(false)
                is ComposerAction.KeepSecret -> action.done(SecretKept(null, "Send a first message, then add the secret"))
                // A new thread has no messages, requests or sessions yet.
                is ComposerAction.PutAttachment, is ComposerAction.ReturnFiles, is ComposerAction.KeepAnswers, is ComposerAction.EditQueued, is ComposerAction.Send, is ComposerAction.Retry, is ComposerAction.TakeBack, is ComposerAction.Discard, is ComposerAction.Answer, is ComposerAction.Redirect, ComposerAction.FreshSession, ComposerAction.KeepSession, ComposerAction.KeepHistory, ComposerAction.OpenParent -> Unit
            }
        }
    }

}

private const val MOST_TITLE = 60

/** The first of [words] as a title: an emoji at the cut goes whole or not at all. */
internal fun cutTitle(words: String): String {
    if (words.length <= MOST_TITLE) return words
    val signs = java.text.BreakIterator.getCharacterInstance().apply { setText(words) }
    return words.substring(0, if (signs.isBoundary(MOST_TITLE)) MOST_TITLE else signs.preceding(MOST_TITLE)).trimEnd()
}

/** A worktree that is there already, for a new thread. */
internal class GivenPlace(val project: ProjectRef, val path: String, val branch: String)

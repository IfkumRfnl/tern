package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.composer.ComposerHost
import dev.terncode.feature.composer.ComposerStart
import dev.terncode.feature.composer.Dictation
import dev.terncode.feature.composer.PickKind
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.NewThreadScreen
import dev.terncode.feature.composer.newthread.NewThreadSource
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.newthread.canLaunch
import dev.terncode.feature.files.Place
import dev.terncode.feature.thread.ui.TakeOff
import dev.terncode.live.Drafts
import dev.terncode.live.LiveNewThread
import dev.terncode.nav.BackEntry
import dev.terncode.nav.Destination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The new-thread destination. The draft outlives the screen: it is there again when the screen is opened anew. */
internal class NewThread(private val app: AppModel) : Feature {
    private val source: NewThreadSource = app.phone?.let { LiveNewThread(it.backend, { env -> app.stack.push(ProjectsFeature.add(env)) }, ::noProject) } ?: ComposerStart.newThread()

    private fun noProject(environmentId: String) {
        val backend = app.phone?.backend ?: return
        app.scope.launch { backend.scratch(environmentId)?.let { id -> source.dispatch(NewThreadAction.PickProject(ProjectRef(environmentId, id))) } }
    }

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        // Covered as soon as it is not the top, and while it makes way for the thread it has started.
        val active: State<Boolean> = remember(at) { derivedStateOf { app.stack.top.value == at } }
        val pickers = rememberPickers(app, Drafts.NEW)
        val view = LocalView.current
        // Not by Compose's keyboard controller, which waits for the next frame.
        val host = remember(source, context, scope, pickers, view) { NewThreadHost(app, source, context, scope, pickers) { context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0) } }
        val to = at as? Destination.NewThread
        LaunchedEffect(to) {
            val environment = to?.environmentId
            val project = to?.projectId
            if (environment != null && project != null) source.dispatch(NewThreadAction.PickProject(ProjectRef(environment, project)))
        }
        DisposableEffect(at) { onDispose { if (app.stack.staying.none { it.value == at }) (source as? LiveNewThread)?.forget() } }
        NewThreadScreen(theme, source, overlays, host, active, onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}

private class NewThreadHost(
    private val app: AppModel,
    private val source: NewThreadSource,
    private val context: Context,
    private val scope: CoroutineScope,
    private val pickers: ((PickKind) -> Unit)?,
    private val hideKeyboard: () -> Unit,
) : ComposerHost {
    override fun pick(kind: PickKind, put: (Attachment) -> Unit) {
        if (pickers != null) pickers(kind) else if (!ComposerStart.pick(kind, put)) app.overlays?.toast("${kind.name}: not built yet")
    }

    override fun canSend(): Boolean {
        if ((source as? LiveNewThread)?.armed() == true) return false
        val canLaunch = canLaunch(source.state.value)
        val isReady = canLaunch && source.settle()
        if (!isReady) app.overlays?.toast(if (canLaunch) "A file cannot be sent. Remove it or pick it again" else "Choose a project")
        return isReady
    }

    /**
     * The keyboard would go with the field, which is a moment later: now the message and the composer sink in one movement.
     * Before the field is emptied: that connects the keyboard anew, and Android would show it once more after it went.
     */
    override fun leaves() = hideKeyboard()

    /** The thread takes the place of this screen, which is gone a moment later: back from the thread is the inbox. */
    override fun sent(message: OutgoingMessage, words: Offset?) {
        TakeOff.from(message.id, words)
        val thread = source.launch(message)
        val self = app.stack.pop() ?: return
        app.stack.push(Destination.Thread(thread.environmentId, thread.threadId), inPlace = !app.panes.panes.wide)
        val next: BackEntry<Destination> = app.stack.top
        scope.launch {
            snapshotFlow { next.settled || app.stack.top !== next }.first { it }
            app.stack.gone(self)
        }
    }

    override fun openChanges(request: ApprovalRequest) = Unit

    override val dictation: Dictation? get() = app.dictation(context)

    override fun sound(model: dev.terncode.feature.composer.model.ModelKey) = source.state.value.project?.let { app.soundMessages(context, it.environmentId, Drafts.NEW, model) }

    /** T3 `NewTaskFiles`: the chosen project's folder, without a thread. */
    override val files: (() -> Unit) = {
        val project = source.state.value.project
        val folder = project?.let { app.phone?.backend?.projectPath(it.environmentId, it.projectId) }.orEmpty()
        if (project == null || folder.isEmpty()) app.overlays?.toast("Choose a project") else app.stack.push(FilesFeature.tree(Place(project.environmentId, folder, "")))
    }

    override fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
    }
}

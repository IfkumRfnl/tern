package dev.terncode.feature.composer.fake

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.newthread.MachineChoice
import dev.terncode.feature.composer.newthread.MachineIcon
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.NewThreadSource
import dev.terncode.feature.composer.newthread.NewThreadState
import dev.terncode.feature.composer.newthread.ProjectChoice
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.newthread.ThreadRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The projects and machines of the prototype; the ids are those of the inbox's made-up data. */
class FakeNewThread(scope: CoroutineScope, models: Models = FakeCatalog.models(ProviderSwitch.Free)) : NewThreadSource {
    override val composer = FakeComposerSource(
        ComposerState("new", isNew = true, run = FakeCatalog.defaults, models = models, suggest = FakeComposerSource.suggest), scope,
    )
    private val flow = MutableStateFlow(
        NewThreadState(
            projects(),
            listOf(
                MachineChoice("studio", "Studio", MachineIcon.Desktop, true, "LAN · 4 ms"),
                MachineChoice("laptop", "Travel laptop", MachineIcon.Laptop, true, "Tailnet · 38 ms"),
                MachineChoice("cloud", "Build box", MachineIcon.Cloud, true, "Tunnel · 71 ms"),
                MachineChoice("mini", "Attic server", MachineIcon.Server, false, "Offline"),
            ),
            ProjectRef("studio", "tide"),
            base = "main",
            branches = listOf("main", "release/2.4", "lane-queue"),
        ),
    )
    override val state: StateFlow<NewThreadState> get() = flow
    val launched = ArrayList<OutgoingMessage>()

    override fun dispatch(action: NewThreadAction) {
        flow.value = when (action) {
            is NewThreadAction.PickProject -> flow.value.copy(project = action.ref)
            NewThreadAction.AddProject, NewThreadAction.NoProject -> flow.value
            is NewThreadAction.SetWorktree -> flow.value.copy(worktree = action.on)
            is NewThreadAction.SetBase -> flow.value.copy(base = action.branch)
            is NewThreadAction.SetFromRemote -> flow.value.copy(fromRemote = action.on)
            is NewThreadAction.SetRepositories -> flow.value
        }
    }

    override fun launch(message: OutgoingMessage): ThreadRef {
        launched += message
        composer.dispatch(ComposerAction.SaveDraft(dev.terncode.feature.composer.model.Draft()))
        composer.change { it.copy(thread = it.thread.copy(outgoing = emptyList())) }
        return ThreadRef(flow.value.project?.environmentId ?: "studio", "new-${launched.size}")
    }

    private fun projects() = listOf(
        project("studio", "harbor", "harbor-api", "h", 0, "~/work/harbor-api"),
        project("studio", "tide", "tidepool", "t", 5, "~/work/tidepool"),
        project("cloud", "quarry", "quarry", "q", 2, "/srv/quarry"),
        project("laptop", "lumen", "lumen-web", "l", 4, "~/code/lumen-web"),
        project("laptop", "atlas", "atlas-docs", "a", 1, "~/code/atlas-docs"),
        project("mini", "kiln", "kiln-cli", "k", 3, "~/src/kiln-cli"),
    )

    private fun project(env: String, id: String, name: String, letter: String, tint: Int, path: String) =
        ProjectChoice(ProjectRef(env, id), name, letter, tint, path)
}

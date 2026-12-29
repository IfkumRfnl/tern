package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.NewThreadSource
import dev.terncode.feature.composer.newthread.NewThreadState
import dev.terncode.feature.composer.newthread.ThreadRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where a new thread starts from. This is the release and debug side: no machine, no model, and nothing is sent until
 * the sync core is wired (a later task). The bench build has its own.
 */
object ComposerStart {
    fun newThread(): NewThreadSource = EmptyNewThread

    /** Whether a picker is there. */
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun pick(kind: PickKind, put: (Attachment) -> Unit): Boolean = false
}

private object EmptyComposer : ComposerSource {
    override val state: StateFlow<ComposerState> =
        MutableStateFlow(ComposerState("new", isNew = true, run = RunSettings(ModelSelection("", "No model"), Access.Ask)))

    override fun dispatch(action: ComposerAction) = Unit
}

private object EmptyNewThread : NewThreadSource {
    override val state: StateFlow<NewThreadState> = MutableStateFlow(NewThreadState())
    override val composer: ComposerSource get() = EmptyComposer
    override fun dispatch(action: NewThreadAction) = Unit
    override fun launch(message: OutgoingMessage) = ThreadRef("", "")
}

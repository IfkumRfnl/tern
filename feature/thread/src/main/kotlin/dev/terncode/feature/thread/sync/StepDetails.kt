package dev.terncode.feature.thread.sync

import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.contentOf
import dev.terncode.feature.thread.model.logOf
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.TurnItem

/** `render_version` of the tails this module writes. */
const val TAIL_VERSION: Long = TailCodec.VERSION.toLong()

/** What an opened step shows, of the item as it is known now. */
object StepDetails {
    fun isActive(item: TurnItem) = item.status == ItemStatus.Pending || item.status == ItemStatus.Running || item.status == ItemStatus.Waiting

    /** Null: the machine has to be asked for the item. */
    fun known(item: TurnItem): StepContent? {
        if (isActive(item) && item is CommandExecutionItem) return StepContent.Output(item.output.orEmpty(), log = logOf(item))
        return contentOf(item, isActive(item), item.title.orEmpty())
    }

    /** Of the machine's own answer: what is missing there is nowhere. */
    fun answered(item: TurnItem?): StepContent = when {
        item == null -> StepContent.Failed("The machine did not answer")
        else -> known(item) ?: StepContent.Words("The machine has not kept it")
    }
}

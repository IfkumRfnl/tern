// After T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (landJump) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.JumpStep
import dev.terncode.feature.thread.model.Landed
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ViewPhase

/** The next step of a jump to a message, after each list that is shown. */
internal fun ThreadModel.jumpOn() {
    when (val step = jump.next(items, earlier, phase == ViewPhase.Live)) {
        JumpStep.Wait, JumpStep.Done -> Unit
        is JumpStep.Load -> {
            // What is read stays where it is while older pages come in above.
            follow.moved(-1f, Float.MAX_VALUE)
            send(ThreadAction.LoadThrough(step.messageId))
        }
        is JumpStep.Open -> {
            openFold(step.key)
            jumpOn()
        }
        is JumpStep.Land -> {
            follow.moved(-1f, Float.MAX_VALUE)
            landed = Landed(items.entries[step.entry].key, System.nanoTime())
            // T3 puts it a fifth of the way down (viewPosition 0.2).
            list.requestScrollToItem(items.start(step.entry), -list.layoutInfo.viewportSize.height / LAND_FROM_TOP)
            readFollow()
        }
    }
}

/** Where a message that is jumped to stands: this part of the screen's height from its top. */
private const val LAND_FROM_TOP = 5

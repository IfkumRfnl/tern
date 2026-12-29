package dev.terncode.feature.composer

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext

/** A clock that only moves when the test moves it. Runs everything at once on the test's own thread. */
@OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class VirtualTime : CoroutineDispatcher(), Delay {
    var now = 10_000L
        private set
    private val due = ArrayList<Pair<Long, () -> Unit>>()
    val scope = CoroutineScope(this + Job())

    override fun isDispatchNeeded(context: CoroutineContext) = false

    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        due += (now + timeMillis) to { with(continuation) { if (isActive) resumeUndispatched(Unit) } }
    }

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due.remove(next)
            now = next.first
            next.second()
        }
        now = end
    }
}

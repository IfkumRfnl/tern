package dev.terncode.sync

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/**
 * The one thread of an environment on which all its state is read and changed. No locks, no coroutines: a queue of tasks.
 * What a task throws is told to [problems] and ends that task only.
 */
class SyncThread(
    factory: ThreadFactory,
    private val now: () -> Long = System::currentTimeMillis,
    private val problems: SyncProblems = LoggedProblems,
    private val elapsed: () -> Long = Elapsed.millis,
) : Executor, SyncClock {
    @Volatile
    private var thread: Thread? = null

    private val queue = ScheduledThreadPoolExecutor(1) { task -> factory.newThread(task).also { thread = it } }.apply { removeOnCancelPolicy = true }

    override fun execute(task: Runnable) {
        queue.execute { run(task::run) }
    }

    /** The executor would keep it to itself. */
    private fun run(task: () -> Unit) {
        try {
            task()
        } catch (e: Throwable) {
            problems.happened("a task on the sync thread", e)
        }
    }

    override fun nowMillis(): Long = now()

    override fun elapsedMillis(): Long = elapsed()

    /** Never, once the thread has ended. */
    override fun after(delayMillis: Long, task: () -> Unit): Cancellable {
        val scheduled = try {
            queue.schedule({ run(task) }, delayMillis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            return Cancellable { }
        }
        return Cancellable { scheduled.cancel(false) }
    }

    /** For whoever must be on it. */
    fun check() = check(Thread.currentThread() === thread) { "not on the sync thread but on ${Thread.currentThread().name}" }

    /** Runs what is queued, then ends. */
    fun shutdown() {
        queue.shutdown()
    }
}

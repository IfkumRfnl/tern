package dev.terncode.feature.thread

import android.content.Context
import dev.terncode.feature.thread.fake.FakeLoad
import dev.terncode.feature.thread.fake.FakeTails
import dev.terncode.feature.thread.fake.FakeTexts
import dev.terncode.feature.thread.fake.FakeThreadSource
import dev.terncode.feature.thread.fake.FakeThreads
import dev.terncode.feature.thread.lab.FileTails
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadSource

/**
 * The bench build's threads: those of the prototype by their ids (`queue`, `flaky`, `parser`, `build`), `mib` and
 * `longest` from `:cli gen`, `every` from the goldens, and a short one for everything else.
 */
object ThreadStart {
    private val tails = HashMap<String, TailStore>()

    @Suppress("UNUSED_PARAMETER")
    fun source(context: Context, environmentId: String, threadId: String): ThreadSource = fake(context, threadId)

    /** The window is what the server sends at most. [delayMs] is how long the machine takes; a tail does not wait for it. */
    internal fun fake(context: Context, id: String, delayMs: Long = 0, window: Int = 500): FakeThreadSource {
        val app = context.applicationContext
        val kept = tails.getOrPut(id) { FakeTails(FileTails(app, id)) }
        val source = FakeThreadSource(FakeThreads.frame(id), kept, delayMs) {
            when (id) {
                "mib" -> FakeThreads.snapshot(text(app, "s1/snapshot-1mib.json"), window)
                "longest" -> FakeThreads.snapshot(text(app, "s1/longest-thread.json"), window)
                "every" -> FakeLoad(FakeThreads.golden(text(app, "thread/every-item.json")))
                else -> FakeLoad(FakeThreads.view(id))
            }
        }
        source.output("12", FakeTexts.TEST_OUTPUT)
        return source
    }

    private fun text(context: Context, path: String): String = context.assets.open(path).use { it.reader().readText() }
}

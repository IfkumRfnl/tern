package dev.terncode.testing.golden

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.StreamUnderTest
import dev.terncode.testing.WorkPagesUnderTest
import kotlinx.serialization.json.JsonObject

/** A core with the subscriptions a session opened on it. */
class Play(private val core: CoreUnderTest, private val threadId: String?) {
    private val opened = ArrayList<StreamUnderTest>()

    val stream: StreamUnderTest get() = opened.last()

    fun subscribe(): StreamUnderTest = (if (threadId == null) core.shell() else core.thread(threadId)).also { opened += it }

    fun late(value: String) = opened[opened.size - 2].receive(value)

    fun workPage(anchor: String, page: String) =
        (stream as? WorkPagesUnderTest ?: throw AssertionError("the stream does not implement WorkPagesUnderTest")).mergeWorkPage(anchor, page)

    fun snapshot() = State(stream.cursor(), Views.normalize(stream.view()).toString())

    /** Everything the suites compare: the cursor and the view in the form of the goldens. */
    data class State(val cursor: Long, val view: String) {
        /** Without the connection status: after a value that cannot be read a core may already be subscribing again. */
        fun withoutSync() = copy(view = JsonObject(RawJson.parse(view).filterKeys { it != "sync" }).toString())
    }

    companion object {
        /** Plays every step of a golden and checks where it says so. */
        fun golden(core: CoreUnderTest, golden: Golden): Play {
            val play = Play(core, golden.threadId)
            for (step in golden.steps) when (step) {
                is Step.Subscribe -> play.subscribe()
                is Step.Value -> play.stream.receive(step.raw)
                is Step.Late -> play.late(step.raw)
                is Step.History -> play.stream.mergeHistoryPage(step.page)
                is Step.Work -> play.workPage(step.anchor, step.page)
                is Step.Check -> check(play.stream, step, golden.name)
            }
            return play
        }

        fun check(stream: StreamUnderTest, step: Step.Check, where: String) {
            val view = stream.view()
            Views.firstUnsortedPath(view)?.let { throw AssertionError("$where: the keys of the view are not sorted at $it") }
            val differences = ArrayList<String>()
            if (stream.cursor() != step.cursor) differences += "cursor: expected ${step.cursor}, got ${stream.cursor()}"
            differences += Views.differences(step.view, Views.normalize(view))
            if (differences.isNotEmpty()) throw AssertionError("$where, line ${step.line}:\n  " + differences.joinToString("\n  "))
        }
    }
}

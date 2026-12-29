package dev.terncode.feature.thread.fake

import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.MachineMark
import dev.terncode.feature.thread.view.PullMark
import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.Workspace
import dev.terncode.feature.thread.view.WorkspaceTools
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.UserMessageItem
import java.time.Instant

/** The threads of the prototype that the bench build opens, and the generated large ones. */
internal object FakeThreads {
    fun frame(id: String): ThreadFrame = when (id) {
        "queue" -> ThreadFrame(
            "Rework the sync queue into lanes", "tidepool", studio,
            Workspace("lane-queue", 164, 52, 3, WorkspaceTools("pnpm dev", "localhost:5173", "2 ahead", background = 1)),
        )
        "flaky" -> ThreadFrame("Fix flaky upload test", "harbor-api", studio, Workspace("fix/upload-flake", 14, 6, 1, WorkspaceTools(git = "2 ahead")))
        "parser" -> ThreadFrame("Review the parser change", "quarry", MachineMark("Build box", 2, true), Workspace("main", tools = WorkspaceTools(git = "Up to date", pull = PullMark(88, PullPhase.Open))))
        "build" -> ThreadFrame("Tidy the build scripts", "lumen-web", MachineMark("Travel laptop", 1, true), Workspace("one-build", 61, 188, 4, WorkspaceTools(pull = PullMark(7, PullPhase.Open))))
        "mib" -> ThreadFrame("A window of one mebibyte", "quarry", MachineMark("Build box", 2, true), Workspace("main", 2190, 1203, 70))
        "longest" -> ThreadFrame("Five thousand items", "quarry", MachineMark("Build box", 2, true), Workspace("main", 9120, 4711, 310))
        "every" -> ThreadFrame("Every kind of item", "atlas-docs", MachineMark("Attic server", 3, false), Workspace("main"))
        else -> ThreadFrame("Threads without a story", "tidepool", studio, Workspace("main"))
    }

    private val studio = MachineMark("Studio", 0, true)

    fun view(id: String): FakeView = when (id) {
        "queue" -> queue()
        "flaky" -> flaky()
        "parser" -> parser()
        "build" -> build()
        else -> FakeView(listOf(Make.user("1", "Say something short."), Make.agent("2", "Something short.")))
    }

    private fun read(id: String, path: String) = Make.row(Make.item("dynamic_tool", id, "toolName" to "Read", "input" to mapOf("file_path" to path)))

    private fun search(id: String, pattern: String) = Make.row(Make.item("file_search", id, "pattern" to pattern))

    private fun queue() = FakeView(
        listOf(
            Make.user("1", FakeTexts.ASK),
            Make.think("2", "Tracing how operations leave the queue"), read("3", "sync/SyncQueue.kt"), read("4", "sync/SyncWorker.kt"), search("5", "queue.all()"),
            Make.command("6", "./gradlew :sync:bench", "output" to FakeTexts.BENCH_OUTPUT, "completedAt" to "2026-06-20T10:01:14.000Z", "exitCode" to 0),
            Make.agent("7", FakeTexts.BASELINE),
            Make.row(Make.item("telepathy", "8", "title" to "canvas.snapshot.v2")),
            Make.edit("9", "sync/LaneQueue.kt", null, "additions" to 96), Make.edit("10", "sync/SyncWorker.kt", FakeTexts.PATCH),
            Make.edit("11", "sync/QueueStore.kt", null, "additions" to 27, "deletions" to 14),
            Make.command("12", "./gradlew :sync:test", "status" to "running", "completedAt" to null),
        ),
        runs = listOf(Make.run(more = arrayOf("startedAt" to Instant.now().minusSeconds(134).toString()))),
    )

    private fun flaky() = FakeView(
        listOf(
            Make.user("1", FakeTexts.FLAKY_ASK), Make.think("2", "Looking for shared state between tests"),
            Make.command("3", "pnpm test --filter upload --repeat 20", "output" to FakeTexts.FLAKY_OUTPUT, "exitCode" to 1, "completedAt" to "2026-06-20T10:01:34.000Z"),
            read("4", "src/upload/assemble.ts"), read("5", "test/upload/multipart.test.ts"), Make.edit("6", "src/upload/assemble.ts", null, "additions" to 14, "deletions" to 6),
            Make.agent("7", FakeTexts.FLAKY_ANSWER),
        ),
    )

    private fun parser(): FakeView {
        val waiting = Make.message("q1", "Also check the error messages for nested strings")
        return FakeView(
            listOf(
                Make.user("1", "Review #88. I care about error recovery and allocation, not style."), read("2", "crates/parse/src/recover.rs"),
                search("3", "Vec::with_capacity"), Make.command("4", "cargo test -p quarry-parse", "status" to "running", "completedAt" to null),
            ),
            runs = listOf(
                Make.run(more = arrayOf("startedAt" to Instant.now().minusSeconds(63).toString())),
                Make.run("run-2", "queued", "userMessageId" to "q1", "queuePosition" to 0),
            ),
            messages = listOf(waiting),
        )
    }

    private fun build() = FakeView(
        listOf(
            Make.user("1", "We have four build scripts that do nearly the same thing. Make it one."), read("2", "scripts/build.mjs"),
            Make.command("3", "pnpm build", "output" to "✓ built in 8.71s"), Make.edit("4", "scripts/build.mjs", null, "additions" to 61, "deletions" to 24),
            Make.agent("5", "Four scripts became one. `--prod`, `--watch` and `--analyze` are flags now. Output is byte for byte the same for the production build. I opened #7."),
        ),
    )

    /** A generated snapshot of `:cli gen`: all of it, or the window that the server would send with the rest as pages. */
    fun snapshot(json: String, window: Int): FakeLoad = split(decoded(DirectDecoder.threadSnapshot(json)), window)

    /** The first value of a golden session. */
    fun golden(json: String): FakeView = decoded((DirectDecoder.threadItem(json) as ThreadStreamItem.Snapshot).snapshot)

    private fun decoded(s: ThreadSnapshot): FakeView {
        restore(s.projection)
        return FakeView(s.projection.visibleTurnItems, s.projection.runs, s.projection.runtimeRequests, s.projection.messages)
    }

    /** The server leaves out of an item what its message says; the core puts it back. */
    private fun restore(p: ThreadProjection) {
        val texts = p.messages.associate { it.id to it.text }
        for (row in p.visibleTurnItems) when (val item = row.item) {
            is UserMessageItem -> if (item.textOmitted) item.text = texts[item.messageId].orEmpty()
            is AssistantMessageItem -> if (item.textOmitted) item.text = texts[item.messageId].orEmpty()
            else -> Unit
        }
    }

    private fun split(v: FakeView, window: Int): FakeLoad {
        val calm = v.copy(runs = emptyList())
        if (v.rows.size <= window) return FakeLoad(calm)
        val pages = ArrayList<List<TimelineRow>>()
        var end = v.rows.size - window
        while (end > 0) {
            val start = maxOf(0, end - PAGE)
            pages += v.rows.subList(start, end)
            end = start
        }
        return FakeLoad(calm.copy(rows = v.rows.takeLast(window), earlier = Earlier(more = true)), pages)
    }

    private const val PAGE = 100
}

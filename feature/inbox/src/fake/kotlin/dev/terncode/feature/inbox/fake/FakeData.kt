package dev.terncode.feature.inbox.fake

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.SnoozePreset
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.sortKey
import java.time.ZoneId

/** The invented data of design/prototype/src/data.js, so the screens can be laid side by side. */
internal class FakeData(private val now: Long) {
    val environments = listOf(
        InboxEnvironment("studio", "Studio", MachineKind.Desktop, 0, MachineLink(LinkStatus.Online, "LAN", 4)),
        InboxEnvironment("laptop", "Travel laptop", MachineKind.Laptop, 1, MachineLink(LinkStatus.Online, "Tailnet", 38)),
        InboxEnvironment("cloud", "Build box", MachineKind.Cloud, 2, MachineLink(LinkStatus.Online, "Tunnel", 71)),
        InboxEnvironment("mini", "Attic server", MachineKind.Server, 3, MachineLink(LinkStatus.Offline, seen = "yesterday")),
    )
    private val harbor = RowProject("studio", "harbor", "harbor-api", "h", 0)
    private val tide = RowProject("studio", "tide", "tidepool", "t", 5)
    private val quarry = RowProject("cloud", "quarry", "quarry", "q", 2)
    private val lumen = RowProject("laptop", "lumen", "lumen-web", "l", 4)
    private val atlas = RowProject("laptop", "atlas", "atlas-docs", "a", 1)
    private val kiln = RowProject("mini", "kiln", "kiln-cli", "k", 3)
    val projects = listOf(harbor, tide, quarry, lumen, atlas, kiln)

    /** The rows of the prototype, then made-up settled and recent ones up to [count]. */
    fun rows(count: Int): List<InboxRow> {
        val base = needs() + working() + recent() + shelves()
        return if (count <= base.size) pick(base, count) else base + more(count - base.size)
    }

    /** Ten rows still show every kind. */
    private fun pick(all: List<InboxRow>, count: Int): List<InboxRow> =
        all.groupBy { it.bucket }.values.let { groups ->
            (0 until all.size).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }.take(count)
        }

    private fun needs() = listOf(
        row(
            "flaky", "Fix flaky upload test", harbor, Bucket.NeedsYou, 20 * SEC, RowLine(LineKind.Code, "pnpm test --filter upload"),
            unread = true, request = RowRequest("r-flaky", RequestKind.Command, "pnpm test --filter upload"),
        ),
        row(
            "retry", "Add retry to the sync job", tide, Bucket.NeedsYou, 2 * MIN,
            RowLine(LineKind.Question, "Should the old endpoint keep working?"),
            RowMarks(ProviderMark.Codex), request = RowRequest("r-retry", RequestKind.Question),
        ),
        row(
            "hooks", "Rename the billing webhooks", harbor, Bucket.NeedsYou, 11 * MIN, RowLine(LineKind.Edits, "", 3, 48, 12),
            request = RowRequest("r-hooks", RequestKind.Files),
        ),
    )

    private fun working() = listOf(
        row("queue", "Rework the sync queue into lanes", tide, Bucket.Working, 134 * SEC, plain("Editing SyncWorker.kt")),
        row(
            "parser", "Review the parser change", quarry, Bucket.Working, 63 * SEC, RowLine(LineKind.Code, "cargo test -p quarry-parse"),
            RowMarks(ProviderMark.Codex, RowPull(88, PullState.Open, "Recover inside nested strings")),
        ),
        row("onboard", "Write the onboarding copy", atlas, Bucket.Working, 21 * SEC, plain("Thinking")),
    )

    private fun recent() = listOf(
        row("build", "Tidy the build scripts", lumen, Bucket.Recent, 5 * HOUR, plain("Done. 4 scripts became 1"), pull(7, PullState.Open), unread = true),
        row("deps", "Update dependency pins", harbor, Bucket.Recent, 26 * HOUR, RowLine(LineKind.Failed, "Not delivered. Open to retry")),
        row(
            "colors", "Chart colours that work for everyone", lumen, Bucket.Recent, 2 * DAY,
            plain("Picked 6 hues, checked 3 kinds of colour vision"), RowMarks(ProviderMark.Gemini, RowPull(5, PullState.Merged)),
        ),
        row(
            "cold", "Trim cold start on the worker", quarry, Bucket.Recent, 3 * DAY, plain("412 ms to 170 ms"),
            RowMarks(ProviderMark.Codex, RowPull(81, PullState.Merged)),
        ),
        row("i18n", "Move strings out of the settings screen", lumen, Bucket.Recent, 4 * DAY, plain("Done. 63 strings"), pull(4, PullState.Open)),
        row("gloss", "Glossary links in the API guide", atlas, Bucket.Recent, 6 * DAY, plain("Done")),
        row("kilnargs", "Argument parsing for kiln bake", kiln, Bucket.Recent, 8 * DAY, plain("Attic server is offline"), RowMarks(ProviderMark.Local)),
    )

    private fun shelves(): List<InboxRow> {
        val titles = listOf(
            "Fix time zone in the weekly report", "Add a health check route", "Explain the lexer tables", "Dark mode for the status page",
            "Speed up image thumbnails", "Shrink the Docker image", "Document the retry rules", "Remove the old feature flags",
        )
        val homes = listOf(harbor, harbor, quarry, lumen, harbor, quarry, atlas, lumen)
        val marks = listOf(ProviderMark.Claude, ProviderMark.Claude, ProviderMark.Codex, ProviderMark.Gemini)
        val words = listOf("Merged", "Done", "Answered", "Merged")
        val until = SnoozePreset.Tomorrow.at(now, ZoneId.systemDefault())
        val cdn = row("cdn", "Compare CDN cache headers", lumen, Bucket.Snoozed, 3 * DAY, plain(""), snoozedUntil = until)
        return listOf(cdn) + titles.mapIndexed { i, title ->
            val pull = if (i % 4 == 0) RowPull(60 - i, PullState.Merged) else null
            row("s$i", title, homes[i], Bucket.Settled, (9 + i * 3) * DAY, plain(words[i % 4]), RowMarks(marks[i % 4], pull))
        }
    }

    /** Titles of different lengths, pull requests, unread marks: like a list that has been used for months. */
    private fun more(count: Int): List<InboxRow> = List(count) { i ->
        val bucket = if (i % 10 < 8) Bucket.Recent else Bucket.Settled
        val pull = if (i % 3 == 0) RowPull(100 + i, PullState.entries[i / 3 % 4]) else null
        row(
            "x$i", "${VERBS[i % VERBS.size]} ${THINGS[i / 3 % THINGS.size]} ${PLACES[i / 7 % PLACES.size]}", projects[i % 5], bucket,
            (9 + i) * DAY / 3, if (i % 11 == 0) RowLine(LineKind.Failed, "Not delivered. Open to retry") else plain(RESULTS[i % RESULTS.size]),
            RowMarks(ProviderMark.entries[i % 4], pull, "tern/branch-$i"), unread = i % 17 == 0,
        )
    }

    private fun plain(text: String) = RowLine(LineKind.Plain, text)

    private fun pull(n: Int, state: PullState) = RowMarks(ProviderMark.Claude, RowPull(n, state))

    @Suppress("LongParameterList")
    private fun row(
        id: String,
        title: String,
        project: RowProject,
        bucket: Bucket,
        age: Long,
        line: RowLine,
        marks: RowMarks = RowMarks(ProviderMark.Claude),
        unread: Boolean = false,
        request: RowRequest? = null,
        snoozedUntil: Long = 0,
    ): InboxRow {
        val at = now - age
        val time = RowTime(at, if (bucket == Bucket.Working) at else 0, snoozedUntil)
        val place = RowPlace(bucket, sortKey(bucket, time), unread = unread)
        return InboxRow(ThreadKey(project.environmentId, id), project, title, place, time, line, marks, request)
    }

    companion object {
        const val SEC = 1000L
        const val MIN = 60 * SEC
        const val HOUR = 60 * MIN
        const val DAY = 24 * HOUR

        private val VERBS = listOf(
            "Fix", "Rework", "Explain", "Measure", "Tidy", "Add tests for", "Review", "Speed up", "Document", "Remove", "Split",
            "Investigate why we still keep", "Rename",
        )
        private val THINGS = listOf(
            "the upload queue", "session expiry", "the parser", "cache headers", "the settings screen", "error recovery", "the build",
            "image thumbnails", "the retry rules", "pagination", "the webhook topics", "cold start",
        )
        private val PLACES = listOf("on the worker", "in the API guide", "for tablets", "before the release", "after the migration", "in CI", "on slow networks")
        private val RESULTS = listOf(
            "Done", "Done. 4 files changed", "Waiting for a review", "Answered", "412 ms to 170 ms", "Merged",
            "Picked 6 hues, checked 3 kinds of colour vision", "Stopped by you",
        )
    }
}

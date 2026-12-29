// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.test.ts. Left out: the cases of
// opens, picks, pull request links and message search, which are not ported.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.search.MatchHint
import dev.terncode.feature.inbox.search.Query
import dev.terncode.feature.inbox.search.SearchRange
import dev.terncode.feature.inbox.search.SubjectPull
import dev.terncode.feature.inbox.search.TermFields
import dev.terncode.feature.inbox.search.ThreadQuery
import dev.terncode.feature.inbox.search.ThreadSubject
import dev.terncode.feature.inbox.search.foldSearchQuery
import dev.terncode.feature.inbox.search.rankItems
import dev.terncode.feature.inbox.search.scoreThread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val DAY = 24L * 60 * 60 * 1000
private const val NOW = 1_792_713_600_000L

private fun thread(
    title: String,
    activityAt: Long = NOW - 30 * DAY,
    branch: String? = null,
    project: String? = null,
    environment: String? = null,
    pulls: List<SubjectPull> = emptyList(),
    id: String = "",
    issue: String? = null,
) = ThreadSubject(id, title, branch, project, environment, pulls, issue, activityAt)

private fun rank(query: String, vararg threads: ThreadSubject): List<String> {
    val q = ThreadQuery(foldSearchQuery(query))
    return rankItems(threads.toList()) { t, typos -> scoreThread(q, t, NOW, typos) }.map { it.title }
}

private fun titles(query: String, vararg titles: String) = rank(query, *titles.map { thread(it) }.toTypedArray())

private fun score(query: String, t: ThreadSubject) = scoreThread(ThreadQuery(foldSearchQuery(query)), t, NOW, false)

private fun found(query: String, t: ThreadSubject) = score(query, t) != null

private fun ranges(title: String, query: String) = score(query, thread(title))?.ranges?.map { it.start to it.end }

class SearchRankingTest {
    @Test
    fun `the thread linked to the pull request or issue that is asked for comes first`() {
        val mentions = thread("Follow up on 412", NOW)
        val linked = thread("Tidy the parser", NOW - 90 * DAY, pulls = listOf(SubjectPull(412, "Parser")))
        assertEquals(listOf("Tidy the parser", "Follow up on 412"), rank("#412", mentions, linked))
        assertEquals("Tidy the parser", rank("eng-7", thread("About eng-7", NOW), thread("Tidy the parser", issue = "ENG-7"))[0])
        assertEquals(MatchHint("Issue", "ENG-7", listOf(SearchRange(0, 5))), score("eng-7", thread("Tidy", issue = "ENG-7"))!!.hint())
    }

    @Test
    fun `whole words over prefixes over newer mid-word matches`() {
        assertEquals(
            listOf("Share auth across worktrees", "Authentication cleanup", "Fix oauth redirect"),
            rank("auth", thread("Fix oauth redirect", NOW), thread("Authentication cleanup"), thread("Share auth across worktrees")),
        )
        assertEquals(
            listOf("Auth across worktrees to share", "Share authentication cleanup"),
            rank("share auth", thread("Share authentication cleanup", NOW), thread("Auth across worktrees to share", NOW - 90 * DAY)),
        )
        assertEquals(listOf("Polish UIs", "Parse ui tokens"), rank("ui", thread("Parse ui tokens", NOW - 200 * DAY), thread("Polish UIs", NOW)))
        assertEquals(listOf("Android build", "Fix auth and sync"), rank("and", thread("Fix auth and sync", NOW - 200 * DAY), thread("Android build", NOW)))
    }

    @Test
    fun `camelCase, kebab, path and digit boundaries start words`() {
        assertEquals(listOf(9 to 15), ranges("useThreadSearch hook", "search"))
        assertEquals(listOf(12 to 16), ranges("fix/sidebar-perf", "perf"))
        assertEquals(listOf(15 to 17), ranges("Upgrade to pnpm12", "12"))
        assertEquals(listOf(8 to 11), ranges("Fix JSONSchema parsing", "sch"))
        assertEquals(listOf(8 to 11), ranges("Fix HTTPServer crash", "ser"))
        assertEquals(listOf(12 to 15), ranges("Rename index.ts", ".ts"))
        assertTrue(score("githuba", thread("GitHubActions setup"))!!.quality < 1)
        assertEquals(listOf("Rename index.ts", "Fix parser.tsx"), titles(".ts", "Fix parser.tsx", "Rename index.ts"))
        assertNull(score("ci", thread("Decision log")))
        assertNull(score("ताब", thread("किताब सूची")))
    }

    @Test
    fun `recent activity decides between equal matches`() {
        assertEquals(
            listOf("Goldbug processes", "Goldbug epilogue"),
            rank("goldbug", thread("Goldbug epilogue", NOW - 20 * DAY), thread("Goldbug processes", NOW - DAY)),
        )
    }

    @Test
    fun `a branch pasted with the worktree prefix`() {
        val t = thread("Cmd+K search", branch = "t3/cmdk-search-v2")
        assertTrue(found("t3/cmdk-search-v2", t))
        assertTrue(found("t3/cmdk", t))
    }

    @Test
    fun `a title holding the words beats the branch prefix and the project name`() {
        assertEquals(
            "T3 Connect Tunnel Lifecycle Review",
            rank(
                "t3 connect",
                thread("Diagnose Connect provisioning failures", NOW, "t3/diagnose-connect", "t3code"),
                thread("T3 Connect Tunnel Lifecycle Review", project = "t3code"),
            )[0],
        )
        assertEquals(
            "T3 Code vs Gemini Token Volume",
            rank("t3code", thread("Fix sidebar lag", NOW, "t3code/sidebar", "t3code"), thread("T3 Code vs Gemini Token Volume", project = "slophouse"))[0],
        )
    }

    @Test
    fun `pull request numbers, branches and projects, every token somewhere`() {
        val t = thread(
            "Trim model lists", branch = "t3/trim-mcp-models", project = "t3code",
            pulls = listOf(SubjectPull(22889, "Smaller MCP payloads")),
        )
        for (q in listOf("#22889", "22889", "trim mcp", "payloads t3code", "models trim")) assertTrue(found(q, t), q)
        assertNull(score("trim lakebed", t))
    }

    @Test
    fun `one typo, only when nothing matches exactly`() {
        assertEquals(listOf("Hosting alternatives to Railway"), titles("railwya", "Hosting alternatives to Railway", "Trim MCP model lists"))
        assertEquals(listOf("Trim MCP model lists"), titles("trim mpc", "Hosting alternatives to Railway", "Trim MCP model lists"))
        assertEquals(listOf("Restore drag handles"), titles("drga", "Restore drag handles", "Organize indicators"))
        assertEquals(emptyList<String>(), rank("22889", thread("Stats", pulls = listOf(SubjectPull(22189)))))
        assertEquals(listOf("t3code perf audit"), titles("t3coed", "t3code perf audit", "Other"))
        assertEquals(listOf("Fix oauth2 redirect"), titles("oath2", "Fix oauth2 redirect"))
        assertEquals(listOf("De-risk idle tunnel cleanup", "Typesafe App Builder"), titles("ilde", "Typesafe App Builder", "De-risk idle tunnel cleanup"))
        assertEquals(emptyList<String>(), titles("ing", "Nightly build fix"))
        assertEquals(listOf("Server restart"), titles("srv", "Server restart", "Other"))
        assertEquals(listOf("Fix sidebar lag"), titles("sidb", "Fix sidebar lag"))
        assertEquals(emptyList<String>(), titles("cron", "Config cleanup"))
        assertEquals(listOf("Fix Sidebar Lag"), titles("fix the sidebar", "Fix Sidebar Lag"))
        assertEquals(emptyList<String>(), titles("the", "Fix sidebar lag"))
        assertEquals(listOf("Don’t merge yet"), titles("don't", "Don’t merge yet"))
        assertEquals(listOf("GitHub API usage"), titles("githbu", "GitHub API usage", "Other"))
        assertEquals(listOf("Fix macOS window"), titles("macso", "Fix macOS window", "Other"))
        assertEquals(listOf("Fix Cmd+Enter"), titles("cmd enter", "Fix Cmd+Enter", "Open links external"))
    }

    @Test
    fun `queries that fold to empty words`() {
        assertEquals(listOf("Fix sidebar lag"), titles("# fix", "Fix sidebar lag"))
        assertEquals(emptyList<String>(), titles("#", "Fix sidebar lag"))
        assertEquals(emptyList<String>(), titles("´´´", "Fix sidebar lag"))
    }

    @Test
    fun `words that only meet across unrelated fields are a coincidence`() {
        val scattered = thread(
            "eMudhra certificate update request",
            pulls = listOf(SubjectPull(22645, "fix model picker"), SubjectPull(22649, "CI speedups")),
        )
        assertNull(score("fix ci", scattered))
        val lakebed = thread("Weekly notes", project = "lakebed", pulls = listOf(SubjectPull(243, "perf: faster cold starts")))
        assertEquals(MatchHint("PR", "#243 perf: faster cold starts", listOf(SearchRange(5, 9))), score("lakebed perf", lakebed)?.hint())
    }

    @Test
    fun `which field matched when the title does not`() {
        val t = thread("Trim model lists", branch = "t3/cleanup-payloads", pulls = listOf(SubjectPull(22889, "Smaller MCP payloads")))
        for (q in listOf("#22889", "pr 22889", "pr22889", "pull request #22889")) {
            assertEquals(MatchHint("PR", "#22889 Smaller MCP payloads", listOf(SearchRange(0, 6))), score(q, t)?.hint(), q)
        }
        assertEquals(MatchHint("Branch", "cleanup-payloads", listOf(SearchRange(0, 7))), score("cleanup", t)?.hint())
        assertNull(score("trim", t)?.hint())
        val flat = thread("Add search", branch = "t3-abcd1234")
        assertNull(score("t3", flat))
        assertNull(score("t3 connect", flat))
        assertNotNull(score("abcd1234", flat))
        for (q in listOf("t3-abcd", "t3-abcd1234 connect", "connect t3-abcd1234")) {
            assertTrue(found(q, thread("Add search", branch = "t3-abcd1234", project = "connect")), q)
        }
    }

    @Test
    fun `letters and numbers typed together`() {
        val all = arrayOf("Upgrade to pnpm 12", "GPT-5 eval", "iOS 26 support", "Other")
        assertEquals(listOf("Upgrade to pnpm 12"), titles("pnpm12", *all))
        assertEquals(listOf("GPT-5 eval"), titles("gpt5", *all))
        assertEquals(listOf("iOS 26 support"), titles("ios26", *all))
        assertEquals(emptyList<String>(), titles("pnpm13", *all))
    }

    @Test
    fun `whole words typed together, but not scattered letters`() {
        val all = arrayOf("VS Code extension settings", "Fix UI bug in sidebar", "I plan to open source all of lakebed in the next few weeks")
        assertEquals(listOf("VS Code extension settings"), titles("vscode", *all))
        assertEquals(listOf("Fix UI bug in sidebar"), titles("fixuibug", *all))
        assertEquals(emptyList<String>(), titles("lint", *all))
        assertEquals(emptyList<String>(), titles("inth", "Show skill names in thread overview"))
        assertEquals(emptyList<String>(), titles("tos", "Move Client State to Server"))
        assertEquals(listOf("T3 Code vs Gemini"), titles("t3co", "T3 Code vs Gemini"))
        assertEquals(listOf("Café menu"), titles("café", "Café menu"))
        assertEquals(listOf("Migrate to Go modules"), titles("gomod", "Migrate to Go modules"))
        assertEquals(0.6, score("vscode", thread("Fixvscode and VS Code"))!!.quality)
        assertTrue("VS Code remote support" in rank("vscode", thread("VS Code remote support"), thread("Old work", NOW - 400 * DAY, "vscode")))
        assertEquals(listOf("Feature: Fix sidebar lag"), titles("fixsid", "Feature: Fix sidebar lag"))
        assertEquals(listOf(0 to 3, 4 to 7), ranges("Fix sidebar lag", "fixsid"))
        assertEquals(emptyList<String>(), titles("fsl", "Fix sidebar lag"))
    }

    @Test
    fun `double quotes ask for whole words together`() {
        val all = arrayOf("Fix sidebar lag", "Sidebar scroll lag", "Fix sidebar lagging", "Lag in the sidebar")
        assertEquals(4, titles("sidebar lag", *all).size)
        assertEquals(listOf("Fix sidebar lag"), titles("\"sidebar lag\"", *all))
        assertEquals(listOf("Fix sidebar lag"), titles("“Sidebar  Lag”", *all))
        assertEquals(emptyList<String>(), titles("\"sidebra lag\"", *all))
        assertEquals(emptyList<String>(), titles("\"fix the sidebar\"", *all))
        assertEquals(4, titles("\"sidebar lag", *all).size)
        assertEquals(listOf("Fix sidebar  lag"), titles("\"sidebar lag\"", "Fix sidebar  lag"))
        val quotes = "\"".repeat(34)
        assertEquals("a${quotes}x", foldSearchQuery("a${quotes}x"))
        assertNull(score("\"#\"", thread("Fix \"\" handling")))
        val t = thread("Trim model lists", branch = "t3/cleanup-payloads", pulls = listOf(SubjectPull(22889, "Smaller MCP payloads")))
        assertEquals(MatchHint("PR", "#22889 Smaller MCP payloads", listOf(SearchRange(15, 27))), score("\"mcp payloads\"", t)?.hint())
        assertNull(score("\"payloads mcp\"", t))
        for (q in listOf("\"t3/cleanup-payloads\"", "\"#22889\"", "\"pr 22889\"")) assertTrue(found(q, t), q)
    }

    @Test
    fun `emoji, Chinese and Japanese`() {
        assertEquals(listOf("🚀 Launch checklist"), titles("🚀", "🚀 Launch checklist", "Launch notes"))
        assertTrue(found("搜索", thread("实现全文搜索")))
        assertTrue(found("検索", thread("新しい検索機能")))
    }

    @Test
    fun `nothing rather than an unrelated thread`() {
        val all = arrayOf(
            "Projectless threads without Git", "Concern about connection setup", "Simplify worktree thread creation", "Start a new conversation",
            "Setting up the sentinel", "I plan to open source all of lakebed in the next few weeks", "Design notes", "Link pull request to thread",
        )
        for (q in listOf("posthog", "cron", "stripe", "gpu", "fxsb", "lint", "deno")) assertEquals(emptyList<String>(), titles(q, *all), q)
    }

    @Test
    fun `pieces of the id and machine names`() {
        val t = thread("Trim model lists", environment = "BeeBox", id = "thread-5fe6f59c-4976")
        assertTrue(found("5fe6f59c", t))
        assertTrue(found("beebox", t))
        assertNull(score("github.com", t))
    }

    @Test
    fun `keywords count less than names`() {
        val pulls = TermFields("Pull requests", listOf("pr", "review"))
        assertNotNull(pulls.score(Query("pr"), false))
        assertNull(pulls.score(Query("re"), false)?.takeIf { it.ranges.isEmpty() })
        assertTrue(pulls.score(Query("review"), false)!!.groupQuality <= 0.65)
        assertTrue(pulls.score(Query("pull"), false)!!.ranges.isNotEmpty())
        assertNull(pulls.score(Query("revi x"), false))
    }
}

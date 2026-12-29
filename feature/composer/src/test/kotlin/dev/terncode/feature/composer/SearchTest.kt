// The cases of T3 Code packages/client-runtime/src/{modelSearch,composerModelMentions}.test.ts and
// packages/shared/src/{searchRanking,composerTrigger}.test.ts at 58a4e59.
package dev.terncode.feature.composer

import dev.terncode.feature.composer.search.MatchBases
import dev.terncode.feature.composer.search.SearchableModel
import dev.terncode.feature.composer.search.Trigger
import dev.terncode.feature.composer.search.TriggerKind
import dev.terncode.feature.composer.search.fileLink
import dev.terncode.feature.composer.search.modelMention
import dev.terncode.feature.composer.search.rankModelMentions
import dev.terncode.feature.composer.search.rankModels
import dev.terncode.feature.composer.search.scoreMatch
import dev.terncode.feature.composer.search.scoreModel
import dev.terncode.feature.composer.search.scoreSubsequence
import dev.terncode.feature.composer.search.triggerAt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RankingTest {
    @Test fun `a word start beats the middle of a word`() {
        val bases = MatchBases(0, 10, 20, 30, markers = "-")
        assertTrue(scoreMatch("gh-fix-ci", "fix", bases)!! < scoreMatch("highfixci", "fix", bases)!!)
    }

    @Test fun `subsequences, also of characters outside the basic plane`() {
        assertTrue(scoreSubsequence("ghfixci", "gfc")!! < scoreSubsequence("github-fix-ci", "gfc")!!)
        assertNull(scoreSubsequence("😀🤨.md", "🔨"))
        assertEquals(9, scoreSubsequence("😀🔨.md", "🔨"))
        assertEquals(0, scoreSubsequence("😀🔨", "😀🔨"))
        assertEquals(3, scoreSubsequence("🔨.md", "🔨"))
    }

    @Test fun `exact tokens before fuzzier ones`() {
        val m = SearchableModel("Claude Opus 4.7", "opencode", "opencode", subProvider = "GitHub Copilot")
        assertTrue(scoreModel(m, "copilot opus")!! < scoreModel(m, "coplt op")!!)
    }

    @Test fun `a star does not beat the exact name`() {
        val star = SearchableModel("Claude Opus 4.7", "claudeAgent", "Claude", favorite = true)
        assertTrue(scoreModel(SearchableModel("Opus 4.7", "cursor", "Cursor"), "opus 4.7")!! < scoreModel(star, "opus 4.7")!!)
    }

    private fun group(driver: String, provider: String, vararg names: String) = names.map { SearchableModel(it, driver, provider) }
    private fun kimi(name: String) = SearchableModel(name, "opencode", "OpenCode", subProvider = "Moonshot")
    private val catalog = group(
        "claudeAgent", "Claude", "Claude Opus 5.5", "Claude Sonnet 5.5", "Claude Fable 5.1", "Claude Fable 5", "Claude Opus 5",
        "Claude Opus 4.8", "Claude Opus 4.7", "Claude Opus 4.6", "Claude Opus 4.5", "Claude Sonnet 5", "Claude Sonnet 4.6",
        "Claude Haiku 5.5", "Claude Haiku 4.5",
    ) + group(
        "codex", "Codex", "GPT-6.1 Sol", "GPT-6 Astra", "GPT-6 Luna", "GPT-6 Sol", "GPT-5.6 Sol", "GPT-5.6 Terra", "GPT-5.6 Luna", "GPT-5.5",
    ) + group("grok", "Grok", "Grok 4.7", "Grok 4.6", "Grok 4.5") + group(
        "antigravity", "Antigravity", "Gemini 3.8 Flash (High)", "Gemini 3.8 Flash (Medium)", "Gemini 3.1 Pro (High)",
    ) + listOf(
        kimi("Kimi K3"), kimi("Kimi K2.5"), kimi("Kimi K2"),
        SearchableModel("DeepSeek V4.1 Flash 1017", "opencode", "OpenCode", "opencode-go/deepseek-v4.1-flash", subProvider = "OpenCode Go"),
    )

    private fun search(q: String, models: List<SearchableModel> = catalog) = rankModels(models, q) { it }.map { it.name }

    @Test fun `a version narrows a family and keeps newest first`() {
        assertEquals(listOf("Claude Opus 4.8", "Claude Opus 4.7", "Claude Opus 4.6", "Claude Opus 4.5"), search("opus 4"))
        assertEquals(listOf("Claude Opus 5.5", "Claude Opus 5", "Claude Opus 4.5"), search("opus 5"))
        assertEquals(listOf("Claude Opus 5.5"), search("opus 5."))
    }

    @Test fun `the exact name first`() {
        assertEquals(listOf("GPT-6 Sol", "GPT-6.1 Sol"), search("gpt-6 sol").take(2))
        assertEquals(listOf("Claude Opus 5", "Claude Opus 5.5"), search("claude opus 5").take(2))
        assertEquals("Grok 4.6", search("Grok 4.6").first())
    }

    @Test fun `providers and ids are found`() {
        assertEquals(listOf("Kimi K3", "Kimi K2.5", "Kimi K2"), search("moonshot"))
        assertEquals(listOf("DeepSeek V4.1 Flash 1017"), search("opencode-go/deepseek-v4.1-flash"))
        assertEquals(listOf("DeepSeek V4.1 Flash 1017"), search("deepseek-v4.1-flash"))
    }

    @Test fun `a star comes before newer ones of the family`() {
        val starred = catalog.map { if (it.name == "Claude Opus 4.5") SearchableModel(it.name, it.driver, it.provider, favorite = true) else it }
        assertEquals(listOf("Claude Opus 4.5", "Claude Opus 5.5", "Claude Opus 5"), search("opus", starred).take(3))
    }

    @Test fun `nothing typed leaves the order alone`() = assertEquals(catalog.map { it.name }, search("  "))
}

class ModelMentionTest {
    private val models = mapOf(
        "traex:gpt" to SearchableModel("GPT-6.1", "codex", "Traex"),
        "opencode:traex-gpt" to SearchableModel("GPT-6.1", "opencode", "OpenCode", subProvider = "Traex"),
        "opencode:opus" to SearchableModel("Claude Opus 5.5", "opencode", "OpenCode", subProvider = "Anthropic"),
        "claude:opus" to SearchableModel("Claude Opus 5.5", "claudeAgent", "Claude"),
    ).toList()

    private fun rank(q: String) = rankModelMentions(models, q) { it.second }.map { it.first }

    @Test fun `marks alone offer nothing`() = listOf("", "-", "---", ":/-/:").forEach { assertEquals(emptyList<String>(), rank(it), it) }

    @Test fun `a model under every provider that serves it`() {
        assertEquals(listOf("opencode:traex-gpt", "traex:gpt"), rank("gpt").sorted())
        assertEquals(listOf("opencode:traex-gpt", "traex:gpt"), rank("gpt-6.1").sorted())
    }

    @Test fun `words joined with a colon, slash or hyphen`() {
        assertEquals(listOf("opencode:traex-gpt"), rank("opencode:traex"))
        assertEquals(listOf("opencode:traex-gpt"), rank("opencode/gpt"))
        assertEquals(listOf("opencode:traex-gpt"), rank("opencode-gpt"))
    }

    @Test fun `the middle of a word is no match`() =
        listOf("src", "g", "agent", "pus").forEach { assertEquals(emptyList<String>(), rank(it), it) }

    @Test fun `what the agent reads`() = assertEquals("model:opencode/anthropic/opus", modelMention("opencode", "anthropic/opus"))
}

class TriggerTest {
    private fun end(text: String) = triggerAt(text, text.length)

    @Test fun `after any kind of space`() {
        for (space in listOf("\u3000", "\u00a0")) {
            val prefix = "日本語$space"
            for ((token, kind) in listOf("@src" to TriggerKind.Path, "#123" to TriggerKind.PullRequest, "\$review" to TriggerKind.Skill, "/model" to TriggerKind.Slash)) {
                val text = prefix + token
                assertEquals(Trigger(kind, token.drop(1), prefix.length, text.length), end(text))
            }
        }
    }

    @Test fun `paths are not commands`() {
        for ((text, cursor) in listOf(
            "Run /tmp/build.sh" to 17, "/etc/hosts" to 10, "Use /etc/hosts now" to 7, "cmd /foo\\bar" to 12, "/Windows\\System32" to 17,
        )) assertNull(triggerAt(text, cursor), text)
    }

    @Test fun `commands`() {
        assertEquals(Trigger(TriggerKind.Slash, "model", 0, 6), end("/model"))
        assertEquals(Trigger(TriggerKind.Slash, "MODEL", 9, 15), end("Question\n/MODEL"))
        assertEquals(Trigger(TriggerKind.Slash, "", 4, 5), end("Use /"))
        assertEquals(Trigger(TriggerKind.Slash, "review", 4, 11), end("Use /review"))
        for (text in listOf("/Model opus", "Use/review", "https://example.com/review", "Use /review ")) assertNull(end(text), text)
    }

    @Test fun `pull requests`() {
        for ((prefix, query, suffix) in listOf(
            Triple("", "", ""), Triple("Compare ", "8737", ""), Triple("Compare (", "", ")"), Triple("Compare(", "fix-name", ")"),
            Triple("((", "fix_name", "))"), Triple("[", "8737", "]"), Triple("{", "8737", "}"), Triple("【", "修正", "】"),
        )) {
            val text = "$prefix#$query"
            assertEquals(Trigger(TriggerKind.PullRequest, query, prefix.length, text.length), triggerAt(text + suffix, text.length), text)
        }
        for (text in listOf("# Heading", "issue#123", "https://example.com/#123", "(#123)", "[issue#123", "[#_fix", "]#123")) assertNull(end(text), text)
        assertEquals(TriggerKind.Path, end("Use @src/(#1")?.kind)
        assertEquals(TriggerKind.Skill, end("Use \$review(#1")?.kind)
    }

    @Test fun `skills but not money`() {
        for (mark in listOf("$", "€", "𑿝")) {
            val text = "Use ${mark}review"
            assertEquals(Trigger(TriggerKind.Skill, "review", 4, text.length), end(text))
        }
        for (text in listOf("budget \$9.99", "only \$.99", "about €20", "raise \$10k", "\$1,000", "£2e6", "raise \$10k.")) assertNull(end(text), text)
        for (text in listOf("$", "\$1password", "\$2fa")) assertEquals(TriggerKind.Skill, end(text)?.kind, text)
    }

    @Test fun `the cursor decides`() {
        assertEquals(Trigger(TriggerKind.Path, "sr", 0, 3), triggerAt("@src rest", 3))
        assertNull(triggerAt("@src rest", 5))
        assertNull(triggerAt("", 0))
        assertEquals("src", triggerAt("@src", 99)?.query)
    }
}

class FileLinkTest {
    @Test fun `as T3 writes them`() {
        assertEquals("[reports:final.md](./reports:final.md)", fileLink("reports:final.md"))
        assertEquals("[file:notes.md](./file:notes.md)", fileLink("file:notes.md"))
        assertEquals("[My File (draft).md](docs/My%20File%20%28draft%29.md)", fileLink("docs/My File (draft).md"))
        assertEquals("[index.ts](C:%5Crepo%5Csrc%5Cindex.ts)", fileLink("C:\\repo\\src\\index.ts"))
        assertEquals("[package.json](@scope/package.json)", fileLink("@scope/package.json"))
        assertEquals("[R\\&copy;.md](./docs/R%26copy;.md)", fileLink("docs/R&copy;.md"))
        assertEquals("[\\_\\_init\\_\\_.py](pkg/__init__.py)", fileLink("pkg/__init__.py"))
        assertEquals("[考試.pdf](%E7%B7%9A%E6%80%A7/%E8%80%83%E8%A9%A6.pdf)", fileLink("線性/考試.pdf"))
        assertEquals("[&#91;TODO&#93;.md](notes/%5BTODO%5D.md)", fileLink("notes/[TODO].md"))
    }

    @Test fun `a name no parser would take for a file`() = assertEquals("[Makefile](./Makefile)", fileLink("Makefile"))
}

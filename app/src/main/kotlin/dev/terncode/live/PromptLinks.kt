// Ported from T3 Code at 2fe9f932 (MIT, see NOTICE): packages/shared/src/promptLinks.ts (sanitizeLinkedPrompt,
// parsePromptLinkRepository, parsePromptLinkPullRequest, parseNewThreadLink and its English errors),
// packages/client-runtime/src/promptLinks.ts (findPromptLinkProjects, resolvePromptLinkModelSelection),
// packages/shared/src/model.ts (resolveSelectableModel, without its table of old slugs) and the notice of
// apps/mobile/src/features/prompt-links/prompt-link-model.ts (promptLinkNotice). Repositories and pull requests of every
// built-in host as T3 reads them at 678a906e (packages/shared/src/promptLinks.ts readRepository, readPullRequest; PromptForges).
package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.feature.composer.model.trimMessageText
import java.net.URLDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal data class LinkedPrompt(val text: String, val hidden: Int)

/** What a `new?…` link asks for. [pull]: a pull request link, whose prompt may be missing; then there is no model. */
internal data class NewThreadLink(val prompt: LinkedPrompt?, val repository: LinkRepository?, val pull: Int?, val provider: String?, val model: String?)

/** [exact]: the model asked for is the one chosen; false when the instance's default stands in. */
internal data class LinkedModel(val instanceId: String, val model: String, val exact: Boolean)

internal object PromptLinks {
    const val MOST = 8_000
    private val OWNER = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")
    private val NAME = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val REPO_SHORT = Regex("^([^/\\s:]+)/([^/\\s]+)$")
    private val PR_SHORT = Regex("^([^/\\s#:]+)/([^/\\s#]+)(?:/|#)(\\d+)$")
    private val ALIASES = mapOf("claude" to "claudeagent")

    /** T3 `sanitizeLinkedPrompt`: what a model would read and a person would not see goes, and is counted. A joiner stays between emoji. */
    fun sanitize(raw: String): LinkedPrompt {
        val (plain, hidden) = Arrivals.visible(raw)
        val points = plain.codePoints().toArray()
        var dropped = 0
        val out = StringBuilder()
        points.forEachIndexed { i, c ->
            if (c != ZWJ) out.appendCodePoint(c) else if (isEmojiPart(points.getOrNull(i - 1)) && isEmojiPart(points.getOrNull(i + 1))) out.appendCodePoint(c) else dropped++
        }
        return LinkedPrompt(trimMessageText(out.toString()), hidden + dropped)
    }

    /** T3 `buildNewThreadLink` with the prompt alone; null when it is too long or nothing of it is left (UserMessageCopyButton). */
    fun build(prompt: String): String? {
        if (prompt.length > MOST || sanitize(prompt).text.isEmpty()) return null
        return "https://app.t3.codes/new?prompt=" + java.net.URLEncoder.encode(prompt, "UTF-8")
    }

    private fun isEmojiPart(c: Int?) = c != null && (c in 0x1F000..0x1FAFF || c in 0x2190..0x2BFF || c == 0xFE0F)

    /** T3 `shortFormRepositoryUrl`: `owner/name` is on GitHub. */
    private fun shortForm(owner: String, name: String): String? {
        val trimmed = name.replace(Regex("\\.git$", RegexOption.IGNORE_CASE), "")
        if (!OWNER.matches(owner) || !NAME.matches(trimmed) || trimmed.all { it == '.' }) return null
        return "https://${LinkRepository.GITHUB}/$owner/$trimmed"
    }

    /** T3 `readRepository` (shared/promptLinks.ts): the short form, or a URL of any built-in host. */
    fun repository(value: String): LinkRepository? {
        val t = value.trim()
        val url = REPO_SHORT.find(t)?.let { shortForm(it.groupValues[1], it.groupValues[2]) ?: return null } ?: t
        return PromptForges.repository(url)
    }

    /** T3 `readPullRequest`. */
    fun pullRequest(value: String): Pair<LinkRepository, Int>? {
        val t = value.trim()
        val short = PR_SHORT.find(t) ?: return PromptForges.pullRequest(t)
        val url = shortForm(short.groupValues[1], short.groupValues[2]) ?: return null
        return PromptForges.pullRequest("$url/pull/${short.groupValues[3]}")
    }

    /** T3 `parseNewThreadLink`; the error is in T3's words. [query]: the raw query of the link, without `?`. */
    fun parse(query: String): Result<NewThreadLink> {
        val params = params(query)
        val raw = params["prompt"]
        if (raw != null && raw.length > MOST) return fail("This prompt is longer than 8,000 characters, so T3 Code did not open it.")
        val sanitized = raw?.let(::sanitize)
        if (sanitized != null && sanitized.text.isEmpty() && sanitized.hidden > 0) return fail("This prompt had only hidden characters, so it may be malicious. T3 Code did not open it.")
        val prompt = sanitized?.takeIf { it.text.isNotEmpty() }
        params["pr"]?.let { pr ->
            val (repository, number) = pullRequest(pr) ?: return fail("This link names a pull request T3 Code cannot read.")
            return Result.success(NewThreadLink(prompt, repository, number, null, null))
        }
        if (prompt == null) return fail("This link has no prompt.")
        val repo = params["repo"]
        val repository = repo?.let(::repository)
        if (repo != null && repository == null) return fail("This link names a repository T3 Code cannot read.")
        return Result.success(NewThreadLink(prompt, repository, null, params["provider"]?.trim()?.ifEmpty { null }?.lowercase(), params["model"]?.trim()?.ifEmpty { null }))
    }

    private fun fail(words: String): Result<NewThreadLink> = Result.failure(IllegalArgumentException(words))

    /** As `URLSearchParams.get`: the first value of each name, `+` read as a space. */
    private fun params(query: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (part in query.removePrefix("?").split('&')) {
            if (part.isEmpty()) continue
            val name = decode(part.substringBefore('='))
            if (name !in out) out[name] = decode(if ('=' in part) part.substringAfter('=') else "")
        }
        return out
    }

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** T3 `findPromptLinkProjects`: projects whose repository is the link's, in the order given. A fork matches its origin. */
    fun projects(projects: List<Pair<String, RepositoryIdentity?>>, repository: LinkRepository): List<String> {
        val keys = PromptForges.keys(repository)
        return projects.filter { (_, identity) -> identity != null && PromptForges.key(identity.origin?.canonicalKey ?: identity.canonicalKey) in keys }.map { it.first }
    }

    /** T3 `resolvePromptLinkModelSelection` over the machine's providers as it sends them. Null: the user's default applies. */
    fun model(providers: List<JsonElement>, provider: String, model: String?): LinkedModel? {
        val driver = ALIASES[provider] ?: provider
        val usable = providers.filter { it.text("driver")?.lowercase() == driver && it.flag("enabled") == true && it.text("availability") != "unavailable" }
        val candidates = usable.filter { it.text("status") == "ready" } + usable.filter { it.text("status") == "warning" }
        val fallback = candidates.firstOrNull() ?: return null
        if (model != null) {
            for (c in candidates) selectable(c.list("models"), model)?.let { return LinkedModel(c.text("instanceId").orEmpty(), it, true) }
        }
        val models = fallback.list("models")
        val slug = (models.firstOrNull { it.flag("isDefault") == true } ?: models.firstOrNull())?.text("slug") ?: return null
        return LinkedModel(fallback.text("instanceId").orEmpty(), slug, model == null)
    }

    private fun selectable(models: List<JsonElement>, value: String): String? {
        val t = value.trim().ifEmpty { return null }
        models.firstOrNull { it.text("slug") == t }?.let { return it.text("slug") }
        models.firstOrNull { it.text("name")?.lowercase() == t.lowercase() }?.let { return it.text("slug") }
        return models.firstOrNull { m -> m.list("aliases").any { (it as? JsonPrimitive)?.content?.lowercase() == t.lowercase() } }?.text("slug")
    }

    /** T3 `promptLinkNotice`. */
    fun notice(hidden: Int, modelUnavailable: Boolean = false, pullUnavailable: Int? = null): String = listOfNotNull(
        if (hidden > 0) "This prompt had hidden characters, it may be malicious. They were removed. Read it before you send." else "This prompt came from a link. Read it before you send.",
        "The requested model is not available, so your default is used.".takeIf { modelUnavailable },
        pullUnavailable?.let { "Pull request #$it could not be loaded, so this task starts from your default branch." },
    ).joinToString("\n\n")

    private const val ZWJ = 0x200D
}

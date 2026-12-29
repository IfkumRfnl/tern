// Keys and passwords kept out of the chat are ported from T3 Code packages/client-runtime/src/secretRequest.ts
// (PASTED_KEY_SHAPES, detectPastedSecret, detectPastedSecrets, pastedSecretsInEdit, pastedSecretNameProblem,
// uniquePastedSecretName, pastedSecretReference, pastedSecretReferenceFiles) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.composer.field

/** A key found in a paste. Never saved, never logged. */
class PastedKey(val name: String, val value: String) {
    override fun toString() = "PastedKey($name)"
}

/** What one paste brought: [start] until [end] of the new text, and [rest], which stays once the keys are out. */
class KeyPaste(val start: Int, val end: Int, val keys: List<PastedKey>, val rest: String) {
    override fun toString() = "KeyPaste(${keys.size})"
}

object PastedKeys {
    private enum class Body { Mixed, Letters, Any }

    /** The first group is the documented prefix, the second, if any, the part made by chance. */
    private class Shape(val name: String, pattern: String, val body: Body = Body.Mixed) {
        val pattern = Regex("^$pattern$")
    }

    // Whole words of documented prefixes and lengths only: a wrong guess would interrupt an ordinary paste.
    private val SHAPES = listOf(
        Shape("OPENROUTER_API_KEY", "(sk-or-v1-)[0-9a-f]{64}", Body.Any),
        Shape("ANTHROPIC_API_KEY", "(sk-ant-(?:api03|admin01)-)([A-Za-z0-9_-]{93})AA"),
        Shape("CLAUDE_CODE_OAUTH_TOKEN", "(sk-ant-oat01-)[A-Za-z0-9_-]{80,120}"),
        Shape("OPENAI_API_KEY", "(sk-(?:proj|svcacct|admin)-)(?:[A-Za-z0-9_-]{74}|[A-Za-z0-9_-]{58})T3BlbkFJ(?:[A-Za-z0-9_-]{74}|[A-Za-z0-9_-]{58})"),
        Shape("OPENAI_API_KEY", "(sk-)[A-Za-z0-9]{20}T3BlbkFJ[A-Za-z0-9]{20}"),
        Shape("GITHUB_TOKEN", "(gh[pousr]_)[A-Za-z0-9]{36}"),
        Shape("GITHUB_TOKEN", "(github_pat_)[A-Za-z0-9]{22}_[A-Za-z0-9]{59}"),
        Shape("GOOGLE_API_KEY", "(AIza)[0-9A-Za-z_-]{35}"),
        Shape("GROQ_API_KEY", "(gsk_)[A-Za-z0-9]{52}"),
        Shape("XAI_API_KEY", "(xai-)[A-Za-z0-9]{80}"),
        Shape("HF_TOKEN", "(hf_)[A-Za-z]{34}", Body.Letters),
        Shape("PERPLEXITY_API_KEY", "(pplx-)[A-Za-z0-9]{48}"),
        Shape("REPLICATE_API_TOKEN", "(r8_)[A-Za-z0-9]{37}"),
        Shape("STRIPE_SECRET_KEY", "((?:sk|rk)_(?:live|test)_)[A-Za-z0-9]{24,247}"),
        Shape("NPM_TOKEN", "(npm_)[A-Za-z0-9]{36}"),
        Shape("LINEAR_API_KEY", "(lin_api_)[A-Za-z0-9]{40}"),
        Shape("SENDGRID_API_KEY", "(SG\\.)[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43}"),
        Shape("SLACK_TOKEN", "(xox[bp]-)\\d{6,}-\\d{6,}(?:-\\d{6,})?-[A-Za-z0-9]{24,64}", Body.Any),
    )

    // Build tools give variables with these prefixes to every browser: their owner publishes the value already.
    private val PUBLIC = listOf("NEXT_PUBLIC_", "NUXT_PUBLIC_", "EXPO_PUBLIC_", "PUBLIC_", "VITE_", "REACT_APP_", "VUE_APP_", "GATSBY_", "STORYBOOK_")
    private val ASSIGNED = Regex("^(?:export[ \\t]+)?([A-Za-z_][A-Za-z0-9_]{0,63})[ \\t]*=[ \\t]*([\"']?)([^\\s\"'#]+)\\2(?:[ \\t]*#.*)?$")
    private val NAME = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
    private val TWO_CAPITALS = Regex("[A-Z]{2}")
    private const val MOST_LINE = 512

    /** The shortest known key is longer, so typing never pays for the search. */
    const val LEAST = 20

    private fun byChance(body: String, kind: Body) = when (kind) {
        Body.Any -> true
        else -> body.any { it in 'a'..'z' } && TWO_CAPITALS.containsMatchIn(body) && (kind == Body.Letters || body.any { it in '0'..'9' })
    }

    private fun nameOf(value: String): String? {
        for (shape in SHAPES) {
            val m = shape.pattern.matchEntire(value) ?: continue
            val body = m.groupValues.getOrNull(2)?.ifEmpty { null } ?: value.substring(m.groupValues[1].length)
            return if (byChance(body, shape.body)) shape.name else null
        }
        return null
    }

    /** The key, when [text] is one of a known shape and nothing else, also as `NAME=value`. */
    fun of(text: String): PastedKey? {
        val line = text.trim()
        if (line.isEmpty() || line.length > MOST_LINE) return null
        val assigned = ASSIGNED.matchEntire(line)
        val name = assigned?.groupValues?.get(1)
        if (name != null && PUBLIC.any { name.uppercase(java.util.Locale.ROOT).startsWith(it) }) return null
        val value = assigned?.groupValues?.get(3) ?: line
        val guessed = nameOf(value) ?: return null
        return PastedKey(name ?: guessed, value)
    }

    /** Whether a key stands anywhere in [text]. */
    fun isIn(text: String): Boolean = text.length >= LEAST && (text.lineSequence().any { of(it) != null } || text.split(WHITE).any { of(it) != null })

    /** The keys that one edit put into [now], or null. */
    fun inEdit(before: String, now: String): KeyPaste? {
        if (now.length < LEAST) return null
        var from = 0
        while (from < before.length && from < now.length && before[from] == now[from]) from++
        var tail = 0
        while (tail < before.length - from && tail < now.length - from && before[before.length - 1 - tail] == now[now.length - 1 - tail]) tail++
        if (now.length - tail - from < LEAST) return null
        // Keys are whole words: one that shares letters with what stood beside it must not lose them.
        fun word(i: Int) = i in now.indices && !now[i].isWhitespace()
        var start = from
        var end = now.length - tail
        if (word(start)) while (word(start - 1)) start--
        if (word(end - 1)) while (word(end)) end++
        val keys = ArrayList<PastedKey>()
        val rest = StringBuilder()
        var at = start
        while (at < end) {
            val stop = now.indexOf('\n', at).let { if (it < 0 || it >= end) end else it + 1 }
            val line = now.substring(at, stop)
            val key = of(line)
            if (key != null) keys += key else rest.append(line)
            at = stop
        }
        return if (keys.isEmpty()) null else KeyPaste(start, end, keys, if (rest.isBlank()) "" else rest.toString())
    }

    enum class NameProblem(val words: String) {
        Invalid("Use letters, digits and underscores, starting with a letter or underscore."),
        Taken("This message already has a key with that name."),
    }

    /** A name works as a variable of the shell, and is no key itself. */
    fun problem(name: String, taken: Collection<String>): NameProblem? =
        if (!NAME.matches(name) || of(name) != null) NameProblem.Invalid else if (name in taken) NameProblem.Taken else null

    fun unique(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        return generateSequence(2) { it + 1 }.map { "_$it" }.map { name.take(64 - it.length) + it }.first { it !in taken }
    }

    /** What the message carries in place of a key: its file is all that the agent needs. */
    fun reference(name: String, file: String) = "$name (saved in `$file`; read it inside commands and never print it)"

    private val WHITE = Regex("\\s+")
    internal const val REFERENCE_END = "never print it)"
    internal val REFERENCE = Regex("\\b([A-Za-z_][A-Za-z0-9_]{0,63}) \\(saved in `([^`\\r\\n]+[\\\\/]secrets[\\\\/]files[\\\\/][0-9a-f]{32})`; read it inside commands and never print it\\)")

    /** The names of the keys that [text] refers to. */
    fun names(text: CharSequence): List<String> = if (!text.contains(REFERENCE_END)) emptyList() else REFERENCE.findAll(text).map { it.groupValues[1] }.toList()
}

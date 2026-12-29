// Ported from T3 Code packages/client-runtime/src/providerUpdateRequiredModels.ts (formatProviderUpdateRequiredNotice),
// packages/client-runtime/src/listFormat.ts and packages/shared/src/semver.ts (parseSemver, compareSemverVersions) at
// 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.sync

import androidx.compose.runtime.Immutable
import java.math.BigInteger
import java.util.Locale

/** A model the provider has that needs a newer version of it. */
@Immutable
data class NeedsUpdate(val slug: String, val name: String, val minVersion: String)

/** What a provider says about models it cannot run until it is updated, and how far its own update reaches. */
@Immutable
data class UpdateRequired(val driver: String, val models: List<NeedsUpdate>, val latestVersion: String? = null, val updateCommand: String? = null) {
    /** T3's words for the models that match [query], or null when none needs an update. */
    fun notice(query: String = ""): String? {
        val q = query.trim().lowercase(Locale.ROOT)
        val found = models.filter { q.isEmpty() || q in it.name.lowercase(Locale.ROOT) || q in it.slug.lowercase(Locale.ROOT) }
        if (found.isEmpty()) return null
        val min = found.map { it.minVersion }.reduce { a, b -> if (Semver.compare(b, a) > 0) b else a }
        val provider = if (driver == "claudeAgent") "Claude Code" else ServerCatalog.KINDS[driver] ?: driver
        val version = withV(min)
        val names = conjunction(found.map { it.name })
        val codex = driver == "codex"
        val latest = latestVersion?.takeIf { Semver.parse(it) != null && Semver.parse(min) != null && Semver.compare(it, min) < 0 }
        return when {
            latest != null && driver == "claudeAgent" && updateCommand == BREW_STABLE ->
                "Using $names requires $provider $version or newer, but the claude-code Homebrew cask only has ${withV(latest)}. Switch to the claude-code@latest cask: $BREW_LATEST"
            latest != null && codex ->
                "Using $names requires the Codex CLI $version or newer, but the newest this install can update to is ${withV(latest)}. Install the Codex CLI another way or wait for a newer release."
            latest != null ->
                "Using $names requires $provider $version or newer, but the newest this install can update to is ${withV(latest)}. Install $provider another way or wait for a newer release."
            codex -> "Update the Codex CLI to $version or newer to use $names."
            else -> "Update $provider to $version or newer to use $names."
        }
    }

    private companion object {
        const val BREW_STABLE = "brew upgrade --cask claude-code"
        const val BREW_LATEST = "brew uninstall --cask claude-code && brew install --cask claude-code@latest"

        fun withV(v: String) = if (v.startsWith("v")) v else "v$v"

        /** "A, B, and C", as Intl.ListFormat says it in English. */
        fun conjunction(items: List<String>): String = when (items.size) {
            0 -> ""
            1 -> items[0]
            2 -> "${items[0]} and ${items[1]}"
            else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
        }
    }
}

/** T3's semver: three numbers, missing ones are 0, a leading v and build metadata are ignored. */
internal object Semver {
    class Parsed(val parts: List<Long>, val pre: List<String>)

    private val NUMBER = Regex("^\\d+$")

    fun parse(value: String): Parsed? {
        val noBuild = value.trim().split("+", limit = 2)[0]
        val main = noBuild.substringBefore('-')
        val pre = noBuild.substringAfter('-', "")
        val segments = main.split('.').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        while (segments.isNotEmpty() && segments.size < 3) segments += "0"
        if (segments.isNotEmpty()) segments[0] = segments[0].removePrefix("v")
        if (segments.size != 3 || segments.any { !NUMBER.matches(it) }) return null
        return Parsed(segments.map { it.toBigInteger().min(BigInteger.valueOf(Long.MAX_VALUE)).toLong() }, pre.split('.').map { it.trim() }.filter { it.isNotEmpty() })
    }

    fun compare(left: String, right: String): Int {
        val a = parse(left)
        val b = parse(right)
        if (a == null || b == null) return left.compareTo(right).coerceIn(-1, 1)
        for (i in 0..2) if (a.parts[i] != b.parts[i]) return a.parts[i].compareTo(b.parts[i])
        if (a.pre.isEmpty() && b.pre.isEmpty()) return 0
        if (a.pre.isEmpty()) return 1
        if (b.pre.isEmpty()) return -1
        for (i in 0 until maxOf(a.pre.size, b.pre.size)) {
            val l = a.pre.getOrNull(i) ?: return -1
            val r = b.pre.getOrNull(i) ?: return 1
            val c = identifier(l, r)
            if (c != 0) return c
        }
        return 0
    }

    private fun identifier(l: String, r: String): Int {
        val ln = NUMBER.matches(l)
        val rn = NUMBER.matches(r)
        return when {
            ln && rn -> BigInteger(l).compareTo(BigInteger(r))
            ln -> -1
            rn -> 1
            else -> l.compareTo(r).coerceIn(-1, 1)
        }
    }
}

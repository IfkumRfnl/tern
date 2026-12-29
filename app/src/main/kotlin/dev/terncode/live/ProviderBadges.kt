// Ported from T3 Code packages/client-runtime/src/state/providerInstanceDisplay.ts (shouldShowInstanceBadge,
// resolveProviderInstanceInitials, normalizeProviderAccentColor) at 7069244d3 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ProviderBadge
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonElement

/** The initials that tell two accounts of one kind of agent apart. Read once per catalog, not per row. One thread. */
internal class ProviderBadges(private val catalog: () -> ServerCatalog?) {
    private var of: ServerCatalog? = null
    private var badges: Map<String, ProviderBadge> = emptyMap()

    fun badge(instanceId: String): ProviderBadge? {
        val now = catalog() ?: return null
        if (now !== of) {
            of = now
            badges = all(now.whole)
        }
        return badges[instanceId]
    }

    private class Entry(val id: String, val driver: String, val agent: String?, val enabled: Boolean, val name: String, val accent: Int?)

    companion object {
        fun all(config: JsonElement): Map<String, ProviderBadge> {
            val entries = config.list("providers").mapNotNull { p ->
                val id = p.text("instanceId") ?: return@mapNotNull null
                val driver = p.text("driver") ?: return@mapNotNull null
                val agent = if (driver != REGISTRY) null else config.at("settings", "providerInstances", id, "config").takeIf { it.text("source") != "local" }.text("agentId")
                Entry(id, driver, agent, p.flag("enabled"), nameOf(id, driver, p.text("displayName")?.trim()), accent(p.text("accentColor")))
            }
            return entries.mapNotNull { e ->
                val alike = entries.filter { isAlike(e, it) }
                if (e.accent == null && alike.size < 2) null else e.id to ProviderBadge(initials(e, alike), e.accent)
            }.toMap()
        }

        private const val REGISTRY = "acpRegistry"

        private fun isAlike(e: Entry, other: Entry) = other.driver == e.driver && (!e.enabled || other.enabled) && (e.driver != REGISTRY || other.agent == e.agent)

        private fun nameOf(id: String, driver: String, said: String?): String {
            val kind = ServerCatalog.nameOfKind(driver) ?: humanized(driver)
            return if (!said.isNullOrEmpty() && said != kind) said else if (id != driver) humanized(id).ifEmpty { kind } else kind
        }

        private fun humanized(slug: String) = slug.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("[_-]+"), " ").trim().split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

        private fun accent(said: String?): Int? = said?.trim()?.takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }?.let { (0xFF000000 or it.drop(1).toLong(16)).toInt() }

        /** Those with the same initials drop the words they all begin with: "Work · Ann" and "Work · Bob" are AN and BO. */
        private fun initials(entry: Entry, alike: List<Entry>): String {
            val own = alike.associateWith { initials(words(it.name)) }
            val taken = own.values.toHashSet()
            for (e in alike) {
                val group = alike.filter { own[it] == own[e] }
                val pick = (if (group.size > 1) apart(e, group).firstOrNull { it.isNotEmpty() && it !in taken } else null) ?: own.getValue(e)
                taken += pick
                if (e === entry) return pick
            }
            return initials(words(entry.name))
        }

        private fun apart(e: Entry, group: List<Entry>): List<String> {
            val all = group.map { g -> words(g.name).map { it.lowercase(Locale.ROOT) } }
            var shared = 0
            while (shared < all[0].size && all.all { it.getOrNull(shared) == all[0][shared] }) shared++
            val words = words(e.name)
            val rest = words.drop(shared)
            if (shared == 0 || rest.isEmpty()) return emptyList()
            return listOf(initials(rest), first(words[0]) + first(rest[0]), first(words[shared - 1]) + first(rest[0]))
        }

        private fun words(name: String): List<String> {
            fun split(text: String) = text.split(Regex("\\s+")).map { it.trim('\'', '’') }.filter { it.isNotEmpty() }
            val all = split(Normalizer.normalize(name, Normalizer.Form.NFC).replace(Regex("[\\p{P}&&[^'’]]+"), " "))
            return if (all.size == 1) split(all[0].replace(Regex("(\\p{Ll})(\\p{Lu})"), "$1 $2")) else all
        }

        private fun initials(words: List<String>): String = if (words.size == 1) glyphs(words[0], 2).uppercase(Locale.ROOT) else words.take(2).joinToString("") { first(it) }

        private fun first(word: String) = glyphs(word, 1).uppercase(Locale.ROOT)

        /** The first [count] letters as a reader sees them: a flag or a joined emoji is one. */
        private fun glyphs(word: String, count: Int): String {
            val at = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(word) }
            return word.substring(0, at.next(count).let { if (it == BreakIterator.DONE) word.length else it })
        }
    }
}

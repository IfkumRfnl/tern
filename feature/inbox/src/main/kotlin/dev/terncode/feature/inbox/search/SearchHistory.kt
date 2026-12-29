// Ported from T3 Code packages/client-runtime/src/searchQueryHistory.ts (rememberSearchQuery, readSearchQueryHistory) at
// 2fe9f932 (MIT, see NOTICE), as apps/mobile/src/features/home/useThreadSearchHistory.ts uses it.
package dev.terncode.feature.inbox.search

/** The last searches of this phone, the newest first. Pure. */
object SearchHistory {
    /** T3 `rememberSearchQuery`: [value] trimmed goes first, once; a blank one changes nothing. */
    fun remember(history: List<String>, value: String): List<String> {
        val query = value.trim()
        return if (query.isEmpty()) history else (listOf(query) + history.filter { it != query }).take(KEPT)
    }

    /** T3 `readSearchQueryHistory`: what was saved, trimmed, without blanks and repeats. */
    fun read(saved: List<String?>): List<String> = saved.mapNotNull { it?.trim()?.ifEmpty { null } }.distinct().take(KEPT)

    const val KEPT = 10
}

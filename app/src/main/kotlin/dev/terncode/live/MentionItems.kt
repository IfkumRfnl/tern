// Ported from T3 Code packages/client-runtime/src/composerThreadItems.ts (matchComposerProjectItems,
// matchComposerEnvironmentItems) and packages/shared/src/composerPullRequestMatches.ts (composerPullRequestsFromLinks) at
// 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.inbox.search.foldSearchQuery
import dev.terncode.feature.projects.Project
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonElement

/** What an `@` word offers besides threads and files, and the thread's own pull requests for a `#` word. */
internal object MentionItems {
    private const val MOST_PROJECTS = 5

    /** The machine's projects whose title or own folder holds the word; never archived ones. A bare `@` offers none. */
    fun projects(projects: List<Project>, environmentId: String, query: String): List<Suggestion.Project> {
        val q = foldSearchQuery(query)
        if (q.isEmpty()) return emptyList()
        // The project's own folder: its parents are shared with every other project. The one that is called so is first.
        val named = projects.filter { it.environmentId == environmentId && !it.archived }.map { Triple(it, foldSearchQuery(it.title), foldSearchQuery(baseName(it.folder))) }
        val (exact, rest) = named.filter { (_, title, folder) -> q in title || q in folder }.partition { (_, title, folder) -> title == q || folder == q }
        return (exact + rest).map { it.first }.take(MOST_PROJECTS).map { Suggestion.Project(it.title, it.folder) }
    }

    /** The other machines whose name holds the word; never the composer's own. A bare `@` offers none. */
    fun machines(machines: List<Pair<String, String>>, environmentId: String, query: String): List<Suggestion.Machine> {
        val q = nfc(query.trim().lowercase(Locale.ROOT))
        if (q.isEmpty()) return emptyList()
        return machines.filter { (id, name) -> id != environmentId && q in nfc(name.lowercase(Locale.ROOT)) }.map { (id, name) -> Suggestion.Machine(id, name) }
    }

    /** A thread's pull requests that it knows the title of; none the user put aside from a stack. */
    fun linked(links: JsonElement?): List<Suggestion.Pull> = links.items.filter { it.text("source") != "stack-dismissed" && it.at("snapshot") != null && it.int("number") > 0 }.map { l ->
        val s = l.at("snapshot")
        Suggestion.Pull(
            l.int("number"), s.words("title"), l.words("url"), s.words("headBranch"), s.words("baseBranch"), s.words("state"), s.flag("isDraft"),
            l.words("host"), l.words("repository"), s.text("updatedAt") ?: l.words("linkedAt"),
        )
    }

    private fun baseName(path: String): String = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
}

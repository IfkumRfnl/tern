// What T3 Code's review offers around a diff at 2fe9f932 (MIT, see NOTICE): hide test files and viewed files
// (apps/mobile/src/features/pull-requests/usePullRequestFileFilter.ts, ReviewSheet.tsx), the changed files to jump to
// (PullRequestFiles.tsx, ReviewSheet.tsx), the empty states when all are hidden.
package dev.terncode.feature.review

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.diff.FileKinds
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile

/** Which files of a patch are shown, and how long lines go. [keep] and [keepWrap] hear of each choice, to remember it. Main thread. */
@Stable
class FileFilter(
    hideTests: Boolean = false,
    hideViewed: Boolean = false,
    private val keep: (tests: Boolean, viewed: Boolean) -> Unit = { _, _ -> },
    wrap: Boolean = false,
    private val keepWrap: (Boolean) -> Unit = {},
) {
    var hideTests by mutableStateOf(hideTests)
        private set
    var hideViewed by mutableStateOf(hideViewed)
        private set

    /** T3's "Word wrap" (`codeWordBreak`, off at first): long lines go on under themselves instead of sideways. */
    var wrap by mutableStateOf(wrap)
        private set

    /** T3's "Repository" pick: only the files of one repository of a turn; null, all of them. */
    var only by mutableStateOf<RepositoryGroup?>(null)

    /** Files marked while the screen is open stay, so marking one never pulls it out from under you. */
    private val markedHere = mutableStateMapOf<String, Boolean>()

    fun hideTests(on: Boolean) {
        hideTests = on
        keep(on, hideViewed)
    }

    fun hideViewed(on: Boolean) {
        hideViewed = on
        keep(hideTests, on)
    }

    fun wrap(on: Boolean) {
        wrap = on
        keepWrap(on)
    }

    fun marked(path: String) {
        markedHere[path] = true
    }

    /** By their place in [patch]. [isRead]: null where files are not marked. */
    fun hidden(patch: Patch, isRead: (PatchFile) -> Boolean?): Set<Int> = patch.files.indices.filterTo(HashSet()) { i ->
        val f = patch.files[i]
        hideTests && FileKinds.isTest(f.path) || hideViewed && isRead(f) == true && markedHere[f.path] != true || only?.holds(f.path) == false
    }

    /** Why nothing shows: only tests changed, or every file was viewed. */
    fun emptyWords(patch: Patch, isRead: (PatchFile) -> Boolean?): Pair<String, String> {
        val tests = hideTests && patch.files.all { FileKinds.isTest(it.path) }
        return if (tests) "Only test files changed" to "Test files are hidden from this review." else "All files are hidden" to "Viewed files are hidden from this review."
    }
}

/**
 * A folder of a turn's patch (T3 `ReviewRepositoryGroup`): a repository in it at [folder], or the thread's own files ([folder]
 * empty), which are those in none of [others].
 */
@Immutable
data class RepositoryGroup(val name: String, val folder: String, val others: List<String> = emptyList()) {
    fun holds(path: String): Boolean =
        if (folder.isEmpty()) others.none { path.startsWith("$it/") } else path.startsWith("$folder/")
}

/** A file to bring to the top of the list; taken once it is there. */
@Stable
class PatchJump {
    var file by mutableStateOf<Int?>(null)
}

/** The changed files, found by a part of their path; the one picked is brought up, unhidden when it was hidden. */
fun Overlays.changedFiles(patch: Patch, hidden: Set<Int>, isRead: (PatchFile) -> Boolean?, jump: PatchJump) {
    val choices = patch.files.mapIndexed { i, f ->
        val about = listOfNotNull(
            "+${f.added} −${f.removed}",
            f.path.substringBeforeLast('/', "").ifEmpty { "Repository root" },
            if (isRead(f) == true) "Viewed" else null,
            if (i in hidden) "Hidden" else null,
        ).joinToString(" · ")
        Choice(i, f.path.substringAfterLast('/'), about, if (isRead(f) == true) Icons.Check else Icons.File)
    }
    choose("Changed files", choices, find = true, empty = "No file has that name") { jump.file = it }
}

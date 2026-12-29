// The whole of a changed file for the unchanged lines around its hunks, as T3 Code reads it: ported from
// apps/web/src/lib/diffFileContents.ts (createPullRequestDiffFileContentsLoader) and packages/contracts/src/pullRequest.ts
// (PullRequestDiffFileContentsInput) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.diff.FileChange
import dev.terncode.diff.FileText
import dev.terncode.diff.PatchFile
import dev.terncode.feature.review.FileReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put

/** `changeType` as T3's diff names a file's change. */
internal fun changeTypeOf(file: PatchFile): String = when (file.change) {
    FileChange.Modified -> "change"
    FileChange.Added -> "new"
    FileChange.Deleted -> "deleted"
    FileChange.Renamed, FileChange.Copied -> if (file.hunks.isEmpty()) "rename-pure" else "rename-changed"
}

/**
 * Both sides of [file] at the pull request's head (`pullRequests.diffFileContents`); null when the host gives none, or the
 * file has changed since its lines were read, and the user is told why.
 */
internal suspend fun PullModel.contents(file: PatchFile): FileText? {
    val newPath = file.newPath ?: file.oldPath ?: return null
    val answer = ask("pullRequests.diffFileContents") {
        put("changeType", changeTypeOf(file))
        put("oldPath", file.oldPath ?: newPath)
        put("newPath", newPath)
    }
    val json = answer.value ?: return null.also { tell(said(answer, calls.name) ?: "The file could not be read") }
    val text = withContext(Dispatchers.Default) { FileText.of(json.words("oldContents"), json.words("newContents")).takeIf { it.fits(file) } }
    if (text == null) tell("This file changed since the diff was loaded. Refresh the diff to expand it.")
    return text
}

/** For the changes' view: the gaps of a file open into its lines. */
internal fun PullModel.reader(): FileReader = { file -> contents(file) }

// Opening a pull request at the comment or section a link names follows T3 Code
// apps/mobile/src/features/pull-requests/PullRequestRouteScreen.tsx (usePullRequestActivityRows targetKey, followLink) at
// 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.terncode.design.page.here
import dev.terncode.feature.review.PatchJump

/** The key of the page's item that [anchor] names: a conversation that holds the comment, else the comment; null while it is not there. */
internal fun anchoredKey(anchor: String, a: Activity): String? {
    val resolved = PullAnchors.review(anchor, a.comments, a.talks)
    a.talks.firstOrNull { t -> t.comments.any { PullAnchors.matches(resolved, it.url) } }?.let { return "t" + it.id }
    return a.comments.firstOrNull { PullAnchors.matches(resolved, it.url) }?.let { "c" + it.id }
}

/** A link to a comment shows the whole conversation, bots and settled ones too, as T3 shows the timeline. */
internal fun anchoredFilter(model: PullModel): ActivityFilter =
    if (model.anchor.let { it != null && it != PullAnchors.CHECKS }) ActivityFilter(bots = true, resolved = true) else ActivityFilter()

/** The page's list, brought once to what the link named when it is there. */
@Composable
internal fun rememberAnchoredList(model: PullModel): LazyListState {
    val list = rememberLazyListState()
    val loaded = model.pull.here != null
    val read = model.activity.here != null
    // Not keyed by the anchor: taking it must not stop the walk it starts.
    LaunchedEffect(model, loaded, read) {
        val anchor = model.anchor
        if (anchor == null || !loaded) return@LaunchedEffect
        val key = if (anchor == PullAnchors.CHECKS) "checks" else anchoredKey(anchor, model.activity.here ?: return@LaunchedEffect)
        model.anchor = null
        if (key == null) return@LaunchedEffect
        // A lazy list has no index by key: it is gone through until the item is in sight.
        repeat(MOST_STEPS) {
            withFrameNanos { }
            val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            if (seen != null) return@LaunchedEffect list.animateScrollToItem(seen.index)
            if (!list.canScrollForward) return@LaunchedEffect
            list.scrollBy(list.layoutInfo.viewportSize.height * 0.9f)
        }
    }
    return list
}

private const val MOST_STEPS = 80

/** The file a link named, once its page of the changes is there; more pages are read until it is, as many as there are. */
internal fun anchorFile(model: PullModel, jump: PatchJump) {
    val digest = model.fileAnchor ?: return
    val patch = model.patch.here ?: return
    val at = patch.files.indexOfFirst { f -> PullAnchors.pathMatches(digest, f.path) || f.oldPath?.let { PullAnchors.pathMatches(digest, it) } == true }
    when {
        at >= 0 -> {
            model.fileAnchor = null
            jump.file = at
        }
        model.cursor != null && !model.hasFailed -> model.morePages()
        else -> model.fileAnchor = null
    }
}

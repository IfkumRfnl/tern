// The row's end badges follow T3 Code apps/mobile/src/features/threads/thread-list-v2-items.tsx (PR and issue badges with
// their taps, subagent count, queued-messages icon) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.inbox.row

/** What a badge stands for; the pull request and the issue open what they name. */
enum class BadgeKind { Pull, Issue, Subagents, Queued }

/** The pull request or the issue under a finger at [x], [y] in the row, with T3's 10 dp around it. */
internal fun RowStyle.badgeAt(shape: RowShape, x: Float, y: Float): BadgeKind? {
    val hit = shape.pieces.firstOrNull { p ->
        (p.kind == Piece.Kind.Pull || p.kind == Piece.Kind.Issues) && x >= p.x - markGap && x <= p.x + p.width + pullGap && y >= p.y - markGap && y <= p.y + p.height + markGap
    } ?: return null
    return if (hit.kind == Piece.Kind.Pull) BadgeKind.Pull else BadgeKind.Issue
}

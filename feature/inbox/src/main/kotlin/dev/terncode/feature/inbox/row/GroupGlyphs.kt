// The groups' icons and tint follow T3 Code apps/mobile/src/features/threads/thread-list-items.tsx (ThreadGroupIcon,
// ThreadGroupTint) and packages/client-runtime/src/threadGroupEditor.ts (suggestions) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.row

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.project.ProjectColors
import dev.terncode.design.project.ProjectMark
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.GroupIcon
import dev.terncode.feature.inbox.model.GroupIconKind

/**
 * T3 names a group's icon as lucide does. Tern draws those it has a shape of its own for; any other stands as the group's
 * initials in its colour, and stays what it is on the machine.
 */
internal object GroupGlyphs {
    /** In the order the edit sheet offers them: T3's suggestions first. */
    val all: Map<String, IconShape> = linkedMapOf(
        "folder" to Icons.Folder, "git-pull-request" to Icons.PullRequest, "git-branch" to Icons.Branch, "git-merge" to Icons.Merged,
        "terminal" to Icons.Terminal, "calendar" to Icons.Calendar, "target" to Icons.Target, "star" to Icons.Star, "zap" to Icons.Bolt,
        "bot" to Icons.Agents, "server" to Icons.Server, "globe" to Icons.Globe, "cloud" to Icons.Cloud, "layers" to Icons.Layers,
        "message-square" to Icons.Thought, "mail" to Icons.Mail, "workflow" to Icons.Workflow, "box" to Icons.Cube, "file" to Icons.File,
        "image" to Icons.Image, "camera" to Icons.Camera, "chart-column" to Icons.Chart, "shield" to Icons.Shield, "key" to Icons.Key,
        "user" to Icons.User, "tag" to Icons.Tag, "bell" to Icons.Bell, "clock" to Icons.Clock, "search" to Icons.Search, "settings" to Icons.Gear,
        "link" to Icons.Link, "mic" to Icons.Mic, "sun" to Icons.Sun, "eye" to Icons.Eye, "pencil" to Icons.Pencil, "monitor" to Icons.Monitor,
        "laptop" to Icons.Laptop, "smartphone" to Icons.Phone, "archive" to Icons.Archive, "refresh-cw" to Icons.Refresh, "circle-help" to Icons.Question,
        "triangle-alert" to Icons.Warning,
    )

    private val ALIASES = mapOf("folder-code" to "folder", "folder-open" to "folder", "folder-git" to "folder", "square-terminal" to "terminal", "package" to "box", "database" to "server", "users" to "user", "message-circle" to "message-square", "badge-question-mark" to "circle-help")

    fun of(name: String): IconShape? = all[name] ?: ALIASES[name]?.let(all::get)
}

private val SIDE = 18.dp

/** [icon] in a square of 18 dp at [at]; [name] is the group's, for an icon that has no shape here. */
internal fun DrawScope.drawGroupIcon(inks: RowInks, icon: GroupIcon, name: String, at: Offset) {
    val side = SIDE.toPx()
    val color = icon.tint ?: 0
    val shape = if (icon.kind == GroupIconKind.Lucide) GroupGlyphs.of(icon.value) else null
    if (shape != null) return drawIcon(shape, ProjectColors.ink(color), at, SIDE)
    if (icon.kind == GroupIconKind.Emoji) {
        val line = inks.emojiSmall.line(icon.value)
        inks.emojiSmall.draw(this, line, at.x + (side - line.width) / 2, at.y + (side - inks.emojiSmall.height) / 2, Color.Black)
        return
    }
    val text = if (icon.kind == GroupIconKind.Monogram) icon.value else ProjectMark.monogram(name)
    drawRoundRect(ProjectColors.fill(color), at, Size(side, side), CornerRadius(side * 0.25f))
    val ink = if (text.codePointCount(0, text.length) == 1) inks.monogramOneSmall else inks.monogramSmall
    val line = ink.line(text)
    ink.draw(this, line, at.x + (side - line.width) / 2, at.y + (side - ink.height) / 2, ProjectColors.ink(color))
}

/** The group's colour behind its heading ([top]) and its rows, down to the last one ([bottom]); off unless the user wants it. */
internal fun DrawScope.drawGroupTint(theme: Theme, icon: GroupIcon?, left: Float, right: Float, top: Boolean, bottom: Boolean) {
    if (!RowChoices.groupTint) return
    val color = ProjectColors.ink(icon?.tint ?: return).copy(alpha = if (theme.dark) 0.10f else 0.08f)
    if (!top && !bottom) return drawRect(color, Offset(left, 0f), Size(right - left, size.height))
    val r = CornerRadius(10.dp.toPx())
    val none = CornerRadius.Zero
    val path = Path().apply { addRoundRect(RoundRect(Rect(left, 0f, right, size.height), if (top) r else none, if (top) r else none, if (bottom) r else none, if (bottom) r else none)) }
    drawPath(path, color)
}

package dev.terncode.design.tokens

import androidx.compose.ui.graphics.Color

/*
 * How a surface on the page is told from the page. After T3's mobile theme
 * (apps/mobile/generated-uniwind-themes.css at ec4afc4a9): in the dark its borders are #191919 on #0a0a0a, which
 * nobody sees, and the fill does the work (card #111111, user bubble #161616, composer #1a1b1b). In the light its
 * borders (#e4e4e7) are seen. So what stands on the page has no outline in the dark and keeps it in the light.
 * Surfaces on a sheet or a menu are not meant: there the outline is all that tells them apart.
 */

/** The outline of a card, a bar or a header that stands on the page ([Backgrounds.base]). */
val Theme.edge: Color get() = if (dark) Color.Transparent else stroke.subtle

/** The ground of code and output on the page. A step darker than the page it would be lost without its outline. */
val Theme.well: Color get() = if (dark) bg.raised else bg.inset

/** A table on the page or on a sheet: its rows are off the ground of both, and its head is off its rows. */
val Theme.tableRows: Color get() = if (dark) Color(0xFF19191C) else bg.raised
val Theme.tableHead: Color get() = if (dark) Color(0xFF27272C) else bg.track
val Theme.tableLine: Color get() = if (dark) Color(0xFF2B2B30) else stroke.subtle

/** The ground of a bar that floats over the page: the composer, the command bar. T3's composer-surface. */
val Theme.bar: Color get() = if (dark) bg.overlay else bg.raised

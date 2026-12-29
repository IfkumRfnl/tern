package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/**
 * What a plus opens: the camera, the phone's pictures and its files, in T3's order, as three tiles a thumb finds without
 * aiming, and [secret] in a row of its own where it can be had. [left]: closed, and nothing was chosen.
 */
internal fun Overlays.attach(title: String, secret: (() -> Unit)? = null, left: () -> Unit = {}, pick: (PickKind) -> Unit) {
    var chosen = false
    openSheet(title, onClosed = { if (!chosen) left() }) { sheet ->
        // Closing and choosing are one step: a picker opens over a sheet that is on its way out.
        fun choose(act: () -> Unit) {
            if (chosen) return
            chosen = true
            sheet.close()
            act()
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(start = 12.dp, top = 4.dp, end = 12.dp), Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    Tile(theme, "Camera", Icons.Camera) { choose { pick(PickKind.Camera) } }
                    Tile(theme, "Photos", Icons.Image) { choose { pick(PickKind.Photos) } }
                    Tile(theme, "Files", Icons.File) { choose { pick(PickKind.Files) } }
                }
                if (secret != null) SecretRow(theme) { choose(secret) }
            }
        }
    }
}

@Composable
private fun RowScope.Tile(theme: Theme, name: String, icon: IconShape, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).surface(theme.ground, radius = CORNER).tap(theme, Press, onClick = onClick).padding(top = 16.dp, bottom = 14.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterHorizontally,
    ) {
        Disc(theme, icon, 46.dp, 22.dp)
        Text(name, Type.labelL, theme.text.primary, maxLines = 1)
    }
}

@Composable
private fun SecretRow(theme: Theme, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().surface(theme.ground, radius = CORNER).tap(theme, Press, onClick = onClick).padding(12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Disc(theme, Icons.Key, 40.dp, 20.dp)
        Column(Modifier.weight(1f)) {
            Text("Secret", Type.labelL, theme.text.primary)
            Text("A key the agent can use, kept out of the chat", Type.labelM, theme.text.tertiary)
        }
        Icon(Icons.ChevronRight, theme.text.tertiary, size = 18.dp)
    }
}

@Composable
private fun Disc(theme: Theme, icon: IconShape, size: Dp, glyph: Dp) {
    Box(Modifier.size(size).surface(theme.bg.state.copy(alpha = 0.08f), radius = size / 2), Alignment.Center) {
        Icon(icon, theme.text.primary, size = glyph)
    }
}

/** A step off the sheet, the way a press is: it suits both themes. */
private val Theme.ground get() = bg.state.copy(alpha = 0.04f)
private val CORNER = 18.dp
private val Press = PressLook(radius = CORNER)

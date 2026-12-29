package dev.terncode.feature.composer.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetRest
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.composer.appear
import dev.terncode.feature.composer.model.RunControls
import dev.terncode.feature.composer.model.TILES
import dev.terncode.feature.composer.model.tiles
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The run settings of one composer: half sheet and All models. It is composed ahead when the composer has been still for
 * a moment ([PREPARE_MS]), one part per frame and out of sight. Opening it then composes nothing: the frame of the tap
 * only moves a layer (docs: evidence/T-0401/README.md).
 */
@Stable
class RunSheet(internal val run: RunControl, private val overlays: Overlays, private val isNew: Boolean) {
    private var sheet: SheetState? = null
    internal val list = ModelListState()

    /** The tiles stay where they are while they are on the screen. */
    internal var shown by mutableStateOf(tiles(run.state.models, run.run.model))
        private set
    internal val isOpen: Boolean get() = sheet?.shown == true

    /** All models are on the screen, and the tiles are not. */
    internal val isFull: Boolean get() = sheet?.rest == SheetRest.Full
    internal val title get() = if (isNew) "New thread" else "This thread"

    /** For the sheet, which is composed outside the screen. */
    internal var theme: Theme by mutableStateOf(DarkTheme)

    internal fun prepare() {
        if (sheet != null) return
        warmIcons()
        sheet = overlays.prepareSheet("Run settings", full = true, halfHint = halfHint(run.controls, shown.size)) { RunBody(theme, this, it) }
    }

    fun open() {
        prepare()
        refresh()
        sheet?.show()
    }

    fun openModels() {
        open()
        sheet?.go(SheetRest.Full)
    }

    internal fun refresh() {
        shown = tiles(run.state.models, run.run.model)
    }

    internal fun discard() {
        sheet?.discard()
        sheet = null
    }

    private fun warmIcons() {
        for (b in Brands.all) b.shape.warm()
        for (i in listOf(Icons.More, Icons.Star, Icons.Cube, Icons.ChevronRight)) i.warm()
        for (i in listOf(Icons.Bolt, Icons.Stack, Icons.Back, Icons.Search, Icons.Check, Icons.EyeOff, Icons.ChevronDown)) i.warm()
    }
}

/** Header, tiles in two or three rows, the rows below, the space at the end; what the layout will say, before it has run. */
internal fun halfHint(c: RunControls, tiles: Int = TILES): Dp {
    val rows = listOfNotNull(c.effort).size + c.selects.size + c.unknown.size + 1
    return (21 + 48 + (tiles / 3 + 1) * 68 - 8 + 14 + rows * 60 + (if (c.toggles.isEmpty()) 0 else 50) - 10 + 16 + 24).dp
}

/** Long enough for the screen to have settled, short enough to be ready before a first tap. */
private const val PREPARE_MS = 450L

@Composable
fun rememberRunSheet(theme: Theme, run: RunControl, overlays: Overlays): RunSheet {
    val sheet = remember(run, overlays) { RunSheet(run, overlays, run.state.isNew) }
    SideEffect { sheet.theme = theme }
    LaunchedEffect(sheet) {
        delay(PREPARE_MS)
        sheet.prepare()
    }
    // While nobody looks at it the tiles follow what is chosen elsewhere, so that opening it has nothing to change.
    LaunchedEffect(sheet) { snapshotFlow { run.run.model to run.state.models }.collect { if (!sheet.isOpen || sheet.isFull) sheet.refresh() } }
    DisposableEffect(sheet) { onDispose { sheet.discard() } }
    return sheet
}

/** What is typed, narrowed and unfolded in All models. Gone when the sheet returns to its half rest. */
@Stable
internal class ModelListState {
    val find = TextFieldState()
    var driver by mutableStateOf<String?>(null)
    var open by mutableStateOf(emptySet<String>())
    var favorites by mutableStateOf(false)

    fun toggle(driver: String) {
        open = if (driver in open) open - driver else open + driver
    }
}

/** The two rests of the sheet lie on top of each other; only one of them is placed. */
@Composable
private fun RunBody(theme: Theme, model: RunSheet, sheet: SheetState) {
    val full = sheet.rest == SheetRest.Full
    var models by remember { mutableStateOf(false) }
    if (full) models = true
    // All models is built while the open half sheet is looked at, so its tap has nothing to build either.
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.shown }.first { it }
        delay(MODELS_MS)
        models = true
    }
    Box(Modifier.fillMaxSize()) {
        HalfBody(theme, model, sheet, Modifier.appear(!full))
        if (models) AllModels(theme, model, sheet, Modifier.appear(full))
    }
    val focus = LocalFocusManager.current
    // Only when All models goes back to half: the sheet is built before it is shown, and a clear then took the keyboard
    // away from the composer under it (2026-12-02).
    var wasFull by remember { mutableStateOf(false) }
    LaunchedEffect(full) {
        if (!full && wasFull) {
            focus.clearFocus()
            model.list.find.edit { replace(0, length, "") }
        }
        wasFull = full
    }
}

/** After the sheet has come to rest. */
private const val MODELS_MS = 420L

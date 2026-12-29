package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Column
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.feature.composer.fake.FakeCatalog
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.settings.HalfSections
import dev.terncode.feature.composer.settings.RunControl
import dev.terncode.feature.composer.settings.RunSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What opening the run settings composes, counted on the PC (acceptance 3). T-0201's sheet composed all of it in the
 * frame of the tap: 7 ms of its 10 to 14 ms there were the UI thread, and the first time also classes and icon paths.
 */
class SheetCostTest {
    private val source = FakeComposerSource(
        ComposerState("t", run = FakeCatalog.defaults, models = FakeCatalog.models()), CoroutineScope(Dispatchers.Unconfined),
    )
    private val store = ComposerStore(source)
    private lateinit var overlays: Overlays
    private lateinit var sheet: SheetState

    private fun run() = RunControl(store, overlays)

    @Test fun `composed at the tap, all of it lands in one frame`() {
        Headless { overlays = rememberOverlays() }.use { it.take() }
        val run = run()
        val model = RunSheet(run, overlays, isNew = false)
        sheet = overlays.openSheet("Run settings") { }
        Headless { Column { HalfSections(DarkTheme, model, sheet) } }.use { ui ->
            val at = ui.take()
            println("SHEET at the tap: $at")
            assertTrue(at.made > 60, at.toString())
        }
    }

    @Test fun `prepared, a frame composes one part and the tap nothing`() {
        lateinit var model: RunSheet
        lateinit var run: RunControl
        Headless {
            val o = rememberOverlays()
            if (!::sheet.isInitialized || overlays !== o) {
                overlays = o
                run = run()
                model = RunSheet(run, o, isNew = false)
                sheet = o.prepareSheet("Run settings") { }
            }
            Column { HalfSections(DarkTheme, model, sheet) }
        }.use { ui ->
            val first = ui.take()
            val parts = (1..10).map {
                ui.frame()
                ui.take()
            }
            println("SHEET prepared: first $first")
            parts.forEachIndexed { i, c -> println("SHEET prepared: frame ${i + 1} $c") }
            assertTrue(sheet.reached(7))
            assertEquals(0, parts.last().composables)
            // T-0401's limit: the tap used to make 82 in one frame. Not relative to the sheet, which got smaller (decision 010).
            assertTrue(parts.maxOf { it.made } <= 38, parts.toString())
            assertTrue(parts.sumOf { it.made } + first.made == 75, "no row of modes: $parts")

            sheet.show()
            ui.frame()
            val tap = ui.take()
            println("SHEET tap: $tap")
            assertEquals(0, tap.composables, "the tap composes nothing of the content")
            assertEquals(0, tap.made)

            run.option("effort", OptionValue.Text("max"))
            ui.frame()
            val effort = ui.take()
            println("SHEET effort: $effort")
            assertEquals(0, effort.made, "another effort makes no node")
            assertTrue(effort.composables < 40, effort.toString())

            run.setAccess(Access.Full)
            ui.frame()
            val full = ui.take()
            println("SHEET full access: $full")
            assertEquals(0, full.made, "Full adds nothing to the sheet, so it keeps its height")

            run.choose(ModelKey("codex", "sol"))
            ui.frame()
            println("SHEET another model: ${ui.take()}")
        }
    }
}

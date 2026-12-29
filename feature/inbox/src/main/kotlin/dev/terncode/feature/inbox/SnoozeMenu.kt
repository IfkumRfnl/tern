// The choices and what stands beside them follow T3 Code packages/client-runtime/src/state/threadSettled.ts
// (resolveSnoozePreset, resolveSnoozePresets) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.inbox

import android.content.Context
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.Overlays
import dev.terncode.feature.inbox.model.INDEFINITE_SNOOZE_UNTIL
import dev.terncode.feature.inbox.model.SnoozeRule
import dev.terncode.feature.inbox.model.snoozeChoices
import java.time.ZoneId

/** "Snooze until": the times of [own] (else the usual ones), Indefinitely, and one the user picks. [snooze] gets the time. */
fun snoozeItems(own: List<SnoozeRule>, context: Context, overlays: Overlays, clock: () -> Long = System::currentTimeMillis, snooze: (Long) -> Unit): List<MenuItem> =
    snoozeChoices(own, clock(), ZoneId.systemDefault()).map { c -> MenuItem.Action(c.label, Icons.Clock, c.wake) { snooze(c.until) } } +
        MenuItem.Action("Indefinitely", Icons.Clock) { snooze(INDEFINITE_SNOOZE_UNTIL) } +
        MenuItem.Action("Custom…", Icons.Calendar) {
            pickMoment(context, clock()) { until ->
                if (until <= clock()) overlays.toast("That snooze time has passed. Choose another time.") else snooze(until)
            }
        }

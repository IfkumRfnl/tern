// The shape of a connection diagnosis follows T3 Code packages/client-runtime/src/connection/diagnosis.ts
// (ConnectionDiagnosis, connectionDiagnosisText) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** One part of the way to a machine, as far as the phone could tell: true worked, false failed, null not checked. */
@Immutable
data class DiagnosisCheck(val label: String, val ok: Boolean?)

/** Why a machine is not connected: what failed, the parts checked, what to do, and plain facts to hand on. */
@Immutable
data class MachineDiagnosis(val headline: String, val checks: List<DiagnosisCheck>, val steps: List<String>, val facts: List<Pair<String, String>>, val retry: Int? = null) {
    /** T3 `connectionDiagnosisText`: what Copy diagnostics puts on the clipboard. No address, no token. */
    fun text(machine: String): String = buildString {
        append("Connection to ").append(machine).append('\n').append(headline).append('\n')
        if (checks.isNotEmpty()) append('\n').append(checks.joinToString("\n") { "${mark(it.ok)} ${it.label}" }).append('\n')
        if (steps.isNotEmpty()) append("\nWhat to do\n").append(steps.joinToString("\n") { "- $it" }).append('\n')
        if (facts.isNotEmpty()) append('\n').append(facts.joinToString("\n") { (k, v) -> "$k: $v" })
    }.trimEnd()

    companion object {
        fun mark(ok: Boolean?): String = when (ok) {
            true -> "✓"
            false -> "✕"
            null -> "·"
        }
    }
}

/** T3's diagnosis details: the headline, each part checked, what to do, and Copy diagnostics. */
@Composable
internal fun DiagnosisCard(theme: Theme, machine: String, d: MachineDiagnosis, overlays: Overlays) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.padding(top = 8.dp)) {
        SectionHeader(theme, "Diagnosis", place = HeaderPlace.Group)
        CardGroup(theme) {
            Column(Modifier.padding(16.dp)) {
                Text(d.headline, Type.titleM, theme.text.primary)
                if (d.retry != null) Text("Retrying · attempt ${d.retry}", Type.labelM, theme.text.secondary, Modifier.padding(top = 4.dp))
                for (c in d.checks) {
                    val color = when (c.ok) { true -> theme.status.success; false -> theme.status.dangerText; null -> theme.text.tertiary }
                    Text("${MachineDiagnosis.mark(c.ok)}  ${c.label}", Type.bodyM, color, Modifier.padding(top = 6.dp))
                }
                if (d.steps.isNotEmpty()) Text("What to do", Type.labelM, theme.text.secondary, Modifier.padding(top = 12.dp))
                for (s in d.steps) Text(s, Type.bodyM, theme.text.primary, Modifier.padding(top = 4.dp))
                Button(theme, "Copy diagnostics", Modifier.padding(top = 12.dp), small = true) {
                    clipboard.setText(AnnotatedString(d.text(machine)))
                    overlays.toast("Copied")
                }
            }
        }
    }
}

/** T3 `ConnectionTraceId`: the trace id of the failed connection, which a tap copies for a report. */
@Composable
internal fun TraceRow(theme: Theme, trace: String, overlays: Overlays) {
    val clipboard = LocalClipboardManager.current
    SettingRow(theme, "Trace ID", trace, true) {
        Button(theme, "Copy", small = true) {
            clipboard.setText(AnnotatedString(trace))
            overlays.toast("Copied")
        }
    }
}

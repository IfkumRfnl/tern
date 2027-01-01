package dev.terncode.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme

/** One choice of an approval: [decision] as T3 writes it. */
data class AskedChoice(val decision: String, val label: String)

/**
 * Every choice of an approval is a button, as in T3. What refuses it and what allows it once stand side by side under the
 * thumb, and what reaches further is above them, so that the card leaves room for the thread. Long words get a line of their own.
 */
@Composable
fun AskedChoices(theme: Theme, choices: List<AskedChoice>, modifier: Modifier = Modifier, enabled: Boolean = true, onPick: (AskedChoice) -> Unit) {
    val pair = pairOf(choices)
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        for (c in choices) if (c !in pair) Choice(theme, c, Modifier.fillMaxWidth(), enabled, onPick)
        if (pair.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { for (c in pair) Choice(theme, c, Modifier.weight(1f), enabled, onPick) }
    }
}

/** The one that refuses and the one that allows it once, if there is one of each and their words fit beside each other. */
internal fun pairOf(choices: List<AskedChoice>): List<AskedChoice> {
    val no = choices.singleOrNull { it.decision == "decline" } ?: return emptyList()
    val yes = choices.singleOrNull { it.decision == "accept" } ?: return emptyList()
    return if (no.label.length <= BESIDE && yes.label.length <= BESIDE) listOf(no, yes) else emptyList()
}

@Composable
private fun Choice(theme: Theme, choice: AskedChoice, modifier: Modifier, enabled: Boolean, onPick: (AskedChoice) -> Unit) {
    val kind = when (choice.decision) {
        "accept" -> ButtonKind.Primary
        "decline" -> ButtonKind.Danger
        else -> ButtonKind.Secondary
    }
    Button(theme, choice.label, modifier, kind, enabled = enabled) { onPick(choice) }
}

private const val BESIDE = 14

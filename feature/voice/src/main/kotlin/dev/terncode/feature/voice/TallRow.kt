package dev.terncode.feature.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** A `ListRow` whose words below the title need more than one line. */
@Composable
internal fun TallRow(theme: Theme, title: String, sub: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) = Row(
    (if (onClick == null) modifier else modifier.tap(theme, onClick = onClick)).fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, Type.bodyM, theme.text.primary, maxLines = 1)
        Text(sub, Type.labelM, theme.text.tertiary, maxLines = 4)
    }
    end()
}

package dev.terncode.design.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** What a screen asked a machine for. */
@Immutable
sealed interface Loaded<out T> {
    data object Waiting : Loaded<Nothing>
    data class Failed(val words: String) : Loaded<Nothing>
    data class Here<T>(val value: T) : Loaded<T>
}

val <T> Loaded<T>.here: T? get() = (this as? Loaded.Here<T>)?.value

/** A screen with a bar and a list. [busy] runs the hairline under the bar. [foot] stands below the list, above the keyboard. */
@Composable
fun Page(
    theme: Theme,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    list: LazyListState = rememberLazyListState(),
    end: (@Composable RowScope.() -> Unit)? = null,
    head: (@Composable () -> Unit)? = null,
    foot: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, title, line = { list.canScrollBackward }, onBack = onBack, end = end)
        HairlineProgress(theme, busy)
        if (head != null) head()
        val insets = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues()
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), list,
            PaddingValues(bottom = if (foot == null) insets.calculateBottomPadding() + 24.dp else 16.dp),
            content = content,
        )
        if (foot != null) Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) { foot() }
    }
}

/** A sentence where rows would be. */
@Composable
fun PageWords(theme: Theme, words: String, modifier: Modifier = Modifier, bad: Boolean = false) {
    val place = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
    Text(words, Type.bodyM, if (bad) theme.status.dangerText else theme.text.secondary, if (bad) place.semantics { liveRegion = LiveRegionMode.Polite } else place)
}

@Composable
fun PageFailed(theme: Theme, words: String, again: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        Text(words, Type.bodyM, theme.text.secondary, Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
        Button(theme, "Try again", Modifier.fillMaxWidth(), onClick = again)
    }
}

/** What is there, or what stands in its place. */
fun <T> LazyListScope.loaded(theme: Theme, state: Loaded<T>, again: () -> Unit, content: LazyListScope.(T) -> Unit) {
    when (state) {
        Loaded.Waiting -> item("waiting") { PageWords(theme, "Loading…") }
        is Loaded.Failed -> item("failed") { PageFailed(theme, state.words, again) }
        is Loaded.Here -> content(state.value)
    }
}

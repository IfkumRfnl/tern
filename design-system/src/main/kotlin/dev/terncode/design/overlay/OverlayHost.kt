package dev.terncode.design.overlay

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import dev.terncode.design.tokens.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The root of a window: [content] with the sheets, menus and toasts of [overlays] above it. Opening one does not
 * compose [content] again.
 */
@Composable
fun OverlayHost(theme: Theme, overlays: Overlays, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SideEffect { overlays.theme = theme }
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize() then CoveredElement(overlays)) { content() }
        Layers(theme, overlays)
        ToastLayer(theme, overlays, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Layers(theme: Theme, overlays: Overlays) {
    for (layer in overlays.layers) {
        key(layer) {
            when (layer) {
                is SheetState -> SheetLayer(theme, layer)
                is MenuState -> MenuLayer(theme, layer)
            }
        }
    }
    // After the layers, so a handler inside a sheet does not win over it.
    Back(overlays)
    val focus = LocalFocusManager.current
    val top = overlays.top
    LaunchedEffect(top) { if (top is SheetState) focus.clearFocus() }
}

@Composable
private fun Back(overlays: Overlays) {
    val scope = rememberCoroutineScope()
    val below = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    PredictiveBackHandler(enabled = overlays.isOpen) { events ->
        val layer = overlays.top
        try {
            events.collect { layer?.backMoved(it.progress) }
            if (layer != null) layer.close()
            // An item that closes its menu and goes back at once (Settle in a thread): this handler is off only with the next
            // composition, and what it still took is for the screen below.
            else scope.launch {
                repeat(2) { withFrameNanos { } }
                below?.onBackPressed()
            }
        } catch (e: CancellationException) {
            layer?.backCancelled()
            throw e
        }
    }
}

/** While a layer is open, what is under it is not there for a screen reader. */
private data class CoveredElement(val overlays: Overlays) : ModifierNodeElement<CoveredNode>() {
    override fun create() = CoveredNode(overlays)

    override fun update(node: CoveredNode) {
        node.overlays = overlays
        node.watch()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "covered"
    }
}

private class CoveredNode(var overlays: Overlays) : Modifier.Node(), SemanticsModifierNode, ObserverModifierNode {
    private var covered = false
    override val shouldClearDescendantSemantics get() = covered
    override fun SemanticsPropertyReceiver.applySemantics() = Unit
    override fun onAttach() = watch()
    override fun onObservedReadsChanged() = watch()

    fun watch() {
        var now = false
        observeReads { now = overlays.isOpen }
        if (now != covered) {
            covered = now
            invalidateSemantics()
        }
    }
}

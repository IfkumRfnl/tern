package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.terncode.nav.Destination
import kotlinx.coroutines.awaitCancellation

/** The screen is seen: it is in front, and so is the app. What streams stops when it is not. */
@Composable
internal fun rememberFront(app: AppModel, to: Destination): Boolean {
    val top by remember(to) { derivedStateOf { app.panes.isFront(to) } }
    var started by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            started = true
            try {
                awaitCancellation()
            } finally {
                started = false
            }
        }
    }
    return top && started
}

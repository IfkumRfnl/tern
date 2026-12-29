// What it offers follows T3 Code apps/mobile/src/features/connection/WelcomeRouteScreen.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.account

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.tokens.Theme

/** For somebody who has no machine on this phone and no account: the two ways to get one. */
@Composable
fun WelcomeScreen(theme: Theme, onSignIn: () -> Unit, onPair: () -> Unit, onBack: () -> Unit) = SkyPage(theme, onBack) {
    Title(theme, "Welcome to Tern Code", "Sign in once to connect to all your computers.")
    Button(theme, "Sign in to T3 Connect", Modifier.fillMaxWidth(), ButtonKind.Primary, onClick = onSignIn)
    Button(theme, "Connect locally instead", Modifier.fillMaxWidth(), ButtonKind.Quiet, onClick = onPair)
}

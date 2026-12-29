package dev.terncode.feature.account.lab

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.feature.account.AccountContent
import dev.terncode.feature.account.AccountSource
import dev.terncode.feature.account.AccountState
import dev.terncode.feature.account.ConnectMachine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The account screen over made-up states, for the phone session. Bench build only; unlike the real screen it can be captured.
 * Extras: `--es at out|failed|byhand|choose|device|code|wrong|password|in|empty`, `--es theme dark|light`, `--ef text 2.0`.
 */
class AccountLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        val mode = ThemeMode.entries.first { it.name.equals(intent.getStringExtra("theme") ?: "system", true) }
        val source = Made(states.getValue(intent.getStringExtra("at") ?: "out"))
        val scale = intent.getFloatExtra("text", 0f)
        setContent {
            val theme = mode.resolve(isSystemInDarkTheme())
            val bar = if (theme.dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
            enableEdgeToEdge(bar, bar)
            window.decorView.setBackgroundColor(theme.bg.base.toArgb())
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (scale == 0f) density else Density(density.density, scale)) {
                AccountContent(theme, source, ::finish)
            }
        }
    }

    private class Made(at: AccountState) : AccountSource {
        override val state = MutableStateFlow(at)
        override val closed: String? = null
        override fun opened() = Unit
        override val done = emptyFlow<Int>()
        override fun start(email: String, strategy: String?) = Unit
        override fun choose(strategy: String) = Unit
        override fun answer(code: String) = Unit
        override fun cancel() = Unit
        override fun refresh() = Unit
        override fun add(machineId: String) = Unit
        override fun signOut() = Unit
    }

    private companion object {
        val machines = listOf(ConnectMachine("a", "Studio", true), ConnectMachine("b", "Attic server", false), ConnectMachine("c", "A laptop with a rather long name that does not fit", false))
        val states = mapOf(
            "out" to AccountState.SignedOut(),
            "failed" to AccountState.SignedOut("T3 could not be reached."),
            "byhand" to AccountState.SignedOut(byHand = listOf("This phone's sign-in, in the account page of T3 under devices")),
            "choose" to AccountState.Choose(listOf("email_code", "password"), newDevice = false, second = false),
            "device" to AccountState.Choose(listOf("email_code"), newDevice = true, second = true),
            "code" to AccountState.Enter("email_code", wrong = false, left = 3, others = listOf("password")),
            "wrong" to AccountState.Enter("email_code", wrong = true, left = 1),
            "password" to AccountState.Enter("password", wrong = false, left = 3, others = listOf("email_code")),
            "in" to AccountState.SignedIn("someone@example.test", machines, loading = false, words = ""),
            "empty" to AccountState.SignedIn("someone@example.test", emptyList(), loading = false, words = ""),
        )
    }
}

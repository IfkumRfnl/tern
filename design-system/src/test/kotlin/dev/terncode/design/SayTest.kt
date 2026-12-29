package dev.terncode.design

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import dev.terncode.design.overlay.Overlays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SayTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + BroadcastFrameClock() + Job())
    private val overlays = Overlays(scope)

    private fun gone() {
        overlays.clearToast(overlays.toast!!)
        Snapshot.sendApplyNotifications()
    }

    @Test fun `a word waits for the toast that is there, and has been said when its own has gone`() {
        val said = ArrayList<String>()
        overlays.toast("Settled")
        Snapshot.sendApplyNotifications()
        scope.launch {
            for (words in listOf("Stop: not confirmed", "Settle: refused")) {
                overlays.say(words)
                said += words
            }
        }
        assertEquals("Settled", overlays.toast?.text)
        gone()
        assertEquals("Stop: not confirmed", overlays.toast?.text)
        assertTrue(said.isEmpty())
        gone()
        assertEquals(listOf("Stop: not confirmed"), said)
        assertEquals("Settle: refused", overlays.toast?.text)
        gone()
        assertEquals(2, said.size)
        scope.cancel()
    }
}

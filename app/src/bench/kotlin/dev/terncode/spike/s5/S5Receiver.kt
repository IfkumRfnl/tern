package dev.terncode.spike.s5

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import dev.terncode.push.PushAddress
import dev.terncode.push.PushInbox
import dev.terncode.push.PushResult
import dev.terncode.push.SeenEvents
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Exported, because the distributor is another app. Nothing is believed without the registration token, and no message
 * without the encryption: a push from anyone who lacks the auth secret does not decrypt.
 */
class S5Receiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val pending = goAsync()
        S5State.worker.execute {
            try {
                val state = S5State.of(context)
                if (known(state, intent)) handle(context, intent, wall, elapsed)
            } catch (e: RuntimeException) { // extras that do not unparcel, a Keystore that is gone: never a crash
                S5State.of(context).event("problem", "receiver:" + e.javaClass.simpleName)
            } finally {
                pending.finish()
            }
        }
    }

    private fun known(state: S5State, intent: Intent): Boolean {
        val mine = state.token ?: return false
        val theirs = try {
            intent.getStringExtra(UnifiedPush.TOKEN)
        } catch (_: RuntimeException) { // any app can send us a broken bundle
            null
        } ?: return false
        return MessageDigest.isEqual(mine.encodeToByteArray(), theirs.encodeToByteArray())
    }

    private fun handle(context: Context, intent: Intent, wall: Long, elapsed: Long) {
        val state = S5State.of(context)
        when (intent.action) {
            UnifiedPush.NEW_ENDPOINT -> endpoint(state, intent.getStringExtra(UnifiedPush.ENDPOINT).orEmpty())
            UnifiedPush.FAILED -> state.event("registration-failed", intent.getStringExtra(UnifiedPush.REASON).orEmpty().take(40))
            UnifiedPush.UNREGISTERED -> {
                state.event("unregistered", "by the distributor")
                state.forget()
            }
            UnifiedPush.MESSAGE -> {
                message(context, state, intent, wall, elapsed)
                intent.getStringExtra(UnifiedPush.ID)?.let { UnifiedPush.acknowledge(context, state.token.orEmpty(), it) }
            }
        }
    }

    private fun endpoint(state: S5State, endpoint: String) {
        if (!PushAddress.acceptable(endpoint)) return state.event("problem", "endpoint refused")
        val change = when (state.endpoint) { null -> "new"; endpoint -> "same"; else -> "changed" }
        state.prefs.edit().putString(S5State.ENDPOINT, endpoint).commit()
        state.event("endpoint", change)
    }

    private fun message(context: Context, state: S5State, intent: Intent, wall: Long, elapsed: Long) {
        val line = JSONObject().put("kind", "push").put("wall", wall).put("elapsed", elapsed)
            .put("coldProcess", elapsed - Process.getStartElapsedRealtime() < COLD_MS)
        state.conditions(line)
        val body = intent.getByteArrayExtra(UnifiedPush.BYTES)
        val key = PhoneKey.load(state.prefs)
        val auth = state.auth
        if (body == null || key == null || auth == null) {
            val reason = if (body == null) "no bytes" else "no key"
            return state.write(line.put("result", "refused").put("reason", reason))
        }
        val start = System.nanoTime()
        val result = PushInbox(key.key, auth, SeenEvents(state)).accept(body) { }
        line.put("bytes", body.size).put("decryptUs", (System.nanoTime() - start) / 1000).put("keystore", key.inKeystore)
        when (result) {
            is PushResult.Accepted -> line.put("result", "accepted").put("key", result.envelope.key).put("at", result.envelope.at)
            is PushResult.Duplicate -> line.put("result", "duplicate").put("key", result.envelope.key).put("at", result.envelope.at)
            is PushResult.Refused -> line.put("result", "refused").put("reason", result.reason.name)
        }
        state.write(line)
    }

    private companion object {
        const val COLD_MS = 2000L
    }
}

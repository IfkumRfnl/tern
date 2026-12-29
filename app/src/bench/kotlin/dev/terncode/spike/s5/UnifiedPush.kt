package dev.terncode.spike.s5

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.terncode.push.PushAddress
import dev.terncode.push.PushTarget
import java.security.SecureRandom

/** The UnifiedPush intent protocol, the part a receiving app needs. */
internal object UnifiedPush {
    private const val TO = "org.unifiedpush.android.distributor."
    private const val FROM = "org.unifiedpush.android.connector."
    const val NEW_ENDPOINT = FROM + "NEW_ENDPOINT"
    const val FAILED = FROM + "REGISTRATION_FAILED"
    const val UNREGISTERED = FROM + "UNREGISTERED"
    const val MESSAGE = FROM + "MESSAGE"
    const val TOKEN = "token"
    const val ENDPOINT = "endpoint"
    const val REASON = "reason"
    const val BYTES = "bytesMessage"
    const val TEXT = "message"
    const val ID = "id"

    /** Package to label, of every app that can distribute pushes. */
    fun distributors(context: Context): Map<String, String> {
        val packages = context.packageManager
        return packages.queryBroadcastReceivers(Intent(TO + "REGISTER"), 0)
            .associate { it.activityInfo.packageName to packages.getApplicationLabel(it.activityInfo.applicationInfo).toString() }
    }

    /** A new token and a new auth secret each time. Answered by a broadcast to [S5Receiver]. */
    fun register(context: Context, distributor: String) {
        val state = S5State.of(context)
        unregister(context)
        val key = PhoneKey.create(state.prefs) { state.event("problem", it) }
        val token = random(16).joinToString("") { "%02x".format(it) }
        state.prefs.edit().putString(S5State.TOKEN, token).putString(S5State.DISTRIBUTOR, distributor)
            .putString(S5State.AUTH, PhoneKey.encode(random(PushTarget.AUTH_BYTES))).commit()
        state.event("register", if (key.inKeystore) "keystore" else "software")
        // Older distributors read the package name, newer ones ask who made the PendingIntent. It does nothing itself.
        val identity = Intent(context.packageName + ".s5.identity").setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(context, 0, identity, PendingIntent.FLAG_IMMUTABLE)
        context.sendBroadcast(
            Intent(TO + "REGISTER").setPackage(distributor).putExtra(TOKEN, token).putExtra("application", context.packageName)
                .putExtra("pi", pending).putExtra(TEXT, "Tern Code push test"),
        )
    }

    fun unregister(context: Context) {
        val state = S5State.of(context)
        val token = state.token
        val distributor = state.distributor
        if (token != null && distributor != null) {
            context.sendBroadcast(Intent(TO + "UNREGISTER").setPackage(distributor).putExtra(TOKEN, token))
        }
        state.forget()
        PhoneKey.delete(state.prefs)
    }

    fun acknowledge(context: Context, token: String, id: String) {
        val distributor = S5State.of(context).distributor ?: return
        context.sendBroadcast(Intent(TO + "MESSAGE_ACK").setPackage(distributor).putExtra(TOKEN, token).putExtra(ID, id))
    }

    /** What the PC needs, or null until the distributor has answered. */
    fun address(context: Context): PushAddress? {
        val state = S5State.of(context)
        val endpoint = state.endpoint ?: return null
        val key = PhoneKey.load(state.prefs) ?: return null
        return PushAddress(endpoint, PushTarget(key.key.point, state.auth ?: return null))
    }

    private fun random(n: Int) = ByteArray(n).also(SecureRandom()::nextBytes)
}

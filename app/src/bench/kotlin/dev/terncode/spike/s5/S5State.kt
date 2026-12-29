package dev.terncode.spike.s5

import android.app.KeyguardManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import dev.terncode.push.SeenStore
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.json.JSONObject

/** Registration, and the evidence file. Nothing here runs unless a push arrives or the spike screen is opened. */
internal class S5State private constructor(private val context: Context) : SeenStore {
    val prefs: SharedPreferences = context.getSharedPreferences("s5", Context.MODE_PRIVATE)
    val token: String? get() = prefs.getString(TOKEN, null)
    val distributor: String? get() = prefs.getString(DISTRIBUTOR, null)
    val endpoint: String? get() = prefs.getString(ENDPOINT, null)
    val auth: ByteArray? get() = prefs.getString(AUTH, null)?.let(PhoneKey::decode)

    /** Outside the app's private folder, so that a cable can fetch it from a build that is not debuggable. */
    private val folder: File? = context.getExternalFilesDir("s5")
    private val arrivals = folder?.let { File(it, "arrivals.jsonl") }
    val cableLine = folder?.let { File(it, "phone-line.txt") }

    val boot: Int get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    fun opened() = prefs.edit().putInt(OPENED, boot).apply()

    fun forget() {
        prefs.edit().remove(TOKEN).remove(DISTRIBUTOR).remove(ENDPOINT).remove(AUTH).commit()
        cableLine?.delete()
    }

    override fun load(): List<String> = prefs.getString(SEEN, "")!!.split('\n').filter { it.isNotEmpty() }

    override fun save(keys: List<String>) {
        prefs.edit().putString(SEEN, keys.joinToString("\n")).commit()
    }

    fun event(kind: String, detail: String) = write(
        JSONObject().put("kind", kind).put("detail", detail).put("wall", System.currentTimeMillis()).put("boot", boot),
    )

    /** To logcat and to the file. Never an endpoint, a token, a key or content. */
    fun write(line: JSONObject) {
        val text = line.put("spike", "S5").toString()
        Log.i(EVIDENCE, text)
        val file = arrivals ?: return
        if (file.length() < MAX_FILE) file.appendText(text + "\n")
    }

    fun lines(): List<String> = arrivals?.takeIf { it.exists() }?.readLines().orEmpty()

    /** What the phone was doing, as far as an app can know. */
    fun conditions(into: JSONObject): JSONObject {
        val power = context.getSystemService(PowerManager::class.java)
        val battery = context.getSystemService(BatteryManager::class.java)
        into.put("deep", power.isDeviceIdleMode).put("interactive", power.isInteractive).put("powerSave", power.isPowerSaveMode)
        into.put("light", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && power.isDeviceLightIdleMode)
        into.put("exempt", power.isIgnoringBatteryOptimizations(context.packageName))
        into.put("charging", battery.isCharging).put("battery", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
        into.put("locked", context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        into.put("bucket", context.getSystemService(UsageStatsManager::class.java).appStandbyBucket)
        return into.put("net", network()).put("boot", boot).put("openedThisBoot", prefs.getInt(OPENED, -1) == boot)
    }

    /** "none" also when Android blocks this app's network while dozing. */
    private fun network(): String {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return "none"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
    }

    companion object {
        const val EVIDENCE = "TC_EVIDENCE"
        const val TOKEN = "token"
        const val DISTRIBUTOR = "distributor"
        const val ENDPOINT = "endpoint"
        const val AUTH = "auth"
        private const val SEEN = "seen"
        private const val OPENED = "openedBoot"
        private const val MAX_FILE = 2_000_000L

        @Volatile private var instance: S5State? = null

        fun of(context: Context): S5State = instance ?: synchronized(this) {
            instance ?: S5State(context.applicationContext).also { instance = it }
        }

        /** One thread, so that pushes are handled in order. Made when first needed. */
        val worker: ExecutorService by lazy { Executors.newSingleThreadExecutor { Thread(it, "s5") } }
    }
}

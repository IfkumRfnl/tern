package dev.terncode.spike.s5

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * Push spike: register with a UnifiedPush distributor, hand the address to the PC, see pushes come in.
 * Started by scripts\push-spike.ps1 (adb shell am start -n dev.terncode.android.bench/dev.terncode.spike.s5.S5Activity).
 * --ez dump true writes the evidence file to logcat again. All work is on the spike's own thread.
 */
class S5Activity : Activity() {
    private lateinit var status: TextView
    private lateinit var buttons: LinearLayout
    private val refresh = object : Runnable {
        override fun run() {
            show()
            status.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // the endpoint is a secret; no screenshots
        status = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 160)
            addView(status)
            addView(buttons)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        background {
            val state = S5State.of(this)
            state.cableLine?.delete() // left over from an earlier visit
            val distributors = UnifiedPush.distributors(this)
            runOnUiThread { fill(distributors) }
        }
        dump(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dump(intent)
    }

    override fun onResume() {
        super.onResume()
        background { S5State.of(this).opened() }
        refresh.run()
    }

    override fun onPause() {
        status.removeCallbacks(refresh)
        super.onPause()
    }

    private fun fill(distributors: Map<String, String>) {
        buttons.removeAllViews()
        for ((name, label) in distributors) button("Register with $label ($name)") { UnifiedPush.register(this, name) }
        if (distributors.isEmpty()) buttons.addView(TextView(this).apply { text = "No distributor. Install ntfy, open it once, then come back here." })
        button("Prepare line for the cable") { prepareCable() }
        button("Copy line for the PC") { copy() }
        button("Unregister and forget") { UnifiedPush.unregister(this) }
    }

    private fun button(label: String, work: () -> Unit) = buttons.addView(
        Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { background { work(); runOnUiThread { show() } } }
        },
    )

    private fun prepareCable() {
        val line = UnifiedPush.address(this)?.toLine() ?: return
        S5State.of(this).cableLine?.writeText(line + "\n")
    }

    private fun copy() {
        val line = UnifiedPush.address(this)?.toLine() ?: return
        val clip = ClipData.newPlainText("Tern push address", line)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        runOnUiThread { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
    }

    private fun show() = background {
        val state = S5State.of(this)
        val address = UnifiedPush.address(this)
        val lines = state.lines()
        val pushes = lines.filter { "\"push\"" in it }
        val text = buildString {
            appendLine("S5 push test")
            appendLine("Distributor: ${state.distributor ?: "none"}")
            appendLine(if (state.token != null && address == null) "Waiting for the distributor's answer" else "Endpoint: ${address?.endpoint ?: "none"}")
            appendLine("Fingerprint: ${address?.fingerprint ?: "none"}")
            appendLine("Line for the cable: ${if (state.cableLine?.exists() == true) "ready" else "not prepared"}")
            appendLine("Pushes so far: ${pushes.size}")
            appendLine()
            lines.takeLast(4).reversed().forEach { appendLine(brief(it)) }
        }
        runOnUiThread { status.text = text }
    }

    private fun brief(line: String): String = JSONObject(line).run {
        if (optString("kind") == "push") "push ${optString("result")} ${optString("reason")} ${optLong("decryptUs") / 1000} ms, deep ${optBoolean("deep")}"
        else "${optString("kind")}: ${optString("detail")}"
    }

    private fun dump(intent: Intent) {
        if (!intent.getBooleanExtra("dump", false)) return
        background { S5State.of(this).lines().forEach { Log.i(S5State.EVIDENCE, it) } }
    }

    private fun background(work: () -> Unit) = S5State.worker.execute(work)
}

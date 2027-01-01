package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** What the manifests and the build say, read as text: which build may do what. */
class BuildRulesTest {
    private val root = File(checkNotNull(System.getProperty("tern.root")))

    private fun text(path: String) = File(root, path).readText()

    @Test
    fun `real machines are a matter of the release build alone`() {
        val build = text("app/build.gradle.kts")
        val types = build.substringAfter("buildTypes {").substringBefore("packaging {")
        assertEquals(1, Regex("realMachines\\.toString\\(\\)").findAll(build).count())
        val release = types.substringAfter("release {").substringBefore("create(\"bench\")")
        assertTrue("realMachines.toString()" in release && "if (realMachines) \"network_security_real\" else \"network_security\"" in release)
        for (other in listOf(types.substringAfter("debug {").substringBefore("release {"), types.substringAfter("create(\"bench\")"))) {
            assertTrue("buildConfigField(\"boolean\", \"REAL_MACHINES\", \"false\")" in other, other)
            assertEquals(listOf("network_security"), Regex("manifestPlaceholders\\[\"networkSecurity\"\\] = \"(\\w+)\"").findAll(other).map { it.groupValues[1] }.toList(), other)
        }
        assertTrue(File(root, "app/src/release/res/xml/network_security_real.xml").exists())
        for (set in listOf("main", "debug", "bench")) assertFalse(File(root, "app/src/$set/res/xml/network_security_real.xml").exists(), set)
        val closed = text("app/src/main/res/xml/network_security.xml")
        assertTrue("<base-config cleartextTrafficPermitted=\"false\"" in closed)
        // The sandbox, and a page of a machine through the tunnel: both end on this phone.
        assertEquals(listOf("127.0.0.1", "localhost"), Regex("<domain [^>]*>([^<]+)<").findAll(closed).map { it.groupValues[1] }.toList())
    }

    @Test
    fun `nothing of the push spike is in any manifest, and only the first screen is open to others`() {
        val main = text("app/src/main/AndroidManifest.xml")
        assertEquals(1, Regex("android:exported=\"true\"").findAll(main).count())
        // Three services, for reading aloud, for notifications the user has turned on and for the app's own update, and nothing else that runs on its own.
        assertEquals(3, Regex("<service").findAll(main).count())
        assertTrue("<service android:name=\"dev.terncode.feature.voice.AloudService\" android:exported=\"false\" android:foregroundServiceType=\"mediaPlayback\" />" in main)
        assertTrue("<service android:name=\".live.WatchService\" android:exported=\"false\" android:foregroundServiceType=\"specialUse\">" in main)
        assertTrue("<service android:name=\".live.UpdateJob\" android:exported=\"false\" android:permission=\"android.permission.BIND_JOB_SERVICE\" />" in main)
        assertEquals(2, Regex("foregroundServiceType").findAll(main).count())
        assertEquals(listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "FOREGROUND_SERVICE_SPECIAL_USE", "POST_NOTIFICATIONS"), Regex("android\\.permission\\.(FOREGROUND_SERVICE\\w*|POST_NOTIFICATIONS|WAKE_LOCK|RECEIVE_BOOT_COMPLETED)").findAll(main).map { it.groupValues[1] }.toList())
        for (dir in listOf("feature", "core", "data", "design-system", "app/src")) {
            val others = File(root, dir).walkTopDown().onEnter { it.name != "build" }.filter { it.name == "AndroidManifest.xml" && it != File(root, "app/src/main/AndroidManifest.xml") }
            for (m in others) assertFalse("<service" in m.readText() || "FOREGROUND_SERVICE" in m.readText(), m.path)
        }
        assertEquals(listOf(".live.ThreadsWidget" to "false", ".live.UsageWidget" to "false", ".widgets.HomeWidgetProvider" to "false", ".widgets.HomeWidgetReceiver" to "false", ".live.UpdateAnswer" to "false", ".live.StopCopy" to "false", ".live.Updated" to "false"), Regex("<receiver android:name=\"([^\"]+)\" android:exported=\"([a-z]+)\"").findAll(main).map { it.groupValues[1] to it.groupValues[2] }.toList())
        assertEquals(7, Regex("<receiver").findAll(main).count())
        val bench = text("app/src/bench/AndroidManifest.xml")
        assertFalse("s5" in bench.lowercase() || "<receiver" in bench || "unifiedpush" in bench || "<queries" in bench, bench)
    }

    @Test
    fun `extras of an intent change the data in the bench build only`() {
        for (m in listOf("inbox/src/plain/kotlin/dev/terncode/feature/inbox/InboxStart.kt", "composer/src/plain/kotlin/dev/terncode/feature/composer/ComposerStart.kt", "thread/src/plain/kotlin/dev/terncode/feature/thread/ThreadStart.kt")) {
            assertFalse(Regex("Extra\\(").containsMatchIn(text("feature/$m")), m)
        }
        val activity = text("app/src/main/kotlin/dev/terncode/MainActivity.kt")
        assertEquals(1, Regex("Extra\\(").findAll(activity).count())
        assertTrue("packageName.endsWith(\".bench\") && intent.getBooleanExtra(\"strict\"" in activity)
        for (module in listOf("inbox", "composer", "thread")) {
            assertFalse(Regex("\"(main|release|debug)\"[^\\n]*src/fake").containsMatchIn(text("feature/$module/build.gradle.kts")), module)
        }
    }
}

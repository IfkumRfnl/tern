plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Every test JVM small and single-threaded in GC unless its module asks for more (20 modules had no cap: G1 with a
// quarter of the RAM and a GC thread per core each). A module's own settings run after this one and win.
// The slow tier: self-tests of the test kit, performance checks, the CLI's own tests, and the app's tests again for the
// bench build. Only with `-Pslow` (before a release, or when their area changes); see tasks/README.md.
val slow = providers.gradleProperty("slow").isPresent

subprojects {
    tasks.withType<Test>().configureEach {
        if (maxHeapSize == null) maxHeapSize = "384m"
        jvmArgs("-XX:+UseSerialGC", "-Xms32m")
        if (slow) systemProperty("tern.slow", "true")
    }
    tasks.matching { it.name == "testBenchUnitTest" }.configureEach { enabled = slow }
}

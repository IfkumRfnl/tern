// Patches as T3 sends them: files, hunks, lines (PLAN.md 3.10, M7). Plain JVM, no dependencies.
import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(3)
    maxHeapSize = "384m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    val fixtures = rootProject.layout.projectDirectory.dir("fixtures/diff").asFile
    inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("tern.fixtures.diff", fixtures.path)
    testLogging { showStandardStreams = true }
}

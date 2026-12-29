import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// How a feature speaks to a machine: one question and its answer, or a stream. It knows no network.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(libs.serialization.json)
    api(libs.coroutines.core)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(5)
    maxHeapSize = "512m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
}

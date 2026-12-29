// T3 account sign-in and T3 Connect (T-0601, PLAN.md 4.4.6 to 4.4.10). Plain JVM, no screens. Lazy.
import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(project(":data:connect"))
    testImplementation(testFixtures(project(":data:connect")))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(8)
    maxHeapSize = "384m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    systemProperty("junit.jupiter.execution.timeout.default", "60 s")
}

import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(project(":core:sync"))
    api(project(":core:calls"))
    api(project(":data:connect")) // proofs, secrets, pairing links
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    testImplementation(project(":core:testing"))
    testImplementation(testFixtures(project(":data:store")))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(if (providers.systemProperty("tern.sandbox").isPresent) 25 else 5)
    maxHeapSize = "384m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    systemProperty("junit.jupiter.execution.timeout.default", "120 s")
    systemProperty("tern.root", rootProject.layout.projectDirectory.asFile.path)
    // -Dtern.sandbox=true runs the tests against the isolated server too; it must be running.
    providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> systemProperty(key, value) }
    // Nothing of a surrounding T3 or agent session reaches the tests or what they start.
    environment = environment.filterKeys { !it.startsWith("T3CODE_") && !it.startsWith("CLAUDE") }
    testLogging { showStandardStreams = true }
}

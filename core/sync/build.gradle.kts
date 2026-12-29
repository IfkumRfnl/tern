import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(project(":core:protocol"))
    testImplementation(project(":core:testing"))
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(8)
    maxHeapSize = "512m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> systemProperty(key, value) }
    systemProperty("tern.api", layout.projectDirectory.file("api/sync.api").asFile.path)
    inputs.file("api/sync.api").withPathSensitivity(PathSensitivity.RELATIVE)
    testLogging { showStandardStreams = true }
}

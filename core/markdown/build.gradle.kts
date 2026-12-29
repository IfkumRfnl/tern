import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    implementation(libs.commonmark)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.strikethrough)
    implementation(libs.commonmark.tasks)
    implementation(libs.commonmark.autolink)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(8)
    maxHeapSize = "512m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> systemProperty(key, value) }
    val fixtures = rootProject.layout.projectDirectory.dir("fixtures/markdown").asFile
    inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("tern.fixtures.markdown", fixtures.path)
    systemProperty("tern.api", layout.projectDirectory.file("api/markdown.api").asFile.path)
    inputs.files("api/markdown.api").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("tern.timings.file", layout.buildDirectory.file("timings.txt").get().asFile.path)
    testLogging { showStandardStreams = true }
}

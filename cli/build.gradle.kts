import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

application {
    applicationName = "tern"
    mainClass = "dev.terncode.cli.MainKt"
    applicationDefaultJvmArgs = listOf("-Xmx256m")
}

dependencies {
    implementation(project(":core:protocol"))
    implementation(libs.serialization.json)
    implementation(libs.coroutines.core)
    implementation(libs.okhttp)
    implementation(project(":data:connect"))
    testImplementation(testFixtures(project(":data:connect")))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // A scripted run that loops ends here and not with the machine.
    timeout = Duration.ofMinutes(10)
    systemProperty("junit.jupiter.execution.timeout.default", "120 s")
    val root = rootProject.layout.projectDirectory
    inputs.dir(root.dir("fixtures")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(root.file("scripts/tern.ps1")).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("tern.root", root.asFile.path)
}

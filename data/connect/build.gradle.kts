import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(libs.serialization.json)
    api(libs.okhttp)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // A scripted run that loops ends here and not with the machine.
    timeout = Duration.ofMinutes(10)
    systemProperty("junit.jupiter.execution.timeout.default", "120 s")
    val root = rootProject.layout.projectDirectory
    systemProperty("tern.node", root.file("tools/toolchain/node/node.exe").asFile.path)
    systemProperty("tern.oracle", root.dir("tools/toolchain/oracle/packages/shared").asFile.path)
    systemProperty("tern.oracle.script", layout.projectDirectory.file("src/test/oracle/verify-dpop.mjs").asFile.path)
    inputs.dir(layout.projectDirectory.dir("src/test/oracle")).withPathSensitivity(PathSensitivity.RELATIVE)
}

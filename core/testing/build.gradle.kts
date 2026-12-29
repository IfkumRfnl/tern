import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    // The suites are abstract JUnit classes in the main source set: the module under test subclasses them.
    api(libs.junit.jupiter)
    implementation(libs.serialization.json)
    testImplementation(libs.junit.launcher)
}

// Goldens and recordings travel as resources, so a module that runs the suites needs no paths.
val goldens = tasks.register<Sync>("goldens") {
    from(rootProject.layout.projectDirectory.dir("fixtures")) { include("core/**", "sessions/**", "frames/**") }
    into(layout.buildDirectory.dir("goldens/fixtures"))
}
sourceSets.main { resources.srcDir(files(layout.buildDirectory.dir("goldens")).builtBy(goldens)) }

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(if (providers.gradleProperty("tern.oracle").isPresent) 25 else 12)
    exclude("**/*SelfTest\$*.class") // suites on purpose without a core; the self tests run them
    maxHeapSize = "512m"
    val root = rootProject.layout.projectDirectory
    systemProperty("tern.root", root.asFile.path)
    providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> systemProperty(key, value) }
    // -Ptern.oracle runs the suites against T3's own client through Node, see OracleCore.
    systemProperty("tern.oracle", providers.gradleProperty("tern.oracle").isPresent.toString())
    inputs.files(root.dir("tools/oracle").asFileTree).withPathSensitivity(PathSensitivity.RELATIVE)
    testLogging { showStandardStreams = true }
}

// Thread screen: timeline, work groups, code and diff views, top bar, workspace sheet, run strip (T-0302).
// Start-up set.
import java.time.Duration

plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.thread"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
    buildFeatures { compose = true }
    buildTypes {
        create("bench") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
    sourceSets {
        // Made-up data: for the tests and the bench build, never for release.
        maybeCreate("bench").kotlin.directories.add("src/fake/kotlin")
        getByName("test").kotlin.directories.add("src/fake/kotlin")
        // No thread source outside the bench build yet.
        getByName("debug").kotlin.directories.add("src/plain/kotlin")
        getByName("release").kotlin.directories.add("src/plain/kotlin")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.useJUnitPlatform()
            it.maxHeapSize = "640m"
            it.jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
            it.timeout.set(Duration.ofMinutes(8))
            val fixtures = rootProject.layout.projectDirectory.dir("fixtures")
            it.inputs.dir(fixtures.dir("core")).withPathSensitivity(PathSensitivity.RELATIVE)
            it.systemProperty("tern.fixtures", fixtures.asFile.path)
            it.systemProperty("tern.counts", layout.buildDirectory.file("counts.txt").get().asFile.path)
            it.testLogging { showStandardStreams = true }
        }
    }
}

dependencies {
    api(project(":design"))
    api(project(":core:sync"))
    api(project(":core:markdown"))
    implementation(libs.activity.compose)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

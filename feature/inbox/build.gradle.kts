// Inbox, command bar, search and the environments sheet (T-0202). Start-up set.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.inbox"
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
        // The app's back stack and feature registry are plain Kotlin and are tested here, with the inbox they start.
        getByName("test").kotlin.directories.add("../../app/src/main/kotlin/dev/terncode/nav")
        // No source of rows yet outside the bench build: an empty inbox.
        getByName("debug").kotlin.directories.add("src/plain/kotlin")
        getByName("release").kotlin.directories.add("src/plain/kotlin")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            it.systemProperty("tern.fixtures", rootProject.layout.projectDirectory.dir("fixtures").asFile.path)
            it.inputs.dir(rootProject.layout.projectDirectory.dir("fixtures/core")).withPathSensitivity(PathSensitivity.RELATIVE)
        }
    }
}

dependencies {
    api(project(":design"))
    api(project(":core:sync"))
    implementation(libs.activity.compose)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

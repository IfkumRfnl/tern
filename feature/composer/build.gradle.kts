// Composer, run settings, approvals and questions, new thread (T-0401). Start-up set.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.composer"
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
        // The inbox's check of a command must say the same as the one in :design until it uses it (see the report of T-0401).
        getByName("test").kotlin.directories.add("../inbox/src/main/kotlin/dev/terncode/feature/inbox/model")
        // No source outside the bench build yet: nothing to choose from.
        getByName("debug").kotlin.directories.add("src/plain/kotlin")
        getByName("release").kotlin.directories.add("src/plain/kotlin")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            it.systemProperty("tern.fixtures", rootProject.layout.projectDirectory.dir("fixtures").asFile.path)
            it.inputs.dir(rootProject.layout.projectDirectory.dir("fixtures")).withPathSensitivity(PathSensitivity.RELATIVE)
        }
        // The sheet is composed without a screen to count what that costs (SheetCostTest).
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":design"))
    api(project(":core:sync"))
    implementation(libs.activity.compose)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

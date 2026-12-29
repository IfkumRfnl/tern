// Dictation: recording, transcription, its settings. Lazy.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.voice"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
    buildFeatures { compose = true }
    buildTypes {
        create("bench") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
    testOptions { unitTests.all { it.useJUnitPlatform() } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
}

dependencies {
    api(project(":design"))
    api(project(":core:calls"))
    // What is read of a reply.
    implementation(project(":core:markdown"))
    implementation(libs.activity.compose)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

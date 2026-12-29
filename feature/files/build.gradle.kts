// Files of a machine: tree, search, viewers. Lazy.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.files"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
    buildFeatures { compose = true }
    buildTypes {
        create("bench") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    testOptions { unitTests.all { it.useJUnitPlatform() } }
}

dependencies {
    api(project(":design"))
    api(project(":core:calls"))
    implementation(project(":feature:prose"))
    implementation(project(":core:markdown"))
    implementation(libs.activity.compose)
    // Only archives with an encrypted entry go through it.
    implementation(libs.zip4j)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

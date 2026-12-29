// Pages of a machine, on this phone and in its own browser. Lazy.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.browser"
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
    implementation(libs.activity.compose)
    implementation(libs.webkit)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

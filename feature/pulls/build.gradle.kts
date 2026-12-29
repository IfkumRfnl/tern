// Pull requests: list, one of them, its changes, review and merge. Lazy.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode.feature.pulls"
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
    implementation(project(":feature:review"))
    implementation(libs.activity.compose)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

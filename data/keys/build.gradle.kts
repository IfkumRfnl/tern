// The phone's keys, in the Android Keystore.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
}

android {
    namespace = "dev.terncode.keys"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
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
    api(project(":data:connect")) // ProofKey
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

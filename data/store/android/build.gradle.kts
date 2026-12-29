// The store's two files on Android, on the platform's own SQLite.
plugins {
    id("com.android.library") // on the classpath through the root project, same AGP
}

android {
    namespace = "dev.terncode.store.android"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 29 }
    buildTypes {
        create("bench") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
}

dependencies {
    api(project(":data:store"))
    implementation(libs.sqldelight.android)
}

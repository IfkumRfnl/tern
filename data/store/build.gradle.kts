import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
    `java-test-fixtures`
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

// Two files, so that a cache can be thrown away without touching a message or a token. The dialect is that of Android 10.
sqldelight {
    databases {
        create("CacheDb") {
            packageName = "dev.terncode.store.cache"
            srcDirs("src/main/cache")
        }
        create("UserDb") {
            packageName = "dev.terncode.store.user"
            srcDirs("src/main/user")
        }
    }
}

dependencies {
    api(project(":core:sync"))
    api(libs.sqldelight.runtime)
    implementation(libs.serialization.json)
    testImplementation(project(":core:testing"))
    testFixturesApi(libs.sqldelight.jvm)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    timeout = Duration.ofMinutes(10)
    maxHeapSize = "384m"
    jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
    systemProperty("junit.jupiter.execution.timeout.default", "120 s")
    providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> systemProperty(key, value) }
    testLogging { showStandardStreams = true }
}

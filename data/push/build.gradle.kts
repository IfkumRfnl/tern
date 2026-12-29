import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// The sender and report of spike S5. PC only, never part of the app.
val spike: SourceSet = sourceSets.create("spike")

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_21 }
    val main = target.compilations["main"]
    val tool = target.compilations["spike"].apply { associateWith(main) }
    target.compilations["test"].associateWith(tool)
}
java { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }

dependencies {
    api(libs.serialization.json)
    "spikeImplementation"(libs.serialization.json)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test { useJUnitPlatform() }

val spikeJar = tasks.register<Jar>("spikeJar") {
    archiveClassifier = "spike"
    from(spike.output)
}

// scripts\push-spike.ps1 runs java on this folder.
tasks.register<Sync>("spikeTool") {
    from(spikeJar, tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("spike-tool"))
}

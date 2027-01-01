import java.time.Duration

/**
 * Whether the release build may speak to the user's own machines (HostPolicy.Real). The lead sets it, after the review of
 * T-0502. No other build ever may, whatever stands here. Goes with the network security configuration of the release build.
 */
val realMachines = true

/** Whether the release build offers T3 sign-in and T3 Connect. On since 2026-12-01: the reviews (T-0601r, T-0601s) are dealt with and S3 has passed its hour (docs/decisions/015). */
val t3Connect = true

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terncode"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.terncode.android"
        minSdk = 29
        targetSdk = 36
        // One number to change for a release: 0.1.0 is 100, 1.2.3 is 10203. scripts/release.sh makes the release.
        versionName = "0.2.2"
        versionCode = versionName!!.split('.').fold(0) { sum, part -> sum * 100 + part.toInt() }
        // The few small libraries of Compose and the camera; the app has none of its own.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The S4 spike names the fonts dev.terncode.R.font.*; they moved to :design.
    sourceSets { maybeCreate("bench").res.directories.add(rootProject.file("design-system/src/spikeAlias/res").path) }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "REAL_MACHINES", "false")
            buildConfigField("boolean", "T3_CONNECT", "false")
            manifestPlaceholders["networkSecurity"] = "network_security"
        }
        release {
            buildConfigField("boolean", "REAL_MACHINES", realMachines.toString())
            buildConfigField("boolean", "T3_CONNECT", t3Connect.toString())
            manifestPlaceholders["networkSecurity"] = if (realMachines) "network_security_real" else "network_security"
            isMinifyEnabled = true
            isShrinkResources = true
            // Whoever builds it signs with their own debug key; scripts/release.sh signs what is released with the app's key.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("bench") {
            initWith(getByName("release"))
            applicationIdSuffix = ".bench"
            buildConfigField("boolean", "REAL_MACHINES", "false")
            buildConfigField("boolean", "T3_CONNECT", "false")
            manifestPlaceholders["networkSecurity"] = "network_security"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isProfileable = true
        }
    }
    packaging { resources.excludes += setOf("META-INF/*.version", "kotlin/**", "DebugProbesKt.bin") }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.useJUnitPlatform()
            it.maxHeapSize = "512m"
            it.jvmArgs("-XX:+UseSerialGC", "-Xms32m") // the build machine is short on memory
            it.timeout.set(Duration.ofMinutes(if (providers.systemProperty("tern.sandbox").isPresent) 15 else 5))
            it.systemProperty("junit.jupiter.execution.timeout.default", "120 s")
            it.systemProperty("tern.root", rootProject.layout.projectDirectory.asFile.path)
            // -Dtern.sandbox=true runs the tests against the isolated server too; it must be running.
            providers.systemPropertiesPrefixedBy("tern.").get().forEach { (key, value) -> it.systemProperty(key, value) }
            it.environment = it.environment.filterKeys { key -> !key.startsWith("T3CODE_") && !key.startsWith("CLAUDE") }
            it.testLogging { showStandardStreams = true }
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
}

val ternCli = configurations.create("ternCli") {
    isCanBeConsumed = false
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}

dependencies {
    implementation(project(":design"))
    implementation(project(":feature:inbox"))
    implementation(project(":feature:composer"))
    implementation(project(":feature:thread"))
    implementation(project(":feature:account"))
    implementation(project(":feature:review"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:render"))
    implementation(project(":feature:browser"))
    implementation(project(":feature:voice"))
    implementation(project(":feature:camera"))
    implementation(project(":feature:workflows"))
    implementation(project(":feature:issues"))
    implementation(project(":feature:tasks"))
    implementation(project(":feature:terminal"))
    implementation(project(":feature:projects"))
    implementation(project(":feature:git"))
    implementation(project(":feature:files"))
    implementation(project(":feature:pulls"))
    implementation(project(":feature:prose"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:usage"))
    implementation(project(":feature:cards"))
    implementation(project(":core:sync"))
    implementation(project(":core:calls"))
    implementation(project(":data:net"))
    implementation(project(":data:account"))
    implementation(project(":data:keys"))
    implementation(project(":data:store:android"))
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.profileinstaller)
    "benchImplementation"(project(":data:push"))
    ternCli(project(":cli"))
    testImplementation(testFixtures(project(":data:store")))
    testImplementation(testFixtures(project(":data:connect")))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

// S1: the synthetic thread fixtures are generated by :cli at build time (the long one is over 2 MB) and packaged
// as assets of the bench build only.
abstract class GenerateThreads : DefaultTask() {
    @get:Classpath abstract val tool: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Internal abstract val root: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction
    fun generate() {
        exec.javaexec {
            mainClass = "dev.terncode.cli.MainKt"
            classpath = tool
            workingDir = root.get().asFile
            maxHeapSize = "512m"
            args("gen", "all", "--out", output.dir("s1").get().asFile.path)
        }
    }
}

val generateThreads = tasks.register<GenerateThreads>("generateS1Threads") {
    tool.from(ternCli)
    root = rootProject.layout.projectDirectory
}

// The notices of what the app is made with, for its own page of them.
abstract class NoticeAsset : DefaultTask() {
    @get:InputFile abstract val notice: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        notice.get().asFile.copyTo(output.file("NOTICE").get().asFile, overwrite = true)
    }
}

val noticeAsset = tasks.register<NoticeAsset>("noticeAsset") { notice = rootProject.layout.projectDirectory.file("NOTICE") }

androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(noticeAsset, NoticeAsset::output) }
    // The gate runs the unit tests of the build that goes to the phone.
    beforeVariants(selector().withBuildType("bench")) { it.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = true }
    onVariants(selector().withBuildType("bench")) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(generateThreads, GenerateThreads::output)
    }
}

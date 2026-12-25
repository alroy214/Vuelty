plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}
// Explicit source-review candidate only; ordinary builds remain fixed OFF.
val inferenceAcceptance = providers.gradleProperty("vueltyEngineInferenceAcceptance").orElse("false").get()
require(inferenceAcceptance in setOf("false", "true")) { "Invalid engine inference acceptance gate" }

android {
    namespace = "com.vuelty.travel.engine"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vuelty.travel.engine.preview"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-runtime-preview"
        buildConfigField("boolean", "ENGINE_INFERENCE_ACCEPTANCE", inferenceAcceptance)
        manifestPlaceholders["engineInferenceMode"] = if (inferenceAcceptance == "true") "v3-enabled" else "v3-disabled"
    }
    buildFeatures { aidl = true; buildConfig = true }
    testOptions {
        unitTests.all { it.systemProperty("vuelty.engine.acceptance.expected", inferenceAcceptance) }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    // Same runtime already used by the AI Preview. Model weights are not dependencies.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    testImplementation("junit:junit:4.13.2")
}
// The isolated V3 Binder is available only in explicit reviewed acceptance builds.
// No signing configuration or publish task. This project is not part of :app.
// CI-only input inventory for exact merged native payload verification.
val releaseRuntimeInputs = providers.provider { configurations.getByName("releaseRuntimeClasspath").files }
tasks.register("recordReleaseRuntimeInputs") {
    val destination = layout.buildDirectory.file("engine-runtime-inputs.txt")
    outputs.file(destination)
    inputs.files(releaseRuntimeInputs)
    doLast {
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        file.writeText(releaseRuntimeInputs.get().map { it.absolutePath }.sorted().joinToString("\n", postfix = "\n"))
    }
}

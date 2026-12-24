plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}
android {
    namespace = "com.vuelty.travel.engine"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vuelty.travel.engine.preview"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-runtime-preview"
    }
    buildFeatures { aidl = true }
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
// No Binder inference or prompt access is exposed; internal adapter only.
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

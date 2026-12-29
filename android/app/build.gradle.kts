plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose"); id("com.google.devtools.ksp") }
// Distribution identity is opt-in. This module does not configure any signing key.
val appVersion = "0.3.0"
val legacyVersionCode = 3
val distributionChannel = providers.gradleProperty("vueltyChannel").orNull
val distributionCodeInput = providers.gradleProperty("vueltyVersionCode").orNull
val distributionVersionCode = distributionCodeInput?.toIntOrNull()
require(distributionChannel == null || distributionChannel in setOf("preview", "stable")) {
    "Unsupported Vuelty distribution channel."
}
require((distributionChannel == null) == (distributionCodeInput == null)) {
    "Supply the Vuelty distribution channel and Android version code together."
}
require(distributionChannel == null || (distributionVersionCode ?: 0) in (legacyVersionCode + 1)..2_100_000_000) {
    "Distribution Android version code must be greater than the legacy version code."
}

// The default and explicit none mode remain engine-free. The explicit preview
// mode can be selected by a reviewed official Preview candidate; model weights
// remain separate, and neither configuration nor build initiates a download.
val modelRuntime = providers.gradleProperty("vueltyModelRuntime").orElse("none").get()
require(modelRuntime in setOf("none", "lab", "preview")) {
    "Unsupported Vuelty model runtime. Use none (default), lab, or preview."
}
require(modelRuntime == "none" || distributionChannel != "stable") {
    "The on-device model runtime may not target Stable."
}
require(modelRuntime != "preview" || distributionChannel == "preview") {
    "The official Preview runtime requires an explicit Preview distribution identity."
}
val localModelInDebug = modelRuntime != "none"
val localModelInRelease = localModelInDebug && distributionChannel == "preview"

// Source-review opt-in only; never add the translation SDK to ordinary or Stable builds.
val itineraryMlKitReview = providers.gradleProperty("vueltyItineraryMlKitReview").orElse("false").get()
require(itineraryMlKitReview in setOf("false", "true")) { "Invalid itinerary translation review flag." }
require(itineraryMlKitReview != "true" || distributionChannel == "preview") {
    "The ML Kit review requires an explicit Preview distribution identity."
}
val itineraryMlKitEnabled = itineraryMlKitReview == "true"

val preferencesRevision = rootProject.file("shared-preferences.rev").readText().trim()
require(preferencesRevision.matches(Regex("[0-9a-f]{40}"))) { "Invalid shared preferences revision" }
val sharedSource = rootProject.file(".gradle/vuelty-preferences/$preferencesRevision/shared")
val preferencesSource = sharedSource.resolve("android-preferences/src/main/java")
val appearanceSource = sharedSource.resolve("android-appearance/src/main/kotlin")
require(
    preferencesSource.resolve("com/alroy/foundation/preferences/PreferencePolicy.java").isFile &&
        appearanceSource.resolve("com/alroy/foundation/appearance/AppearancePanel.kt").isFile
) {
    "Shared preferences are not provisioned. Run bash scripts/bootstrap-shared-preferences.sh from the repository root."
}

kotlin.sourceSets.getByName("main").kotlin.srcDir(appearanceSource)

android {
    sourceSets.getByName("main").java.srcDir(preferencesSource)
    if (itineraryMlKitEnabled) {
        sourceSets.getByName("main").java.srcDir("src/itineraryMlKit/java")
        sourceSets.getByName("test").java.srcDir("src/itineraryMlKitTest/java")
    } else {
        sourceSets.getByName("main").java.srcDir("src/withoutItineraryMlKit/java")
    }
    // Compile the same validation-only IPC contract as the independent engine, not its runtime.
    sourceSets.getByName("main").aidl.srcDir(rootProject.file("engine-companion/src/main/aidl"))
    // Keep the opt-in distribution APK online without widening Stable or local release builds.
    if (distributionChannel == "preview") {
        sourceSets.getByName("release") {
            manifest.srcFile(if (localModelInRelease) "src/previewDistribution/AndroidManifest.xml"
                else "src/previewDistribution/AndroidManifestNormal.xml")
            res.srcDir("src/previewDistribution/res")
        }
    }
    namespace = "com.vuelty.travel"
    compileSdk = 36
    defaultConfig {
        applicationId = if (distributionChannel == "preview") "com.vuelty.travel.preview" else "com.vuelty.travel"
        minSdk = 26
        targetSdk = 35
        versionCode = distributionVersionCode ?: legacyVersionCode
        versionName = if (distributionChannel == "stable") appVersion else "$appVersion-preview"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (localModelInDebug) {
        sourceSets.getByName("test").java.srcDir("src/modelLabTest/java")
        sourceSets.getByName("androidTest").java.srcDir("src/modelLabAndroidTest/java")
    }

    sourceSets.getByName("debug").java.srcDir(
        if (localModelInDebug) "src/localTravelModel/java" else "src/withoutTravelModel/java",
    )
    sourceSets.getByName("release").java.srcDir(
        if (localModelInRelease) "src/localTravelModel/java" else "src/withoutTravelModel/java",
    )
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    buildTypes {
        getByName("debug") {
            manifestPlaceholders["vueltyEngineRuntime"] = if (localModelInDebug) "ai" else "normal"
            buildConfigField("boolean", "LOCAL_TRAVEL_ENGINE_AVAILABLE", localModelInDebug.toString())
            buildConfigField("boolean", "NORMAL_PREVIEW_PUBLIC_GUIDE_ENABLED", "false")
            buildConfigField("boolean", "GOOGLE_CALENDAR_PREVIEW_ENABLED",
                providers.gradleProperty("vueltyGoogleCalendarPreview").map { (it == "true").toString() }.getOrElse("false"))
        }
        getByName("release") {
            manifestPlaceholders["vueltyEngineRuntime"] = if (localModelInRelease) "ai" else "normal"
            if (distributionChannel == "preview") {
                manifestPlaceholders["vueltyPreviewNetworkPolicy"] =
                    if (localModelInRelease) "@xml/preview_ai_guide_network" else "@xml/preview_guide_network"
            }
            buildConfigField("boolean", "LOCAL_TRAVEL_ENGINE_AVAILABLE", localModelInRelease.toString())
            // Exact slim official Preview only; municipal evidence remains independently disabled.
            buildConfigField("boolean", "NORMAL_PREVIEW_PUBLIC_GUIDE_ENABLED",
                (distributionChannel == "preview" && modelRuntime == "none").toString())
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    if (itineraryMlKitEnabled) implementation("com.google.mlkit:translate:17.0.3")
    if (localModelInDebug) debugImplementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    if (localModelInRelease) releaseImplementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    implementation("androidx.room:room-runtime:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("com.google.android.gms:play-services-auth:22.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

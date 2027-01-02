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

// Explicit, reviewed build-only opt-in. No auth or network call at configuration/build time.
// Debug keeps the existing Google selected-file support. Signed Normal remains default-off.
val googleDrivePreviewInput = providers.gradleProperty("vueltyGoogleDrivePreview").orElse("false").get()
require(googleDrivePreviewInput in setOf("false", "true")) {
    "Use true or false for the Google Drive Preview option."
}
val googleDriveInRelease = googleDrivePreviewInput == "true"
require(!googleDriveInRelease || (distributionChannel == "preview" && modelRuntime == "none")) {
    "Google Drive opt-in is limited to the slim Normal Preview distribution."
}

// Separate build-only Calendar opt-in; both switches remain off by default.
val googleCalendarNormalPreviewInput = providers.gradleProperty("vueltyGoogleCalendarNormalPreview").orElse("false").get()
require(googleCalendarNormalPreviewInput in setOf("false", "true")) { "Use true or false for Google Calendar Normal Preview." }
val googleCalendarInRelease = googleCalendarNormalPreviewInput == "true"
require(!googleCalendarInRelease || (distributionChannel == "preview" && modelRuntime == "none")) {
    "Google Calendar opt-in is limited to the slim Normal Preview distribution."
}

// Reviewed first-party identity is independent of Drive/Calendar and off by default.
val accountPreviewInput = providers.gradleProperty("vueltyAccountPreview").orElse("false").get()
require(accountPreviewInput in setOf("false", "true"))
val accountInRelease = accountPreviewInput == "true"
require(!accountInRelease || (distributionChannel == "preview" && modelRuntime == "none")) {
    "Vuelty account is limited to the slim Normal Preview distribution."
}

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
    // Compile the same validation-only IPC contract as the independent engine, not its runtime.
    sourceSets.getByName("main").aidl.srcDir(rootProject.file("engine-companion/src/main/aidl"))
    // Keep the opt-in distribution APK online without widening Stable or local release builds.
    if (distributionChannel == "preview") {
        sourceSets.getByName("release") {
            manifest.srcFile(when {
                localModelInRelease -> "src/previewDistribution/AndroidManifest.xml"
                // Shared narrow removal of unused legacy Google Sign-In service for either modern AuthorizationClient.
                googleDriveInRelease || googleCalendarInRelease || accountInRelease -> "src/googleCalendarRelease/AndroidManifest.xml"
                else -> "src/previewDistribution/AndroidManifestNormal.xml"
            })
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
    // One implementation shared by Debug and the explicitly reviewed release variant.
    // Move the existing files (do not leave duplicate declarations in debug/release).
    sourceSets.getByName("debug").java.srcDir("src/googleDrive/java")
    sourceSets.getByName("release").java.srcDir(
        if (googleDriveInRelease) "src/googleDrive/java" else "src/withoutGoogleDrive/java",
    )
    if (googleDriveInRelease) sourceSets.getByName("release").res.srcDir("src/googleDriveRelease/res")
    // Debug sync, reviewed connection-only release UI and default-off stub stay isolated.
    sourceSets.getByName("debug").java.srcDir("src/googleCalendar/java")
    sourceSets.getByName("release").java.srcDir(
        if (googleCalendarInRelease) "src/googleCalendarRelease/java" else "src/withoutGoogleCalendar/java",
    )
    if (googleCalendarInRelease) sourceSets.getByName("release").res.srcDir("src/googleCalendarRelease/res")
    sourceSets.getByName("debug").java.srcDir("src/withoutVueltyAccount/java")
    sourceSets.getByName("release").java.srcDir(
        if (accountInRelease) "src/vueltyAccount/java" else "src/withoutVueltyAccount/java",
    )
    if (accountInRelease) sourceSets.getByName("release").res.srcDir("src/vueltyAccount/res")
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
                    when {
                        localModelInRelease -> "@xml/preview_ai_guide_network"
                        accountInRelease && googleDriveInRelease -> "@xml/preview_guide_account_drive_network"
                        accountInRelease && googleCalendarInRelease -> "@xml/preview_guide_account_calendar_network"
                        accountInRelease -> "@xml/preview_guide_account_network"
                        // Calendar adds only www.googleapis.com, already in the exact Drive policy.
                        // The union is therefore exactly the existing Drive allowlist, no extra host.
                        googleDriveInRelease && googleCalendarInRelease -> "@xml/preview_guide_google_drive_network"
                        googleDriveInRelease -> "@xml/preview_guide_google_drive_network"
                        googleCalendarInRelease -> "@xml/preview_guide_google_calendar_network"
                        else -> "@xml/preview_guide_network"
                    }
            }
            buildConfigField("boolean", "LOCAL_TRAVEL_ENGINE_AVAILABLE", localModelInRelease.toString())
            buildConfigField("boolean", "GOOGLE_CALENDAR_PREVIEW_ENABLED", googleCalendarInRelease.toString())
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
    if (accountInRelease) {
        releaseImplementation(platform("com.google.firebase:firebase-bom:35.3.0"))
        releaseImplementation("com.google.firebase:firebase-auth")
        releaseImplementation("androidx.credentials:credentials:1.3.0")
        releaseImplementation("androidx.credentials:credentials-play-services-auth:1.3.0")
        releaseImplementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    }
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
    if (googleDriveInRelease || googleCalendarInRelease) releaseImplementation("com.google.android.gms:play-services-auth:22.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

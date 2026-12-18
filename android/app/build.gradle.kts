plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose"); id("com.google.devtools.ksp") }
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
    namespace = "com.vuelty.travel"
    compileSdk = 35
    defaultConfig { applicationId = "com.vuelty.travel"; minSdk = 26; targetSdk = 35; versionCode = 3; versionName = "0.3.0-preview"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        getByName("debug") {
            buildConfigField("boolean", "GOOGLE_CALENDAR_PREVIEW_ENABLED",
                providers.gradleProperty("vueltyGoogleCalendarPreview").map { (it == "true").toString() }.getOrElse("false"))
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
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
    implementation("androidx.compose.material:material-icons-extended")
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

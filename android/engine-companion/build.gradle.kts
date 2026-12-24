plugins { id("com.android.application") version "8.11.1" }

android {
    namespace = "com.vuelty.travel.engine"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vuelty.travel.engine.preview"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-handshake-preview"
    }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies { testImplementation("junit:junit:4.13.2") }
// Deliberately no model or runtime dependency: protocol 1 is handshake only.
// No signing configuration or publish task. This project is not part of :app.

# vuelty. Travel Calendar

Discover. Plan. Experience.

Android-first native Kotlin + Jetpack Compose. Early preview, not a production travel planner.

- android/: native application, API 26+, target 35, Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, JDK 17.
- prototype/: standalone interactive web reference.
- GitHub Actions builds and tests a debug APK. Main previews are also available as direct APK downloads under Releases.

APK and artifact names include the app version and the GitHub Actions build number:

- Main: `Vuelty-Preview-v0.3.0-build-17.apk`
- Pull request: `Vuelty-PR34-v0.3.0-build-17.apk`
- Other branch: `Vuelty-Branch-v0.3.0-build-17.apk`

These names describe the source of a debug preview, not a production release.

Open android/ in Android Studio with SDK 35 and Gradle 8.9, or run gradle testDebugUnitTest lintDebug assembleDebug there.

Demo itinerary June 5–8, 2023; times and bookings are illustrative. No live bookings, ticket codes, network permission or cloud AI. Local deterministic text import does not invent arrival time. Map and wallet are placeholders until verified data and provider integration. No production signing. The PRD and UI binary originals remain in the local starter archive pending upload.

# vuelty. Travel Calendar

Discover. Plan. Experience.

Android-first native Kotlin + Jetpack Compose. Early preview, not a production travel planner.

- android/: native application, API 26+, target 35, Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, JDK 17.
- prototype/: standalone interactive web reference.
- GitHub Actions builds, tests and publishes a debug APK artifact.

Run `bash scripts/bootstrap-shared-preferences.sh` from the repository root to populate the pinned Pointify preferences and appearance modules (on Windows, use Git Bash). The same exact revision is used in CI. Then open android/ in Android Studio with SDK 35 and Gradle 8.9, or run gradle testDebugUnitTest lintDebug assembleDebug there.

Demo itinerary June 5–8, 2023; times and bookings are illustrative. No live bookings, ticket codes, network permission or cloud AI. Local deterministic text import does not invent arrival time. Map and wallet are placeholders until verified data and provider integration. No production signing. The PRD and UI binary originals remain in the local starter archive pending upload.

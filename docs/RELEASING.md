# Vuelty Android releases

| Channel | Source | Application ID | GitHub release |
| --- | --- | --- | --- |
| PR Preview | Latest successful commit of an open same-repository pull request | `com.vuelty.travel.preview` | `pr-<pr>-preview-<build>`, non-latest prerelease |
| Main Preview | Successful Android Preview run for the current main commit | `com.vuelty.travel.preview` | `main-preview-<build>`, non-latest prerelease |
| Stable | Explicit dispatch on main with a successful current main run ID | `com.vuelty.travel` | `v<version>`, latest release |

The ordinary Android job runs lint and JVM tests, compiles the debug app and test APK, and retains a debug artifact for development. A separate job builds unsigned release candidates. The publisher uses only the matching successful GitHub workflow attempt, rechecks the source and current branch or PR head, and does not execute candidate code with signing secrets. It signs and verifies the APK certificate, then attaches the APK and checksum directly. The debug checks are not device or signed release runtime verification; run device smoke tests before declaring a stable build ready.

## One-time owner setup

1. Create two different permanent PKCS12 keys with alias `vuelty`, one Preview and one Stable. Do not reuse Pointify's keys. Back them up securely. For each different keystore, use `keytool -genkeypair -storetype PKCS12 -keystore <private-file>.p12 -alias vuelty -keyalg RSA -keysize 3072 -validity 10000` on a trusted machine. Use `keytool -exportcert -storetype PKCS12 -keystore <private-file>.p12 -alias vuelty -file vuelty-cert.der` to get the DER certificate.
2. Create GitHub environments `vuelty-preview-signing` and `vuelty-stable-signing` restricted to `main`; protect Stable with an owner reviewer. In each environment add its own `VUELTY_KEYSTORE_BASE64` and `VUELTY_STORE_PASSWORD` secrets and the corresponding `VUELTY_CERT_SHA256` variable (the 64-character SHA-256 of the exported DER certificate). Never put keys or passwords in Git or chat.
3. After merging the workflow, set repository variable `VUELTY_SIGNED_PREVIEW_ENABLED=true` when the Preview environment is ready. This enables signed Preview publishing and disables new legacy debug releases on main. Existing releases and CI artifacts remain available.
4. Validate Preview signing and an on-device update with two consecutive builds. For Stable, bump the version in Gradle for each new release, test on a device, then dispatch **Publish signed Vuelty APK** on main with the successful current main Android Preview run ID. An existing tag is not overwritten.

Old debug APKs use a different certificate; the signed Preview installs alongside them. Back up any test data before replacing the legacy debug install with Stable.

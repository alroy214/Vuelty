# Vuelty Android releases

| Channel | Source | Application ID | GitHub release |
| --- | --- | --- | --- |
| PR Preview | Latest successful commit of an open same-repository pull request | `com.vuelty.travel.preview` | `pr-<pr>-preview-<build>`, non-latest prerelease |
| Main Preview | Successful Android Preview run for the current main commit | `com.vuelty.travel.preview` | `main-preview-<build>`, non-latest prerelease |
| Stable | Explicit dispatch on main with a successful current main run ID | `com.vuelty.travel` | `v<version>`, latest release |

The ordinary Android job runs lint and JVM tests, compiles the debug app and test APK, and retains a debug artifact for development. A separate job builds unsigned release candidates. The publisher uses only the matching successful GitHub workflow attempt, rechecks the source and current branch or PR head, and does not execute candidate code with signing secrets. It signs and verifies the APK certificate, then attaches the APK and checksum directly. The debug checks are not device or signed release runtime verification; run device smoke tests before declaring a stable build ready.

## One-time owner setup

- Use the existing shared **official** signing entry, not a new Vuelty key and not the separate Pointify PR Preview signer. Verify its DER certificate SHA-256 against a trusted known official APK or the owner-maintained official fingerprint before configuring it. If an existing Stable Vuelty APK has a different certificate, stop rather than overwrite its update path.
- Configure `vuelty-preview-signing` and `vuelty-stable-signing` to allow only `main`, with required owner review in **both**. The owner configures the same official `VUELTY_KEYSTORE_BASE64` and `VUELTY_STORE_PASSWORD` secrets separately in the protected environments. Use repository variables `VUELTY_OFFICIAL_KEY_ALIAS` and `VUELTY_OFFICIAL_CERT_SHA256` for the same alias and pin in both channels; never create environment variables that shadow them. The private key and passwords never belong in Git, logs, chat, or shared workflow artifacts.
- Keep `VUELTY_SIGNED_PREVIEW_ENABLED` unset until the workflow has merged and the protected configuration is verified. When first enabled, the legacy debug publication on main stops. Existing public assets are not rewritten.
- Verify the first signed Preview and a second consecutive signed Preview on-device. Stable is separate: bump the version, test on-device, then explicitly dispatch **Publish signed Vuelty APK** on main using the successful current main Android Preview run ID. An existing tag is never overwritten.

### Existing debug installs

The new signed Preview uses a separate application ID. It installs alongside old debug builds but does not update them or inherit their saved trips. A Stable APK with a different signer likewise cannot replace an installed debug APK in place. Leave the old app installed; if migration is needed, establish what the existing export covers and verify it before changing the old installation. The current backup omits some trip data; a full migration has not been proven.

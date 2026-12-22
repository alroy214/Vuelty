# Vuelty Preview server upgrade: phone and tablet acceptance

This checks a real **in-place update downloaded by Vuelty**. It is not a
rebuild, sideload of the target, restore, or proof of Stable compatibility.

## Inputs and gate

- Obtain owner-approved official signed baseline and newer target for the
  `com.vuelty.travel.preview` package. The baseline must already include the
  #221 Settings updater. Get the exact hashes and common signing certificate
  fingerprint independently from the approved protected signing records (#37).
- Both releases must be visible in the app's canonical GitHub Releases feed as
  non-draft `main-preview-N` prereleases, with their matching APK and
  `SHA256SUMS.txt`. The target must be the newest eligible offer; never redirect
  or reconfigure the app's feed to manufacture a pass.
- Preflight is read-only and does not install anything. Put Android SDK build
  tools `aapt` and `apksigner` on PATH and use Python 3.11+:

```sh
python3 scripts/vuelty_preview_server_upgrade_preflight.py --probe
python3 scripts/vuelty_preview_server_upgrade_preflight.py \
  --baseline "$BASELINE_BUILD" --target "$TARGET_BUILD" \
  --baseline-sha256 "$BASELINE_APK_SHA256" --target-sha256 "$TARGET_APK_SHA256" \
  --signer-sha256 "$PREVIEW_CERT_SHA256"
```

A missing/ambiguous release, unexpected newest offer, release checksum or
independent pin mismatch, bad signature, wrong package, or bad Android
version blocks testing. A passing preflight means only that both exact
downloadable binaries are eligible. Legacy `preview-N` debug releases,
build 719/saved-trip migrations, and Stable do not qualify.

## Run each row independently

| Lab device | Android and viewport | Baseline / target Android codes | Updater + installer evidence | State after update |
|---|---|---|---|---|
| Phone, compact width | Record model and Android version; label emulator or physical | Record both | Pending | Pending |
| Tablet, expanded width | Record model and Android version; label emulator or physical | Record both | Pending | Pending |

1. Use a disposable Preview installation without a real account. Install
   **only the exact baseline**. Record the version code without reading private
   app storage (`adb shell dumpsys package com.vuelty.travel.preview` can
   report it). Create a distinctive synthetic trip with a local dated plan.
   Change a recognizable appearance preference. Relaunch and confirm both
   persisted before starting.
2. In Settings, select the Preview update card, **Check for updates**, and
   verify the exact target version. Tap **Download and verify**, wait for verification,
   and tap **Install update**. If Android requires explicit app-source permission,
   grant it in Android Settings and return to retry Install update from the same
   verified download. Confirm the update in the normal Android installer.
   Do not use ADB, the browser, or a file manager to install the target.
3. Reopen Preview, confirm the installed Android code and unchanged package,
   then confirm that the exact synthetic trip, its dated plan, and appearance
   preference are still present. Relaunch again to confirm persistence. Do not
   uninstall, clear data, or export/restore as a substitute.
4. Record the evidence and first failure separately for both rows. If only one
   passes, only that form factor passed. Emulation is not physical sign-off.
   A real online search opt-in and offline model execution are separate checks.

Current public feed status is not established by this document. Run the probe
and verify the approved signed pair before any acceptance session.

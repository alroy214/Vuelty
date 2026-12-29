#!/usr/bin/env bash
# Unsigned, disposable build only. No emulator, account, runtime, signer or publication.
set -euo pipefail
[[ -z "${PYTHONOPTIMIZE:-}" ]]
[[ "${GITHUB_EVENT_NAME:-}" == workflow_dispatch ]]
[[ "${GITHUB_REF:-}" == refs/heads/review/vuelty-sync-saf ]]
[[ "${GITHUB_SHA:-}" =~ ^[0-9a-f]{40}$ ]]
cd "$(dirname "$0")/.."
[[ "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
proof="${RUNNER_TEMP:?}/vuelty-google-drive-pair-proof"
test ! -e "$proof"
mkdir "$proof"
temp="$(mktemp -d "$RUNNER_TEMP/vuelty-google-drive-build.XXXXXXXX")"
trap 'rm -rf -- "$temp"' EXIT
analyzer="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
test -x "$analyzer"
aapt="$(find "$ANDROID_HOME/build-tools" -type f -name aapt | sort -V | tail -1)"
test -x "$aapt"
signer="$(dirname "$aapt")/apksigner"
test -x "$signer"
for mode in off on; do
    enabled=false; policy=preview_guide_network
    if [[ "$mode" == on ]]; then enabled=true; policy=preview_guide_google_drive_network; fi
    mkdir "$proof/$mode"
    opts=(-PvueltyChannel=preview -PvueltyVersionCode=10004 -PvueltyModelRuntime=none "-PvueltyGoogleDrivePreview=$enabled")
    gradle --no-daemon -p android :app:clean :app:assembleRelease "${opts[@]}"
    gradle --no-daemon -p android :app:dependencies --configuration releaseRuntimeClasspath "${opts[@]}" > "$proof/$mode/dependencies.txt"
    mapfile -t apks < <(find android/app/build/outputs/apk/release -maxdepth 1 -type f -name '*.apk')
    test "${#apks[@]}" = 1
    apk="$temp/$mode.apk"
    cp "${apks[0]}" "$apk"
    if "$signer" verify "$apk" >/dev/null 2>&1; then echo "Unexpected signed APK"; exit 1; fi
    mapfile -t packaged < <(find android/app/build/intermediates/packaged_manifests -type f -name AndroidManifest.xml)
    test "${#packaged[@]}" = 1
    cp "${packaged[0]}" "$proof/$mode/packaged-manifest.xml"
    mapfile -t merged < <(find android/app/build/intermediates/merged_manifest -type f -name AndroidManifest.xml)
    test "${#merged[@]}" = 1
    cp "${merged[0]}" "$proof/$mode/merged-manifest.xml"
    cp android/app/build/outputs/logs/manifest-merger-release-report.txt "$proof/$mode/manifest-merger-report.txt"
    "$analyzer" manifest print "$apk" > "$proof/$mode/apk-manifest.xml"
    "$aapt" dump xmltree "$apk" AndroidManifest.xml > "$temp/$mode-manifest-tree.txt"
    "$aapt" dump --values resources "$apk" > "$temp/$mode-resource-table.txt"
    policy_path="$(python3 scripts/vuelty_google_drive_pair_audit.py resolve "$temp/$mode-manifest-tree.txt" "$temp/$mode-resource-table.txt" "$policy")"
    "$analyzer" resources xml --file "/$policy_path" "$apk" > "$proof/$mode/apk-network.xml"
    python3 scripts/vuelty_google_drive_pair_audit.py inspect "$apk" "$proof/$mode" "$temp/$mode-manifest-tree.txt" "$temp/$mode-resource-table.txt" "$policy"
done
python3 scripts/vuelty_google_drive_pair_audit.py compare "$proof"

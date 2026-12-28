#!/usr/bin/env bash
# Keep the emulator runner command a single invocation. Full normal suite first.
set -euo pipefail
cd "$(dirname "$0")/../android"
gradle --no-daemon connectedDebugAndroidTest
if [[ "${VUELTY_PROVE_EMBEDDED_ASK:-false}" == true ]]; then
    normal="${RUNNER_TEMP:?}/vuelty-normal-test-results"
    embedded="${RUNNER_TEMP:?}/vuelty-embedded-ask-results"
    results=app/build/outputs/androidTest-results
    mv "$results" "$normal"
    status=0
    gradle --no-daemon -PvueltyModelRuntime=lab :app:connectedDebugAndroidTest \
        '-Pandroid.testInstrumentationRunnerArguments.class=com.vuelty.travel.CalendarAssistantGuideUiTest#unsupportedSendShowsUnavailableInsteadOfSilentIdleAndCalendarCommandsStillWork' || status=$?
    if [[ -d "$results" ]]; then mv "$results" "$embedded"; fi
    mv "$normal" "$results"
    if (( status != 0 )); then exit "$status"; fi
fi

# The normal debug identity has no Preview updater. Run just the real Preview
# geometry regression for relevant changes, or whenever exact ancestry is unknown.
preview_settings_paths=(
    'android/shared-preferences.rev'
    'scripts/bootstrap-shared-preferences.sh'
    'scripts/vuelty_persistence_instrumentation.sh'
    '.github/workflows/android-instrumentation.yml'
    'android/app/src/androidTest/java/com/vuelty/travel/AppearanceSettingsUiTest.kt'
    'android/app/src/main/java/com/vuelty/travel/VueltyAppearanceDialog.kt'
    'android/app/src/main/java/com/vuelty/travel/VueltyPreviewCheckCard.kt'
    'android/app/src/main/java/com/vuelty/travel/VueltyAutomaticUpdates.kt'
    'android/app/src/main/java/com/vuelty/travel/TripScreens.kt'
    'android/app/src/main/java/com/vuelty/travel/MainActivity.kt'
    'android/app/build.gradle.kts'
    'android/app/src/main/AndroidManifest.xml'
    'android/app/src/debug/AndroidManifest.xml'
    ':(glob)android/app/src/previewDistribution/**'
    ':(glob)android/app/src/main/res/values*/**'
)
preview_settings_required=true
base_sha="${VUELTY_PERSISTENCE_BASE_SHA:-}"
if [[ "${GITHUB_EVENT_NAME:-}" == pull_request && "$base_sha" =~ ^[0-9a-f]{40}$ ]] &&
    [[ "$(git -C .. rev-parse --verify HEAD)" == "${GITHUB_SHA:-}" ]] &&
    [[ "$(git -C .. rev-parse --verify 'HEAD^1')" == "$base_sha" ]] &&
    git -C .. rev-parse --verify 'HEAD^2' >/dev/null &&
    git -C .. diff --quiet "$base_sha" HEAD -- "${preview_settings_paths[@]}"; then
    preview_settings_required=false
    echo 'Focused Preview Settings regression not required for this exact unrelated PR diff.'
fi
if [[ "$preview_settings_required" == true ]]; then
    echo 'Running focused Preview Settings regression (relevant changes, manual run, or unverified ancestry).'
    results=app/build/outputs/androidTest-results
    normal="${RUNNER_TEMP:?}/vuelty-normal-settings-results"
    preview="${RUNNER_TEMP:?}/vuelty-preview-settings-results"
    test_class=com.vuelty.travel.AppearanceSettingsUiTest
    test_method=actualPortraitSettingsDialogReachesEntireLastUpdateAction
    mv "$results" "$normal"
    status=0
    gradle --no-daemon -PvueltyChannel=preview -PvueltyVersionCode=1227 -PvueltyModelRuntime=none \
        :app:connectedDebugAndroidTest \
        "-Pandroid.testInstrumentationRunnerArguments.class=$test_class#$test_method" || status=$?
    if [[ -d "$results" ]]; then mv "$results" "$preview"; fi
    mv "$normal" "$results"
    if [[ -d "$preview" ]]; then mv "$preview" "$results/preview-settings"; fi
    adb logcat -d -s SettingsViewportQA:I '*:S' || true
    if (( status != 0 )); then exit "$status"; fi
    python3 - "$results/preview-settings" "$test_class" "$test_method" <<'PY'
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

results, class_name, method_name = sys.argv[1:]
cases = [case for path in Path(results).rglob("TEST-*.xml")
         for case in ET.parse(path).iter("testcase")]
assert len(cases) == 1, f"Expected exactly one focused test; got {len(cases)}"
case = cases[0]
assert case.get("classname") == class_name and case.get("name") == method_name, "Wrong focused test"
assert all(case.find(tag) is None for tag in ("skipped", "failure", "error")), "Focused test did not pass"
print("PASS: Preview identity portrait Settings geometry test actually executed")
PY
fi

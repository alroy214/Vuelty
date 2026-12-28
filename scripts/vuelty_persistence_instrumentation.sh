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
    exit "$status"
fi

# QA-only: the existing default debug package cannot expose the Preview updater.
# Preserve the normal full suite; execute just the actual portrait Preview dialog test.
if [[ "${GITHUB_EVENT_NAME:-}" == pull_request && "${GITHUB_REPOSITORY:-}" == alroy214/Vuelty &&
      "${GITHUB_HEAD_REF:-}" == review/settings-dialog-viewport-1224 ]]; then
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

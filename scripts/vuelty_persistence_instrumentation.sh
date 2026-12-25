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

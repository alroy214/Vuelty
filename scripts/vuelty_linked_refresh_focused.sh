#!/usr/bin/env bash
# Isolated manual local-only diagnostic, never substitutes for the full suite.
set -euo pipefail
[[ "${GITHUB_EVENT_NAME:-}" == workflow_dispatch ]]
[[ "${GITHUB_REF:-}" == refs/heads/review/vuelty-sync-saf ]]
case "${VUELTY_FOCUSED_LINKED_REFRESH:-false}:${VUELTY_FOCUSED_LINKED_REFRESH_UI:-false}" in
    true:false) mode=original ;;
    false:true) mode=ui ;;
    *) echo 'Exactly one isolated focused mode required.'; exit 1 ;;
esac
[[ "${GITHUB_SHA:-}" =~ ^[0-9a-f]{40}$ ]]
cd "$(dirname "$0")/../android"
[[ "$(git -C .. rev-parse --verify HEAD)" == "$GITHUB_SHA" ]]
status=0
if [[ "$mode" == original ]]; then
    echo 'FOCUSED DIAGNOSTIC ONLY: linked refresh Room + updater cancellation; not aggregate acceptance.'
    gradle --no-daemon :app:connectedDebugAndroidTest \
        '-Pandroid.testInstrumentationRunnerArguments.class=com.vuelty.travel.GoogleTripLinkedRefreshRoomTest,com.vuelty.travel.VueltyPreviewCheckCardTest#cancellingADownloadRestoresTheOfferWithoutStagingOrInstalling' || status=$?
    # Only fixed, non-sensitive labels from the disposable local fixture. No raw logs.
    adb logcat -d -v threadtime -s VueltyUpdaterQa:I '*:S' | grep -E ' I VueltyUpdaterQa *: WAIT_(OFFER|TRANSFER)_(START|DONE)$' || true
else
    echo 'FOCUSED DIAGNOSTIC ONLY: linked refresh Room + UI; not aggregate acceptance.'
    gradle --no-daemon :app:connectedDebugAndroidTest \
        '-Pandroid.testInstrumentationRunnerArguments.class=com.vuelty.travel.GoogleTripLinkedRefreshRoomTest,com.vuelty.travel.GoogleTripLinkedRefreshUiTest' || status=$?
fi
report_status=0
python3 - "$mode" <<'PY' || report_status=$?
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
expected = {
    ('com.vuelty.travel.GoogleTripLinkedRefreshRoomTest','remoteOnlyRefreshReviewsAndUpdatesSameTripWithoutImplicitBaselineAdvance'),
    ('com.vuelty.travel.GoogleTripLinkedRefreshRoomTest','failedSecondRevisionRollsBackReservedDraftAndKeepsPriorLink'),
    ('com.vuelty.travel.GoogleTripLinkedRefreshRoomTest','staleLocalRevisionAfterReviewBlocksWithoutImportingOrUpdating'),
}
mode = sys.argv[1]
if mode == 'original':
    expected.add(('com.vuelty.travel.VueltyPreviewCheckCardTest','cancellingADownloadRestoresTheOfferWithoutStagingOrInstalling'))
elif mode == 'ui':
    expected.update({
        ('com.vuelty.travel.GoogleTripLinkedRefreshUiTest','openingAndCancellingRefreshDoesNotAuthorizeOrWrite'),
        ('com.vuelty.travel.GoogleTripLinkedRefreshUiTest','eventSummaryUsesStableUidAndDistinguishesTombstoneFromChangedRow'),
        ('com.vuelty.travel.GoogleTripLinkedRefreshUiTest','categoryOnlyChangeShowsBothActualCategoriesAndColorSwatches'),
    })
else:
    raise AssertionError('Unknown focused mode')
actual = {}
for path in Path('app/build/outputs/androidTest-results').rglob('TEST-*.xml'):
    for case in ET.parse(path).iter('testcase'):
        key = (case.get('classname'),case.get('name'))
        assert key in expected and key not in actual, 'Unexpected or duplicate focused testcase'
        actual[key] = 'FAIL' if any(case.find(tag) is not None for tag in ('failure','error','skipped')) else 'PASS'
for key in sorted(expected):
    print('FOCUSED '+key[0]+'.'+key[1]+' '+actual.get(key,'MISSING'))
assert set(actual) == expected and all(v == 'PASS' for v in actual.values()), 'Focused fixture acceptance failed'
PY
if (( status != 0 )); then exit "$status"; fi
exit "$report_status"

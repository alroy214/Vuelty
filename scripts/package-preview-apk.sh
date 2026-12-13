#!/usr/bin/env bash
# Run from android/ after the existing build. Never modify the signed APK bytes.
set -euo pipefail

source_dir=app/build/outputs/apk/debug
source_apk="$source_dir/app-debug.apk"
[[ -f "$source_apk" && -s "$source_apk" ]]

case "${GITHUB_EVENT_NAME:?}" in
    push|pull_request|workflow_dispatch) ;;
    *) exit 1 ;;
esac

if [[ "${GITHUB_REF:?}" == refs/heads/main && "$GITHUB_EVENT_NAME" != pull_request ]]; then
    # Keep the existing main publisher and its artifact/file contract untouched.
    apk_name=Vuelty-Preview.apk
else
    version_name=$(jq -er '
        [.elements[] | select(.outputFile == "app-debug.apk") | .versionName]
        | if length == 1 and (.[0] | type) == "string" then .[0] else error("Expected one debug APK") end
    ' "$source_dir/output-metadata.json")
    version=${version_name%-preview}
    version=${version#v}
    [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z]+)*$ ]]
    [[ "${GITHUB_RUN_NUMBER:?}" =~ ^[1-9][0-9]*$ ]]

    if [[ "$GITHUB_EVENT_NAME" == pull_request ]]; then
        [[ "${PR_NUMBER:?}" =~ ^[1-9][0-9]*$ ]]
        label="PR${PR_NUMBER}"
    else
        label=Branch
    fi
    apk_name="Vuelty-${label}-v${version}-build-${GITHUB_RUN_NUMBER}.apk"
fi

mkdir -p dist
cp -- "$source_apk" "dist/$apk_name"
sha256sum "dist/$apk_name"
printf 'apk_name=%s\n' "$apk_name" >> "${GITHUB_OUTPUT:?}"

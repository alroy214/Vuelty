#!/usr/bin/env bash
set -euo pipefail

source_dir=app/build/outputs/apk/debug
version_name=$(jq -er '.elements[] | select(.outputFile == "app-debug.apk") | .versionName' \
    "$source_dir/output-metadata.json")
version=${version_name%-preview}
version=${version#v}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z]+)*$ ]]
[[ "${GITHUB_RUN_NUMBER:?}" =~ ^[0-9]+$ ]]

if [[ "${GITHUB_EVENT_NAME:?}" == pull_request ]]; then
    [[ "${PR_NUMBER:?}" =~ ^[0-9]+$ ]]
    label="PR${PR_NUMBER}"
elif [[ "${GITHUB_REF:?}" == refs/heads/main ]]; then
    label=Preview
else
    label=Branch
fi

artifact_name="Vuelty-${label}-v${version}-build-${GITHUB_RUN_NUMBER}"
apk_name="$artifact_name.apk"
mkdir -p dist
cp "$source_dir/app-debug.apk" "dist/$apk_name"
sha256sum "dist/$apk_name"
printf 'apk_name=%s\nartifact_name=%s\n' "$apk_name" "$artifact_name" >> "${GITHUB_OUTPUT:?}"

#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
revision="$(tr -d '\r\n' < "$repo_root/android/shared-preferences.rev")"
if [[ ! "$revision" =~ ^[0-9a-f]{40}$ ]]; then
    echo "Invalid shared preferences revision" >&2
    exit 1
fi

source_root="$repo_root/android/.gradle/vuelty-preferences"
checkout="$source_root/$revision"
policy="shared/android-preferences"
appearance="shared/android-appearance"
class_path="$policy/src/main/java/com/alroy/foundation/preferences/PreferencePolicy.java"
panel_path="$appearance/src/main/kotlin/com/alroy/foundation/appearance/AppearancePanel.kt"
mkdir -p "$source_root"

if [[ -e "$checkout" ]]; then
    if [[ "$(git -C "$checkout" rev-parse HEAD)" != "$revision" || ! -f "$checkout/$class_path" || ! -f "$checkout/$panel_path" ]] ||
        [[ -n "$(git -C "$checkout" status --porcelain -- "$policy" "$appearance")" ]]; then
        echo "The cached shared preferences checkout is inconsistent: $checkout" >&2
        exit 1
    fi
    exit 0
fi

stage="$(mktemp -d "$source_root/stage.XXXXXXXX")"
trap 'rm -rf -- "$stage"' EXIT
git -C "$stage" init --quiet
git -C "$stage" remote add origin https://github.com/alroy214/Pointify.git
git -C "$stage" sparse-checkout set "$policy" "$appearance"
git -C "$stage" -c credential.helper= fetch --quiet --filter=blob:none --depth=1 origin "$revision"
git -C "$stage" checkout --quiet --detach FETCH_HEAD
[[ "$(git -C "$stage" rev-parse HEAD)" == "$revision" ]]
test -f "$stage/$class_path"
test -f "$stage/$panel_path"
mv -T -- "$stage" "$checkout"

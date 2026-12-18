#!/usr/bin/env bash
set -euo pipefail

die() { printf '::error::%s\n' "$*" >&2; exit 1; }

current_head() {
  if [[ "$source_kind" == pr ]]; then
    gh api "repos/$GITHUB_REPOSITORY/pulls/$pr" --jq \
      'select(.state == "open" and .head.repo.full_name == .base.repo.full_name) | .head.sha'
  else
    gh api "repos/$GITHUB_REPOSITORY/branches/main" --jq .commit.sha
  fi
}

metadata() {
  local apk=$1 line
  line=$(aapt dump badging "$apk" | sed -n '/^package: /p')
  apk_id=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$line")
  version_code=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<< "$line")
  version=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<< "$line")
}

case "$CHANNEL" in preview|stable) ;; *) die "Unknown channel";; esac
aapt() { "$ANDROID_HOME/build-tools/35.0.0/aapt" "$@"; }
signer() { "$ANDROID_HOME/build-tools/35.0.0/apksigner" "$@"; }

prepare() {
  [[ "$SOURCE_RUN" =~ ^[0-9]+$ ]] || die "Invalid run ID"
  local api run workflow attempt event number branch
  api="repos/$GITHUB_REPOSITORY/actions"
  run=$(gh api "$api/runs/$SOURCE_RUN")
  workflow=$(gh api "$api/workflows/android.yml" --jq .id)
  jq -e --arg repo "$GITHUB_REPOSITORY" --argjson wf "$workflow" '
    .workflow_id == $wf and .head_repository.full_name == $repo and
    .status == "completed" and .conclusion == "success"
  ' <<< "$run" >/dev/null || die "Candidate workflow is not trusted and successful"
  source_sha=$(jq -r .head_sha <<< "$run")
  attempt=$(jq -r .run_attempt <<< "$run")
  event=$(jq -r .event <<< "$run")
  number=$(jq -r .run_number <<< "$run")
  branch=$(jq -r .head_branch <<< "$run")
  [[ "$source_sha" =~ ^[a-f0-9]{40}$ && "$attempt" =~ ^[0-9]+$ && "$number" =~ ^[0-9]+$ ]]
  pr=
  source_kind=main
  if [[ "$event" == pull_request ]]; then
    [[ "$CHANNEL" == preview ]] || die "Stable releases cannot use a pull request"
    pr=$(jq -er '.pull_requests | if length == 1 then .[0].number else empty end' <<< "$run")
    [[ "$pr" =~ ^[0-9]+$ ]]
    source_kind=pr
  else
    [[ "$branch" == main && ( "$event" == push || "$event" == workflow_dispatch ) ]]
  fi
  [[ "$(current_head)" == "$source_sha" ]] || die "Candidate is no longer current"
  gh api --paginate --slurp "$api/runs/$SOURCE_RUN/attempts/$attempt/jobs?per_page=100" |
    jq -e '[.[].jobs[] | select(.conclusion == "success") | .name] |
      (index("build") != null) and (index("release-candidate") != null)' >/dev/null ||
    die "Required build and candidate jobs did not pass"

  mkdir candidates
  gh run download "$SOURCE_RUN" --repo "$GITHUB_REPOSITORY" \
    --name "Vuelty-release-candidates-$attempt" --dir candidates
  local digest
  digest=$(awk -v file="$CHANNEL.apk" '$2 == file {print $1}' candidates/SHA256SUMS.txt)
  [[ "$digest" =~ ^[a-f0-9]{64}$ ]]
  printf '%s  %s\n' "$digest" "candidates/$CHANNEL.apk" | sha256sum -c -

  local apk_id version_code version expected_id base_version tag filename title
  metadata "candidates/$CHANNEL.apk"
  expected_id=com.vuelty.travel
  if [[ "$CHANNEL" == preview ]]; then expected_id+=.preview; fi
  [[ "$apk_id" == "$expected_id" && "$version_code" == "$((number + 3))" ]] ||
    die "Unexpected application ID or version code"
  base_version=${version%-preview}
  [[ "$base_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
  if [[ "$CHANNEL" == stable ]]; then
    [[ "$version" == "$base_version" ]]
    tag="v$base_version"
    filename="Vuelty-v$base_version.apk"
    title="Vuelty $base_version"
  elif [[ "$source_kind" == pr ]]; then
    [[ "$version" == "$base_version-preview" ]]
    tag="pr-$pr-preview-$number"
    filename="Vuelty-PR$pr-v$base_version-build-$number.apk"
    title="Vuelty PR $pr Preview #$number"
  else
    [[ "$version" == "$base_version-preview" ]]
    tag="main-preview-$number"
    filename="Vuelty-Preview-v$base_version-build-$number.apk"
    title="Vuelty Preview #$number"
  fi
  printf 'SOURCE_RUN=%s\nSOURCE_SHA=%s\nSOURCE_KIND=%s\nSOURCE_PR=%s\nRELEASE_TAG=%s\nRELEASE_FILE=%s\nRELEASE_TITLE=%s\n' \
    "$SOURCE_RUN" "$source_sha" "$source_kind" "$pr" "$tag" "$filename" "$title" >> "$GITHUB_ENV"
}

sign_apk() {
  [[ -n "${SIGNING_KEY:-}" && -n "${SIGNING_PASSWORD:-}" && "${SIGNING_ALIAS:-}" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$ && "${CERT_PIN:-}" =~ ^[a-fA-F0-9]{64}$ ]] ||
    die "Signing environment is not configured"
  local actual result
  umask 077
  umask 077
  SIGN_WORK=$(mktemp -d)
  trap 'rm -rf -- "$SIGN_WORK"' EXIT
  printf '%s' "$SIGNING_KEY" | base64 --decode > "$SIGN_WORK/key.p12"
  keytool -exportcert -alias "$SIGNING_ALIAS" -storetype PKCS12 -keystore "$SIGN_WORK/key.p12" \
    -storepass:env SIGNING_PASSWORD -file "$SIGN_WORK/cert.der"
  actual=$(sha256sum "$SIGN_WORK/cert.der" | cut -d' ' -f1)
  [[ "$actual" == "${CERT_PIN,,}" ]] || die "Keystore certificate does not match the pin"

  mkdir dist
  signer sign --ks "$SIGN_WORK/key.p12" --ks-key-alias "$SIGNING_ALIAS" --ks-pass env:SIGNING_PASSWORD \
    --key-pass env:SIGNING_PASSWORD --v4-signing-enabled false \
    --out "dist/$RELEASE_FILE" "candidates/$CHANNEL.apk"
  result=$(signer verify --print-certs "dist/$RELEASE_FILE")
  [[ $(grep -Ec '^Signer #[0-9]+ certificate SHA-256 digest:' <<< "$result") -eq 1 ]]
  actual=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<< "$result")
  [[ "${actual,,}" == "${CERT_PIN,,}" ]] || die "Signed APK does not match the certificate pin"
  (cd dist && sha256sum "$RELEASE_FILE" > SHA256SUMS.txt)
}

publish_apk() {
  source_kind=$SOURCE_KIND
  pr=$SOURCE_PR
  [[ "$(current_head)" == "$SOURCE_SHA" ]] || die "Candidate changed during signing"
  (cd dist && sha256sum -c SHA256SUMS.txt)
  local refs
  refs=$(gh api "repos/$GITHUB_REPOSITORY/git/matching-refs/tags/$RELEASE_TAG" \
    | jq -r --arg tag "$RELEASE_TAG" '.[] | select(.ref == ("refs/tags/" + $tag)) | .ref')
  if [[ -n "$refs" ]]; then
    printf 'Tag %s already exists; leaving it unchanged.\n' "$RELEASE_TAG"
    return
  fi
  local flags=(--prerelease --latest=false)
  if [[ "$CHANNEL" == stable ]]; then flags=(--latest); fi
  gh release create "$RELEASE_TAG" "dist/$RELEASE_FILE" dist/SHA256SUMS.txt \
    --repo "$GITHUB_REPOSITORY" --target "$SOURCE_SHA" --title "$RELEASE_TITLE" \
    --notes "Permanently signed APK from successful Android build $SOURCE_RUN. Commit: $SOURCE_SHA." \
    "${flags[@]}"
}

case "${1:-}" in
  prepare) prepare ;;
  sign) sign_apk ;;
  publish) publish_apk ;;
  *) die "Usage: $0 prepare|sign|publish" ;;
esac

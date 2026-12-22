# Reviewed policy: Vuelty modern Main Preview

- Workflow: `.github/workflows/vuelty-modern-main-preview.yml`, introduced
  by #228 after #226 retired automatic legacy debug publication. #229 retained
  that retirement while integrating the modern app (expected Android CI blob
  `c443a3ec65ca935c785d88a1730442d0c9fc7f5b`).
- This lane runs only from reviewed current main and compiles **the exact
  pinned integrated main merge #229
  `2f597c09737982038e7482db84792f6ad1bb39a1`**. It includes reviewed #221–#224
  and #227 changes; the older standalone #221 pin is superseded. The
  `main-preview-N` tag format is required by the app discovery contract.
  Release notes must state the exact pinned source SHA. A newer source or
  Android CI blob requires another explicit reviewed pin update.
- Do not merge #37 wholesale or promote #225's synthetic proof artifact.
  No Stable or PR publishing is defined. No GitHub Release mutation is
  present in the workflow. Default disabled signing (repository variable
  VUELTY_MODERN_PREVIEW_SIGNING_ENABLED unset).
- Before enabling this lane, verify the existing official signing lineage, not
  a disposable debug/lab key. Owner configures protected environment
  vuelty-preview-signing (main only, reviewed deployment with required reviewer,
  no bypass) and its existing VUELTY_KEYSTORE_BASE64 and VUELTY_STORE_PASSWORD.
  VUELTY_OFFICIAL_KEY_ALIAS and VUELTY_OFFICIAL_CERT_SHA256 are trusted,
  verified configuration from existing official signing records; don't copy
  random keys, read secrets, or infer an alias/fingerprint from BeatDrop.
  In the protected environment configure VUELTY_REVIEWED_PREVIEW_SOURCE_SHA
  for exact pinned commit, VUELTY_REVIEWED_PREVIEW_BUILD for exact future N.
  Set signing enable switch only after explicit approval. Keep credential
  values out of chat, code and logs.
- Reserve two increasing unique N (owner-approved allocations, not synthetic
  #225 version 10004). Check history for signed but unpublished N as well as
  tags. Workflow checks monotonic canonical tags and blocks reruns of a given
  run; do not allocate an N twice on separate dispatches.
- Manual run on main, first attempt only. A non-secret build job compiles exact
  source and outputs unsigned artifact. Isolated job downloads only same-run
  artifact, rechecks review pins, exact SHA-256, package/version and approved
  certificate before signing (fresh runner without checkout/app scripts).
  Sign job uploads a verified signed artifact, not a public release.
- Review exact successful signed job and the resulting final APK + checksum.
  With separate public Preview release authorization, browser creates new
  non-latest GitHub prerelease tag `main-preview-N` targeting exact source
  `2f597c09737982038e7482db84792f6ad1bb39a1` and uploads only `Vuelty-Preview-v0.3.0-build-N.apk` and
  `SHA256SUMS.txt`. No existing tag/asset overwrite. Recheck tag absent and
  N highest immediately before publish. Record precise source/workflow/run
  provenance and independent hash. Repeat for second strictly newer N and
  same official signer. The two APKs may have identical app code with versions
  advanced only for a pure updater acceptance; do not call this a content upgrade.
- #224 then preflights actual public feed with independent digests and signer
  and installs only the baseline manually. Phone + tablet each update from
  app Settings/real server including OS installer and preserve synthetic trip,
  plan and appearance. Do not use sideloaded target as success evidence.
- This pin update neither enables signing nor changes key configuration.
  Legacy Stable or debug installations (including old 719) are separate
  continuity/migration issues and must not be overwritten.

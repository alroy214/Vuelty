# Modern Vuelty Preview publisher: review decision

This is a review, not a signing configuration. Do not merge the evidence
workflow for rollout, copy its APK hash into a publisher, or use its synthetic
Android version code as an allocated release number. It emits JSON only.

## What cannot be promoted directly

- At review, main `f37d254` still built legacy `com.vuelty.travel` Debug and
  automatically published `preview-N` on a successful non-PR main run. Main
  has neither the modern app identity nor the protected publishing workflow.
- Modern updater #221 (`fdcb986`) is 418 commits ahead and 4 behind main.
  A whole-branch merge is not a narrow, reviewed release integration.
- Old publisher #37 contains useful run/head/attempt and signer checks, but
  targets an earlier Gradle/SDK setup and mixes PR Preview, Main Preview and
  Stable. Its signed activation and live upgrade were never demonstrated.
  Do not merge or enable that whole workflow to prove the modern main channel.
- The canonical server feed has no eligible `main-preview-N` pair. Existing
  legacy debug builds do not establish the new Preview signing lineage or an
  upgrade path from legacy build 719.

## Recommended slices with clear gates

1. **Review-only evidence**: this workflow checks pinned #221 with the current
   shared-source bootstrap and Gradle. It verifies non-debuggable unsigned
   `com.vuelty.travel.preview`, exact synthetic version, updater permission
   and FileProvider manifest contract, default absence of the local engine,
   and reports source SHA, workflow SHA, run/attempt, size and APK digest.
   It is not an official candidate or protected input.
2. **Separate review and owner decision**: choose a reviewed modern
   integration onto current main (or explicitly approve a different trusted
   Preview source policy). Review suppression of the old auto-publishing
   Debug job as a distinct change so integrating cannot publish a legacy APK
   unexpectedly. Keep Stable and PR release behavior out of the first modern
   channel change.
3. **Main Preview only, off by default**: a future protected publisher must
   select an approved successful build from current trusted source, using a
   pinned workflow ID/path, exact repository, trigger, ref, SHA, conclusion,
   attempt and exact unsigned artifact identity. Re-check current SHA and
   approval, package/version, candidate digest and manifest independently
   before any signing. Never execute app-supplied scripts in the signing
   context. A protected reviewer authorizes signer use; a release
   operation is a separate authorized step. Reject debug, fork/stale inputs,
   unexpected output names, downgrade or unknown certificate. Keep the
   expected certificate in owner-protected configuration; do not mint a
   substitute or retrieve key material for this evidence draft.
4. **Bootstrap two real immutable test releases**: once separately approved,
   use the same official Preview signer for an updater-enabled baseline and a
   newer target, both built from the protected source with strictly
   increasing Android version codes. The app expects tag `main-preview-N`,
   a direct `Vuelty-Preview-vX.Y.Z-build-N.apk`, matching line in
   `SHA256SUMS.txt`, package `com.vuelty.travel.preview` and version code
   `N + 3`. No public release is authorized by this draft. The canonical feed
   only lists real releases; if a non-public rehearsal is wanted first,
   treat any private fixture as non-production evidence.
5. **Run #224 on both form factors**: choose independently verified
   baseline and target pins, complete the normal updater/installer flow
   from the canonical release server, and check retained synthetic trip,
   plan and preferences independently on phone and tablet. An unsigned lab
   build, digest-only check, install-over by ADB, or successful Preview
   publish cannot substitute for either result.

# 0278. Stored picture signatures carry a revision that every likeness consumer keys on

Status: Accepted

## Context

`PictureLikeness` answers from stored hashes and vectors but only announced whether the model was ready. A vector replaced while its predicted tags stayed equal, or a hash written by the hash backfill, changed what `similar`, `saveLikeness` and `copyCandidates` would answer with no signal, so Smart Codex look-alikes, an open Save suggestion's visual ranking and an open Codex cleaning sheet stayed stale until something else moved.

## Decision

- `PictureLikeness.revision` rises by one each time writes to the signature table have been quiet for `LIBRARY_SETTLE_MS`, and never falls within a process. Its value means nothing; only a change does. `signatureRevision` drives it from `observeVisionChanges`, the table invalidation, dropping the store's first emission on collection, so every writer counts (the tagger, the hash backfill, a model delete, rows removed with their post) and collecting it runs no query. `PictureLikeness.None` holds 0.
- `CodexMembers` evaluates on predicted tags and the revision together under one throttle, beside `ready`. `rememberSmartCodexMembers`, `observeCodexCleaningCopies` and `CodexSaveRelevanceLoader` ask again when it moves.
- Library membership is not part of the revision; each consumer already observes it. A Review deck, the For You Codex lane and a Similar in Library level each ask once, when they open.

## Consequences

During a long backfill the revision moves only at pauses, as the tag index does. Tags and revision settle on the same table signal but publish apart (the tag index may count or read first), so one settle can cost a Smart Codex evaluation with the new revision and old tags, then another a throttle period later; both are correct. A likeness consumer added later must key on `revision` or go stale.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/vision/PictureLikeness.kt`: `PictureLikeness.revision`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/SignatureRevision.kt`: `signatureRevision`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/LibraryLikeness.kt`: `LibraryLikeness`
- `app/src/main/java/com/theoriacodex/app/vision/AppPictures.kt`: `appPictures`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexMembers.kt`: `CodexMembers.evaluate`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SmartCodexScreenState.kt`: `rememberSmartCodexMembers`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCollectionSource.kt`: `observeCodexCleaningCopies`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoader.kt`: `CodexSaveRelevanceLoader.looks`

## Guarded by

- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/SignatureRevisionTest.kt`: `the revision rises once per settled burst of writes and not for the first emission (ADR 0278)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexMembersFlowTest.kt`: `tile counts match an independent oracle after every like, removal, rule edit, alias change, picture tag change and picture signature change (ADR 0257, 0278)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SmartCodexScreenTest.kt`: `an open Smart Codex recomputes its look-alikes when picture signatures change with tags unchanged (ADR 0278)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCollectionSourceTest.kt`: `the cleaning sheet asks for look-alikes again when picture signatures change (ADR 0278)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoaderTest.kt`: `an open lookup reads the Codices' likeness again when picture signatures change, and scores follow (ADR 0278)`
- Left to prose: that `appPictures` feeds the revision from Room's table invalidation, which covers the hash backfill's writes; only the app's wiring shows it, and no host test builds `appPictures`.

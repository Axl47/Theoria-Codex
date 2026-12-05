# 0243. Library likeness ranks saved posts by the tagger's picture vector, and only a hash-close look-alike counts as a copy

Status: Accepted

## Context

The vision tagger stores a picture vector beside each post's perceptual hash. That makes it possible to find posts that look alike across every source, and to work offline. A calibration of the stored int8 vectors on edited and redrawn pictures showed two things. Copies (resized, recompressed, cropped, bordered, recoloured, captioned) mostly score above `NEAR_COPY_LIKENESS`. A redraw of the same subject by another artist can score just as high, while its hash stays far from the original's. So likeness alone cannot tell a copy from a different picture of the same scene, and the hash alone misses crops and borders. Mirrored copies fail both tests and stay unmatched.

## Decision

- The Library is the active profile's own Codices (`ProfileLibraryIds.belongsTo`, without `system:` virtual Codices) plus its likes. It is read in keyset pages ordered by row id (`LibrarySignatures`), lists each post once, and keeps a hash even when the vector comes from an older model. `LibraryLikeness` reads it on every call and keeps no cache, so a save, unlike or model change shows up on the next call. A page's continuation comes from the raw rows, so a row whose source the app no longer knows is skipped without ending the scan. Both membership queries mark `codex_id IN` with a unary plus, so SQLite looks up each post's few memberships (Library) or walks memberships in row order (Codex) instead of probing every Codex per post or sorting every page; on 20k posts spread over 100 Codices a host run dropped from 250 to 32 ms and from 760 to 33 ms.
- Likeness is the cosine of the stored int8 values, computed from integer dot products, where the per-vector scales cancel out (`PictureVector`). Vectors of different sizes, empty, zero or non-finite ones give no likeness rather than a guess.
- `similar` ranks by likeness, then by post key, so ties are stable. It leaves out the seed, its excluded posts (such as file mirrors), and any post whose hash is the same picture as a higher-ranked match or as the seed (its stored hash, else the post's own). Its seed vector comes from storage first, then this session's analysis, and a new analysis only when the caller allows one. A seed the current model already found unreadable gives an empty answer, not a retry. A model that is not ready, or that changes during the scan, fails the call rather than mixing two models' vectors.
- `copies` lists same-picture posts (hash within `SAME_PICTURE_MAX_DISTANCE`) first, by distance, then near copies. A near copy needs likeness of at least `NEAR_COPY_LIKENESS`, and its hash within `NEAR_COPY_MAX_DISTANCE` when both posts have one. It trusts a vector only from the current, ready model; if that model goes away during the scan, only the same-picture matches remain, without a likeness.
- Codex cleaning never removes a post on likeness. `copyCandidates` only names posts to review. A target post qualifies when another Codex holds the same picture by hash, or a hash-close post that passes the near-copy likeness. Each target checks at most `MAX_LIKENESS_CHECKS` neighbours that have a vector, nearest hash first, so a Library full of similar hashes cannot make the scan quadratic in vector work. Posts without a hash are never candidates, and a model lost during the scan leaves only the hash matches. Every Codex passed in must belong to the profile. The cleaning sheet and the Review deck both ask per comparison Codex (`codexCleaningCopies`), so a Codex added to the selection never hides a look-alike another one found; a comparison that fails gives no look-alikes and leaves the others. A look-alike enables Review, while Remove and its counts keep counting the exact same posts only. The Review deck shows the exact same posts first, then the look-alikes (`codexCleaningReviewPosts`). Likes cleaning stays exact-only, because a Review swipe would remove the item but keep the like.
- `codexLikeness` keeps each Codex's best few likenesses to a picture, crediting every Codex that holds a post.
- Similar in Library is a trail level (`TrailRequest.LibrarySimilar`, labelled `LIBRARY_SIMILAR_LABEL`). The Viewer's trail opener tries online Similar first, for at most `ONLINE_SIMILAR_TIMEOUT_MS`, and opens the Library level when that fails, finds nothing or times out, reporting the Library level's own outcome so a failed lookup offers a retry; readiness is read when deciding, so a model that became ready meanwhile still gets the fallback; on a source without online Similar it opens the Library directly (`openSimilar`). The fallback lives only in the opener: For You builds its levels with `trailSpec`, so its Similar stays online and never deals saved posts back. The Similar chip and Lift's Similar target show when either answer is possible (`similarTrailAvailable`). The Library can also be asked for explicitly: by holding the Similar chip or from the info sheet's More menu.
- A Library level asks the engine for `LIBRARY_CANDIDATES` matches and shows the first `LIBRARY_LEVEL_SIZE` that are still saved, are not a file mirror of the seed (checked after loading, so a mirror learned meanwhile is caught) and pass Animated only. It never hides liked, saved or watched posts (`libraryTrailFilters`), because every post on it is saved. Any trail level that would show after the active profile changed since the trail was asked for is dropped, not shown.
- Save ranking adds a look term per Codex. `saveLikeness` keeps each Codex's best `SAVE_LIKENESS_PER_CODEX` likenesses to the incoming picture in one scan of memberships. For several posts it uses the mean of the vectors already known and never analyses. `saveVisualEvidence` maps their mean from `SAVE_LIKENESS_FLOOR` (a same-kind picture, above the unrelated median) up to a copy at `SAVE_LIKENESS_FLOOR + SAVE_LIKENESS_SPAN`. Without a search it adds `VISUAL_WEIGHT` times that to the tag density, capped at `MAX_UNSEARCHED_SCORE` so it stays below `SEARCH_SAVE_TIER`; the cap never takes a Codex below its own tag score. With a search it only raises the incidental term. With no visual evidence (no model, no vector, nothing indexed), every score is exactly the tag score (`codexVisualEvidence` gives null). The tag scores are published first and the look joins when it lands (`CodexSaveRelevanceLoader.visualEvidence`). Only the explicit Save entry points, the info sheet's and post menu's preload (when it offers Save) and the Codex picker, may analyse the picture, and only while one of them is open; Viewer page ranking and quick-save suggestions use what is already known, including a vector an explicit entry analysed. The look is recomputed whenever the saved Library changes, so a membership or new vector never leaves a stale look behind.
- The thresholds live in `PictureLikeness.kt` and were set without the owner's Library. Checking near-copy and Similar quality on a real Library is a manual step before release.

## Consequences

A Library scan reads every saved signature, so cost grows with the Library. The page size bounds memory, and cancellation is checked between pages. An index or cache becomes worthwhile only if device timing on a large Library says so. Mirrored copies and heavy crops are missed by design. Raising `NEAR_COPY_MAX_DISTANCE` would catch more of them, at the cost of letting redraws in.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/vision/PictureLikeness.kt`: `PictureLikeness`, `LibraryCopy`, `LikenessSearch`, `NEAR_COPY_LIKENESS`, `NEAR_COPY_MAX_DISTANCE`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/LibraryLikeness.kt`: `LibraryLikeness`
- `vision-kit/src/main/kotlin/com/theoriacodex/app/vision/PictureEmbedding.kt`: `PictureVector`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/VisualSignatureRepository.kt`: `LibrarySignatures`, `LibraryScope`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/VisualSignatureDao.java`: `librarySignatures`, `codexSignatures`, `signature`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomVisualSignatureRepository.kt`: `RoomVisualSignatureRepository`
- `app/src/main/java/com/theoriacodex/app/vision/AppPictures.kt`: `appPictures`, `activeLibraryScope`
- `app/src/main/java/com/theoriacodex/app/ui/trails/TrailOpening.kt`: `openSimilar`, `openLevel`, `ONLINE_SIMILAR_TIMEOUT_MS`
- `app/src/main/java/com/theoriacodex/app/ui/trails/TrailSpecs.kt`: `librarySimilarTrailPager`, `libraryTrailFilters`, `LIBRARY_SIMILAR_LABEL`, `LIBRARY_CANDIDATES`, `LIBRARY_LEVEL_SIZE`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCollectionSource.kt`: `observeCodexCleaningCopies`, `codexCleaningCopies`, `codexCleaningReviewPosts`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCleaningSheet.kt`: `CodexCleaningSheet`, `CleaningActions`
- `app/src/main/java/com/theoriacodex/app/ui/TriageFeeds.kt`: `cleaningReviewSnapshots`
- `app-logic/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevance.kt`: `CodexSaveRelevance.scoreEach`, `codexVisualEvidence`, `VISUAL_WEIGHT`, `MAX_UNSEARCHED_SCORE`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoader.kt`: `CodexSaveRelevanceLoader`, `PreloadCodexSaveRelevance`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RelatedPostsLoader.kt`: `LocalLibraryLikenessReady`, `similarTrailAvailable`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTrailRow.kt`: `rememberLibrarySimilarFork`, `ViewerForkChip`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerInfoSheet.kt`: `ViewerInfoActions`

## Guarded by

- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `similar ranks the Library by likeness and shows each picture once, never the seed, its copies or excluded posts (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `the seed comes from storage, then this session, then an analysis only when allowed (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `similar fails without a ready model or when the model changes during the scan (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `copies lists the same picture by hash distance, then near copies by likeness, and only trusts an embedding of the current model (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `codex likeness keeps each Codex's best few and credits every Codex holding a picture (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `cleaning candidates are target posts with the same picture or a hash-close look-alike elsewhere, never just the identical post (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `a scan cancelled between pages stops and the next call answers in full (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessRankingTest.kt`: `similar matches a double-precision oracle over the stored bytes for any paging (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/PictureEmbeddingTest.kt`: `likeness of stored bytes is the cosine of what they encode and refuses unusable vectors (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `a profile's Library is its own Codices and likes, each post once, hashes whatever the model (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `pages continue after the last row, past a row of an unknown source, and together list every row once (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `Codex rows come once per membership with the Codex they belong to (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `a stored signature says whether the current model already looked at the post (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/vision/ActiveLibraryScopeTest.kt`: `the Library is the active profile's own Codices and likes, never another profile's or a virtual Codex (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/ui/trails/LibrarySimilarTrailTest.kt`: `Similar falls back to the Library when online Similar fails, finds nothing or is too slow, and then reports the Library's answer (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/ui/trails/LibrarySimilarTrailTest.kt`: `without online Similar the Library opens directly, and without a ready model Similar stays online only (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/ui/trails/LibrarySimilarTrailTest.kt`: `the Library level lists saved look-alikes in order, skips posts no longer saved and the seed's file mirrors, honours Animated only and stops at thirty (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/ui/trails/LibrarySimilarTrailTest.kt`: `a Library level keeps Animated only and never hides liked, saved or watched posts, and Similar specs such as For You's stay online (ADR 0243)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLibrarySimilarTest.kt`: `a source without online Similar shows the Similar chip once the Library can answer (ADR 0243)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLibrarySimilarTest.kt`: `without online Similar or a ready model there is no Similar chip (ADR 0243)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLibrarySimilarTest.kt`: `holding the Similar chip offers the Library explicitly (ADR 0243)`
- `vision-kit/src/test/kotlin/com/theoriacodex/app/vision/LibraryLikenessTest.kt`: `save likeness reads one post's own picture, analysing only when allowed, and several posts by the mean of what is known (ADR 0243)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceTest.kt`: `a near-copy Codex outranks one saved to a minute ago, a weak look-alike does not, and no look reaches a recorded search save (ADR 0243)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceTest.kt`: `visual evidence rises from a same-kind picture to a copy, none means today's scores exactly, and a look elsewhere never lowers a Codex (ADR 0243)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoaderTest.kt`: `tag scores come first, the picture is analysed only once a Save entry asks, and a close look lifts its Codex (ADR 0243)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoaderTest.kt`: `tags read by the Save entry's analysis rank the post even when no Codex has a vector (ADR 0243)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoaderTest.kt`: `the look follows Library changes and only analyses while a Save entry is open (ADR 0243)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCollectionSourceTest.kt`: `copy candidates are asked per comparison, and a comparison that fails leaves the others' look-alikes (ADR 0243)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCollectionSourceTest.kt`: `the cleaning Review deck shows the exact same posts first, then look-alikes, and nothing else (ADR 0243)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCleaningUiTest.kt`: `a look-alike in a comparison enables Review while Remove still counts only the exact same posts (ADR 0243)`
- `scripts/verify_vision_acceptance_device.sh`: `phase similar same`, `phase likeness`
- `app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/VisionAcceptanceActivity.kt`: `"similar" -> similar()`, `"likeness" -> likeness()`
- Left to prose: the profile re-check before a trail level shows, which needs the whole shell and navigation graph to exercise.
- Left to prose: threshold quality on a real Library, which needs the owner's saved posts on a phone.

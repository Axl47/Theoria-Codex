# 0243. Library likeness ranks saved posts by the tagger's picture vector, and only a hash-close look-alike counts as a copy

Status: Accepted

## Context

The vision tagger stores a picture vector beside each post's perceptual hash. That makes it possible to find posts that look alike across every source, and to work offline. A calibration of the stored int8 vectors on edited and redrawn pictures showed two things. Copies (resized, recompressed, cropped, bordered, recoloured, captioned) mostly score above `NEAR_COPY_LIKENESS`. A redraw of the same subject by another artist can score just as high, while its hash stays far from the original's. So likeness alone cannot tell a copy from a different picture of the same scene, and the hash alone misses crops and borders. Mirrored copies fail both tests and stay unmatched.

## Decision

- The Library is the active profile's own Codices (`ProfileLibraryIds.belongsTo`, without `system:` virtual Codices) plus its likes. It is read in keyset pages ordered by row id (`LibrarySignatures`), lists each post once, and keeps a hash even when the vector comes from an older model. `LibraryLikeness` reads it on every call and keeps no cache, so a save, unlike or model change shows up on the next call.
- Likeness is the cosine of the stored int8 values, computed from integer dot products, where the per-vector scales cancel out (`PictureVector`). Vectors of different sizes, empty, zero or non-finite ones give no likeness rather than a guess.
- `similar` ranks by likeness, then by post key, so ties are stable. It leaves out the seed, its excluded posts (such as file mirrors), and any post whose hash is the same picture as a higher-ranked match or as the seed. Its seed vector comes from storage first, then this session's analysis, and a new analysis only when the caller allows one. A seed the current model already found unreadable gives an empty answer, not a retry. A model that is not ready, or that changes during the scan, fails the call rather than mixing two models' vectors.
- `copies` lists same-picture posts (hash within `SAME_PICTURE_MAX_DISTANCE`) first, by distance, then near copies. A near copy needs likeness of at least `NEAR_COPY_LIKENESS`, and its hash within `NEAR_COPY_MAX_DISTANCE` when both posts have one. It trusts a vector only from the current, ready model.
- Codex cleaning never removes a post on likeness. `copyCandidates` only names posts to review. A target post qualifies when another Codex holds the same picture by hash, or a hash-close post that passes the near-copy likeness. Each target checks at most `MAX_LIKENESS_CHECKS` neighbours, nearest hash first, so a Library full of similar hashes cannot make the scan quadratic in vector work. Posts without a hash are never candidates. Every Codex passed in must belong to the profile.
- `codexLikeness` keeps each Codex's best few likenesses to a picture, crediting every Codex that holds a post.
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
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `pages continue after the last row and together list every row once (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `Codex rows come once per membership with the Codex they belong to (ADR 0243)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySignaturesTest.kt`: `a stored signature says whether the current model already looked at the post (ADR 0243)`
- `app/src/test/java/com/theoriacodex/app/vision/ActiveLibraryScopeTest.kt`: `the Library is the active profile's own Codices and likes, never another profile's or a virtual Codex (ADR 0243)`
- Left to prose: threshold quality on a real Library, which needs the owner's saved posts on a phone.

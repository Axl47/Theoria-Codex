# 0349. A Like's row holds every tag its post's stored copy teaches

Status: Accepted

## Context

Likes saved before full training tags ([0088](0088-training-tags.md)) kept only 20 tags. So that For You still learns from every tag, `keptTagEvidence` merges each Like with its post's stored Library copy on every rebuild, and `shareTagAffinityInputs` observes the Likes collection to do it. Every Like or Save then decodes the liked posts' stored payloads again (#331).

## Decision

- Every write that can leave a Like short of its post's stored tags adds them to the row (`liked_posts.tags_json`), in the same transaction: making a Like, restoring Likes (a Likes clear's Undo, a Codex cleaning's Undo, a backup merge), and each change to a liked post's stored copy. All of these go through `SharedPosts`, the only writer of post rows (`insertLike`, `teachLikes`).
- The row learns `tasteTags`, which is what `trainingTagsFor` returns, so the row holds the same tags the read-time merge computes. It keeps its own tags first and drops only case repeats (`normalizeLikedTags`), so `blue_hair` and `blue hair` both stay.
- Rows written before this change stay short until a one-time backfill rewrites them. Until that backfill has finished, For You keeps merging stored copies when it reads.

## Consequences

A Like row only gains tags: a stored copy that later loses a tag leaves it in the row, and the read-time merge already counted it as well. A post write checks the post's Like rows through their `(source, source_post_id)` index and rewrites only rows that gain a tag. A Like that comes back through a restore gets the stored copy's tags even if its snapshot was short. A row whose tags cannot be read counts as empty, as reads already treat it, so it never fails the write. `scripts/check_architecture.py` (`like_rows_are_written_through_shared_posts`) keeps Like row writes inside `SharedPosts`.

The row learns tags even when its post is in none of the profile's Codices, where the read-time merge does not look, and it may hold two spellings of one tag (`blue_hair`, `blue hair`). So the switch to reading rows alone must keep deduplicating by `normalizeMatchToken`, and should call `tasteTags` instead of the `trainingTagsFor` alias so the two cannot drift.

## Applies to

- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/SharedPosts.kt`: `insertLike`, `teachLikes`, `insertIfMissing`, `merge`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/CodexLikesDao.java`: `likesOfPost`, `updateLikeTags`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomCodexLikesRepository.kt`: `toggleLikeInside`, `restoreClearedLikes`, `restoreCleanedCodex`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomProfileBackupStore.kt`: `merge`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLikeTagsTest.kt`: `a Like keeps every tag of the post's stored copy, each spelling kept (ADR 0349)`, `a liked post's stored copy gaining tags teaches its Like (ADR 0349)`, `undoing a Likes clear brings a short legacy Like back with its stored copy's tags (ADR 0349)`, `a backup merge brings a short Like in with its post's tags (ADR 0349)`, `a Like row whose tags cannot be read is rewritten with its post's tags, not left to fail writes (ADR 0349)`

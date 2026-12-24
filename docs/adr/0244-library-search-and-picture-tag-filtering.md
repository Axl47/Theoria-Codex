# 0244. Codex tag filtering keys Picture Tags beside source tags, and Library search is a Codex screen over every saved post that is never treated as a Codex

Status: Accepted

## Context

Pixiv, Iwara and many Custom Sites tag in Japanese or barely at all, so a Codex's own tags cannot find their posts by an English word. The on-device tagger already keeps an app-wide index of predicted tags (`PictureTags.library`), refreshed as backfill runs and emptied when the model is deleted. Users also wanted to filter across every saved and liked post at once, which no single Codex holds. At 20,000 posts with 25 source and 20 predicted tags each, keying every post on each filter change costs hundreds of milliseconds, and predictions change far more often than the posts do.

## Decision

- A post's filter keys are its source taxonomy values other than exclusions, their translations (Pixiv's English names, never an exclusion's), its creators' names (or its author name when a site gives no creator profile), and its confident predicted tags (`PredictedTagUse.EVIDENCE`), all normalized with `normalizeMatchToken`, so one key matches whichever layer spells it. The chip row shows only source keys that some but not all posts carry (`CodexTagIndex.chipTags`); the tag sheet lists every key, predicted ones included, so they stay searchable without filling persistent screen space. The chip row stays while any key is chosen, even over an empty list, so a filter can always be cleared.
- The index is forward: `CodexSourceTags` maps each `Post` instance to a sorted array of key ids, built once per posts list; `CodexTagIndex` adds a per-`PostId` predicted layer over a copy of its dictionary, so a prediction refresh rebuilds only that layer. Counts come from one pass and a filter walks candidates in order. A candidate instance the index has not seen (a new save or a replaced payload) is keyed on the spot with the same extractor, so results never depend on index freshness.
- Chosen keys are never pruned. A key the index does not know keeps its text, matches nothing, and stays in the tag sheet with a count of zero so it can be removed on its own, because a Picture Tag can disappear and return as backfill runs or the model is reinstalled. No index is built while a screen is loading with no posts yet, so the sheet never claims there are no tags; until the first index exists, a screen with chosen keys stays in its loading state instead of showing every post. Codex filter reconciliation waits for the Codex to load, so a restored source or language filter is not cleared against an empty list.
- Library search (`AppScreen.LibrarySearch`) carries the profile it was opened for. Whether it may show comes from `LibraryAccessViewModel`, scoped to its back-stack entry, which reads the stored settings alone, once loaded, never state that also waits on a profile's Likes; so neither a restored screen nor one opened mid-switch is closed by a profile that is no longer, or not yet, current, and a returning screen has the answer on its first frame. When another profile becomes active the screen pops itself once it is on top, never the Viewer above it. It reads `CodexRepository.observeLibrary`, the posts of the incremental snapshot in [0296](0296-the-library-is-one-incremental-snapshot.md), over the profile's Library as `ProfileLibraryIds.libraryScope` defines it for Library likeness too ([0245](0245-library-likeness.md)): its own Codices without `system:` virtual ones, even one restored from a backup, plus its liked posts, so a like whose Likes membership was removed still counts. One row per post with its earliest and latest save, a like counting as a save at its like time. The read is continuous, like every Codex's post read, through the same retained content flows: an exception to ADR 0013's membership gating, accepted because a gated read held past a visit showed stale payloads and every lifetime that fixed it added a new owner. Ordering then follows every Codex: the store order (`rememberLibraryPosts`: Date added uses the latest save when newest first and the earliest when oldest first) and the Codex refinements (`rememberSortedCodexPosts`) are retained across a Viewer trip and computed off the main thread when the sort changes, and on the first frame or a changed list in place, as every Codex does. Usage sorts are hidden and a restored one falls back to Date added, because the Library has no statistics of its own.
- The Viewer origin is `library:<profile>` with the Codex stream source, never a `codex:` id, so the Viewer offers no removal, Codex statistics do not attribute usage to it, and downloads and the trail's root crumb say Library. The screen reuses `CodexDetailScreen` with a custom header, which already turns off editing, removal and Triage.

## Consequences

Codices with sparse or Japanese tags become searchable in English offline, at the cost of an index build off the main thread when a Codex's posts change. A chosen tag can show "No matching posts" after predictions are cleared rather than vanishing. Adding another key layer means another per-post array in `CodexTagIndex`; giving the Library its own statistics would let usage sorts return.

## Applies to

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagFilter.kt`: `CodexTag`, `CodexSourceTags`, `CodexTagIndex`, `TagKeys`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `CodexTagFilter`, `rememberCodexTagFilter`, `rememberCodexTagIndex`, `codexSortOptions`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailScreen.kt`: `CodexDetailScreen`, `CodexPostFilter`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LibrarySearch.kt`: `libraryPosts`, `rememberLibraryPosts`, `LibrarySearchHeader`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/LibraryPosts.kt`: `LibraryPost`, `LibrarySnapshot`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileLibraryIds.kt`: `libraryScope`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/CodexLikesDao.java`: `library`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomCodexLikesRepository.kt`: `observeLibrarySnapshot`
- `app/src/main/java/com/theoriacodex/app/ui/LibrarySearchDestination.kt`: `LibrarySearchDestination`, `LibraryAccessViewModel`, `librarySort`, `libraryFlow`, `libraryViewerId`
- `app/src/main/java/com/theoriacodex/app/ui/CodexTagSheetRequest.kt`: `openLibrarySearch`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagIndexModelTest.kt`: `the index agrees with a per-post reference on random libraries (ADR 0244)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterTest.kt`: `confident predicted tags find posts in English and join the list but not the chips (ADR 0244)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterTest.kt`: `a selected tag that no longer exists keeps its text and matches nothing (ADR 0244)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterStateTest.kt`: `a restored Picture Tag selection matches once predictions arrive and stops when they go (ADR 0244)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterStateTest.kt`: `a restored source filter is kept while the Codex loads (ADR 0244)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LibraryPostsTest.kt`: `newest first uses each post's latest save and oldest first its earliest (ADR 0244)`
- `app/src/test/java/com/theoriacodex/app/ui/LibrarySearchFlowTest.kt`: `the Library holds one profile's saved and liked posts and follows new Codices (ADR 0244)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibraryReadTest.kt`: `library search follows membership and payload writes, with each post's first and last save (ADR 0244)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibraryMembershipTest.kt`: `Library search and the picture scope admit the same posts for the active profile (ADR 0244, 0245)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibraryMembershipTest.kt`: `Library search follows likes alone and dates a liked-only post by its like (ADR 0244)`
- `app/src/test/java/com/theoriacodex/app/ui/LibraryAccessViewModelTest.kt`: `Library search waits for stored settings, keeps its answer for a returning screen and closes when another profile becomes active (ADR 0244)`
- Left to prose: the Viewer's `library:` origin is checked on device, since it depends on navigation and the Viewer route together.

# 0248. Continue strip and Swipe new

Status: Accepted

## Context

Triage Swipe, Save suggestions and the unread marks already exist; Phase 2 wires them into daily catch-up. The Library header is persistent chrome, and unread marks are owned by the new-post checks, which can drop and re-add ids.

## Decision

- The Continue strip is one row in the Library header, composed only when `continueItem` returns something, so it takes no space and no copy when nothing is in progress. In progress means started, unfinished and active within `CONTINUE_WINDOW_MS`; the newest of a gallery, a chapter or episode, and a search wins.
- A gallery is in progress when its furthest viewed page is past the first and short of its known length, so reaching the last page ends it even if the reader pages back; single-media posts and galleries of unknown length never qualify. Its activity time is its `ReadingPosition.lastViewedAt` (page turns), and a History entry with no reading position never shows, since it would reopen on page one.
- A chapter or episode comes from `SeriesRepository.observeResumable`: the newest-read stored series, followed or not, that still has an unread entry, resumed through `continueEntry` like the series page's own Continue button. Only listed entries rank the series, and the winner's row and its listed entries are combined only when they belong to the same series, so a delisted chapter or a winner change never throws or publishes the old series.
- A search stands only while no post was viewed and no chapter was read after it. Reopening a chapter at its saved position without moving it records nothing (ADR 0013's no-op writes stay silent, ADR 0015's read time stays honest), so it does not supersede the search; that gap is accepted.
- Swipe new triages the shelf's loaded unread posts in the existing deck. Each decision marks that post seen, as the next bullet says; Undo does not un-mark, because a seen mark never reverts. A check that drops a seeded id before the write and re-adds it later can bring it back unread, as it can for the Viewer.
- `TriageDestination` claims its seed once into a ViewModel on its back-stack entry, so a later hand-off for the same or another request cannot change a deck that is open or recreated; after process death there is nothing to claim and the deck closes (ADR 0095).
- Sort unfiled seeds the Likes deck with liked posts held by no made Codex, using the mirror-expanded membership already shared as `LocalCodexPostIds`. Its Save targets are the deck's usual suggestions, tags only until the picture model and signatures exist (ADR 0245).
- A folded copy is not new. Where the app folds one file's posts into one card, the one `FileSieve` hands back every copy it hid together with the card that kept its place (`FileFold.absorbed`, never stored on a card), and it rides the search results and the Followed and Searches feeds up to the screen that owns them. That screen runs one effect that drops each copy's unread mark and not-yet-announced entry from the stores of the units it shows (`NewPostMarks.absorbing`, over `CreatorFollowsRepository.absorb` and `absorbSavedSearchPosts`), and runs again whenever a copy is unread again, as after a check. The drop writes no seen mark, so the unit's witness, its engagement and a skipped unit's skip stay as they were, and a dropped copy is not announced while its card still is. A card that was never marked and has a copy that was takes over that copy's mark and announcement, so a file still shows as new when a later load keeps the other copy; a card already seen stays seen, which is the intended meaning of 'a mirror of something you saw is not new'. After a feed loads, marks exist only for ids that are cards, so every per-id reader and writer is right as it is. Before a feed loads, and on screens that fold without a unit (Search, For You, a creator page), counts and notifications can still include a copy, as they did for #819, and the drop does not carry a comeback to the card's own unit. Swipe new and the Viewer mark the card they show in Followed and in every saved search, so a post unread in both leaves neither behind. The global `FileMirrorIndex` is not used for seen writes, because it links across the whole session and can clear a different visible card. Counts stay per id: a mirrored file counts once for each profile that posted it (#819).

## Consequences

The strip needs no state of its own. Unfollowed series count, so a series read once resurfaces for 14 days. Revisit the window if the strip lingers too long.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/resume/ContinueItem.kt`: `continueItem`, `CONTINUE_WINDOW_MS`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `observeResumable`
- `app/src/main/java/com/theoriacodex/app/ui/ContinueViewModel.kt`: `ContinueViewModel`
- `app/src/main/java/com/theoriacodex/app/ui/TriageDestination.kt`: `markSeenOnDecision`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/TriageDecisionMarking.kt`: `markDecidedPosts`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `rememberSortUnfiledAction`
- `app/src/main/java/com/theoriacodex/app/ui/NewPostsEffects.kt`: `newPostsSeenHandler`, `newPostsDecisionHandler`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `foldedByFile`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/AbsorbedMarks.kt`: `absorbing`
- `app/src/main/java/com/theoriacodex/app/ui/NewPostsEffects.kt`: `AbsorbedMarksEffect`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LiveCodexFeed.kt`: `LiveCodexFeedState`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/resume/ContinueItemTest.kt`: `a gallery is in progress between its first and last page only (ADR 0248)`, `a gallery's reading time, not its first view, ranks it and a gallery without a reading position never shows (ADR 0248)`, `the newest activity wins and anything older than the window is gone (ADR 0248)`, `a search stands only while nothing was opened after it (ADR 0248)`, `a chapter finished after a search supersedes it though the series is no longer resumable (ADR 0248)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepositoryTest.kt`: `resumable is the newest read series with an unread entry, followed or not (ADR 0248)`, `a delisted read chapter neither crashes nor ranks the resumable series (ADR 0248)`, `resuming follows the newest opened chapter and reports the last read time (ADR 0248)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `every decided card is reported to the marker once and Undo does not unreport it (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `sort unfiled shows only when there is something to sort and hands the unfiled likes to the deck (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/SwipeNewSeenTest.kt`: `a decided post stops being unread in Followed and in every saved search (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/AbsorbedMarksEffectTest.kt`: `a copy the feed folded is dropped from Followed and dropped again when a check marks it again (ADR 0248)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/DistinctByFileTest.kt`: `every copy a fold hides is reported with the card that kept its place (ADR 0248)`, `a later fold carries an earlier hidden copy to the card that now owns its file (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/AbsorbedMarksTest.kt`: `a copy of a card you already saw is not new and the card stays seen (ADR 0248)`, `a copy of a card that is still new leaves one mark on the card (ADR 0248)`, `a card nobody marked takes the mark of the copy that was dropped, announcement included (ADR 0248)`, `dropping a copy writes no seen mark, so the witness and a skipped unit stay as they were (ADR 0248, 0250)`, `the same drop on saved searches keeps the card and takes the copy's announcement (ADR 0248)`, `dropping twice changes nothing more (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/AbsorbedMarksInvariantTest.kt`: `after any load no copy stays new, and a file with something new keeps exactly one new card whichever order loads it (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SavedSearchesCodexViewModelTest.kt`: `the feed reports each copy a saved search folds away with the card that kept its place (ADR 0248)`
- Left to prose: the claimed seed (a Compose back-stack ViewModel); the Continue row's clock, expiry refresh and cache reset; the race between a check and a seen write, which is the base's behaviour for the Viewer too.

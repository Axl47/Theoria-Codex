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
- A decided card clears every unread mark it stands for, through the one path the Viewer uses: Swipe new marks the decided post, and every post the shelf's file deduplication folded into it, in both Followed and every saved search, so a post unread in both leaves neither behind. The folded ids come from the same `groupedByFile` pass that chose the card and travel with the feed state and the claimed seed; the global `FileMirrorIndex` is not used for seen writes, because it links across the whole session and can clear a different visible card. The Followed and Searches shelves treat a card as unread when any post folded into it is, so a hidden mirror cannot hold an unread mark with no card. A Searches branch deduplicates its own results before the shelf does, so only mirrors folded by the shelf itself are carried there. The Viewer and a scroll visit still mark only the post they show. Counts stay per id: a mirrored file counts once for each profile that posted it (#819).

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
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SavedCodex.kt`: `standsForUnread`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `groupedByFile`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LiveCodexFeed.kt`: `LiveCodexFeedState`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/resume/ContinueItemTest.kt`: `a gallery is in progress between its first and last page only (ADR 0248)`, `a gallery's reading time, not its first view, ranks it and a gallery without a reading position never shows (ADR 0248)`, `the newest activity wins and anything older than the window is gone (ADR 0248)`, `a search stands only while nothing was opened after it (ADR 0248)`, `a chapter finished after a search supersedes it though the series is no longer resumable (ADR 0248)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepositoryTest.kt`: `resumable is the newest read series with an unread entry, followed or not (ADR 0248)`, `a delisted read chapter neither crashes nor ranks the resumable series (ADR 0248)`, `resuming follows the newest opened chapter and reports the last read time (ADR 0248)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `every decided card is reported to the marker once and Undo does not unreport it (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `sort unfiled shows only when there is something to sort and hands the unfiled likes to the deck (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/SwipeNewSeenTest.kt`: `deciding the card of a mirrored file clears the mark of every profile that posted it (ADR 0248)`, `a decided post stops being unread in Followed and in every saved search (ADR 0248)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/DistinctByFileTest.kt`: `every hidden copy is reported under the one post that kept its place (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SavedNewPostsTest.kt`: `a card stands for the mirror of its file that is still unread, whichever copy the shelf kept (ADR 0248)`
- Left to prose: the claimed seed (a Compose back-stack ViewModel); the Continue row's clock, expiry refresh and cache reset; the race between a check and a seen write, which is the base's behaviour for the Viewer too.
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCopiesTest.kt`: `a series read through one group's copy of its last chapter is not resumable (ADR 0248, 0253)`, `an older unfinished series still resumes behind twenty newer ones finished through one group's copies (ADR 0248, 0253)`

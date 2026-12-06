# 0247. Continue strip and Swipe new

Status: Accepted

## Context

Triage Swipe, Save suggestions and the unread marks already exist; Phase 2 wires them into daily catch-up. The Library header is persistent chrome, and unread marks are owned by the new-post checks, which can drop and re-add ids.

## Decision

- The Continue strip is one row in the Library header, composed only when `continueItem` returns something, so it takes no space and no copy when nothing is in progress. In progress means started, unfinished and active within `CONTINUE_WINDOW_MS`; the newest of a gallery, a chapter or episode, and a search wins.
- A gallery is in progress when its furthest viewed page is past the first and short of its known length, so reaching the last page ends it even if the reader pages back; single-media posts and galleries of unknown length never qualify.
- A chapter or episode comes from `SeriesRepository.observeResumable`: the newest-read stored series, followed or not, that still has an unread entry, resumed through `continueEntry` like the series page's own Continue button.
- A search stands only while no post was opened after it; opening anything supersedes it.
- Swipe new triages the shelf's loaded unread posts in the existing deck. Each decision marks that post seen through the shelf-scoped handler; Undo does not un-mark, because a seen mark never reverts. A check that drops a seeded id before the write and re-adds it later can bring it back unread, as it can for the Viewer.
- Sort unfiled seeds the Likes deck with liked posts held by no made Codex, using the mirror-expanded membership already shared as `LocalCodexPostIds`. Its Save targets are the deck's usual suggestions, tags only until the picture model and signatures exist (ADR 0245).

## Consequences

The strip needs no state of its own. Unfollowed series count, so a series read once resurfaces for 14 days. Revisit the window if the strip lingers too long.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/resume/ContinueItem.kt`: `continueItem`, `CONTINUE_WINDOW_MS`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `observeResumable`
- `app/src/main/java/com/theoriacodex/app/ui/ContinueViewModel.kt`: `ContinueViewModel`
- `app/src/main/java/com/theoriacodex/app/ui/TriageDestination.kt`: `markSeenOnDecision`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/TriageDecisionMarking.kt`: `markDecidedPosts`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `rememberSortUnfiledAction`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/resume/ContinueItemTest.kt`: `a gallery is in progress between its first and last page only (ADR 0247)`, `the newest activity wins and anything older than the window is gone (ADR 0247)`, `a search stands only while nothing was opened after it (ADR 0247)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepositoryTest.kt`: `resumable is the newest read series with an unread entry, followed or not (ADR 0247)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `every decided card is reported to the marker once and Undo does not unreport it (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `sort unfiled shows only when there is something to sort and hands the unfiled likes to the deck (ADR 0247)`
- Left to prose: the race between a check and a seen write, which is the base's behaviour for the Viewer too.

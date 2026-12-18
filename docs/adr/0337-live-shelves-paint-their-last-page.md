# 0337. Library's live shelves paint their last page at launch and swap it like Search's cached page

Status: Accepted

## Context

Search and For You paint the last page they showed while fresh results load (ADRs 0080, 0082 and 0214). Library's Followed and Searches shelves showed "Loading posts…" at every launch until the network answered, while the rest of Library is local and appears at once. The live feeds behind them are append-only (ADR 0152), are shared by the shelf and the full collection, and their branches (one per followed creator or saved search) answer at different times.

## Decision

- Each shelf keeps its last first page in its own single-slot `FirstPageStore` file in the cache directory (`followed_shelf.json`, `saved_searches_shelf.json`), keyed by the active profile and the shelf's branches (`KeptShelfKey`): the selected follows by membership and creator, or the selected saved searches by id and replay key. A read under any other key returns nothing, so another profile's shelf, or one from before an unfollow, a filter change or an edited search, never shows. A profile change resets the feed.
- A load (first load, pull-to-refresh or Retry) that ends with at least one branch answering writes the shelf's fresh posts, without kept leftovers; load-more pages are never written. Writes go through the store's `admit`, which refuses a retired profile under the same lock as profile deletion's clear. Settings' cache clearing deletes both files.
- Only a ViewModel's first build reads the file, alongside the fetch. Kept posts show only while no fresh post has, are filtered to sources still available (and enabled, for saved searches) each time the feed resets, and teach `FileMirrorIndex` their files as Search's cached page does.
- While kept posts show, branch answers are held back and nothing loads more. When the load ends with an answer: unscrolled, the fresh posts replace the kept page; once the shelf row or the collection grid has scrolled past its first item (`keptScrolled`), kept posts stay in place, a fresh copy takes its kept twin's place, and fresh posts go after them. A load with no answer leaves the kept page with the shelf's refresh failure. A reset under the same key keeps the kept page; pull-to-refresh replaces it whole.

## Consequences

A relaunch shows each shelf's posts from the disk caches at once; fresh posts arrive together when the slowest branch answers instead of one creator at a time. A scrolled kept page can keep a post the creator removed until the next refresh. The kept page carries no file groupings, so a kept card stands for itself alone until the fresh posts arrive. New-post marks are unchanged: they are recorded per post key, so a kept card on screen marks only that post.

## Applies to

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LiveCodexFeed.kt`: `LiveCodexFeedController` (`reset`, `readKept`, `settleKept`, `rememberPage`, `keptScrolled`), `LiveCodexFeedState`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/KeptShelfPage.kt`: `KeptShelfKey`, `StoredShelfPage`, `KeptPage`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/FollowedCodexViewModel.kt`: `synchronize`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SavedSearchesCodexViewModel.kt`: `synchronize`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LiveCodexRefresh.kt`: `KeepScrolledKeptPage`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/FirstPageStore.kt`: `FOLLOWED_SHELF_FILE_NAME`, `SAVED_SEARCHES_SHELF_FILE_NAME`, `FILE_NAMES`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LiveCodexKeptPageTest.kt`: `the kept page shows at once and the complete answer replaces it while unscrolled (ADR 0337)`, `a scrolled kept page stays in place, takes fresh copies and fresh posts go after it (ADR 0337)`, `a load where no branch answers keeps the kept page with a refresh failure until Retry answers (ADR 0337)`, `a page kept under another key reads as nothing (ADR 0337)`, `a reset under the same key keeps the kept page and one under another key drops it (ADR 0337)`, `a kept page read after fresh posts showed is ignored (ADR 0337)`, `load more is not kept and a pull to refresh writes the new first page without kept leftovers (ADR 0337)`, `random timings never mix a kept page with partial fresh posts and always settle on fresh posts (ADR 0337)`, `the stored page refuses writes for a retired profile and reads nothing for another key (ADR 0337)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/FollowedCodexViewModelTest.kt`: `a relaunch paints the page kept for its profile and follows, never another profile's or one from before an unfollow (ADR 0337)`, `switching profile while the kept page shows drops it (ADR 0337)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/LiveShelfLaunchJourneyTest.kt`: `theFollowedShelfPaintsItsLastPageAtColdStartAndTheRefreshReplacesIt_adr_0337`, `anotherProfileSeesNoKeptShelfAtColdStart_adr_0337`, `switchingProfileWhileTheKeptShelfShowsDropsIt_adr_0337`, `aShelfKeptBeforeAnUnfollowShowsNothing_adr_0337`

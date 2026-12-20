# 0248. In progress and Swipe new

Status: Accepted

## Context

Library keeps Codices, Saved and History in the same space. Unfinished reading belongs in History. Swipe, Save suggestions and unread marks support daily catch-up.

## Decision

- In progress is the first scrolling item in History’s All view. It shows up to three unfinished items from the past 14 days, newest first, after applying the source filter. Searches stay in the ordinary timeline. Galleries shown here do not repeat in its daily rows.
- A gallery is in progress when its furthest viewed page is past the first and short of its known length, so reaching the last page ends it even if the reader pages back; single-media posts and galleries of unknown length never qualify. Its activity time is its `ReadingPosition.lastViewedAt` (page turns), and a History entry with no reading position never shows, since it would reopen on page one.
- For each recently read series with an unread chapter or episode, followed or not, use the same continuation and downloaded-copy preference as the series page. Only listed entries rank a series. Reuse the loaded entries to resolve local copies.
- Hide stores a local marker for the item’s reading position. Reopening at the same place keeps it hidden. A changed position invalidates the marker. Markers live in the UI restore store, outside backups, and are dropped once their item no longer qualifies (aged out, cleared, finished or moved). Pruning removes only the markers it judged, so a concurrent Hide survives. Undo removes the marker without altering history or reading progress.
- Swipe new triages the shelf's loaded unread posts in the existing deck. Each decision marks that post seen, as the next bullet says; Undo does not un-mark, because a seen mark never reverts. A check that drops a seeded id before the write and re-adds it later can bring it back unread, as it can for the Viewer.
- `TriageDestination` claims its seed once into a ViewModel on its back-stack entry, so a later hand-off for the same or another request cannot change a deck that is open or recreated; after process death there is nothing to claim and the deck closes (ADR 0095).
- Sort unfiled seeds the Likes deck with liked posts held by no made Codex, using the mirror-expanded membership already shared as `LocalCodexPostIds`. Its Save targets are the deck's usual suggestions, tags only until the picture model and signatures exist (ADR 0245).
- A left swipe in Sort unfiled means "leave unfiled". It is kept per Likes Codex in the UI restore store, so it needs no database change and is not in the app's backup files; Android's own device backup copies that store as a whole. Undo removes the mark its swipe added and no earlier one. A deck opens only after every mark write is in. Later decks leave those Likes out until no other unfiled Like remains, then offer every unfiled Like again. A right swipe likes an already liked post, which changes nothing, so it comes back. The store keeps the newest `MAX_LEFT_UNFILED` marks; an older one is offered again.
- A decided card clears every unread mark it stands for, through the one path the Viewer uses: Swipe new marks the decided post, and every post the shelf's file deduplication folded into it, in both Followed and every saved search, so a post unread in both leaves neither behind. The folded ids come from the same `groupedByFile` pass that chose the card and travel with the feed state and the claimed seed; the global `FileMirrorIndex` is not used for seen writes, because it links across the whole session and can clear a different visible card. A Multi-Search and a saved search's pages hand on the posts they folded away (`FileGroups.folded`) beside the cards they kept, and each later fold, the shelf's and live Search's included, runs over cards and folded posts together, so the record covers every copy and a later post matching a folded copy folds too. Live Search keeps its record beside its results (`SearchContentUiState.copies`): a later page keeps the cards on screen in place (`plusFiles`), fresh posts replacing a scrolled cached page record their copies under the cards kept, and a new search replaces the record. An Animated search drops stills from each source page before any fold (ADR 0011), so a still never takes the card of its animated copy. A creator page keeps its record the same way, per feed (`CreatorUiState.copies`, parked with its feed): a later page keeps the cards in place and folds into them with the folded posts already loaded (`mergeFeedPosts`, `plusFiles`), and a refresh replaces the record, so seeing a card there in the grid or the Viewer clears every copy. Every grid that keeps a record (Search, a creator page, the Followed and Searches collections) writes a seen card again when a later page or branch folds another copy into it (`SeenPostsEffect`'s `copies`); a followed creator's cards would otherwise never be written twice, because they stay tracked after they are seen. A linked group's page does not fold, so it has no copies to record. Unit counts stay per id: a mirrored file counts once for each profile that posted it (#819). Inbox rows, the Followed and Searches sheet counts and the Library dot read that count through `unitNewCount` or the per-id marks alone.
- A Followed or Searches card is new when a post in its group, the card and every copy folded into it, is new and no post in it was seen in Followed or any saved search (`CardMarks`); a post only listed when a follow or search began, its baseline, is not seen here (#1329). Several new copies of one file make one new card; a card whose file was seen in any copy is not new, including a copy on another site known this session (`FileMirrorIndex`, #1322); that copy is read only: it hides the marker, and the card's own mark, its Inbox row and the Library dot stay until the card is seen. The shelf sorts and seeds Swipe new with new cards, and its label counts each new card once plus each new post no loaded card stands for (`newCount`). The collection grid badges cards by the same rule from the marks it read at open, counting what the Viewer showed as seen, so badges stay for the visit and a copy folding in later never marks a card new again.

## Consequences

The Library header stays the same size when progress changes. Unfollowed series still qualify. Hiding a title does not change reading progress or backups.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/SeenPosts.kt`: `SeenPostsEffect`
- `app-logic/src/main/kotlin/com/theoriacodex/app/resume/InProgressItem.kt`: `inProgressItems`, `IN_PROGRESS_WINDOW_MS`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `observeResumableEntries`, `resumableSeries`
- `app/src/main/java/com/theoriacodex/app/ui/InProgressViewModel.kt`: `InProgressViewModel`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/Repositories.kt`: `InProgressHiddenStore`
- `feature-library/src/main/kotlin/com/theoriacodex/app/recents/RecentsInProgress.kt`: `InProgressSection`
- `app/src/main/java/com/theoriacodex/app/ui/TriageDestination.kt`: `markSeenOnDecision`, `onTriageDecision`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/TriageDecisionMarking.kt`: `markDecidedPosts`, `leaveSkippedUnfiled`, `leftUnfiledAfterSwipes`
- `app/src/main/java/com/theoriacodex/app/ui/TriageFeeds.kt`: `settledTriage`
- `app-logic/src/main/kotlin/com/theoriacodex/app/codex/UnfiledLikes.kt`: `unfiledOffer`, `leftUnfiledKey`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/Repositories.kt`: `LeftUnfiledStore`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `rememberSortUnfiledAction`
- `app/src/main/java/com/theoriacodex/app/ui/NewPostsEffects.kt`: `newPostsDecisionHandler`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CardMarks.kt`: `CardMarks`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SavedCodex.kt`: `savedMarks`
- `app/src/main/java/com/theoriacodex/app/ui/NewPostsEffects.kt`: `rememberCardMarks`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`: `groupedByFile`, `plusFiles`
- `app-logic/src/main/kotlin/com/theoriacodex/app/search/state/SearchContract.kt`: `SearchContentUiState`
- `app-logic/src/main/kotlin/com/theoriacodex/app/search/state/SearchStateReducer.kt`: `SearchStateReducer`
- `app-logic/src/main/kotlin/com/theoriacodex/app/feed/FeedResults.kt`: `mergeFeedPosts`
- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/state/CreatorStateContract.kt`: `CreatorUiState`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SavedSearchFeedLoader.kt`: `SavedSearchQueryBranch`, `SavedSearchBranch`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/NewPostMarks.kt`: `unitNewCount`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LiveCodexFeed.kt`: `LiveCodexFeedState`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/resume/InProgressItemTest.kt`: `a gallery is in progress between its first and last page only (ADR 0248)`, `items are ranked by reading time and leave after the window (ADR 0248)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepositoryTest.kt`: `resumable is the newest read series with an unread entry, followed or not (ADR 0248)`, `a delisted read chapter neither crashes nor ranks the resumable series (ADR 0248)`, `resuming follows the newest opened chapter and reports the last read time (ADR 0248)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageDeckTest.kt`: `every decided card is reported to the marker once and Undo does not unreport it (ADR 0248)`, `left swipes and Undo in any order leave exactly the passed likes unfiled (ADR 0248)`, `reopening reads the marks only after the last swipe and Undo have landed (ADR 0248)`, `Undo of a swipe on a like already left unfiled keeps that mark (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `sort unfiled shows only when there is something to sort and hands the unfiled likes to the deck (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/SwipeNewSeenTest.kt`: `deciding the card of a mirrored file clears the mark of every profile that posted it (ADR 0248)`, `a decided post stops being unread in Followed and in every saved search (ADR 0248)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/DistinctByFileTest.kt`: `every hidden copy is reported under the one post that kept its place (ADR 0248)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/model/FoldRecordInvariantTest.kt`: `whatever pages and branches a load arrives in, every copy stays recorded under the card that shows its file (ADR 0248)`, `copies matched by picture alone stay recorded under some shown card through every fold (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SavedSearchesCodexViewModelTest.kt`: `every copy of one file stays recorded under the card that shows it, from any source, page or search (ADR 0248)`, `an Animated Multi-Search keeps the animated copy of a file whose still copy it hides (ADR 0248)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SavedNewPostsTest.kt`: `seen marks join each follow's seen posts, keyed by its source, with each search's (ADR 0248)`, `a post new for a follow stays new when a saved search only listed it at its first check (ADR 0248)`, `posts only listed when a follow or search began are not seen marks (ADR 0248)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/CardMarksInvariantTest.kt`: `one new card per file with a new copy and none seen, and clearing a card clears every copy (ADR 0248)`, `a card whose file was seen as another post known elsewhere is not new, and its own mark stays (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/NewPostMarkersTest.kt`: `a folded file is one card, new only while no copy was seen, and scrolling past it clears every copy (ADR 0019, 0248)`, `scrolling a Search card clears every copy the search folded into it, wherever it is new (ADR 0019, 0248)`
- `ui-kit/src/test/kotlin/com/theoriacodex/app/creator/state/CreatorFoldRecordTest.kt`: `a later page folds a copy of a copy folded earlier into its card and records every copy (ADR 0248)`, `a parked feed keeps its record and a refresh replaces it (ADR 0248)`, `whatever pages, refreshes, feed switches, failures and late answers a creator page goes through, its cards and record cover what it loaded (ADR 0248)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/CreatorProfileViewModelTest.kt`: `the Viewer reads which copies each creator card stands for, so viewing a card clears every copy (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerRestorationWorkflowTest.kt`: `the Viewer clears the copies a creator card stands for only when opened from that creator's feed (ADR 0248)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/SeenPostsTest.kt`: `a card that stays tracked is written again when a later page folds another copy into it (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/search/state/SearchRequestReducerTest.kt`: `a later page folds a copy of a copy folded earlier into its card and records every copy (ADR 0248)`, `a new search replaces the record of folded copies (ADR 0248)`, `fresh posts replacing a scrolled cached page record their copies under the cards kept in place (ADR 0248)`, `a cached first page shows one card per file and records its copies (ADR 0248)`
- `app/src/test/java/com/theoriacodex/app/ui/InProgressViewModelTest.kt`: `hide survives a restart until new progress, and Undo restores without touching progress (ADR 0248)`, `markers are dropped once their item no longer qualifies (ADR 0248)`, `a refresh moves the series cutoff forward (ADR 0248)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/codex/UnfiledLikesTest.kt`: `likes left unfiled are not offered again until only those are left, per profile (ADR 0248)`
- Left to prose: The screen triggers that refresh at expiry and on return. The back-stack owner claims a Swipe seed once. The existing race between a check and a seen write also applies to the Viewer.
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCopiesTest.kt`: `a series read through one group's copy of its last chapter is not resumable (ADR 0248, 0253)`, `an older unfinished series still resumes behind newer ones finished through one group's copies (ADR 0248, 0253)`

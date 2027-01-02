# 0082. Search requests end through one reducer that keeps results on screen and ignores foreign answers

Status: Accepted

## Context
Searches run live while the user edits, may answer partially, and may reuse a cached first page. A late or failed answer must not flicker, replace the wrong search, or lose the user's place.

## Decision
- Every search is live, so results on screen stay until the next search's results replace them (`retainsResultsWhileRefreshing`).
- The continuation is stored with the results on screen (`SearchContentUiState.continuation`) and changes only when they do; `canLoadMore` is read from it. Early results and a cached first page carry none. A new search that is cancelled, or a refresh that fails, before showing anything therefore leaves the posts on screen paging on. Nothing loads a page while a search runs. A page belongs to the results on screen only while they are the search it was asked for, otherwise the request is cancelled. A failed page keeps the retried source so Retry repeats it.
- A search that never answered still becomes the applied one, so Retry repeats it, and it is recorded for its mode; an answer that reports failure counts as a search that never answered. A temporary source pick becomes the applied search the same way but is never recorded for its mode. A cached first page shown before the answer arrives is not recorded for its mode (`recordForMode = false`), so the mode's entry stays as the preceding search left it, which may be a failure or a partial result.
- The applied query may be a normalized form of what was asked; it is kept as `shownQuery`.
- While a cached first page shows (`CachedFirstPage.SHOWN`), partial results wait for the complete answer to avoid flicker. Unscrolled, the complete answer replaces it and asks the grid back to the top (`rootResult`) unless an open restore request is moving the grid (a restore that has moved it counts as scrolling the page), so newer posts the answer puts in front show first instead of the grid staying anchored on a cached post; a press begun on a card before the swap opens that post, never the card that moved under the finger; a drag on the cached page counts as scrolling it. After the user scrolls it (`SCROLLED`), shown posts stay put and new ones go below unless they copy a post above (`refreshed`); a fresh post takes the cached picture hash when its own missed the listing's wait for the same preview.

- A refresh of the posts on screen (`rerunApplied`) that brings an answer asks for the top the same way, from its first partial answer on, but only for a grid that is at the top and still when the answer arrives (`onlyFromTop`, decided once by `SearchScrollRestorationEffect` before the new posts are laid out). A user who has scrolled keeps their place. A failed refresh leaves the posts and the place alone.

## Consequences
Partial results can only show on an empty or unscrolled grid.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/search/state/SearchStateReducer.kt`: `SearchStateReducer`, `rootResult`, `refreshed`, `withFailedRequest`
- `app-logic/src/main/kotlin/com/theoriacodex/app/search/state/SearchContract.kt`: `SearchContentUiState`, `canLoadMore`, `retainsResultsWhileRefreshing`
- `app-logic/src/main/kotlin/com/theoriacodex/app/feed/CachedFirstPage.kt`: `CachedFirstPage`, `withPictureHashOf`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/search/state/SearchRequestReducerTest.kt`: `fresh posts that replace an unscrolled cached page return the grid to the top, a scrolled one stays (ADR 0082)`, `fresh posts leave a restore that is moving or has moved the grid alone (ADR 0082)`, `a refresh that replaces shown posts asks for the top once, from its first answer (ADR 0082)`, `begin loading clears old error while retaining visible content (ADR 0082)`, `the results on screen keep their place until an answer replaces them (ADR 0082)`, `a page for a search no longer on screen is cancelled (ADR 0082)`, `a search that never answers becomes the applied search so Retry repeats it (ADR 0082)`, `a temporary search that never answers becomes the applied search without replacing the mode's last one (ADR 0082)`, `a cached first page shown before the answer leaves the mode's last search in place (ADR 0082)`, `page failure merges provider status and leaves the search and its retry in place (ADR 0082)`, `after early results an untouched draft follows whichever query the request ends on (ADR 0082)`, `a cached first page holds back early results and is not yet the mode's search (ADR 0080, 0082)`, `a scrolled cached page keeps its posts in place when the fresh ones arrive (ADR 0082)`, `a refresh that fails leaves the cached first page on screen (ADR 0082)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/search/state/SearchPlaceReducerTest.kt`: `a refresh answered by failure keeps the place of the posts it leaves on screen (ADR 0082)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchPageRecoveryTest.kt`: `scrolling on while a refresh runs leaves it alone, and after it fails loads the next page (ADR 0082)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchApplyScrollTest.kt`: `fresh results that add newer posts ahead of an unscrolled cached page show the newest first (ADR 0082)`, `a press begun on a cached card before the swap opens that post, not the one moved under it (ADR 0082)`, `a drag on the cached page keeps its posts in place when the answer lands (ADR 0082)`, `a cached page whose first posts are hidden still counts as unscrolled at its top (ADR 0082)`, `a refresh at the top shows the newest first, also when its first answer is partial (ADR 0082)`, `a refresh never moves a user who had scrolled or scrolls while it runs (ADR 0082)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchRefreshPresentationTest.kt`: `a failed refresh keeps the loaded posts on screen under one message with Retry (ADR 0082)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/search/state/SearchScrollRestorationTest.kt`: `a refresh returns only a grid that was at the top, and may do so on its first partial answer (ADR 0082)`

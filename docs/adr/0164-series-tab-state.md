# 0164. The Series tab keeps some state across process death, holds the grid until saved options arrive, and drops stale answers

Status: Accepted

## Context

Source calls are slow, sources and extensions can change while answers are in flight, and the system can kill the process while the tab is open. The tab must not show the Following grid under default options and then reorder it, and must not ask a source for a listing the screen hides.

## Decision

- Across process death only the search text, the browsed source and the view are kept (`SAVED_SEARCH`, `SAVED_BROWSE`, `SAVED_VIEW`); the browsed listing, its filters, the filter sheet, the kind filter and the view's other state restart at the source's popular series. Search and browsed source show again once sources have loaded. The Following grid's sort and filter persist across launches through `SeriesLibraryPreferences`, whose preferences open lazily on the first read, off the main thread; a write comes after it.
- The saved view is restored at once. When there is none, the default (Following when any series are followed, else Browse) is chosen only after the saved options are read, and a view chosen with `chooseView` during that read wins. `content` passes no followed series until `libraryLoaded`, so the Following grid never shows under the defaults first.
- Browse loads a listing only while it shows with nothing browsed, no search on screen and sources loaded (the state collector in `SeriesTabViewModel`'s `init`, which calls `browse`); it takes the source browsed before process death, else the first. `searchAllSources` starts the search before switching to Browse for the same reason.
- A source that is replaced (its extension updated) is browsed afresh when Browse shows, else dropped until its listing shows. A search on screen, or one sent before the sources loaded, runs in every source that is new or replaced. Labels are taken again on each change because a source turned on can share a name with one already listed. An answer from a source switched off or replaced meanwhile is dropped.
- Each listing on screen (the browsed one, one row per source of a search) is a `PagedListing`, which holds its source, query, answer and load together; the tab's state is built from them. Replacing or closing a listing cancels its load in the same step, and an answer that arrives anyway is dropped, so no caller has a second thing to remember. Its `generation` tells the screen a replaced listing from the one it replaced when their next page is the same number. `followShown` is followed in the view model, not in the tab's composition, because the pager drops the composition before it reports another tab settled; once the tab is left the filter sheet closes and a filtered browse returns to popular.
- The filter sheet's filters load afresh each time it opens, since some sources fill theirs in from what they fetched meanwhile; a source whose filters fail to load offers none, and the sheet still searches it. Searching before the filters load keeps the filters of the listing on screen and changes only the text.
- A source's own results open on the source results route (shared with genres) above the tab (source and query as arguments), so they survive process death like any route and the tab holds no second listing. `openSource` hands the listing the search already loaded for that source and query to `SourceResultsHandover`, with its paging flags reset, and the route's first start takes it, so the screen shows at once and sends the source no second request for page one. The holder keeps one listing in memory, never in route arguments since a listing can be long; any take clears it, a take for another source or query finds nothing, and after process death, or when the row had not loaded, the route fetches page one.
- Nulls in `SeriesTabState` and `SeriesTabContent` mean "not yet" or "none", never an error: `sources` is null until the extensions that are on have loaded; `search` is null while no search shows, and an empty list for a search sent before the sources loaded, which then runs; `view` is null until the followed series are first read; `kind` (`filter` in `SeriesTabContent`) is null for both kinds; `following` is null until the followed series and the saved options have been read, and, with Downloaded shown, until download counts arrive.
- Returning from a source's results keeps the tab's query and scroll positions, which are saved with the tab's composition. The screen takes each listing and the query or kind shown with it from the same `content` emission, so a tab coming back never shows a new query above old rows.
- `arranged` keeps the stored order (unread first, most first) for ties, in either direction. Series a time sort has no time for go last in either direction, so reversing a sort never brings them to the top.

## Consequences

Anything new that must survive process death goes through the saved-state handle; everything else is expected to restart. `SeriesTabViewModel.state` is rebuilt from the current query, sources and listings whenever one of them changes, and shows a listing only while its source is one of those and, for a search row, its query is the one searched; no emission pairs a query or source with another's answer.

## Applies to

- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesTabViewModel.kt`: `SeriesTabState`, `SeriesTabContent`, `content`, `browse`, `showSources`, `showSearches`, `search`, `followShown`, `openFilters`, `openSource`, `searchSource`, `searchAllSources`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesTabScreen.kt`: `SeriesTabScreen` query state
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesLibrary.kt`: `SharedPreferencesSeriesLibraryPreferences`, `arranged`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/PagedListing.kt`: `PagedListing`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SourceResultsHandover.kt`: `SourceResultsHandover`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesSourceResultsViewModel.kt`: `SeriesSourceResultsViewModel`

## Guarded by

- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesTabListingOwnershipTest.kt`: `answersArrivingInAnyOrderOnlyEverShowUnderTheQueryThatAskedForThem_adr_0164`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesTabViewModelTest.kt`: `aSourceOpenedFromGlobalSearchShowsTheResultsAlreadyLoadedWithoutAskingAgain_adr_0164`, `aSourceScreenWithNothingHandedOverAsksTheSourceItself_adr_0164`

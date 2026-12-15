# 0247. One Search chip opens each Codex screen's own tag search, and Library › Codices carries the same chip

Status: Accepted

## Context

Phase 1 ([0244](0244-library-search-and-picture-tag-filtering.md)) made every Codex screen's tag sheet search source and picture tags over the posts that screen holds, but only Library › Codices had a Search icon, crowded beside a text sort label, and inside a Codex the same sheet hid behind a "Tags" chip. Title bars have no room for another icon.

## Decision

- The first chip of every `CodexDetailChipRow` is the Search chip: icon only, content description "Search <screen name>", opening the existing tag sheet with the field focused (`CodexTagFilter.openFocused`, the same state the Library search request sets). With tags chosen it shows them with the Search glyph and a Clear action. There is no second entry, so the old idle "Tags" chip is gone.
- Scope is the posts the screen holds, as before: a Codex, Likes, Followed and Searches (the pages loaded so far), or the whole Library on Library search. The chip is always tappable, as the Tags chip was, and the sheet appears once the tag index exists.
- Selection dismisses the sheet and a search request arriving during it is consumed without opening, so nothing surfaces over selection mode.
- The tag filter (`rememberCodexTagFilter`) owns the index, the posts on screen, the typed filter draft and the open sheet. The draft lives with the filter, so it survives the sheet unmounting while the posts reload, and it is cleared whenever the sheet closes or turns into Search sites, so the field still starts empty each time the sheet opens.
- Search sites builds its options from the Codex's member posts (even when a Smart Codex's tag filter indexes the whole Library for rule editing) and remembers both the tag index (`CodexSiteSearchOptions.builtFor`) and member list (`CodexSiteSearchOptions.posts`) they came from. It edits a query only from options built for the posts on screen (`canSearchSitesWith`): while the index or the options catch up, the sheet stays open with the query in progress, and its tag chips and Draw are disabled.
- Library › Codices keeps the same `CodexSearchChip`. Library actions groups New Codex, Sort Codices and idle transfers. Sort Codices shows its current sort and direction and opens the existing sort picker. Active transfers stay in the header so progress remains visible.

## Known limits

While the index rebuilds for changed posts, the chip row and tag list keep showing the previous snapshot rather than blanking, so the row does not flicker on every membership change. An empty Codex has no chip row.

## Consequences

Search looks and behaves the same on every Codex screen without a new row or word. A Codex's current sort is no longer visible until the menu opens.

## Applies to

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSearchChip.kt`: `CodexSearchChip`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `CodexTagFilter`, `rememberCodexTagFilter`, `CodexDetailChipRow`, `canSearchSitesWith`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheet.kt`: `CodexTagFilterSheet`, `CodexTagSheets`, `CodexSiteSearchOptions`, `codexSiteSearchOptions`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagSearchSheet.kt`: `CodexTagSearchSheet`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexLibraryActionsMenu.kt`: `CodexLibraryActionsMenu`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexListScreen.kt`: `CodexListHeaderActions`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `the search chip opens its screen's tags and asks for the field focus (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `a search request that arrives during selection is consumed without opening the sheet (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexGridReorderUiTest.kt`: `the header's Search chip opens Library search and Sort Codices says its mode and direction (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterTest.kt`: `Search sites built for earlier posts cannot add or draw until the posts on screen are indexed (ADR 0247)`, `Smart Codex Search sites uses only the Codex's members even when the tag index covers the whole Library (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterStateTest.kt`: `typed filter text survives a reload of the Codex's posts (ADR 0247)`
- Left to prose: focus itself (Robolectric dialogs cannot take it, so the test checks the request flag).

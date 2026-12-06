# 0247. One Search chip opens each Codex screen's own tag search, and Library › Codices carries the same chip

Status: Accepted

## Context

Phase 1 ([0244](0244-library-search-and-picture-tag-filtering.md)) made every Codex screen's tag sheet search source and picture tags over the posts that screen holds, but only Library › Codices had a Search icon, crowded beside a text sort label, and inside a Codex the same sheet hid behind a "Tags" chip. Title bars have no room for another icon.

## Decision

- The first chip of every `CodexDetailChipRow` is the Search chip: icon only, content description "Search <screen name>", opening the existing tag sheet with the field focused (`CodexTagFilter.openFocused`, the same state the Library search request sets). With tags chosen it shows them with the Search glyph and a Clear action. There is no second entry, so the old idle "Tags" chip is gone.
- Scope is the posts the screen holds, as before: a Codex, Likes, Followed and Searches (the pages loaded so far), or the whole Library on Library search. The chip is enabled, and the sheet shown, only while the tag index was built from exactly the posts the screen now holds (list equality, the same key that rebuilds the index), so a tap or request never shows tags of replaced posts.
- Selection dismisses the sheet and a search request arriving during it is consumed without opening, so nothing surfaces over selection mode. An empty Codex has no chip row, as before, so Library search with no saved post offers no way to reopen the sheet.
- Library › Codices uses the same `CodexSearchChip` in its existing header, and Sort is icon-only. The visible sort label told the user the current mode and direction; they remain in the sort button's content description ("Sort Codices: <mode>") and state description ("Ascending"/"Descending"), and the open menu marks the active choice.

## Consequences

Search looks and behaves the same on every Codex screen without a new row or word. A Codex's current sort is no longer visible until the menu opens. Another entry on these bars (a Continue strip, "More like this Codex") adds one chip item or header action.

## Applies to

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSearchChip.kt`: `CodexSearchChip`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `CodexTagFilter`, `rememberCodexTagFilter`, `CodexDetailChipRow`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexLibrarySortMenu.kt`: `CodexLibrarySortMenu`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexListScreen.kt`: `CodexListHeaderActions`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `the search chip opens its screen's current tags, stays enabled for an equal reload and asks for the field focus (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `the search chip is disabled while the tag index is missing (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterSheetTest.kt`: `a search request that arrives during selection is consumed without opening the sheet (ADR 0247)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexGridReorderUiTest.kt`: `the header's Search chip opens Library search and Sort says its mode and direction without a label (ADR 0247)`
- Left to prose: focus itself (Robolectric dialogs cannot take it, so the test checks the request flag).

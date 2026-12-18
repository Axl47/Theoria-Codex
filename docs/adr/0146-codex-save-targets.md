# 0146. Save-to-Codex surfaces share one save path, exclude Likes, and rank like the one-tap suggestions

Status: Accepted

## Context

A post can be saved from the picker sheet or by one-tap surfaces, and both must behave the same. Saves must finish after the sheet closes, and Likes is filled only by liking.

## Decision

- `CodexSaver` is the one save path behind the Save-to-Codex picker and quick save, so both behave the same. `CodexSaveViewModel` is activity-owned so save jobs survive sheet dismissal and configuration changes.
- The picker never offers Likes as a target (`SaveToCodexSheet` filters it out before ranking): Likes is filled by liking.
- The picker ranks by relevance like the one-tap suggestions (`rankSaveTargets`) when relevance sorting is on, and by the library sort alone otherwise.
- `SaveSuggestionSource` observes the active profile's Codices, their Library snapshot ([0296](0296-the-library-is-one-incremental-snapshot.md)) and covers once and shares them across every post being asked about; each post adds only its relevance lookup. The shared library stops 5 s after its last collector.
- A live suggestion ranks again when `SearchSaveMemory` records a save from its search. The save is remembered only once it lands, by the save's owner rather than its caller, so a caller that leaves mid-write loses nothing and a failed save teaches nothing; the library's own update can therefore rank before the memory knows. A Codex awaiting deletion is left out before ranking, so it is neither offered nor named as holding the post, and takes no quick save from a fan or drop already on screen.

## Consequences

Any new save surface must go through `CodexSaver` and `rankSaveTargets` to stay consistent with the others.

## Applies to

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSaver.kt`: `CodexSaver`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveViewModel.kt`: `CodexSaveViewModel`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SaveToCodexSheet.kt`: picker target list and ranking
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SaveSuggestionSource.kt`: `SaveSuggestionSource`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/QuickSaveViewModelTest.kt`: `a save is remembered when it lands, whether or not its caller is still there (ADR 0146)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SaveSuggestionSourceTest.kt`: `a search save remembered after the library has re-ranked still moves that Codex to the top (ADR 0146)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/codex/SearchSaveMemoryTest.kt`: `watching a search reports its saves as they are recorded, and no other search's (ADR 0146)`
- Left to prose: the shared save path, the Likes exclusion and the shared library predate this section.

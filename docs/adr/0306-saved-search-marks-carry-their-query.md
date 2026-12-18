# 0306. Saved-search new-post marks are tied to the query they were taken for

Status: Accepted

## Context

A saved search's new-post marks live in the UI restore store under its id, while its query lives in the saved-search store. The query changes under the same id when it is edited, when a backup is restored over an edit, or by any later writer of that store. A reset wired to one writer misses the others, and misses a process death between the query write and the reset. Marks left from the old query count the new query's whole first page as new.

## Decision

- `SavedSearchNewPosts.queries` holds, per saved search, the `replayKey` its marks and check attempt were taken for: kind, Multi-Search sources and a digest of the mode-normalized query in its stored encoding, term order and spelling included, which is what `replaysAs` compares (ADR 0218). A hash that folds order or case would miss edits a source answers differently.
- One keeper, `followSavedSearchQueries`, compares those keys with the stored searches and, in one write, drops the marks and attempt of each changed one, so its next check sets a baseline and stays due, and records the new key. No writer of saved searches resets marks itself. A failed pass is reported and retried by the next change or start.
- The same write resets the changed search's pending alert. Leaving it to the witness (ADR 0250) is not enough: a new baseline can hold the same seen posts, and the search would stay Skipped.
- The keeper runs once, awaited, after restore and profile-deletion recovery, then on every change of the saved searches.
- A check claims a saved search only when no key is recorded or the recorded one is its own, and records it, so a check can neither refresh marks the keeper has not dropped nor land after the keeper dropped its claim.
- Only the keeper removes entries: it drops the marks, attempt and key of a deleted search together, so they cannot pass for unkeyed ones if its id returns. A check never prunes, since the list it read can be older than another pass's claim.
- Marks stored before keys were recorded are kept and tied to the search as it then stands.

## Consequences

Editing back before the next check still starts over once the keeper has seen the edit. A change to the stored query encoding, its schema version included, or to what replay compares reads as every query changing and resets all marks once; a test pins one key so that cannot happen unnoticed.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/NewPostMarks.kt`: `SavedSearchNewPosts`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SavedSearchRepository.kt`: `replayKey`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/CellUiRestoreRepository.kt`: `followSavedSearches`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SavedSearchNewPosts.kt`: `followSavedSearchQueries`, `SavedSearchNewPostsChecker.checkIfStale`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `keepSavedSearchMarksCurrent`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SavedSearchNewPostsTest.kt`: `restoring a backup over an edited saved search drops the edited query's marks (ADR 0306)`, `a check still running never forgets the query of a search saved after it started (ADR 0306)`, `marks taken for another query are dropped with their attempt, and others are kept (ADR 0306)`, `marks stored before queries were recorded are kept and tied to the search as it stands (ADR 0306)`, `no mix of edits, restores, checks and restarts leaves marks from another query (ADR 0306)`, `a deleted search's marks never come back under another query (ADR 0306)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/FileBackedSavedSearchRepositoryTest.kt`: `the replay key keeps term order and spelling, and reads the same between versions (ADR 0306)`
- Left to prose: that the keeper starts after recovery and no other writer resets marks.

# 0287. Followed checks read one projection of the followed series

Status: Accepted

## Context

A background run decided which followed series were due by reading the Following list's query, then each series row and often its chapter list, one query per series (#453). The Inbox read the same series again through a narrower query of its own. Every query that starts from `followed = 1` scanned the whole series table (#785). A failed check leaves no trace on the series, so pacing a series by its last attempt (#822) needs somewhere to store it.

## Decision

- `SeriesDao.CHECK_INPUTS` is the one projection of the followed series: each one's check time and attempt time, joined to a narrow row per stored entry (number, group, season, upload date, first-seen stamp, read flag, listing order), delisted entries included. `checkRows` runs it once for the due decision and `observeCheckRows` feeds the Inbox; `RoomSeriesRepository` groups the rows into `SeriesCheckFacts` in one place.
- Two readers in core-data share those facts. `releaseHistory` paces from listed entries only and collapses copies with the predicate the reading list uses (`copyGroups`). `unitInput` builds the Inbox's `SeriesCheckInput`, one arrival per chapter ([0291](0291-a-chapter-arrives-once.md)). Copies are collapsed in Kotlin because one grouped SQL query cannot return a chapter's rows as one release when the copies rule holds and as separate releases when it does not, and a second definition of "the same chapter" would drift from the first.
- The Inbox's type carries no check or attempt time: every check stamps one, and the Inbox must not wake for it. For the same reason the projection is not ordered by check time; `checkFollowed` orders the due series itself, never checked first, then the oldest check, so a run its time budget cuts short leaves the most recently checked series for the next run.
- A listing refresh writes only what changed (#311). `storeEntries` still writes the series row on every check, because the check time lives on it, but upserts an entry only when it is new, differs from its stored row (name, number, group, upload date, memo, season, listing position or progress) or has just been withdrawn, and makes no entry write when nothing differs. An entry's position is its index in the listing, so a chapter added at the top still rewrites every row, as does a source whose upload dates come from relative text ("3 hours ago") or whose entry memo is not byte-stable.
- `checkFollowed` reads the full series row by primary key only for a series it is about to request, and skips one that disappeared in between. A repository without its own projection builds `checkFacts` from `observeFollowed`, `series` and `storedEntries`, so test fakes need no change.
- A check that fails stamps `series.attempted_at_epoch_ms` (`SeriesDao.markAttempted`, through `SeriesRepository.recordCheckAttempt`, which a repository without that column leaves a no-op) and leaves the last successful check alone (#822). A series whose extension is missing made no request and is not stamped, and a stamp that cannot be written is reported without failing the run. Only the skipped wait reads it, as the later of the last check and the last attempt (`SeriesCheckFacts.verdict`); the adaptive wait still reads the last successful check, so a series that is not skipped and failed is due again on the next run ([0015](0015-series-entry-storage.md)). A backup carries neither time.
- Schema 30 (`MIGRATION_29_30`) adds the nullable `series.attempted_at_epoch_ms`, empty for every existing series, and `index_series_followed`, a plain index declared on `SeriesEntity` so Room validates it; a partial index on `followed = 1` cannot be declared on an entity. `StoredSeries.attemptedAtEpochMs` round-trips through `toStored` and `toEntity` because every setter rewrites the whole series row, so a field missing from `StoredSeries` would be wiped by the next unrelated write.

## Consequences

Deciding what is due costs one query however many series are followed, and a due series costs one primary-key read before its request. The Inbox re-runs the wider join whenever a series or entry row changes, as it did the narrower one, and drops results that did not change. A version-29 build refuses a version-30 library with "Saved data could not be opened safely", so once a release carries schema 30 a fix goes forward, never back.

## Applies to

- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `CHECK_INPUTS`, `checkRows`, `observeCheckRows`, `markAttempted`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesEntity.java`: `SeriesEntity`, `attemptedAtEpochMs`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesCheckRow.java`: `SeriesCheckRow`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/TheoriaRoomDatabase.java`: `MIGRATION_29_30`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `checkFacts`, `observeCheckInputs`, `toFacts`, `storeEntries`, `recordCheckAttempt`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesCheckFacts.kt`: `SeriesCheckFacts`, `EntryFacts`, `unitInput`, `releaseHistory`, `checkFactsOf`, `verdict`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesRepository.kt`: `SeriesRepository.checkFacts`, `SeriesRepository.recordCheckAttempt`, `StoredSeries.attemptedAtEpochMs`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesUpdates.kt`: `checkFollowed`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCheckFactsTest.kt`: `one query gives every followed series its check time, attempt time and chapter facts, and nothing of an unfollowed one (ADR 0287)`, `a background run decides what is due without reading any series or chapter list one at a time (ADR 0287)`, `a run asks first about the series it checked longest ago, and before those about one never checked (ADR 0287)`, `an unrelated write to a series keeps its attempt time (ADR 0287)`, `followed-series reads search the followed index (ADR 0287)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesRefreshWritesTest.kt`: `a refresh that lists exactly what is stored rewrites no chapter row (ADR 0287)`, `a refresh rewrites only the chapters that were added, changed or newly withdrawn (ADR 0287)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/SeriesCheckPaceTest.kt`: `a failed check stamps its attempt and leaves the last successful check alone, and a series with no extension is not stamped (ADR 0287)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomUpgradeJourneyTest.kt`: `a series stored before attempt times keeps everything and has no failed check on record (ADR 0287)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesCheckScheduleTest.kt`: `a chapter the source stopped listing does not pace the series (ADR 0287)`

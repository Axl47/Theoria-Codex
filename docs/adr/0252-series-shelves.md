# 0252. Followed series sit on named local shelves

Status: Accepted

## Context

A long Following list needs the reader's own grouping, and readers moving from Mihon or Aniyomi already have it as categories. A grouping has to survive a source switch, a backup and the clean-up that drops series nobody follows or started, and must stay local like the rest of the library.

## Decision

- **Storage.** Shelves are rows of `series_shelves` (an id and a unique name) and memberships rows of `series_shelf_members`, both added by schema 26. A membership cascades away with its shelf or its series. Names are trimmed, 1 to `MAX_SHELF_NAME_LENGTH` characters and unique as written (`shelfName`); the sheet and the rename dialog stop typing at the limit and an import truncates. Schema 26 also adds `series.page_layout` (`PageLayout`), carried by a source switch and backup v8 but read and written by nothing until two-page spreads are built (#858).
- **Where shelves live in the UI.** The Following controls show one chip per shelf once a shelf exists; tapping one shows only its series, tapping it again shows all, and the choice is remembered with the other Following options but not counted as a filter. Holding a chip offers Rename and Delete; Delete offers Undo, which brings the shelf back with its series that still exist. Shelves for one series are set from a checkbox sheet, reached from the hold menu of a Following card or from ⋮ › Shelves on the Series page while the series is followed; the sheet also makes a new shelf with the series on it.
- **Shelves follow the series.** `moveSeries` copies memberships to the new source before deleting the old series, in the same transaction. A series on a shelf counts as kept, so it reaches a backup even unfollowed and unstarted.
- **Backups and imports.** A backup holds the shelf list in order (so empty shelves survive) and each series' shelf names, as version 8 only when it holds any ([0024](0024-profile-backup-format.md)). Restoring reuses a shelf of the same name, creates the rest and only adds memberships ([0014](0014-series-backup-merge.md)). Mihon-family categories import as shelves ([0039](0039-tachiyomi-backup-import.md)).

## Consequences

Shelves are per device and per library, not per profile. Names that differ only in case are different shelves, matching Mihon's restore. A series can sit on several shelves, so a shelf is a filter, not a folder; sorting within it is the Following sort.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesShelves.kt`: `SeriesShelfRepository`, `shelfName`, `MAX_SHELF_NAME_LENGTH`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesShelves.kt`: `RoomSeriesShelves`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesShelfEntity.java`: `SeriesShelfEntity`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesShelfMemberEntity.java`: `SeriesShelfMemberEntity`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/TheoriaRoomDatabase.java`: `MIGRATION_25_26`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `moveSeries`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesShelfChips.kt`: `ShelfChips`, `rememberShelfTools`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/ShelfSheet.kt`: `ShelfSheet`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesTabViewModel.kt`: `content`, `chooseShelf`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesActions.kt`: `SeriesAction`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesShelvesTest.kt`: `shelf names are trimmed, never blank, never too long and never shared (ADR 0252)`, `a removed shelf comes back with its series, and a series that is gone stays off it (ADR 0252)`, `a series that is not stored, or a shelf that is gone, takes no membership (ADR 0252)`, `any run of shelf edits leaves the shelves and members a plain model predicts (ADR 0252)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesCopiesTest.kt`: `switching a series' source keeps its shelves, and a preferred group is stored trimmed or cleared (ADR 0252, 0253)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomUpgradeJourneyTest.kt`: `a series stored before shelves keeps everything, prefers no group, has no page layout and sits on no shelf (ADR 0252)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesShelvesTest.kt`: `a selected shelf shows only its members (ADR 0252)`, `the Series page offers Shelves only while the series is followed (ADR 0252)`, `deleting the chosen shelf clears it and Undo brings it back (ADR 0252)`, `the hold menu opens the shelf sheet for that series (ADR 0252)`

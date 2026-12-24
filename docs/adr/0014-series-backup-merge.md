# 0014. Restoring a series backup only adds to what the device holds

Status: Accepted

## Context

A backup restore runs on devices that may already hold the series, further along or with a newer source list. Restoring must never take progress or state away.

## Decision

- A backup holds series that are followed, have a chosen reading mode, an opened entry, or progress (including entries the source no longer lists). A series that was only opened, never read or followed, is not the user's and is excluded.
- Entries the source stopped listing are included so one that returns is as the user left it.
- `mergeRestoredSeries` only adds: flags OR, existing reading mode, opened entry, memo, preferred group and page layout win over the backup's.
- A backup also holds shelves by name, in shelf order so empty ones survive, and each series' memberships. A series with a membership, a group choice or a layout is kept in the backup. Restoring reuses a shelf of the same name, creates the rest, and unions memberships; none is removed.
- `mergeRestoredEntry` takes the further progress: read on either side, and the later page together with the page count it was recorded against. A side without a count (Mihon backups) takes the other's only if it reaches that page, so a page never exceeds its count. The in-page offset follows the page: a later page brings its own offset, and on the same page the farther offset wins (ADR 0192). The later read time and the stored memo win.
- When the device already holds entries for the series (listed or not), the device's rows reflect the source's current list; an entry only the backup has arrives as not listed: kept with progress, neither unread nor new. When the device's list continues such an entry at another address, by the rules a refresh pairs moved entries with (ADR 0015, 0256), its progress goes there and it arrives as moved. Continue (`continueEntry`) works from the listed entries only, so if the restored opened entry is not listed it is not found; Continue then falls back to the latest listed entry the user is partway through, else the first unread entry in reading order, else the last entry, until a refresh lists it again.
- Restoring inserts posts the device lacks and ignores conflicts (`insertPost`), so a post already on the device keeps its stored payload, including its offline paths and resolved media; a backup's payload never replaces it.

## Consequences

Repeated restores are idempotent and cannot regress device progress.

## Applies to

- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `keptSeries`, `mergeRestoredSeries`, `mergeRestoredEntry`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomProfileBackupStore.kt`: `merge`, `mergeSeries`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/CodexLikesDao.java`: `insertPost`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesRepository.kt`: `continueEntry`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/SeriesTurnoverTest.kt`: `a backup from before a turnover restores its progress onto the episodes the device lists now, and the reverse (ADR 0014, 0256)`, `a restored series Continues at the episode the device lists now (ADR 0014, 0256)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomProfileBackupStoreTest.kt`: `a series kept only for its reading mode or an opened chapter is in the backup (ADR 0014)`, `an unfollowed series with chapters marked read from its page, never opened, makes the round trip (ADR 0014)`, `series restore with their progress and add to a stored series without taking from it (ADR 0014)`, `restoring a backup never unfollows a series or turns off its new-chapter downloads (ADR 0014)`, `a restore onto a series the device already opened merges progress and lists nothing the device lacks (ADR 0014, 0025)`, `replaying an import keeps existing media and history while repairing Likes membership (ADR 0014)`, `shelves, a group choice and a layout on a series nobody follows or started survive a backup file into a fresh library (ADR 0014)`, `a restore keeps the device's group and layout, fills the blanks, and unions memberships (ADR 0014)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesProgressTest.kt`: `with its opened chapter no longer listed, continue takes the latest one partway through, else the first unread, else the last (ADR 0014)`
- Left to prose: that the series page hands `continueEntry` only listed entries is wiring in the feature module, which no test in this module builds, so it is unguarded.

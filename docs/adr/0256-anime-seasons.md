# 0256. A season-based anime is one series listed season by season

Status: Accepted

## Context

An Aniyomi extension can group an anime into seasons: its details report `FetchType.Seasons`, and `getSeasonList` returns one anime per season with its own address, title and number. Such anime were refused. Seasons often restart their numbering and some extensions reuse episode addresses across seasons, so two seasons can each have an "Episode 1" that must keep its own progress.

## Decision

- Only the extension decides: an anime is season-based when its details say so, and details decide both ways, so an anime made flat again lists flat. There are no title heuristics, and separately followed series are never grouped.
- A seasonal episode's address is `<season address>\n<episode address>`. Identity is the address, so progress, resume, downloads, offline copies and announcements keep the seasons apart without knowing about them. `core-domain` alone knows the format (`seasonalAddress`, `seasonAddress`, `addressInSeason`, `inSeason`); `AniyomiSeriesSource` builds it and gives the extension back the episode's own address, and the repository reads it only to pair an episode across a change of grouping. Flat anime keep their addresses.
- `entries` asks for the season list, then each season's episodes in turn, and returns one list: seasons by season number, newest first, each in the extension's order. A season whose list fails keeps its stored episodes; the refresh fails only when the season list fails or every season does. A season that is itself season-based fails like any other season ("Seasons aren't supported yet"), so the anime's other seasons still list.
- `SeriesEntry.season` holds the season's title, made unique within the series, in a nullable Room column refreshed like the name. It is backed up with each episode as an advisory `season` key (ADR 0024), because switching sources pairs episodes by it: a restored series lists by season at once, a build without seasons ignores the key, and a backup written without it restores with none until the next refresh; a restore fills a label the device lacks and keeps one it has.
- Two entries pair only within one season: the moved-entry key includes the season, and switching sources carries progress only to a candidate of the same season, skipping when more than one remains. A retitled season misses pairing for that refresh rather than pairing wrongly. When an anime turns season-based or flat, which the addresses' shape tells, the refresh announces nothing (ADR 0015), and an episode keeps its progress and Continue from the dropped episode of the other shape with the same address within its season; the rest pair by number and group only when no number and group repeats in the new listing and every episode of the other shape that this listing drops finds exactly one. A season that fails while an anime turns season-based fails the refresh, so the turnover waits for a complete listing. A season that lists later still pairs by its addresses, never by number. Extensions that keep episode addresses carry everything; a flat list renumbered per season at new addresses carries nothing rather than guessing. Offline copies stay with the old addresses. A listing with a failed season is marked partial, and a source switch to a partial listing fails before moving or deleting anything.
- `SeriesEntry.title` prefixes the season where one entry is named outside its season's list: the Viewer title, Continue, download progress and failures, and the notice for a single new episode.
- Following, unread counts, the background check, Continue and the Viewer's next episode see the whole series in reading order, crossing seasons. Only the Series page shows one season at a time: the chapter-list header names the season and opens a menu of them, the choice survives recreation, it opens on the season to continue, and sort, filters, search and every download-menu action, deleting included, apply to the season on screen. Removing a whole series' downloads stays in the Library, and Mark all as watched stays whole-series, with its undo. Seasons are those the source still lists; the menu appears from two of them, and with one the page still acts on that season alone, so Delete downloads never reaches a season the source dropped. A download or delete action always runs on the scope that is on screen at that moment: the menu captures its season's addresses when it opens, its actions use that set, and it closes as soon as the scope on screen differs from the one it captured (first load, refresh or a new selection). Next unwatched starts from Continue, resolved once over the whole series, when Continue is in the season on screen, else at that season's first unwatched episode.

## Consequences

An anime with twelve seasons costs thirteen calls per refresh, sequential and inside each call's existing limits. Season labels follow the extension's titles, so two seasons that swap places can swap labels; nothing else depends on them.

## Accepted limits

Recorded from the review of #864 (issue #865) as not worth their cost for two users:

- Season labels are the pairing key. Two seasons with one title, removed or reordered, can move a saved selection or an episode's progress to the other; a stable key would need a stored column, and switches between extensions could not use season addresses anyway.
- A warm adapter keeps its grouping for background checks until the series is opened or refreshed, or the extension reloads; checking details on every check would cost a call per series.
- An empty last season, an empty season list, or a season arriving as another vanishes keeps the old episodes listed and announces nothing, as ADR 0015's empty and baseline listings do.
- A season choice whose title vanishes stays saved for the page; the page shows the season to continue, else the newest, and the choice returns if a season takes that title again.
- A flat episode address holding a literal line feed is cut after its first line feed once the adapter's cache is gone, and counts as seasonal when listings pair entries across a change of grouping, for any series.
- A season that lists no episodes on the refresh that turns an anime season-based counts as complete, so with renumbered addresses the other seasons can take its episodes' progress by number.
- An anime with a season that always fails, nested ones included, stays flat with its old episodes until that season loads.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSource.kt`: `entries`, `mediaUpdates`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/Series.kt`: `SeriesEntry`, `title`, `seasonalAddress`, `seasonAddress`, `addressInSeason`, `inSeason`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesSwitch.kt`: `EntryMatcher`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesRepository.kt`: `Release`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`: `storeEntries`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesEntryMoves.kt`: `movedEntries`, `changesGrouping`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesSeasons.kt`: `seriesSeasons`, `SeasonHeaderLabel`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesPageViewModel.kt`: `selectSeason`, `download`, `deleteDownloads`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/TheoriaRoomDatabase.java`: `MIGRATION_26_27`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesDownloads.kt`: `download`, `delete`, `names`, `chaptersToDownload`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `mergeRestoredEntry`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SeriesBackupRecords.kt`: `BackupSeriesEntryRecord`
- `app/src/main/java/com/theoriacodex/app/series/SeriesNotifications.kt`: `newEntriesText`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/AniyomiSeriesSourceTest.kt`: `a season-grouped anime lists every season newest first, each episode addressed and named within its season (ADR 0055, 0064, 0256)`, `a season that fails keeps its stored episodes, and the refresh fails only when every season does (ADR 0256)`, `details decide grouping both ways, and a season that holds seasons fails alone, and fails an anime turning season-based (ADR 0256)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/SeriesMoveTest.kt`: `a destination with a season that did not load moves nothing, deletes nothing and keeps the progress (ADR 0256)`, `a seasonal anime restored from a backup, over episodes an earlier restore left without seasons, carries each episode's progress to the same season when it switches source (ADR 0256)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ProfileBackupServiceTest.kt`: `each episode keeps its season through a backup, and an entry written without one restores with none (ADR 0256)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesSwitchTest.kt`: `an episode with a season matches only candidates of the same season, and none when two remain (ADR 0256)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSeriesSeasonsTest.kt`: `an entry's season is stored, read back and updated when the listing refreshes (ADR 0256)`, `episodes of two seasons sharing a number never pair as one moved entry (ADR 0256)`, `an anime that turns season-based keeps each episode's progress by its own address, and announces nothing (ADR 0015, 0256)`, `a regrouped episode at a new address keeps its progress only by a number no other episode shares (ADR 0015, 0256)`, `a season missing from the regrouping listing moves nothing by number, and keeps its progress when it lists (ADR 0015, 0256)`, `seasonal episodes that gain their season labels are not a regrouping, so a new one is announced (ADR 0015, 0256)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SeriesEntryMovesTest.kt`: `numbers repeated across the new seasons pair nothing, even beside a season that kept its addresses (ADR 0015, 0256)`, `a seasonal episode stored without its label pairs with a flat one by address, not by number (ADR 0015, 0256)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomUpgradeJourneyTest.kt`: `a series entry stored before seasons keeps everything and lists no season (ADR 0256)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesSeasonsTest.kt`: `a season-based anime shows one season at a time, opening on the season to continue, and keeps the choice (ADR 0256)`, `the download menu downloads and deletes only the season on screen (ADR 0256)`, `with one season left, Delete downloads keeps the copies of a season the source no longer lists (ADR 0256)`, `Next unwatched in a season that Continue is not in starts at that season's first unwatched episode (ADR 0256)`, `Next unwatched in the season Continue is in starts at Continue, not at an episode started earlier (ADR 0256)`, `a delete acts on the season its menu showed even if the selection changes before the tap (ADR 0256)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/SeriesDownloadMenuTest.kt`: `a download menu opened before the listing closes when a season arrives, so Delete never reaches the whole series (ADR 0256)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesUpdateScheduleTest.kt`: `a notification names the one new entry with its season, or counts several as chapters or episodes (ADR 0256)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/AnimeSeasonsJourneyTest.kt`: `aSeasonBasedAnimeSwitchesSeasonsFromItsHeaderAndKeepsEachEpisodeOnesProgressUnderOneFollow_adr_0256`

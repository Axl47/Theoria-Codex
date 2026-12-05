# 0030. Usage statistics are kept per profile and calendar year, split by local day, and merge by maximum

Status: Accepted

## Context

Statistics are local and must survive DST changes, long gaps and restoring the same backup repeatedly. Each profile has its own statistics, and each calendar year can be viewed on its own.

## Decision

- The store (schema 4, `STATISTICS_DATASTORE_SCHEMA_VERSION`) holds one `ProfileStatisticsStoreRecord` per profile — the same yearly records, lifetime watched-tag table/floors, and undated legacy year markers used by version 6 backups — and rebuilds the in-memory `ProfileStatisticsSnapshot` lifetime counters from those years on decode. Every record updates the in-memory lifetime and the year of its local date (`record`); `addUsage` credits each daily slice to its own year, so a session across New Year gives each year its own general, Codex and post time.
- A Codex's entries, opens and viewed posts go to the profile that owns its id (`ProfileLibraryIds.statisticsOwner`); system Codices and everything else go to the active profile. `AppUsageTracker` follows the active profile, flushing the current interval before switching profiles.
- Yearly watched tags are capped at `YEARLY_WATCHED_TAGS_PER_SOURCE` (500) per source with their own floors; the lifetime table keeps `WATCHED_TAGS_PER_SOURCE`.
- Schema 2 and 3 files migrate as they are decoded, in a pure function (`migrateLegacyStatistics`): Main takes every global counter, tag table and floor, dated days go to their years and the undated remainder to `LEGACY_STATISTICS_YEAR`, and each Codex's statistics and entry counts go to the profile that owns its id. The file is rewritten as schema 4 on the next change.
- `splitDailyUsage` allocates elapsed time with a wall-clock anchor in the local zone (midnight, DST) and only allocates dates inside the retention window, even after a long interval.
- `mergeRestored` merges each profile's years by keeping the larger value of each counter and rebuilds the lifetime from them (`mergeRestoredProfiles`), so restoring a backup twice changes nothing; a legacy backup restores through the same migration (`mergeRestoredLegacy`).
- Searched tags are no longer seeded from Recents, which is device-wide and cannot say which profile searched; the seed flags (`searchesByTagSeeded`, `searchesByTypedTagSeeded`) are only carried through older files and backups.
- Daily counters added later (`readingMs`, `animeMs`) read as zero for older days.
- Typed (non-general) searched terms live in `StatisticsTypedTagCountRecord`, apart from `StatisticsTagCountRecord`, so a build that predates typed counting skips them instead of reading an artist as a general tag.
- A completed search counts only the terms it required and ran. Unified runs only portable general tags, so terms left in a draft or owned by a source are not counted.
- Series time fields (`readingMs`, `animeMs`) are absent from stores and backups written before series time counted, and read as zero.
- A history key that is not an ISO date fails validation like any other bad field, so the store resets.
- A facet added by a later build is skipped rather than failing the whole store.
- `watchedByTag` is a Space-Saving table of at most `WATCHED_TAGS_PER_SOURCE` tags per source, and `watchedBySource` stays exact. Each source has a floor in `watchedTagFloors`, an upper bound on the count of any tag absent from its table. A view first counts the tags its source already holds, then adds the new ones. When a new tag reaches a full source, every entry tied at the lowest count leaves (their estimate equals the new floor, so nothing they said is lost), the floor rises to that count, and the new tag starts one above it. Every stored count is at least its source's floor; new tags enter in tag order, and a tag that comes back counts on from the floor. Counts therefore only overestimate, by at most the floor a tag inherited when it entered.
- `capWatchedTags` runs in `normalize`, on every load, write and restore. It drops entries below the floor, and a source over the limit keeps its highest counts, ties broken by tag, so exactly the limit remains; the largest count that does not fit becomes the floor. Version 2 files, written before the cap, load through it and are written back as version 4, which carries the floors; restoring merges counts and floors by maximum, then caps, so a twice-restored backup changes nothing.
- `WATCHED_TAGS_PER_SOURCE` was picked on a host fixture (`HeavyWatchedTagsTest`): 30,000 watched posts of 35 Zipf-distributed booru tags, 800 kept posts and eight planted interests. Uncapped, that history holds about 117,000 tags (about 5 MB rewritten per view). 4,000 is the smallest limit that keeps all eight interests proven in the same order as exact counts, with the same proven default lanes. Because tied entries leave together, a source holds between roughly 1,500 entries and the limit, and the fixture's floor settles near 138 of 30,000 watched posts. At 2,000 two interests swap and the weakest one's score halves.
- Pinning tags on kept posts against eviction was measured and rejected: a post's tags are counted when it is viewed, before it is kept, so a niche tag first seen on a full table already enters at the floor. Pinning kept about half of the niche tags, held about 11,700 entries (530 KB per view) at 800 kept posts, grew with the library, and would make statistics depend on library and Likes.
- `AppUsageTracker` is the process-lifetime owner of monotonic foreground timing and mutually exclusive route-category timing (`StatisticsUsageCategory`): at most one category counts at a time, and screens such as Settings count as foreground time with no category.

## Consequences

Counters are monotonic; there is no way to subtract on restore. The watched-tag limit is per source, so the file still grows with the number of sources watched, Custom Sites included; nothing caps the total. Tag counts on the Statistics screen can read a little high for tags that entered a full table. A floor is at most views times tags per post divided by the limit, so a heavy source's floor stays under a fixed share of its watched posts; a source with fewer tags per post has a lower floor.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/DailyStatistics.kt`: `splitDailyUsage`, `DailyActivity`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/Repositories.kt`: `StatisticsRepository.mergeRestored`, `StatisticsRepository.mergeRestoredLegacy`, `LifetimeStatistics`, `ProfileStatisticsSnapshot`, `YearlyStatistics`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/StatisticsRepositories.kt`: `StatisticsTypedTagCountRecord`, `StatisticsStoreRecord`, `parseHistoryDay`, `searchedTerms`, `STATISTICS_DATASTORE_SCHEMA_VERSION`, `OLDEST_STATISTICS_DATASTORE_SCHEMA_VERSION`, `recordWatched`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileStatistics.kt`: `record`, `addUsage`, `mergeRestoredProfiles`, `profileSnapshotFromYears`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileStatisticsMigration.kt`: `migrateLegacyStatistics`, `LEGACY_STATISTICS_YEAR`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileLibraryIds.kt`: `statisticsOwner`, `ownerOf`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/WatchedTagCounts.kt`: `WATCHED_TAGS_PER_SOURCE`, `YEARLY_WATCHED_TAGS_PER_SOURCE`, `recordWatchedTags`, `capWatchedTags`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/HeavyWatchedTagsTest.kt`: `HeavyWatchedTagsTest`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/statistics/AppUsageTracker.kt`: `AppUsageTracker`, `StatisticsUsageCategory`, `followActiveProfile`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRouteWorkflow.kt`: `recordVisiblePost`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/DailyStatisticsTest.kt`: `midnight slices retain foreground Other and respect a DST day (ADR 0030)`, `history is bounded by calendar age and count without changing lifetime totals (ADR 0030)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/StatisticsRepositoriesTest.kt`: `restoring a backup keeps the larger count of each typed term and both seed flags (ADR 0030)`, `typed counts keep their own list so older records and builds read general counts unchanged (ADR 0030)`, `searches count typed terms with their type and only what ran (ADR 0030)`, `a history key that is not a date resets the store and keeps the original aside (ADR 0030)`, `statistics additions saturate and negative deltas are ignored (ADR 0030)`, `days and stores written before series time read it as zero (ADR 0030)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ProfileBackupServiceTest.kt`: `statistics travel per profile and year and restoring them twice changes nothing (ADR 0030)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ProfileStatisticsTest.kt`: `a legacy store splits by profile and year without counting anything twice (ADR 0030)`, `each profile and year records separately and lifetime is the sum (ADR 0030)`, `yearly watched tags keep their own smaller cap (ADR 0030)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/ProfileStatisticsBackupTest.kt`: `restoring onto another year adds the years, revives a removed profile, and is idempotent (ADR 0030)`, `a legacy backup restores into the legacy year with each codex under its profile (ADR 0030)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/WatchedTagCountsTest.kt`: `a new tag at a full source evicts the lowest count and starts one above it (ADR 0030)`, `tied lowest counts leave together and a tag seen again counts on from its estimate (ADR 0030)`, `a view counts the tags already held before adding new ones, whatever their order (ADR 0030)`, `an uncapped table keeps its top counts and floors at the largest count that did not fit (ADR 0030)`, `restoring a backup reads absent tags at each side's floor and changes nothing the second time (ADR 0030)`, `a version 2 file with an uncapped map loads capped and is written back as version 4 with its floor (ADR 0030)`
- `app/src/test/java/com/theoriacodex/app/statistics/AppUsageTrackerTest.kt`: `foreground timing uses mutually exclusive categories and ignores duplicate lifecycle events (ADR 0030)`, `returning from background records one new open and uncategorized time remains total only (ADR 0030)`, `route categories map home tabs and secondary destinations without overlap (ADR 0030)`, `a session across New Year splits general and Codex media time into each year (ADR 0030)`
- Left to prose: `WATCHED_TAGS_PER_SOURCE` and the rejected pinning design are tuning choices measured on `HeavyWatchedTagsTest`'s fixture.

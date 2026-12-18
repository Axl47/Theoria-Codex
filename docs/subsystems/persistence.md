# Persistence

How app data survives restarts, crashes, rollbacks and moves to a new phone: the Room library database, the JSON
state files and DataStores, profile removal, backup and restore, and usage statistics. What a Codex, like or series
row means belongs to [library.md](library.md) and [series.md](series.md); this doc owns how such data is stored,
read back, recovered and carried between installs.

## Owns

- The Room database (`TheoriaRoomDatabase`), its migrations, and the one copy of each post that Codices, Likes and
  Recents share (`SharedPosts`).
- Every JSON file and DataStore: one Json configuration (`DurableJson`), opening and recovery (`JsonDataStore`,
  `AtomicJsonFileStore`), the cells repositories keep state in (`StateCell`, `WriteBehind`), and the storage records
  and golden files that pin each stored format.
- Profile removal (`ProfileDeletionService`) and the guard that blocks writes to a removed profile.
- Profile backups: format, export, restore and the daily backup (`ProfileBackupService`, `AutoBackupWorkflow`).
- Usage statistics: recording, storage, thumbnails, Stats share files and the yearly recap (`CellStatisticsRepository`,
  `AppUsageTracker`, `StatsShareFile`, `WrappedRecapSource`).
- The developer copy from production into Debug, and the release data acceptance check.
- Not owned: what library rows mean ([library.md](library.md)); series rows and the series download queue
  ([series.md](series.md)); source ids, credentials and Custom Site definitions ([sources.md](sources.md)); For You
  verdicts and picture analysis ([discovery.md](discovery.md)); media caches ([media.md](media.md)); the startup
  failure screen and Settings screens ([shell.md](shell.md)).

## Flow

### Startup

1. `ApplicationDataReadiness` runs `awaitDurableStores` once: every DataStore opens (`JsonDataStore.awaitReady`)
   while `openProfileLibrary` runs Room's pending migrations.
2. Interrupted work finishes next: a restore (`ProfileBackupService.recoverPendingRestore`), then a profile removal
   (`ProfileDeletionService.recoverPendingDeletion`).
3. Only then do routes see repositories. A store that cannot open shows the startup failure screen, and Retry runs
   the same steps on the same container.

### Writes

1. A repository applies its rules through `StateCell.updateReturning`; a result equal to the current value writes
   nothing.
2. A durable cell (`FileStateCell`, `JsonDataStore`) writes the file before observers see the change. A hot cell
   (`writeBehind`) shows it at once and writes a few seconds later.
3. The Viewer reports each visible post (`recordVisiblePost`), which updates the device-wide reading position and
   the profile's statistics ([viewer.md](viewer.md)); `AppUsageTracker` adds foreground time.
4. Every lifecycle flush point calls `DataDependencies.flushPendingWrites`, which saves every hot cell
   (`WriteBehind.flushAll`).

### Backup and restore

1. Export flushes every pending write, reads every store, rereads them to confirm nothing changed meanwhile, and
   encodes the backup at the lowest version that holds it (`ProfileBackupCodec`).
2. The daily backup runs when the app leaves the foreground and writes through `AutoBackupFolder`.
3. Restore decodes and validates the document, checks limits, writes a journal, merges each store by the backup's
   own identities, then deletes the journal. A crash in between leaves the journal for the next startup.

### Profile removal

1. `ProfileDeletionService` writes a journal, retires the profile in `ProfileLibraryWriteGuard`, removes its library,
   statistics, caches and settings entry, then deletes the journal.

## Invariants

### Room

- The database upgrades only through explicit, tested migrations and never falls back to wiping; it migrates at
  startup before anything writes, and a library older than schema 25 is refused and left intact.
  [0012](../adr/0012-room-explicit-migrations.md)
- A post is stored once; a like commits together with its system-Codex membership, and an unlike leaves no stale
  item. [0016](../adr/0016-shared-post-storage.md)
- A Like's row holds every tag its post's stored copy teaches. [0349](../adr/0349-like-rows-hold-their-posts-tags.md)
- A removal that offers Undo never deletes the post row, which carries its picture analysis. What such a removal
  leaves unreferenced goes at a later launch, after the first frame. [0016](../adr/0016-shared-post-storage.md)
- `SharedPosts` is the only writer of post rows and writes sparsely: an absent field never erases stored data, and a
  row is rewritten only when its decoded value changes. Compare decoded values, never payload strings.
  [0016](../adr/0016-shared-post-storage.md) [0296](../adr/0296-the-library-is-one-incremental-snapshot.md)
- `LocalPostPayloadCodec` requires an explicit schema version and a JSON identity that matches the row key, so a
  corrupt or future payload is never read as a missing post. [0016](../adr/0016-shared-post-storage.md)
- Single-statement reads skip transactions, and a write that changes nothing touches no row, except that a series
  listing refresh always rewrites the series row for its check time.
  [0013](../adr/0013-room-read-paths-and-projections.md) [0287](../adr/0287-followed-checks-read-one-projection.md)
- The Library is read as one decoded snapshot per profile: a membership change rereads only keys and save times, and
  `PostChangeJournal`, which `SharedPosts` fills, names the only posts to reread.
  [0296](../adr/0296-the-library-is-one-incremental-snapshot.md)

### Stored formats

- Stores serialize storage records (`PostStorageRecord`, `QueryStorageRecord`, `RecentSearchPayloadRecord`), never
  domain models. A missing version means the original shape; an unknown explicit version fails closed, and a newer
  optional field is written only when set. [0038](../adr/0038-stored-record-compatibility.md)
- Persisted ids and hashes never change form: a source's id and the v3 query hash, whose slot for the retired score is
  always written as none. [0009](../adr/0009-stored-data-compatibility.md)
- Every file, Room payload and export uses `DurableJson` (its record names the exceptions), which accepts only strict
  JSON, and one malformed list entry is dropped (`decodeEachOrSkip`) while its neighbours still load.
  [0033](../adr/0033-durable-json-configuration.md)
- A store gets its record's serializer with serializer\<Foo\>(), never Foo.serializer(), which typed Detekt
  cannot resolve. [0316](../adr/0316-reified-serializers-for-typed-detekt.md)
- Golden files are bytes a real build wrote. Never regenerate one to make a change pass: add a new golden, since
  `assertStoredFormat` fails for any declared property no golden holds.
  [0034](../adr/0034-golden-files-pin-stored-formats.md)
- The minified acceptance APK writes every stored format, restarts, reads it back, and loads literal files that Gson
  builds wrote. [0200](../adr/0200-release-data-acceptance.md)
- A portable post snapshot carries no device paths or stream addresses, and keeps a query in a page address only as
  Gelbooru-style page, s and id keys. `mergeSparsePost` never lets an absent field erase known media or metadata, and
  never mixes a stand-in clip with a full file. [0023](../adr/0023-post-snapshots.md)
  [0320](../adr/0320-stand-in-clips-are-marked-by-their-listing.md)

### Files and DataStores

- The startup gate awaits every DataStore. One that cannot open rethrows to the failure screen and changes nothing on
  disk, and code that collects a store before the gate opened it uses `whenOpened`, which waits for Retry.
  [0032](../adr/0032-datastore-open-and-recovery.md) [0186](../adr/0186-app-container-startup-and-wiring.md)
- A file from a newer build throws `UnsupportedStoreSchemaException` and stays in place; an unreadable file is renamed
  aside (`setAsideCorruptFile`) before the default replaces it. [0032](../adr/0032-datastore-open-and-recovery.md)
- Memory holds what a later read of the file would produce, and an unchanged result writes nothing.
  [0032](../adr/0032-datastore-open-and-recovery.md)
- `AtomicJsonFileStore` syncs each temporary file before the rename replaces the live one, then syncs the directory
  where the filesystem allows; only an intent (`AtomicJsonFileStore.writeIntent`) requires that directory sync, so
  only an intent's rename is promised to survive a power loss. [0032](../adr/0032-datastore-open-and-recovery.md)
- `AsynchronousStore.close` returns once DataStore released the file, and a store opened on a file still releasing
  waits up to `DATASTORE_CLOSE_TIMEOUT`. [0335](../adr/0335-datastores-own-their-lifetime.md)
- Reading positions and gallery reading modes refuse any version but 1 and skip one unreadable entry; a cached first
  page is disposable and dropped whole when its file or shape does not match. [0021](../adr/0021-local-state-files.md)
- Repositories keep their rules over a `StateCell`, so in-memory fakes and durable stores run one code path, and
  `LibraryRepositoryContract` holds the fakes to Room. [0035](../adr/0035-repository-state-cells.md)

### Write-behind

- Reading positions, statistics and tag suggestions write behind through the app's one `WriteBehind`; reads see a
  change at once. [0215](../adr/0215-write-behind-hot-local-stores.md)
- The delay starts at the first unsaved change and does not restart. One write runs at a time with the newest value,
  and a failed write retries. [0215](../adr/0215-write-behind-hot-local-stores.md)
- Pending writes flush on activity and process stop, when the Viewer closes, before a profile is created, switched or
  removed, before a backup reads anything, and before restore returns.
  [0215](../adr/0215-write-behind-hot-local-stores.md)

### Profiles

- Profile removal runs from a fail-closed journal and deletes it only after the library, statistics, caches and
  settings entry are gone, so a crash repeats the whole removal. [0026](../adr/0026-profile-deletion-journal.md)
- `ProfileLibraryWriteGuard` blocks a removed profile until the process exits or a restore brings it back
  (`ProfileLibraryWriteGuard.reinstate`). [0026](../adr/0026-profile-deletion-journal.md)
  [0025](../adr/0025-profile-backup-restore.md)
- After pending restores and deletions, startup recreates a missing profile still named by stored Codices or likes,
  and a profile still under its default name takes its Likes Codex's name, which a profile rename sets first.
  [0324](../adr/0324-profiles-with-stored-content-come-back.md)

### Backup and restore

- A backup is written at the lowest version that holds its content, and a build refuses a version it does not know.
  An advisory field, whose loss on an older build is only cosmetic, does not raise the version.
  [0024](../adr/0024-profile-backup-format.md)
- Credentials and extension trust never enter a backup, and the previous release reads every backup this build
  writes at a version that release knows. [0024](../adr/0024-profile-backup-format.md)
- Restore only adds: it merges by the backup's own identities and itself deletes nothing on the device. Existing settings
  win, but a newer Recents entry or reading position, an imported pin with the same id, and imported preferences
  (when asked) replace the device's. [0025](../adr/0025-profile-backup-restore.md)
- The restore journal is written only after the checks recovery would also pass, and startup finishes a pending one
  before routes open. [0025](../adr/0025-profile-backup-restore.md)
- The daily backup writes a part file, reads it back, then renames it; pruning removes only complete files it named,
  never the one just written even after the clock was set back, and a run's result is dropped if the folder changed.
  [0155](../adr/0155-settings-backup.md)
- Developer copy reads production through a read-only connection, never Room's writable helper, and fails if
  production commits mid-read. It carries everything a backup does; a new store is added to both its ends.
  [0184](../adr/0184-developer-copy-pipeline.md)

### Statistics

- Statistics are kept per profile and calendar year, split by local day; restore merges each counter by maximum, so
  restoring twice changes nothing. [0030](../adr/0030-statistics-recording.md)
- Watched tags are a capped table with a floor per source and one row per tag, whatever its spelling, and
  `capWatchedTags` runs on every load, write and restore. [0030](../adr/0030-statistics-recording.md)
  [0279](../adr/0279-one-tag-identity.md)
- `AppUsageTracker` counts at most one route category at a time and saves the old profile's interval before
  following a switch. [0030](../adr/0030-statistics-recording.md)
- Timer ticks never read posts, and live usage reaches only the profile it was measured for.
  [0086](../adr/0086-statistics-attribution.md)

## Threading and lifetime

- `ApplicationDataReadiness` lives for the process: it does no work until started, every caller shares one attempt,
  and a failed attempt runs again only on Retry.
- DataStore transforms run on the IO dispatcher (`updateDataInBackground`) and still obey the caller's cancellation.
- The application scope parents the app's stores and is never closed; any other owner closes the stores it opens.
- Each write-behind cell runs its reads, updates and flushes on its own single-threaded queue off the main thread,
  and its updates cannot be cancelled.
- The Viewer records a visible post under one lock without cancellation, and the activity-stop flush waits for that
  lock, so closing the Viewer never drops a view.
- Restore and profile removal each run behind their own lock and, once admitted, without cancellation.
- `AppUsageTracker` and the statistics thumbnail work (`ThumbnailStatisticsRepository`) live for the process;
  `BackupViewModel` belongs to the activity, so a running backup job survives UI recreation.
- `AppBackgroundObserver` is attached once per container and never removed; on process stop it records usage,
  flushes, then starts the daily backup.

## Saved data

- The Room database (schema history in `core-data-android/schemas`): Codices and their items, likes, posts, Recents,
  media durations, series and shelves, For You verdicts, picture signatures and description vectors.
- DataStore JSON files: settings, UI restore, sites and statistics (schema 4).
- Atomic JSON files: reading positions, gallery reading modes, pinned searches, the query store, tag suggestions,
  For You lane dials, the offline and download queues, and the restore and profile-removal journals.
- Disposable: the search first page ([feed.md](feed.md)), the For You deck and the live shelves' last pages
  ([library.md](library.md)) in the cache directory. Statistics
  thumbnails are private files outside it, and saved rate limits are in no-backup storage ([sources.md](sources.md)).
- An unreadable file is kept beside the original under a name holding its size and SHA-256.
- Backups are documents in a folder the person picks; the daily backup's schedule stays in device-local preferences.
- Never in a backup: credentials, extension trust, verdicts, picture signatures, series pages, downloads, offline copies.

## More decisions

- Picture signatures and For You verdicts in Room: [0017](../adr/0017-visual-similarity-storage.md)
- Settings limits and source weights: [0036](../adr/0036-settings-persistence-rules.md),
  [0029](../adr/0029-source-weights-normalization.md)
- Startup order and container wiring: [0186](../adr/0186-app-container-startup-and-wiring.md)
- Statistics thumbnails: [0037](../adr/0037-statistics-thumbnail-store.md)
- Stats sharing and comparison: [0159](../adr/0159-stats-sharing.md)
- The yearly recap and year shares: [0242](../adr/0242-yearly-recap-and-share-scoping.md)

## Code map

- `core-data-android/src/main/java/com/theoriacodex/data/android/room/`: `TheoriaRoomDatabase`, `ForYouVerdictEntity`,
  `VisualSignatureEntity`, `RecentsDao.raiseWatchedMediaProgress`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/`: `openProfileLibrary`, `SharedPosts`,
  `PostChangeJournal`, `RoomLibrarySnapshots`, `LocalPostPayloadCodec`, `RetainedPostPayloads`,
  `RoomCodexLikesRepository`, `RoomProfileBackupStore`
- `core-data-android/src/sharedTest/kotlin/com/theoriacodex/data/android/room/`: `RoomUpgradeScenario`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/`: `ApplicationDataReadiness`, `JsonDataStore.awaitReady`,
  `whenOpened`, `UnsupportedStoreSchemaException`, `FileStoreRecoveryRegistry`, `setAsideCorruptFile`,
  `AtomicJsonFileStore.writeIntent`, `updateDataInBackground`, `withDataStoreScope`, `FileLeases`,
  `AsynchronousStore.close`, `DATASTORE_CLOSE_TIMEOUT`, `DurableJson`, `decodeEachOrSkip`, `PostStorageRecord`,
  `QueryStorageRecord`, `RecentSearchPayloadRecord`, `StateCell.updateReturning`, `FileStateCell`,
  `WriteBehind.flushAll`, `writeBehind`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/`: `ProfileBackupService.recoverPendingRestore`,
  `ProfileBackupCodec`, `ProfileBackupStore.merge`, `validateBackupSeries`, `ReadOnlyProfileBackupFiles`,
  `ProfileDeletionService.recoverPendingDeletion`, `ProfileLibraryWriteGuard.reinstate`, `statisticsOwner`,
  `CellStatisticsRepository`, `STATISTICS_WRITE_DELAY`, `mergeRestoredProfiles`, `capWatchedTags`, `splitDailyUsage`,
  `StatisticsThumbnailStore`, `FileBackedReadingPositionRepository`, `decodeGalleryReadingModes`, `FirstPageStore`,
  `requireSettingsCapacity`, `SourceWeightSettings`, `portablePostSnapshot`, `mergeSparsePost`
- `core-data/src/testFixtures/kotlin/com/theoriacodex/data/`: `assertStoredFormat`, `LibraryRepositoryContract`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/query/QueryHash.kt`: `RETIRED_SCORE`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`,
  `DataDependencies.flushPendingWrites`
- `app/src/main/java/com/theoriacodex/app/statistics/AppBackgroundObserver.kt`: `AppBackgroundObserver`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRouteWorkflow.kt`: `recordVisiblePost`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/backup/`: `AutoBackupWorkflow`, `AutoBackupFolder`,
  `BackupDocuments`, `BackupViewModel`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/statistics/`: `AppUsageTracker`,
  `ThumbnailStatisticsRepository`, `StatsShareFile`, `parseStatsShare`, `StatsShareRecap`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/WrappedRecapSource.kt`: `WrappedRecapSource`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/`: `StatisticsProjection`, `WrappedRecapProjection`
- `app/src/developerCopy/java/com/theoriacodex/app/developercopy/`: `DeveloperCopyProvider`, `stageReadOnlyLibrary`
- `app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/`: `ReleaseDataAcceptanceActivity`

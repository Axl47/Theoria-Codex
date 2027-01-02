# Series and extensions

How manga and anime reach the app: the in-process host for Mihon and Aniyomi extensions, the Series tab and page,
stored series with their chapters, episodes, seasons and shelves, the series download queue and its offline copies,
and the background check that announces new chapters and new posts from followed creators and saved searches. The
Viewer that reads a series session is [viewer.md](viewer.md); the Room schema and the backup format are
[persistence.md](persistence.md).

## Owns

- The extension host: repos, trust, loading and calling Mihon and Aniyomi extensions (`ExtensionCatalog`,
  `ExtensionRegistry`, `ExtensionCalls`), and the extension API reproduced under
  `extension-host/src/main/kotlin/eu/kanade/tachiyomi/`.
- Extension choices, reading languages, per-source settings, and the image tags that send covers and pages to a source's own client
  (`DeviceExtensionChoices`, `FilePreferences`, `ExtensionImages`).
- Stored series and their entries: listings, progress, Continue, seasons, other groups' copies, shelves and source
  switches (`SeriesRepository`, `SeriesShelfRepository`, `carryProgress`).
- Series sessions: which entries the Viewer reads, where each resumes, and where its progress goes (`SeriesReader`).
- The series download queue and the offline copies of chapters and episodes (`SeriesDownloads`, `EpisodeDownloads`).
- The background check job and the announce pass it shares with followed creators and saved searches
  (`runBackgroundChecks`, `UnitAlerts`), series notifications, the Inbox, and share links (`TheoriaShareLinks`).
- Not owned: the Viewer's paging, players and reader ([viewer.md](viewer.md)); the post download queue, where clips
  encode; Codices, creator follows and saved searches ([library.md](library.md)); HTTP clients and the media spool
  ([media.md](media.md)); shared source contracts, failure reasons and browser checks ([sources.md](sources.md));
  Room migrations and profile backups ([persistence.md](persistence.md)); routes and Settings ([shell.md](shell.md)).

## Flow

### Load and read

1. A repo is added with the signing key its index names. Installing from it verifies the APK, moves it into the
   private folder and turns the extension on (`ExtensionCatalog.installFrom`).
2. The first lookup of a source loads only the extension recorded as offering it (`ExtensionChoices.owners`) from a
   verified read-only copy (`ExtensionLoader`), and `ExtensionRegistry` publishes one complete offer. A change to an
   extension's package (`watchPackages`) relists the device; a changed offer reloads the Series tab and Extensions page.
3. The Series tab and page call sources through `ExtensionCalls.calling`; a refresh stores the entries it lists
   (`storeEntries`). Covers and pages are tagged addresses the app's media client answers through the source.
   A genre on the series page, or a source in the tab's search, opens that source's results above it.
4. Opening an entry builds a session over the stored entries (`SeriesReader.session`). Each open asks
   `SeriesReader.resolve` for fresh pages or streams, or reads the offline copy, and progress comes back through
   `SeriesReader.record`.

### Check and download

1. The periodic `SeriesUpdateJobService` runs `runBackgroundChecks`: an announce pass, the series, creator and
   saved-search stages side by side, then another announce pass. It then refreshes stored extension health if stale.
2. The series stage (`checkFollowed`) lists each followed series that is due (`checkVerdict`), stores its entries and
   queues new ones where the series downloads them; `UnitAlerts.announce` posts from the stored evidence.
3. `SeriesDownloads` drains its two lanes one entry at a time (`SeriesDownloadJobService`), the user's first: media are
   resolved as the fetch starts and saved through `SeriesTransport` into staging, then committed to the offline store.
   An offline episode plays as one local stream (`offlineEntryMedia`).

## Invariants

### Trust and loading

- An APK installs only from a repo pinned to the key it named when added: the package the index named, signed by
  that key, no older than the installed copy, fetched over https within size limits. Only `ExtensionCatalog` writes
  the private folder. [0063](../adr/0063-extension-repos-and-install.md)
- An extension runs only while on and signed by the certificate it was trusted with (the repo's key on install, else
  the one shown in `TurnOnDialog`); a new signer turns it off until the user approves again.
  [0007](../adr/0007-series-sources-and-extensions.md) [0160](../adr/0160-extensions-page-flow.md)
- Code loads only from a read-only copy: Android's own for an installed package, else a locked copy matching the
  listed file's package, signer, version and length. Only debug builds also load pushed APK files.
  [0063](../adr/0063-extension-repos-and-install.md) [0189](../adr/0189-extension-host-wiring.md)
- Extension choices and settings, installed APKs, the image key and the download queue are never backed up or
  transferred; a profile backup carries only the repos. [0189](../adr/0189-extension-host-wiring.md) [0061](../adr/0061-extension-preferences-storage.md) A change is written even if its page closes first; a failed one says "Change not saved", or "Not saved. Try again."
  for a repo add or install, which may leave only a trust. [0319](../adr/0319-extension-settings-writes.md)
- Saved reading languages set the defaults of extensions turned on afterwards; ones already on keep theirs, without being loaded. [0310](../adr/0310-saved-reading-languages.md)
- Nothing loads at startup. A lookup loads only the source's recorded owner; only an unknown source, or one its
  owner no longer offers, loads every extension that is on, an image lookup never does, and the offer changes only
  when a listing completes. [0062](../adr/0062-extension-registry-loading.md)
- Names under `extension-host/src/main/kotlin/eu/kanade/tachiyomi/` and the preference and Injekt stand-ins are fixed
  by extension binaries, and derived files keep their Mihon or Aniyomi attribution.
  [0056](../adr/0056-extension-binary-compatibility.md)
- A source id is the first eight MD5 bytes of lowercased name/lang/versionId, big-endian with the high bit cleared
  (`sourceId`). Each kind has its own id prefix, so `seriesKind` needs only the id.
  [0065](../adr/0065-extension-source-ids.md) [0007](../adr/0007-series-sources-and-extensions.md)

### Calls and failures

- Extension code never runs on its caller's thread. Every call, load and settings hook goes through one boundary
  (`ExtensionWork.limited`) in pools of its own, with a deadline (`CALL_LIMIT_MS`) measured outside the pool; late work
  is abandoned and changes nothing, since the host writes its caches only after the boundary returns.
  [0060](../adr/0060-extension-isolation-and-failures.md) [0280](../adr/0280-extension-work-boundary.md)
- Only the caller's own cancellation is rethrown. Anything else an extension throws is a typed source failure with its
  own message; only a virtual machine error ends the process, at the thread that raised it, and a failed load breaks
  only that extension. [0060](../adr/0060-extension-isolation-and-failures.md)
  [0280](../adr/0280-extension-work-boundary.md) [0331](../adr/0331-followed-check-failure-list.md)
- An extension's error text is never shown, except `UnsupportedEntriesException`, which is written for the user and
  offers no Retry. [0161](../adr/0161-series-page-refresh.md) [0162](../adr/0162-series-source-listing-and-filters.md)
- `extensionClient` shares the app's connection pool and IPv4/IPv6 handling but keeps Mihon's timeouts, user agent and
  interceptors (plus the rate-limit refusal, [0050](../adr/0050-source-host-outages-and-challenges.md)), the browser's cookies and its own queue; a challenge a hidden pass cannot clear is never an answer: it
  is recorded as an outage for the browser check. [0057](../adr/0057-extension-challenge-handling.md)

### Media

- An image tag is honored only with the install's HMAC over address and tag; anything else is an ordinary request that
  loads no extension, and an image loads only its source's recorded owner. A page no longer held is rebuilt from its
  tag through the source's own image request. [0059](../adr/0059-extension-image-tags.md)
- Media addresses and streams expire within minutes, so they are never stored: they are asked for at each open and
  when a download fetch starts. [0007](../adr/0007-series-sources-and-extensions.md) [0027](../adr/0027-series-download-queue.md)
- Every stream server is asked at once, within `SERVER_LIMIT_MS` each and `LIST_LIMIT_MS` for the list, and
  downloads resolve through the same lookup as playback. [0055](../adr/0055-aniyomi-stream-resolution.md)
- Only the extension's details decide whether an anime has seasons. A seasonal episode's address is its season's,
  a line feed and its own (`seasonalAddress`), and entries pair only within one season unless grouping changes. [0256](../adr/0256-anime-seasons.md)

### Stored series

- A listing never deletes an entry: an unlisted one keeps its row and progress as `NOT_LISTED`, and an empty listing
  changes nothing. A refresh writes only the entries that changed. [0015](../adr/0015-series-entry-storage.md)
  [0287](../adr/0287-followed-checks-read-one-projection.md)
- A listing reports new entries only against a stored list it matches, or on a first listing those dated after the
  follow, else (or when its addresses change grouping) it is a baseline. A new address continues a dropped entry
  only when its release, or across groupings its address in a season, is unambiguous, and then answers for the old one; one source stores in order. [0015](../adr/0015-series-entry-storage.md) [0028](../adr/0028-series-storage-and-switching.md) [0256](../adr/0256-anime-seasons.md)
- Memos are stored as the source gave them and handed back; one over `MAX_MEMO_LENGTH` is stored empty. A listing
  without a memo keeps the stored one, an empty memo clears it, and details only add.
  [0064](../adr/0064-extension-source-state.md)
- Other groups' copies of a manga chapter read as one chapter wherever chapters are listed (`readingChapters`), while
  each row keeps its own progress. [0253](../adr/0253-other-groups-copies-are-one-chapter.md)
- A chapter arrives once, whichever group's copy brings it: another copy of a known chapter takes its first-seen time
  (`chapterArrivals`), so it is neither announced nor downloaded as new. [0291](../adr/0291-a-chapter-arrives-once.md)
- A source switch stays within one kind, never lowers the target's progress, carries shelves, preferred group and
  layout, and refuses a target listing that would lose progress.
  [0028](../adr/0028-series-storage-and-switching.md) [0252](../adr/0252-series-shelves.md)
- Restoring a backup or importing a Mihon-family one only adds: the further progress and the device's own choices
  and posts win. [0014](../adr/0014-series-backup-merge.md) [0039](../adr/0039-tachiyomi-backup-import.md)

### Sessions and links

- Opening a series session loads no extension, and an offline entry opens with no connection and no extension.
  [0192](../adr/0192-series-reader-session.md) [0255](../adr/0255-offline-episode-downloads.md)
- Series progress goes only to the series, never to History, statistics or a Codex, and is written in the app's
  scope one write at a time, in the order reported. [0192](../adr/0192-series-reader-session.md)
- A shared link never changes progress: it opens the page with the entry highlighted, opening that entry peeks when
  the series has progress, and the source vets an unchecked series' address before any extension call.
  [0240](../adr/0240-shareable-deep-links.md)

### Downloads

- The offline store is the truth for what is on the device; beside it there are only the queue file and the removals a
  source switch still owes, settled at the next start if the app dies mid-switch.
  [0027](../adr/0027-series-download-queue.md) [0292](../adr/0292-extension-health-stored.md)
- Two lanes share one worker, one entry at a time. The automatic lane waits for an unmetered network, and stops,
  keeping its entry, when the user's lane has work; an entry the user asks for moves to theirs. [0027](../adr/0027-series-download-queue.md)
  [0191](../adr/0191-series-background-work.md) [0298](../adr/0298-episode-saves-resume-across-runs.md) The Downloads sheet lists both in run order.
- An interrupted episode keeps its finished files and resumes only onto the same rendition or the same bytes. The queue
  owns that partial and deletes it when the entry leaves; queue mutations finish even if their caller is cancelled.
  [0298](../adr/0298-episode-saves-resume-across-runs.md) [0027](../adr/0027-series-download-queue.md)
- An episode file, segment or subtitle is kept only if Media3 reads it, and a refused variant gives way to the next.
  [0290](../adr/0290-episode-downloads-recognise-files-with-media3.md) [0255](../adr/0255-offline-episode-downloads.md)
- Every extra audio track and subtitle is saved too: one refused for good is dropped, while a passing failure holds the
  episode for a later run. [0298](../adr/0298-episode-saves-resume-across-runs.md)
- An entry that keeps failing leaves the queue once it has been held `MAX_HOLDS` times and for `MAX_HELD`. Waiting for
  a source that is off never counts, and that notice follows the queue, not a download job (`followDownloadsWaiting`).
  [0292](../adr/0292-extension-health-stored.md)
- Delete when finished never deletes while a reader is open, nor the entry the series was last opened at.
  [0027](../adr/0027-series-download-queue.md)

### Checks and notifications

- Checks only record evidence; `UnitAlerts.announce` is the only code that posts, counts or skips, and a manual
  check never posts. [0250](../adr/0250-unified-background-checks.md)
- The background check lists a followed series only once due by its own release pace (`checkWait`), decided for all of
  them from one query (`SeriesCheckFacts`). A stored listing with entries resets its check time; a failed check stamps
  only the attempt, which spaces out skipped series. [0015](../adr/0015-series-entry-storage.md)
  [0287](../adr/0287-followed-checks-read-one-projection.md)
- One followed check runs at a time (`SeriesDependencies.checkFollowed`), and a series whose extension is missing is
  neither counted nor failed. [0191](../adr/0191-series-background-work.md)
  [0219](../adr/0219-followed-check-progress-pill.md)
- Extension updates are counted from stored health (`ExtensionHealth`), never by reading a repo; the check job and the
  Extensions page refresh it. [0292](../adr/0292-extension-health-stored.md)
- With Wi-Fi only chosen the check job waits for an unmetered network. [0015](../adr/0015-series-entry-storage.md)
- `NEW_CHAPTERS_CHANNEL` and the update job's names never change: Android keys the user's channel choices and the
  persisted job to them. [0207](../adr/0207-series-notifications.md) [0250](../adr/0250-unified-background-checks.md)
- A notification opens a series only through the unexported `SeriesNotificationActivity`.
  [0207](../adr/0207-series-notifications.md)

### Screens

- No refresh runs while a series moves to another source (`whileMoving`), and a failed one keeps the stored series
  on screen. [0161](../adr/0161-series-page-refresh.md)
- A text setting can hold a token, so it shows its value only inside its dialog (`ExtensionSettingRows`).
  [0160](../adr/0160-extensions-page-flow.md)

## Threading and lifetime

- `ExtensionSourceHost` lives as long as the app: `ExtensionSourceHost.attach` only builds lazies, and the host waits
  for `ExtensionSourceHost.bind` to supply the choice store.
- Source calls run on 32 threads of their own (`HostServices.calls`) and stream work on 32 more
  (`HostServices.detached`), beside the IO pool, with deadlines measured on the default dispatcher. Loads and settings
  hooks run on daemon threads; a hung one is abandoned.
- The first image an extension serves loads it on an HTTP client thread; later images only read the published table.
- Progress writes and source switches run in `SeriesDependencies.scope`, so a closing Viewer's last report lands.
- System jobs run the download lanes and the update check through `AppJobRunner`. A system stop leaves the rest queued,
  while queue mutations and a check's stored results finish without cancellation.
- `SeriesTabViewModel` holds check progress and failures for the tab's lifetime.

## Saved data

- Room ([persistence.md](persistence.md)) holds series, entries, shelves and memberships: unlisted rows, each entry's
  position (a page, or milliseconds for an episode) and in-page offset, season labels, preferred groups, check and
  attempt times.
- No-backup files hold extension choices and source names, repos and health, per-source preferences, installed APKs,
  the image key, the download queue and its owed removals; offline copies and partial episodes stay out of backups too.
- Profile backups carry kept series with their entries, the shelves and the repos, never check times, the queue or
  offline files.
- `NewPostMarks` keep check evidence and baselines with each follow and saved search.

## More decisions

- Real-extension device harness: [0058](../adr/0058-extension-device-harness.md)
- Series tab state across process death and stale answers [0164](../adr/0164-series-tab-state.md); the switch source
  sheet [0163](../adr/0163-series-switch-source-sheet.md)
- Episode clips: selection, tracks, encoding and their job: [0223](../adr/0223-episode-clips.md)

## Code map

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/`: `ExtensionCatalog`, `ExtensionCatalog.installFrom`,
  `ExtensionRegistry`, `ExtensionLoader`, `ExtensionPackages`, `ExtensionHealth`, `extensionClient`, `ExtensionCalls`,
  `ExtensionCalls.calling`, `ExtensionWork.limited`, `CALL_LIMIT_MS`, `HostServices.calls`, `HostServices.detached`,
  `ExtensionImages`, `MihonImages`, `MihonSeriesSource`, `AniyomiSeriesSource`, `AniyomiStreams`,
  `SERVER_LIMIT_MS`, `LIST_LIMIT_MS`, `FilePreferences`, `SourceSettings`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/`, `extension-host/src/main/kotlin/androidx/preference/`,
  `extension-host/src/main/kotlin/uy/kohesive/injekt/`: `HttpSource`, `AnimeHttpSource`, `CloudflareInterceptor`,
  `sourceId`, `Preference`, `Injekt`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/`: `ExtensionChoices.owners`, `ExtensionRepos`,
  `SeriesSource`, `SeriesEntry`, `UnsupportedEntriesException`, `MAX_MEMO_LENGTH`, `seriesKind`, `missingChapters`, `seasonalAddress`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/links/`: `TheoriaShareLinks`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/`: `SeriesRepository`, `checkFollowed`, `checkVerdict`,
  `checkWait`, `SeriesCheckFacts`, `chapterArrivals`, `movedEntries`, `carryProgress`, `readingChapters`, `SeriesShelfRepository`,
  `decodeTachiyomiBackup`, `SeriesDownloads`, `SeriesDownloadQueue`, `MAX_HOLDS`, `MAX_HELD`, `EpisodeDownloads`, `EpisodeTracks`,
  `PartialSave`, `offlineEntryMedia`, `SeriesTransport`, `NewPostMarks`
- `core-data/src/main/kotlin/com/theoriacodex/data/checks/`: `UnitAlerts`, `UnitAlerts.announce`, `seriesUnits`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomSeriesRepository.kt`,
  `RoomSeriesShelves.kt`: `RoomSeriesRepository`, `storeEntries`, `NOT_LISTED`, `moveSeries`, `RoomSeriesShelves`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/SeriesDao.java`: `mergeRestoredSeries`,
  `mergeRestoredEntry`, `COPIES`
- `app/src/main/java/com/theoriacodex/app/extensions/`, `app/src/main/java/com/theoriacodex/app/di/ExtensionSources.kt`,
  `DeviceExtensionChoices.kt`: `ExtensionSourceHost.attach`, `ExtensionSourceHost.bind`, `watchPackages`,
  `SeriesDependencies.checkFollowed`, `SeriesDependencies.scope`, `DeviceExtensionChoices`
- `app/src/main/java/com/theoriacodex/app/series/`, `app/src/main/java/com/theoriacodex/app/AppJobRunner.kt`:
  `SeriesReader.session`, `SeriesReader.resolve`, `SeriesReader.record`, `SeriesDownloadJobService`,
  `SeriesUpdateJobService`, `followDownloadsWaiting`, `AppJobRunner`, `NEW_CHAPTERS_CHANNEL`,
  `SeriesNotificationActivity`, `SeriesPageDestination`, `openShareLink`
- `app/src/main/java/com/theoriacodex/app/checks/`: `runBackgroundChecks`, `AnnouncePass`, `InboxSheet`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/`: `SeriesHttpTransport`, `Media3FileProbe`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/`: `SeriesTabViewModel`, `PagedListing`,
  `SeriesPageViewModel`, `whileMoving`, `SwitchSourceViewModel`, `ExtensionsViewModel`, `TurnOnDialog`,
  `ExtensionSettingRows`, `MissingSeriesViewModel`, `ShelfSheet`, `SharedEntryFocus`

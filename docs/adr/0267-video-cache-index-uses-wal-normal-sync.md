# 0267. Video cache metadata database uses SQLite WAL with NORMAL synchronous commits

Status: Accepted

## Context

Perfetto traces taken on the owner's Samsung S24+ after [0266](0266-feed-cards-attach-in-one-pass-and-recycle-when-unplaced.md) showed that Media3's `SimpleCache` holds its global monitor lock across every `CacheFileMetadataIndex.set(...)` SQLite write inside `touchSpan`, `commitFile`, and metadata updates. Because `VideoPlaybackInfrastructure` passed Media3's default `StandaloneDatabaseProvider` (which leaves `SQLiteOpenHelper`'s journal and synchronous settings at Android's defaults), every cache hit and span commit performed a `FULL`-synchronous `fsync()` inside the `SimpleCache` monitor lock (~5-7 ms per write on `feedPrefetchedEnter`, blocking a concurrent entering card's loader for ~5.9 ms, and up to ~17.7 ms of lock contention across six concurrent loaders during `feedStandingStart`).

`exoplayer_internal.db` stores only disposable metadata for files in `cacheDir/theoria_codex/media3/previews` (never user data or Room state). On Android 16+ (API 36+, our supported window), `SQLiteOpenHelper.setOpenParams` exposes `SQLiteDatabase.OpenParams.Builder` to configure both WAL journal mode and `NORMAL` synchronous commits directly for all pool connections. Under SQLite WAL with `synchronous = NORMAL`, commits append to the WAL without a per-transaction `fsync()`: an app process crash preserves committed transactions, and while sudden power loss can roll back several recent uncheckpointed transactions (including content-ID mappings), the database stays consistent and `SimpleCache.initialize` rebuilds missing file metadata or discards orphaned spans on restart.

## Decision

- Replace `StandaloneDatabaseProvider(appContext)` in `VideoPlaybackInfrastructure` with `VideoCacheDatabaseProvider(appContext)`, a subclass of `StandaloneDatabaseProvider` that calls `setOpenParams(SQLiteDatabase.OpenParams.Builder().setJournalMode("WAL").setSynchronousMode("NORMAL").build())`.
- Keep the existing `"exoplayer_internal.db"` file name, schema version, and `LeastRecentlyUsedCacheEvictor` intact so existing installs switch to WAL in place with no cache wipe and no Room schema change.
- Because the cache sits in shared `VideoPlaybackInfrastructure`, every request eligible for the shared cache (progressive HTTP(S) playback with `cache = true`, Custom Sites included) benefits equally; the latency gain depends on the device's prior SQLite defaults.

## Consequences

On the owner's Samsung S24+ (Android 17, 64 Mbps loopback, 150 ms connect, 100 ms TTFB, alternating against `origin/main` at `b5174d88b`):
- `feedPrefetchedEnter` (n=5 alternating):
  - App-recorded `firstFrame=` (`feed_prefetched_enter_recorded_ttff_ms`): **74 ms** `[61..87]` -> **57 ms** `[50..70]` (-17 ms, 4 of 5 runs below base minimum).
  - Benchmark active callback to first frame (`feed_prefetched_enter_active_ttff_ms`): **62 ms** `[57..78]` -> **51 ms** `[46..62]` (-11 ms, 4 of 5 runs below base minimum).
  - First byte (`feed_prefetched_enter_first_byte_ms`): **27 ms** `[18..27]` -> **18 ms** `[15..32]` (-9 ms).
  - Placement to first frame (`feed_prefetched_enter_ttff_ms`): **118 ms** `[113..139]` -> **114 ms** `[109..123]`; scroll start to first frame: **153 ms** -> **151 ms**; `2/2` `PREFETCH` starts and `2/2` reused players on all runs.
- `feedStandingStart` (n=5 alternating):
  - Last card first frame (`feed_standing_last_frame_ms`): **579 ms** `[565..807]` -> **545 ms** `[521..588]` (-34 ms).
  - Median card first frame (`feed_standing_ttff_ms`): **539 ms** `[484..757]` -> **513 ms** `[493..575]` (-26 ms).
  - App-recorded `firstFrame=` (`feed_standing_recorded_ttff_ms`): **474 ms** `[415..706]` -> **446 ms** `[438..521]` (-28 ms).
- `feedScroll` (n=5 alternating):
  - `feed_scroll_ttff_ms`: **453 ms** -> **427 ms** (-26 ms); `feed_scroll_entered_active_ttff_ms`: **124 ms** -> **99 ms** (-25 ms); `feed_scroll_entered_first_byte_ms`: **47 ms** -> **37 ms** (-10 ms); `0` rebuffers.
- Regression checks (n=3 alternating): `feedToViewer` (`viewer_ttff_from_feed_ms` 157 -> 153 ms, `viewer_time_to_playing_from_feed_ms` 266 -> 252 ms, `feed_return_all_playing_ms` 327 -> 305 ms, `feed_bytes_after_viewer_open_mb` 0 -> 0) and `mp4Faststart` (`ttff_ms` 477 -> 467 ms, `peak_rss_mb` 494.26 -> 491.36 MB) showed no regressions.
  - Perfetto (`step3-wal-feedPrefetchedEnter.pftrace`) confirmed `INSERT OR REPLACE` into `ExoPlayerCacheFileMetadata` dropped from ~5-7 ms (with 5.9 ms lock contention between concurrent entering cards) to 0.12-0.41 ms with zero lock contention.
- Tradeoff: a sudden power loss before a WAL checkpoint could roll back recent uncheckpointed cache touch timestamps or content-ID mappings in the disposable cache; `SimpleCache.initialize` rebuilds missing file metadata when mappings survive and discards orphaned spans whose mappings were lost.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `VideoPlaybackInfrastructure`, `VideoCacheDatabaseProvider`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoCacheDatabaseProviderTest.kt`: `video cache database opens in WAL mode with NORMAL synchronous commits (ADR 0267)`
- Left to prose: real flash `fsync()` latency and multi-loader `SimpleCache` lock contention are device-storage properties verified on the owner's phone via `feedPrefetchedEnter`, `feedStandingStart`, and `feedScroll` A/B runs.

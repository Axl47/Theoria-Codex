# 0269. Cold-start first-screen video prefetch with live in-flight head adoption

Status: Accepted

[0273](0273-progressive-video-http.md) supersedes the progressive HTTP request and response rules below.

## Context

Even after standing feeds start their cards at once ([0262](0262-feed-players-start-at-once-when-the-feed-stands-still.md)) and look-ahead prefetches cards past the screen ([0263](0263-feed-video-lookahead-prefetch.md)), the videos on the first screen after a cold process start still wait until `TheoriaAppContainer` finishes opening Room, `SearchCoordinator.initializeRoute()` completes, Compose lays out the grid, and each card's player opens a fresh HTTP/1.1 connection ([0118](0118-video-http-transport.md)). On a slow host (400 ms connect, 150 ms TTFB) that leaves every first-screen card waiting roughly 620 ms for its first byte after becoming active, and roughly 505–709 ms on real provider hosts where TCP+TLS dominates start time.

OkHttp 5.5.1 offers no public API to pre-open pooled connections without sending an HTTP request, and HTTP/1.1 connections cannot be warmed through the shared HTTP/2 client ([0229](0229-video-start-warm-up-tail-and-stand-in-hold.md)). However, the app already stores the restored Search first page (`FirstPageStore`, [0021](0021-local-state-files.md)) and persisted query/tab state on disk, which are readable well before Room finishes opening and the UI mounts.

## Decision

- `TheoriaApplication` tracks the first created `Activity` through `ActivityLifecycleCallbacks.onActivityPreCreated` (`StartupHostState`). Startup prefetch runs only when that first `Activity` is a feed host (`MainActivity` without an incoming link, share, or Codex payload, or the debug-only `ComponentActivity` benchmark host). Background cold starts (`SeriesUpdateJobService`) and share/deep-link launches never trigger startup video prefetch or initialize `VideoPlaybackInfrastructure`.
- Once durable preferences, UI restoration state, custom-site profiles, account availability (`refreshAccountAvailability()`), and `CustomSourceRuntime` are ready during `TheoriaAppContainer.awaitDurableStores()`, `launchStartupFeedPrefetch` schedules `prefetchStartupFeedVideos` at most once per container inside `runCatchingPreservingCancellation` so a failing durable store still surfaces the startup recovery screen ([0186](0186-startup-recovery-when-durable-storage-fails.md)) without crashing the process.
- `prefetchStartupFeedVideos` checks App Lock (`appLockOn`) and metered status (`isMediaNetworkMetered`) before touching the lazy `VideoPlaybackInfrastructure`, and selects only Search first-screen posts that the tab will actually display, capped at `FIRST_SCREEN_PREFETCH_CARDS` (6):
  - `startupFirstScreenVideoRequests` runs only when `restoredHomeTab` is `Search` (skipping `ForYou`, `Library`, and `Series`, since For You deck filtering depends on Room verdicts and skips).
  - It resolves the restored query and `SearchSourceScope` via the shared `restoredSearchTarget` helper used by `SearchCoordinator.initializeRoute()`, skips when deferred visibility filters (`hideLiked`, `hideSaved`, `hideWatched`, or a restricted `AnimatedDurationRange` outside nhentai) are active, loads `searchFirstPage` strictly for that `searchExecutionKey`, filters by `scope.sources(enabledSources, availableSources)` and `filterSearchResults` (`animatedOnly = query.hidesStillsOnPhone` and `dateRange`), and slices from the saved `SearchScrollState.firstVisibleItemIndex`.
  - Selection uses `Post.feedPreviewPlayback(metered = false)` across all sources, Custom Sites included, matching what single-page feed cards play (multi-page galleries with a previously watched page may still switch to that page once the card binds).
- `EarlyVideoHeads` launches up to `FIRST_SCREEN_PREFETCH_CARDS` bounded `Range: bytes=0-${FIRST_SCREEN_HEAD_BYTES - 1}` (1 MiB) synchronous fetches in parallel on `prefetchHeadClient` (HTTP/1.1 via `videoClient`, respecting ADR 0118). Progressive cacheable URLs fetch their head if not already cached (`isFullyCached || getCachedLength > 0`); non-cacheable manifests receive `warmConnection` instead.
- Buffered bytes are packed into fixed 16 KiB `ByteChunk` arrays before appending, keeping in-memory buffering strictly bounded to at most 1 MiB per head (6 MiB total) regardless of network packet sizes, and freed chunk-by-chunk as the adopter reads or when committed/cancelled.
- If a head finishes before playback asks for byte 0, `InFlightVideoHead` closes the completed `206` response cleanly (returning the HTTP/1.1 connection to `videoClient`'s pool), commits the buffered bytes into `SimpleCache` through `YieldingCache` and `RangeRecordingDataSource`, signals `commitDone` so `HandOverCache` (`earlyHeads.committingJob(key)`) never waits for trailing-movie fetches, marks the key as `PREFETCH`, and launches `prefetchTrailingMovie` as a tracked speculative job.
- If playback opens byte 0 while the head is still connecting or streaming, `AdoptingHttpDataSource` adopts the `InFlightVideoHead` directly without opening a second connection, recording `MediaStartPath.JOINED` via `MediaTransport.joinedInFlight`:
  - `AdoptingHttpDataSource` reports the full document length (`Content-Range` total for `206`, or `Content-Length` for a full `200` within `FIRST_SCREEN_HEAD_BYTES`) so `CacheDataSource` never mistakes the 1 MiB head boundary for EOF.
  - When a `DataSpec` needs bytes past the adopted 1 MiB head (such as a 2 MiB `BoundedLockCache` chunk or an unbounded Viewer read), `AdoptingHttpDataSource` waits for the adopted head's response to close cleanly and continues seamlessly from `spec.subrange(adoptedRead)` on its delegate, reusing that warm connection.
  - If a server ignores `Range` and sends a `200 OK` larger than `FIRST_SCREEN_HEAD_BYTES` (or unknown length), or sends a `206` with an unknown total (`bytes 0-N/*`), adoption is declined so playback falls back cleanly to its delegate without truncating the stream.
  - Any fetch failure before headers arrive lets playback fall back to its delegate; any error mid-stream propagates to the adopter.
- `EarlyVideoHeads` tracks both in-flight heads and auxiliary speculative jobs (manifest warm-ups and trailing-movie fetches) under a cancellation generation and `allowSpeculative`, cancelling all of them immediately when the network becomes metered (`mediaNetworkMeteredChanges`) or when the Viewer acquires a stream (`onViewerStreamAcquired`), and stopping the metered observer once idle.

## Consequences

On the owner's Samsung S24+ (Android 17) against the slow-host loopback bench (`feedColdStart`, 400 ms connect, 150 ms TTFB, 64 Mbps, 5-run interleaved A/B):

- First-screen cards start from `JOINED` or `PREFETCH` instead of waiting for a new connection after becoming active: `feed_cold_first_byte_ms` dropped from 628 ms (`[600..649]`) to 20 ms (`[14..27]`), `feed_cold_recorded_ttff_ms` from 999 ms (`[936..1324]`) to 382 ms (`[348..444]`), `feed_cold_ttff_ms` from 1081 ms (`[1041..1422]`) to 481 ms (`[446..536]`), and `feed_cold_process_to_first_frame_ms` from 3616 ms (`[3456..3706]`) to 2953 ms (`[2812..3303]`), with 6 connections (unchanged), 0 rebuffers, 4 JOINED + 2 PREFETCH / 0 NETWORK starts, and all 6 visible cards still autoplaying together.
- `feedStandingStart`, `feedSwitchStart`, `feedScroll`, `feedPrefetchedEnter`, `feedToViewer`, and `mp4Faststart` are unchanged.
- When `SearchViewModel` refreshes the first page on open and the server returns a different set of top posts than the cached first page, any prefetched heads for replaced posts remain bounded (at most 1 MiB each on Wi-Fi) and are discarded or left in LRU cache without blocking playback of the new posts.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `EarlyVideoHeads`, `InFlightVideoHead`, `AdoptingHttpDataSourceFactory`, `FIRST_SCREEN_PREFETCH_CARDS`, `FIRST_SCREEN_HEAD_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `prefetchFirstScreen`, `cancelFirstScreenPrefetch`, `onViewerStreamAcquired`, `onViewerStreamReleased`, `bind`, `playbackDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayerPool.kt`: `release`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequest.kt`: `feedPreviewPlayback`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `MediaTransport.joinedInFlight`, `MediaStartListener`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchCoordinator.kt`: `RestoredSearchTarget`, `restoredSearchTarget`, `selectRestoredSearchTarget`
- `app/src/main/java/com/theoriacodex/app/MainActivity.kt`: `hasIncomingPayload`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `runWhenStartupFeedHostCreated`, `isStartupFeedHostActivity`
- `app/src/main/java/com/theoriacodex/app/di/StartupFeedPrefetch.kt`: `launchStartupFeedPrefetch`, `prefetchStartupFeedVideos`, `startupFirstScreenVideoRequests`, `firstScreenVideoRequests`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`, `scheduleStartupFeedPrefetch`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `early first-screen head caches into shared cache and reuses its connection (ADR 0269)`, `playback opening mid-connect adopts the in-flight head and continues past the head on the same connection (ADR 0269)`, `trickled reads pack into bounded chunks without corrupting adopted bytes (ADR 0269)`, `a non-range response larger than the head budget or an unknown-total partial response falls back without truncating playback (ADR 0269)`, `a failed early head lets playback fall back cleanly to its own request (ADR 0269)`, `early first-screen prefetch skips metered networks, cached clips, and bounds requests to the first screen (ADR 0269)`, `opening the Viewer cancels unadopted heads, manifest warmups, and trailing movie fetches (ADR 0269)`, `cache handover during head commit does not wait for a stalled trailing movie fetch (ADR 0269)`
- `app/src/test/java/com/theoriacodex/app/di/StartupFeedPrefetchTest.kt`: `search tab prefetches only the restored query first screen from its saved scroll offset and applies query filters (ADR 0269)`, `search tab skips startup prefetch when deferred visibility filters are active (ADR 0269)`, `non-search tabs produce no startup video requests (ADR 0269)`, `app lock or metered startup skips prefetch without initializing playback infrastructure (ADR 0269)`, `a failing startup store does not crash startup prefetch and background launches do not trigger it (ADR 0269)`
- Left to prose: cold-start first-byte and first-frame gains under slow-host conditions are measured on the physical phone with `feedColdStart` in `scripts/media_bench_device.py`.

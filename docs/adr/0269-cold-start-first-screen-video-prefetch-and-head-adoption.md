# 0269. Cold-start first-screen video prefetch with live in-flight head adoption

Status: Accepted

[0273](0273-progressive-video-http.md) supersedes the progressive HTTP request and response rules below.

## Context

Even after standing feeds start their cards at once ([0262](0262-feed-players-start-at-once-when-the-feed-stands-still.md)) and look-ahead prefetches cards past the screen ([0263](0263-feed-video-lookahead-prefetch.md)), the videos on the first screen after a cold process start still wait until `TheoriaAppContainer` finishes opening Room, `SearchCoordinator.initializeRoute()` completes, Compose lays out the grid, and each card's player opens a fresh HTTP/1.1 connection ([0118](0118-video-http-transport.md)). On a slow host (400 ms connect, 150 ms TTFB) that leaves every first-screen card waiting roughly 620 ms for its first byte after becoming active, and roughly 505–709 ms on real provider hosts where TCP+TLS dominates start time.

OkHttp 5.5.1 offers no public API to pre-open pooled connections without sending an HTTP request, and HTTP/1.1 connections cannot be warmed through the shared HTTP/2 client ([0229](0229-video-start-warm-up-tail-and-stand-in-hold.md)). However, the app already stores the restored Search first page (`FirstPageStore`, [0021](0021-local-state-files.md)) and persisted query/tab state on disk, which are readable well before Room finishes opening and the UI mounts.

## Decision

- Only the first activity in a process can start this work. A fresh `MainActivity` without an incoming payload qualifies, as does the debug benchmark host. On activity recreation the saved navigation stack, a pending link or a session scroll position can override the persisted tab and scroll. In that case the restored grid makes the first request through [0271](0271-feed-open-visible-video-head-prefetch.md).
- `StartupFeedPrefetch` waits for the host, preferences, UI state, account availability and custom sources. If the first account check fails, wait for the same retry as Search. A retry can bring the saved source back into the registry and change the restored query.
- Backgrounding, a new host or incoming payload, a failed restore and a confirmed empty Search retire startup work. A configuration change keeps it alive. Opening the Viewer from Search leaves the handoff to the player pool. A cold start directly in the Viewer stops startup requests. Other destinations stop startup without cancelling requests the grid or a player has taken over.
- The grid never waits for history, paging or filter metadata to enable playback. When Search can jump at first layout, it asks the grid to measure from the saved position ([0081](0081-search-history-and-scroll-restoration.md)). Otherwise the visible rows play immediately. Empty layouts and placeholders cannot claim startup requests. A visible set of stills can.
- Startup gives the grid the selected cards’ reading positions and any watched posts needed to resolve missing gallery pages. Live history replaces this initial snapshot when available. Without a snapshot or live history, the card uses its own media.
- App Lock, a metered network, a tab other than Search, or filters that need deferred metadata (likes, saves, watch history or restricted duration) skip speculation. So does a scroll anchor beyond the cached page.
- Search and startup resolve the same query and source scope. The saved index refers to the source-scoped posts **before** visibility filters. Map it through `buildRelatedFeedProjection` after date and animation filtering, using the same fallback as scroll restoration if the anchor is hidden.
- Take at most six cards from that point, counting stills. The measured grid later supplies the actual visible indices. Both use `feedVisibleVideoRequests` for all sources, including Custom Sites. Read the latest page for each card from reading positions. Only load watched posts from Room when the cached gallery lacks a selected page. A watched still produces no video request.
- `EarlyVideoHeads` launches up to `FIRST_SCREEN_PREFETCH_CARDS` bounded `Range: bytes=0-${FIRST_SCREEN_HEAD_BYTES - 1}` (1 MiB) synchronous fetches in parallel on `prefetchHeadClient` (HTTP/1.1 via `videoClient`, respecting ADR 0118). Progressive cacheable URLs fetch their head if not already cached (`isFullyCached || getCachedLength > 0`); non-cacheable manifests receive `warmConnection` instead.
- Buffered bytes are packed into fixed 16 KiB `ByteChunk` arrays before appending, keeping in-memory buffering strictly bounded to at most 1 MiB per head (6 MiB total) regardless of network packet sizes, and freed chunk-by-chunk as the adopter reads or when committed/cancelled.
- If a head finishes before playback asks for byte 0, `InFlightVideoHead` closes the completed `206` response cleanly (returning the HTTP/1.1 connection to `videoClient`'s pool), commits the buffered bytes into `SimpleCache` through `YieldingCache` and `RangeRecordingDataSource`, signals `commitDone` so `HandOverCache` (`earlyHeads.committingJob(key)`) never waits for trailing-movie fetches, marks the key as `PREFETCH`, and launches `prefetchTrailingMovie` as a tracked speculative job.
- If playback opens byte 0 while the head is still connecting or streaming, `AdoptingHttpDataSource` adopts the `InFlightVideoHead` directly without opening a second connection, recording `MediaStartPath.JOINED` via `MediaTransport.joinedInFlight`:
  - Replay from the producer's buffer is a local transfer, including bytes buffered after adoption. Its first positive playback read records `JOINED` and the producer's protocol. Only a subsequent socket transfer supplies a bandwidth sample ([0274](0274-video-byte-delivery.md)).
  - `AdoptingHttpDataSource` reports the full document length (`Content-Range` total for `206`, or `Content-Length` for a full `200` within `FIRST_SCREEN_HEAD_BYTES`) so `CacheDataSource` never mistakes the 1 MiB head boundary for EOF.
  - When a `DataSpec` needs bytes past the adopted 1 MiB head (such as a 2 MiB `BoundedLockCache` chunk or an unbounded Viewer read), `AdoptingHttpDataSource` waits for the adopted head's response to close cleanly and continues seamlessly from `spec.subrange(adoptedRead)` on its delegate, reusing that warm connection.
  - If a server ignores `Range` and sends a `200 OK` larger than `FIRST_SCREEN_HEAD_BYTES` (or unknown length), or sends a `206` with an unknown total (`bytes 0-N/*`), adoption is declined so playback falls back cleanly to its delegate without truncating the stream.
  - Any fetch failure before headers arrive lets playback fall back to its delegate; any error mid-stream propagates to the adopter.
- `EarlyVideoHeads` tracks both in-flight heads and auxiliary speculative jobs (manifest warm-ups and trailing-movie fetches) under a cancellation generation and `allowSpeculative`, cancelling all of them immediately when the network becomes metered (`mediaNetworkMeteredChanges`) or when the Viewer acquires a stream (`onViewerStreamAcquired`), and stopping the metered observer once idle.

## Consequences

The historical first-byte figures below measure transfer start. They can precede delivery to playback and are unsuitable as delivery baselines. The first-frame results stand.

On the owner's Samsung S24+ (Android 17) against the slow-host loopback bench (`feedColdStart`, 400 ms connect, 150 ms TTFB, 64 Mbps, 5-run interleaved A/B):

- First-screen cards start from `JOINED` or `PREFETCH` instead of waiting for a new connection after becoming active: `feed_cold_first_byte_ms` dropped from 628 ms (`[600..649]`) to 20 ms (`[14..27]`), `feed_cold_recorded_ttff_ms` from 999 ms (`[936..1324]`) to 382 ms (`[348..444]`), `feed_cold_ttff_ms` from 1081 ms (`[1041..1422]`) to 481 ms (`[446..536]`), and `feed_cold_process_to_first_frame_ms` from 3616 ms (`[3456..3706]`) to 2953 ms (`[2812..3303]`), with 6 connections (unchanged), 0 rebuffers, 4 JOINED + 2 PREFETCH / 0 NETWORK starts, and all 6 visible cards still autoplaying together.
- `feedStandingStart`, `feedSwitchStart`, `feedScroll`, `feedPrefetchedEnter`, `feedToViewer`, and `mp4Faststart` are unchanged.
- When `SearchViewModel` refreshes the first page on open and the server returns a different set of top posts than the cached first page, any prefetched heads for replaced posts remain bounded (at most 1 MiB each on Wi-Fi) and are discarded or left in LRU cache without blocking playback of the new posts.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `EarlyVideoHeads`, `InFlightVideoHead`, `AdoptingHttpDataSourceFactory`, `FIRST_SCREEN_PREFETCH_CARDS`, `FIRST_SCREEN_HEAD_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `prefetchFirstScreen`, `stopStartupFeedPrefetch`, `cancelFirstScreenPrefetch`, `onViewerStreamAcquired`, `onViewerStreamReleased`, `bind`, `playbackDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayerPool.kt`: `release`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackRequest.kt`: `feedPreviewPlayback`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `MediaTransport.joinedInFlight`, `MediaStartListener`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchCoordinator.kt`: `RestoredSearchTarget`, `restoredSearchTarget`, `selectRestoredSearchTarget`
- `app/src/main/java/com/theoriacodex/app/MainActivity.kt`: `hasIncomingPayload`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `registerStartupFeedHostCallbacks`, `isStartupFeedHostActivity`
- `app/src/main/java/com/theoriacodex/app/di/StartupFeedPrefetch.kt`: `StartupFeedPrefetch`, `prefetchStartupFeedVideos`, `startupFirstScreenVideoRequests`, `startupWatchPresentation`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `awaitDurableStores`, `scheduleStartupFeedPrefetch`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaApp.kt`: `StartupFeedDestinationEffect`
- `app/src/main/java/com/theoriacodex/app/ui/routes/SearchRoute.kt`: `SearchRoute`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedVisibleVideoPrefetchEffect.kt`: `feedVisibleVideoRequests`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/PostWatchPresentation.kt`: `rememberPostWatchPresentation`
- `feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchScrollEffects.kt`: `SearchScrollRestorationEffect`

## Guarded by

- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchAutoplayTest.kt`: `visible videos play together through paging, a stalled or failed restore and absent watch history (ADR 0269)`

- `app/src/test/java/com/theoriacodex/app/ui/StartupFeedDestinationTest.kt`: `opening the Viewer preserves the pending card transfer but leaving for Library retires it (ADR 0269)`, `a failed Search restore retires startup downloads even though the tab is still selected (ADR 0269)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVisibleVideoPrefetchTest.kt`: `the first request skips temporary rows and the unwatched first page of a gallery (ADR 0269)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchScrollRestorationTest.kt`: `the cached page restores the saved card without waiting for a slow refresh (ADR 0269)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `early first-screen head caches into shared cache and reuses its connection (ADR 0269)`, `playback opening mid-connect adopts the in-flight head and continues past the head on the same connection (ADR 0269)`, `trickled reads pack into bounded chunks without corrupting adopted bytes (ADR 0269)`, `a non-range response larger than the head budget or an unknown-total partial response falls back without truncating playback (ADR 0269)`, `a failed early head lets playback fall back cleanly to its own request (ADR 0269)`, `early first-screen prefetch skips metered networks, cached clips, and bounds requests to the first screen (ADR 0269)`, `opening the Viewer cancels unadopted heads, manifest warmups, and trailing movie fetches (ADR 0269)`, `cache handover during head commit does not wait for a stalled trailing movie fetch (ADR 0269)`
- `app/src/test/java/com/theoriacodex/app/di/StartupFeedPrefetchTest.kt`: `search tab prefetches only the restored query first screen from its saved scroll offset and applies query filters (ADR 0269)`, `search tab skips startup prefetch when deferred visibility filters are active (ADR 0269)`, `non-search tabs produce no startup video requests (ADR 0269)`, `app lock or metered startup skips prefetch without initializing playback infrastructure (ADR 0269)`, `a gallery starts on its watched page even when that page is a still or only in history (ADR 0269)`, `a pending link or saved navigation defers selection to the restored screen (ADR 0269)`, `startup waits for the host and cancels outstanding fetches once on exit (ADR 0269)`, `leaving while stores load prevents a late startup fetch (ADR 0269)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedOpenVideoPrefetchTest.kt`: `a first grid without videos retires startup requests even before a feed owns them (ADR 0269)`
- Left to prose: cold-start first-byte and first-frame gains under slow-host conditions are measured on the physical phone with `feedColdStart` in `scripts/media_bench_device.py`. Add `--cold-scroll-index 40` to put forty synthetic posts above the six timed clips. This runs Search’s restore effect against cached results while a simulated refresh lasts one configured first-byte interval. The extra posts use distinct URLs for a seventh clip. Its requests are visible in the server counters and excluded from the six playback timings. With `--cold-scroll-index 120` only forty posts are cached. The loopback server holds the second page for four seconds. The benchmark checks that all six top cards render before the reply arrives.

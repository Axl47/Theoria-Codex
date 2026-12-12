# Media delivery and playback

How a post's bytes get from a provider to pixels: the shared HTTP clients, the disk spool every reader joins and the
queue that orders its downloads, the caches, the decoders, and the pooled players behind cards and the Viewer. Which
cards are on screen and when they play is [feed.md](feed.md); the paged Viewer and its prefetch plan are
[viewer.md](viewer.md); source adapters and their request rules are [sources.md](sources.md).

## Owns

- Every HTTP client the app builds (`AppHttpClients`), what the app remembers about hosts (`ConnectionMemory`), and
  the metered reading media decisions use (`NetworkMonitor`).
- Media policy: which rendition a card or the Viewer loads (`previewMediaDeliveryPlan`, `withVideoQuality`).
- The media spool (`MediaSpool`), one download per file shared by every reader: one instance for GIFs, one for Pixiv
  ugoira archives. Download admission (`MediaAdmission`) orders their speculative steps.
- Disposable caches (`MediaCacheMaintenance`): Coil's image cache, the shared video cache and the spools.
- Video playback: player pools, stream requests, warm-ups, prefetch and the feed's look-ahead (`FeedVideoLookahead`).
- Decoding: streaming and file-backed GIFs, animated WebP, ugoira frames, and Viewer image bounds.
- Length lookups (`MediaDurationCoordinator`) and diagnostics: the log, the report, media start timing (`MediaStart`).
- Not owned: source adapters and their headers ([sources.md](sources.md)); downloads and offline copies
  ([library.md](library.md)); the picture tagger ([discovery.md](discovery.md)); the Diagnostics page
  ([shell.md](shell.md)).

## Flow

1. A card or page asks for media, and policy picks a rendition from what the post offers.
2. Images load through Coil on the images client. A request the post's model marks as a GIF goes to `SpoolGifFetcher`,
   which opens or joins the file's spool entry and hands Coil the finished, delay-patched file.
3. `MediaSpool.open` attaches a lease. The entry's one transfer asks admission for a turn per chunk, writes a part file,
   and publishes the whole file under its final name.
4. A Viewer GIF page plays from the growing file: `loadStreamedViewerGif` indexes arrived frames and `KotlinGifDecoder`
   draws them. A file it rejects falls back to the platform Movie decoder, then to Coil.
5. A video card or page leases a pooled player; `VideoPlaybackInfrastructure.bind` builds its source over the shared
   video cache (progressive web files only) and `videoHttpClient`.
6. Ahead of demand, a card's touch-down warms the stream's connection, the Viewer prefetches neighbours, and the feed's
   look-ahead fills the start of the next cards' videos while every player is idle.
7. A Pixiv ugoira downloads its ZIP through the ugoira spool and decodes frames from the part that has arrived.
8. Each start of one item writes one `MediaTimingEvent` into an in-memory ring that the diagnostics report reads.

## Invariants

### Policy and HTTP

- Delivery plans, media kind and quality decide from what the media offers, never from source names; the only source
  exceptions are Pixiv cards starting from the medium rendition and sources that keep cards on the preview.
  [0074](../adr/0074-media-quality-and-kind.md) [0105](../adr/0105-feed-media-delivery.md)
- A card paints its preview first and steps up only to the largest downscaled rendition, or to an original the post
  says is small when none is lighter; other originals are failure fallbacks, and a static sample never replaces a
  playing animation. [0105](../adr/0105-feed-media-delivery.md)
- Playback and prefetch read the metered state `NetworkMonitor` keeps instead of asking the system (animation export
  alone reads a live snapshot, since it enforces download settings). On a metered network feed previews play the
  Data saver rendition, and warm-ups and the feed look-ahead do not run.
  [0074](../adr/0074-media-quality-and-kind.md) [0102](../adr/0102-app-http-clients.md)
  [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md) [0263](../adr/0263-feed-video-lookahead-prefetch.md)
- Every client derives from `AppHttpClients`, sharing one pool, cookie jar and address lookup; only a fixed list of
  files, which only shrinks, may build an OkHttp client of its own. [0102](../adr/0102-app-http-clients.md)
- Media requests replace the User-Agent only with the browser agent verified for that URL. A 429 marks the host for
  background work without holding back pictures the user opens, and spool range requests never mark it.
  [0102](../adr/0102-app-http-clients.md) [0226](../adr/0226-viewer-gif-bandwidth.md)
- Video HTTP is HTTP/1.1 only and abandons a half-read response by cancelling its call instead of draining it.
  [0118](../adr/0118-video-http-transport.md)

### Spool

- A file downloads once to disk, keyed by its URL and headers less unkeyed ones (a rotating token), and every reader
  joins that one download. [0233](../adr/0233-media-spool.md)
- Readers see only the contiguous prefix of one transfer through one `SpoolView`; a new transfer id means what they
  read belongs to a dead version, and they start again from byte 0. [0232](../adr/0232-growing-spool-state.md)
- Bytes of two versions never share a transfer: a range needs a strong validator, a length, byte ranges and the same
  effective URL, and counts only as the exact 206. Anything else refuses ranges or restarts, at most three times.
  [0232](../adr/0232-growing-spool-state.md) [0233](../adr/0233-media-spool.md)
- Only an entry the open Viewer page reads adds parallel ranges, up to four connections; every other entry, and any
  host without ranges, stays on one GET. [0226](../adr/0226-viewer-gif-bandwidth.md) [0233](../adr/0233-media-spool.md)
- A transfer publishes its part file only once it holds exactly the file's length and starts with a media signature,
  so no reader sees a partial file. [0233](../adr/0233-media-spool.md) [0108](../adr/0108-media-disk-caches.md)
- A transfer lives exactly as long as some lease, and a partial file stays for a resume only with a strong validator.
  A request silent for 5 s fails and the transfer resumes from the prefix; four failures in a row fail the entry.
  [0233](../adr/0233-media-spool.md)
- The state lock guards only the map, per-key ops and retention, never suspends, and is never held during seeds,
  drains, fences or deletions; slow per-key work runs as spool-owned ops a caller's cancellation cannot half-finish.
  [0236](../adr/0236-spool-lock-scope.md)
- A file that fails to decode is discarded: deleted when no reader holds it, otherwise doomed until its last reader
  closes while the next open downloads beside it. A file from an earlier run is adopted at most once.
  [0237](../adr/0237-spool-discard.md)
- Eviction goes least recently used within a byte and file budget, counts bytes still arriving, and never takes a leased
  entry, a running request or the current Viewer page's GIF. [0232](../adr/0232-growing-spool-state.md)
  [0233](../adr/0233-media-spool.md) [0226](../adr/0226-viewer-gif-bandwidth.md)
- The spool names no media type or source: the body check is a parameter, and each instance evicts and clears only its
  own directory. [0233](../adr/0233-media-spool.md) [0239](../adr/0239-ugoira-streams-from-the-spool.md)

### Admission

- Downloads take a turn per step (a spool chunk of at most 2 MiB, or one whole prefetch), ordered by each consumer's
  live role, so the order is decided again at every chunk. [0234](../adr/0234-media-download-priority-admission.md)
- On-screen roles never wait and never count; speculative roles share two turns across the process with bounded
  overtaking, and Media3 playback never goes through admission. [0234](../adr/0234-media-download-priority-admission.md)
- Cancelling a step frees its turn, and a worker stuck past its drain limit has its turn released as abandoned.
  [0234](../adr/0234-media-download-priority-admission.md) [0236](../adr/0236-spool-lock-scope.md)
- A neighbour GIF's download pauses between chunks while the current page is neither ready nor failed, for at most a
  capped time per visit, and is never cancelled for it. [0226](../adr/0226-viewer-gif-bandwidth.md)

### Caches

- Owners clear their own disposable caches; pinned offline media is never cleared, and a clear keeps any file a reader
  or a transfer is using. [0108](../adr/0108-media-disk-caches.md)
- A cached body that fails to decode is evicted so the next load downloads it again; network and HTTP failures keep it.
  [0108](../adr/0108-media-disk-caches.md) [0237](../adr/0237-spool-discard.md)
- The image loader keeps a 512 MB disk cache and ignores cache headers, since media URLs name files that never change.
  [0183](../adr/0183-application-image-loader-and-memory.md)
- Only progressive web files that do not opt out use the shared video cache, never manifests or full-length episodes;
  headers are part of its key, and background readers lock it 2 MiB at a time.
  [0117](../adr/0117-video-cache-bounded-locks.md)
- The video cache's index opens in WAL with NORMAL commits (`VideoCacheDatabaseProvider`), so no write inside the
  cache's lock waits on a sync; a power loss can drop recent entries, which the cache rebuilds or discards.
  [0267](../adr/0267-video-cache-index-uses-wal-normal-sync.md)

### Players and prefetch

- Players are pooled by the application with deferred, paced release; the Viewer pool releases nothing while one of its
  players plays, and every lease starts at its requested item. [0119](../adr/0119-video-player-tuning.md)
- A pooled feed player keeps its decoder across a rebind only on a settled feed, once ready and without an error;
  otherwise the slot stops and clears first. [0264](../adr/0264-feed-players-reuse-warm-decoders-across-rebinds.md)
- An open Viewer stops every feed preview, so none holds a decoder, a download or a cache range the Viewer needs.
  [0117](../adr/0117-video-cache-bounded-locks.md)
  [0264](../adr/0264-feed-players-reuse-warm-decoders-across-rebinds.md)
- `viewerPlayback` is the one place the Viewer's player and prefetcher get a stream, so both use the same location,
  headers and cache key; subtitles load only once selected, and a failed one ends only its track.
  [0116](../adr/0116-stream-playback-requests.md)
- A warm-up is one single-byte range request on playback's own client, capped in flight and per origin, and never
  cancelled half-way by its caller. [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md)
- Prefetch reads a bounded head once from its first missing byte, plus a small trailing movie box accepted only as the
  exact 206 for that span. [0117](../adr/0117-video-cache-bounded-locks.md)
  [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md)
- The feed look-ahead fetches one card at a time, only while every feed player is idle and no stronger admission step
  waits; it never waits for another writer and hands its range to playback at the cache lock.
  [0263](../adr/0263-feed-video-lookahead-prefetch.md)
- A stand-in clip waits up to 400 ms for the full video before binding, and only while the page's resolution is
  pending. [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md)

### Decoding

- The streaming GIF decoder never reads past the committed byte count and allocates only within `GifLimits`; Movie only
  gets a file already walked under those limits. [0231](../adr/0231-streaming-gif-decoder.md)
- The spool's finished file is a GIF's only stored copy. Delays are patched in place only in a finished file, through
  `awaitPreparedGif`, and feed cards decode that file with the platform decoder so every card still autoplays.
  [0230](../adr/0230-animated-media-start-from-disk.md) [0235](../adr/0235-gif-spool-fetcher-and-first-frame.md)
- A Viewer GIF plays while it downloads, from the streamed player's frame 1; it reports readiness, length and completion
  only once its transfer has an outcome. [0238](../adr/0238-viewer-gif-plays-while-downloading.md)
- Ugoira archives hold per-frame and total limits on declared and inflated bytes, publish frames in list order, start
  again on a transfer restart, and pass the central-directory check before playback completes.
  [0230](../adr/0230-animated-media-start-from-disk.md) [0239](../adr/0239-ugoira-streams-from-the-spool.md)
- The ugoira bearer token never reaches a spool key or file; a 401 or 403 refreshes it once, and only the spool retries
  the archive's 429 and 5xx. [0239](../adr/0239-ugoira-streams-from-the-spool.md)
- A cached ugoira archive is discarded only on proof its bytes are bad, offline archives are never touched, and display
  frames decode to hardware bitmaps. [0112](../adr/0112-pixiv-ugoira-playback.md)
- Viewer images decode to hardware bitmaps, and a tall page is bounded by the GPU's largest texture edge and 64 MiB.
  [0120](../adr/0120-viewer-image-decoding.md)

### Lengths and diagnostics

- One application-scoped coordinator owns length lookups, paced per source because they share a host with playback; a
  stored answer never changes an outcome, and an episode's streams are never probed.
  [0104](../adr/0104-duration-lookups.md)
- The log is redacted before disk, bounded, and written on one background thread, except a crash, written on the
  crashing thread; traffic counting exists only in debug builds. [0103](../adr/0103-diagnostics-log-and-usage.md)
- A timing event holds only numbers, booleans and enums; the debug source reference is stripped from release builds.
  [0227](../adr/0227-media-start-timing-and-startup-bench.md)
- A video start no extractor could read records its response's status, media type and body kind; the source key goes
  only to the log, and resets when a player takes a new playlist.
  [0265](../adr/0265-rejected-video-responses-say-what-they-were.md)

## Threading and lifetime

- `AppHttpClients`, `VideoPlaybackInfrastructure`, the pools, both spools and `MediaAdmission.shared` belong to the
  application and outlive any screen. The spool's slow work runs in its own scope, and every entry point that takes its
  state lock runs on the IO dispatcher, so the main thread never waits behind a directory listing.
- Lock order: the spool's state lock, then its admission-transfer map, then admission's own lock. An entry's own lock
  never nests with the state lock. A lease follows its role on the unconfined dispatcher, so a role change reaches
  admission inside the batch that made it.
- The GIF frame index runs on the IO dispatcher; the decoder runs only on the Viewer's GIF render thread.
- Warm-ups run in the infrastructure's scope; `ViewerLoadControl` state lives on its player's playback thread.
- The feed look-ahead is one per process with one worker; the newest feed leads and hands the lead back when it leaves.
- The diagnostics log has one writer thread, and reads and clears run on it too.

## Saved data

- Disposable and never backed up: Coil's image cache (512 MB), the shared video cache, the GIF spool (128 MiB, 64
  files, reused for a day) and the ugoira spool (512 MiB, 128 files) with its frame lists. A clear loses only downloads.
- Spool part files are named by key, entry generation and transfer; a doomed file's modification time is set to 0 so no
  later run adopts it.
- Offline ugoira copies keep the archive and its timing sidecar together; they are user data no clear touches.
- Recent hosts sit in preferences, read lazily; the IPv6 judgement and the timing ring stay in memory. The diagnostics
  log and crash files are bounded and redacted, and stored lengths are only a cache.

## More decisions

- Policy: Pixiv's medium preview, the storage breakdown [0074](../adr/0074-media-quality-and-kind.md); lazy link
  refresh, the tagger's motion input [0105](../adr/0105-feed-media-delivery.md)
- HTTP: IPv6 memory, recent-host warm-up, stalled-page rescue [0102](../adr/0102-app-http-clients.md)
- Spool: the answer table [0233](../adr/0233-media-spool.md); key ops [0236](../adr/0236-spool-lock-scope.md);
  adoption across runs [0237](../adr/0237-spool-discard.md); starvation bounds
  [0234](../adr/0234-media-download-priority-admission.md)
- GIFs: fetcher roles and failures [0235](../adr/0235-gif-spool-fetcher-and-first-frame.md); motion gate and known
  limits [0238](../adr/0238-viewer-gif-plays-while-downloading.md); reader quirks
  [0231](../adr/0231-streaming-gif-decoder.md)
- Players: start buffer, keyframe scrubbing, separate audio [0119](../adr/0119-video-player-tuning.md); stream types
  and subtitle sniffing [0116](../adr/0116-stream-playback-requests.md)
- Timing: trace slices and the start-up bench [0227](../adr/0227-media-start-timing-and-startup-bench.md)
- Tests: the loopback stream fixture and emulator decoder skips
  [0109](../adr/0109-media-kit-device-and-fixture-tests.md)

## Code map

- `media-kit/src/main/kotlin/com/theoriacodex/app/network/`: `AppHttpClients`, `warmRecentHosts`, `ConnectionMemory`,
  `StalledPageRescue`, `recordingRateLimits`, `withoutRateLimitRecording`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/NetworkMonitor.kt`, `MediaNetworkPolicy.kt`, `PostMedia.kt`,
  `MediaCacheMaintenance.kt`, `UndecodableImageEviction.kt`, `MediaDurationCoordinator.kt`: `NetworkMonitor`,
  `isMediaNetworkMetered`, `previewMediaDeliveryPlan`, `mediaDeliveryPlan`, `MediaCacheMaintenance`,
  `UndecodableImageEviction`, `MediaDurationCoordinator`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/`: `mediaKind`, `withVideoQuality`, `feedPreviewLocation`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/`: `MediaSpool.open`, `MediaSpool.clear`,
  `MediaSpool.discard`, `SpoolLease`, `SpoolState`, `SpoolView`, `SpoolTransfer`, `SpoolEntry.finish`, `spoolEvictions`,
  `SpoolGifFetcher`, `awaitPreparedGif`, `SPOOL_STALL_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/MediaAdmission.kt`: `MediaAdmission`,
  `MediaAdmission.shared`, `MediaAdmission.demand`, `AdmissionTransfer`, `AdmissionRole`, `MEDIA_ADMISSION_TURNS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/`: `StreamingGifDecoder`, `KotlinGifDecoder`,
  `GifBlockWalker`, `GifFrameIndex`, `GifLimits`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/FileBackedGifDecoder.kt`, `AnimatedWebPDecoder.kt`:
  `FileBackedGifDecoder`, `PreparedGifFiles`, `AnimatedWebPDecoder`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`, `FeedPreviewPlayerPool.kt`,
  `ViewerVideoPlayerPool.kt`: `VideoPlaybackInfrastructure.bind`, `VideoCacheDatabaseProvider`, `ViewerLoadControl`,
  `FeedPreviewPlayerPool.acquire`, `FeedPreviewPlayerPool.stopForViewer`, `ReusableVideoSlotPool`, `ViewerVideoPlayerPool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`, `VideoHttpDataSource.kt`,
  `VideoMediaSources.kt`, `VideoPlaybackRequest.kt`: `BoundedLockCache`, `HandOverCache`, `YieldingCache`,
  `videoHttpClient`, `AbandoningHttpDataSource`, `usesSharedCache`, `StreamMediaSourceFactory`, `viewerPlayback`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoConnectionWarmer.kt`, `Mp4TrailingMovie.kt`,
  `FeedVideoLookahead.kt`: `VideoConnectionWarmer`, `cachedTrailingMovieSpan`, `FeedVideoLookahead`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifBytes.kt`, `ViewerGifStream.kt`, `ViewerGifMotion.kt`:
  `viewerGifPageRole`, `readViewerGifWithinLimits`, `loadStreamedViewerGif`, `gifMotionRule`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraClient.kt`, `PixivUgoiraArchive.kt`,
  `PixivUgoiraFrames.kt`, `UgoiraZipStream.kt`: `PixivUgoiraClient`, `withUgoiraAuthRetry`, `copyArchiveForOffline`,
  `ugoiraArchiveRequest`, `checkUgoiraArchiveStructure`, `decodeUgoiraFrames`, `UgoiraZipIndex`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerImageRequest.kt`: `viewerPageDecodeBounds`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/`: `DiagnosticLogStore`, `DiagnosticReporter`,
  `NetworkUsage`, `MediaStart`, `MediaStartListener`, `MediaTimingLog`, `MediaTimingEvent`, `SniffingDataSource`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `TheoriaApplication.newImageLoader`,
  `IMAGE_DISK_CACHE_MAX_BYTES`

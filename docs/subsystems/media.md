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
- Video playback: player pools, stream requests and every speculative transfer before playback (`VideoTransfers`).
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
   draws them, a saved or content-URI one as one complete transfer. A file it rejects falls back to Movie, then Coil.
5. A video card or page leases a pooled player; `VideoPlaybackInfrastructure.bind` builds its source over the shared
   video cache (progressive web files only) and `videoHttpClient`, and claims the video for playback.
6. Ahead of demand, a cold start and each grid fetch the first 1 MiB of the visible cards' videos, the look-ahead fills
   the next cards' (or only warms their connections), a touch-down warms one and the Viewer prefetches neighbours.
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
- Playback reads the metered state `NetworkMonitor` keeps instead of asking the system; speculative video requests and
  animation export ask Android itself. On a metered network feed previews play the Data saver rendition, and warm-ups
  and feed prefetch do not run. [0074](../adr/0074-media-quality-and-kind.md) [0102](../adr/0102-app-http-clients.md)
  [0275](../adr/0275-speculative-video-transfers.md)
- Every client, the extension host's included, derives from `AppHttpClients`, sharing one pool and address lookup; only
  a fixed list of files, which only shrinks, may build an OkHttp client of its own.
  [0102](../adr/0102-app-http-clients.md) [0057](../adr/0057-extension-challenge-handling.md)
- A post's media is looked up again when it names no address or lists a marked stand-in clip, or when its adapter says
  remote video links expire or listings omit pages (`requiresLazyMediaResolution`). [0105](../adr/0105-feed-media-delivery.md)
- Media requests replace the User-Agent only with the browser agent verified for that URL. A 429 marks the host for
  background work without holding back pictures the user opens; downloads stand down, and spool range requests never mark it.
  The player retries a 429 once, then the Viewer tries another stream. [0102](../adr/0102-app-http-clients.md) [0226](../adr/0226-viewer-gif-bandwidth.md) [0050](../adr/0050-source-host-outages-and-challenges.md)
- Video HTTP is HTTP/1.1 only. A seek abandons an unanswered request at once, and closing a half-read response cancels it
  instead of draining it, except that a feed card idle for 40 ms on an unmetered network reads out its bounded chunk, so its socket returns to the pool.
  [0118](../adr/0118-video-http-transport.md)
  [0270](../adr/0270-feed-video-connection-reuse-and-idle-chunk-completion.md)
- Every progressive video read checks its response the same way (`ProgressiveVideoHttp`): one 206 interval at the
  requested offset, or a whole file read from 0 that skips to the position without being stored first. Versions of a
  file behind one URL are not told apart. [0273](../adr/0273-progressive-video-http.md)

### Spool

- A file downloads once to disk, keyed by its URL and headers, and every reader
  joins that one download. [0233](../adr/0233-media-spool.md)
- Readers see only the contiguous prefix of one transfer through one `SpoolView`; a new transfer id means what they
  read belongs to a dead version, and they start again from byte 0. [0232](../adr/0232-growing-spool-state.md)
- Bytes of two versions never share a transfer: a range needs a strong validator, a length, byte ranges and the same
  effective URL, and counts only as the exact 206. Anything else refuses ranges or restarts, at most three times.
  [0232](../adr/0232-growing-spool-state.md) [0233](../adr/0233-media-spool.md)
- Every request has its own HTTP/1.1 connection, so one file's lost packet never stops another's. Only the open Viewer
  page's entry adds ranges, up to four connections; every other, and any host without ranges, stays on one GET. [0226](../adr/0226-viewer-gif-bandwidth.md) [0351](../adr/0351-spool-connections.md)
- A transfer publishes its part file only once it holds exactly the file's length and starts with a media signature,
  so no reader sees a partial file. [0233](../adr/0233-media-spool.md) [0108](../adr/0108-media-disk-caches.md)
- A transfer lives exactly as long as some lease, and a partial file stays for a resume only with a strong validator.
  A request silent for 5 s, cut or ending short fails, and the transfer resumes from the prefix at once, then after 500
  ms and 1 s; four in a row, the last three under 16 KiB each, fail the entry, as does, with no retry, a download bringing under 64 KiB in 120 s of reads. [0233](../adr/0233-media-spool.md) [0321](../adr/0321-spool-short-responses-count-as-failed-tries.md)
- The state lock guards only the map, per-key ops and retention, never suspends, and is never held during seeds,
  drains, fences or deletions; slow per-key work runs as spool-owned ops a caller's cancellation cannot half-finish,
  and a last reader's download is cancelled without waiting for it. [0236](../adr/0236-spool-lock-scope.md)
  [0308](../adr/0308-spool-last-reader-stops-without-waiting.md)
- A file that fails to decode is discarded: deleted when no reader holds it, otherwise doomed until its last reader
  closes while the next open downloads beside it. A file from an earlier run is adopted at most once.
  [0237](../adr/0237-spool-discard.md)
- Eviction goes least recently used within a byte and file budget, counts bytes still arriving, and never takes a leased
  entry, a running request or the current Viewer page's GIF. [0232](../adr/0232-growing-spool-state.md)
  [0233](../adr/0233-media-spool.md) [0226](../adr/0226-viewer-gif-bandwidth.md)
- The spool names no media type or source: the body check is a parameter, and each instance evicts and clears only its
  own directory. [0233](../adr/0233-media-spool.md) [0239](../adr/0239-ugoira-streams-from-the-spool.md)

### Admission

- Downloads take a turn per step (a spool chunk of at most 1 MiB, or one whole prefetch), ordered by each consumer's
  live role, decided again at every chunk. On-screen roles never wait and never count, speculative roles share two
  turns, each counted for at most a 4 s lease from its grant, with bounded overtaking, and Media3 playback never goes through admission. [0234](../adr/0234-media-download-priority-admission.md) [0339](../adr/0339-admission-lease-starts-at-grant.md)
- Cancelling a step frees its turn, an abandoned download's turns, steps and reservation leave with it, only the
  download a reservation was made for takes it, and a finished or failed entry's readers lend no priority. [0234](../adr/0234-media-download-priority-admission.md) [0236](../adr/0236-spool-lock-scope.md) [0318](../adr/0318-admission-reservations-belong-to-their-download.md)
- A neighbour GIF's download pauses between chunks while the current page is neither ready nor failed, for at most a
  capped time per visit, and is never cancelled for it. [0226](../adr/0226-viewer-gif-bandwidth.md)

### Caches

- Owners clear their own disposable caches, keeping offline media and any file in use; a cached body that fails to
  decode is evicted so the next load downloads it again, while network and HTTP failures keep it.
  [0108](../adr/0108-media-disk-caches.md) [0237](../adr/0237-spool-discard.md)
- The image loader keeps a 512 MB disk cache and ignores cache headers, since media URLs name files that never change.
  [0183](../adr/0183-application-image-loader-and-memory.md)
- Only progressive web files that do not opt out use the shared video cache, never manifests or full-length episodes;
  headers are part of its key. A feed card asks for 1 MiB at a time, growing to 4 MiB; prefetch asks for 2 MiB.
  [0117](../adr/0117-video-cache-bounded-locks.md) [0272](../adr/0272-feed-video-refill-and-range-growth.md)
- The video cache's index opens in WAL with NORMAL commits (`VideoCacheDatabaseProvider`), so no write inside the
  cache's lock waits on a sync; a power loss can drop recent entries, which the cache rebuilds or discards.
  [0267](../adr/0267-video-cache-index-uses-wal-normal-sync.md)

### Players and prefetch

- Players are pooled by the application with deferred, paced release; the Viewer pool releases nothing while one of its
  players plays, and every lease starts at its requested item. [0119](../adr/0119-video-player-tuning.md)
- A pooled feed player keeps its decoder across a rebind only on a settled feed, once ready and without an error;
  otherwise the slot stops and clears first. [0264](../adr/0264-feed-players-reuse-warm-decoders-across-rebinds.md)
- A feed card and the Viewer retry the same decoder errors once. A visible card whose video, GIF or animation fails
  for a reason that can pass keeps asking, 1 to 60 s apart. [0301](../adr/0301-feed-card-decoder-retry.md)
- An open Viewer stops every feed preview, so none holds a decoder, a download or a cache range the Viewer needs.
  [0264](../adr/0264-feed-players-reuse-warm-decoders-across-rebinds.md)
- `viewerPlayback` is the one place the Viewer's player and prefetcher get a stream, so both use the same location,
  headers and cache key; subtitles load only once selected, and a failed one ends only its track.
  [0116](../adr/0116-stream-playback-requests.md)
- A card, the prefetchers and the pool build one identical request for a video (`feedPreviewPlayback`), so they share
  its cache entry; its declared type picks the first container parser tried, and manifests keep HLS or DASH.
  [0268](../adr/0268-feed-card-mime-and-hinted-progressive-extractors.md)
- `VideoTransfers` gives each video one speculative owner. Playback claims the video first, cancels that work and never
  waits for it, except that one player may join a head still downloading, for at most 1.2 s to its first byte.
  [0275](../adr/0275-speculative-video-transfers.md)
  [0269](../adr/0269-cold-start-first-screen-video-prefetch-and-head-adoption.md)
- A placed grid fetches the heads of at most six visible videos, each once per appearance; a head waits up to 40 ms for
  a connection a paused card is about to free, unless a player already wants it.
  [0271](../adr/0271-feed-open-visible-video-head-prefetch.md)
- The look-aheads, one for video heads and one for whole GIFs and WebP animations ([0352](../adr/0352-feed-animations-start-sooner.md)), each fetch one card at a time, only while
  every feed player is idle and no stronger admission step waits; otherwise only the next two video cards' connections warm. [0311](../adr/0311-next-row-connection-warm-up.md) Leaving
  the grid, opening the Viewer or a metered network cancels feed prefetch and warm-ups, not the Viewer's own prefetch.
  Of all these, only a visible card or a press reaches a rate-limited host. [0263](../adr/0263-feed-video-lookahead-prefetch.md) [0275](../adr/0275-speculative-video-transfers.md) [0050](../adr/0050-source-host-outages-and-challenges.md)
- A warm-up is one single-byte range request on playback's own client, capped in flight and per origin (the next row's
  only by the look-ahead), and ends with the press, grid or Viewer request that asked for it.
  [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md) [0275](../adr/0275-speculative-video-transfers.md)
- Prefetch reads a bounded head once from its first missing byte, plus a small trailing movie box accepted only as the
  exact 206 for that span. [0117](../adr/0117-video-cache-bounded-locks.md)
  [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md)
- A feed card buffers until it can play, even past its 1 MiB target; once ready, a paused card stops loading.
  [0270](../adr/0270-feed-video-connection-reuse-and-idle-chunk-completion.md)
  [0272](../adr/0272-feed-video-refill-and-range-growth.md)
- A clip its listing marks as a stand-in ([0320](../adr/0320-stand-in-clips-are-marked-by-their-listing.md)) waits up to
  400 ms for the full video while its page resolves; readers decide from the mark alone. [0229](../adr/0229-video-start-warm-up-tail-and-stand-in-hold.md)

### Decoding

- The streaming GIF decoder never reads past the committed byte count and allocates only within `GifLimits`; Movie only
  gets a file already walked under those limits. [0231](../adr/0231-streaming-gif-decoder.md)
- The spool's finished file is a GIF's only stored copy, patched in place only when finished, before the platform
  image decoder reads it (the Viewer's fallback re-times its bytes in memory), and feed cards decode it there so every card still autoplays.
  [0230](../adr/0230-animated-media-start-from-disk.md) [0235](../adr/0235-gif-spool-fetcher-and-first-frame.md)
- A Viewer GIF, saved ones too, plays while it arrives; when it runs out it shows the spinner until 1.5 s more, or the
  end, is in. It reports readiness, length and completion only once its transfer has an outcome. [0238](../adr/0238-viewer-gif-plays-while-downloading.md) [0336](../adr/0336-local-viewer-gifs-stream.md)
- Ugoira archives hold per-frame and total limits on declared and inflated bytes, publish frames in list order, start
  again on a transfer restart, and pass the central-directory check before playback completes.
  [0230](../adr/0230-animated-media-start-from-disk.md) [0239](../adr/0239-ugoira-streams-from-the-spool.md)
- A ugoira archive request carries no token, so a cached archive depends on no account; only the spool retries its 429,
  5xx and transport failures, a refused archive refetches its frame list once, retrying if it moved, and a held frame list keeps its card still. [0239](../adr/0239-ugoira-streams-from-the-spool.md) [0112](../adr/0112-pixiv-ugoira-playback.md)
- A cached ugoira archive is discarded only on proof its bytes are bad, offline archives are never touched, and display
  frames decode to hardware bitmaps. [0112](../adr/0112-pixiv-ugoira-playback.md)
- Ugoira exports read the archive once, convert a frame at a time, and publish after MP4 finalization. [0300](../adr/0300-ugoira-mp4-export.md)
- Viewer images decode to hardware bitmaps, and a tall page is bounded by the GPU's largest texture edge and 64 MiB. A
  vertical page shown above that size decodes the part on screen again over it, within 48 MiB, or stays scaled.
  [0120](../adr/0120-viewer-image-decoding.md) [0313](../adr/0313-tall-viewer-strips-decode-the-screens-part-again.md)

### Lengths and diagnostics

- One application-scoped coordinator owns length lookups, paced per source because they share a host with playback; a
  stored answer never changes an outcome, and an episode's streams are never probed.
  [0104](../adr/0104-duration-lookups.md)
- The log is redacted before disk, bounded, and written on one background thread, except a crash, written on the
  crashing thread; traffic counting exists only in debug builds. [0103](../adr/0103-diagnostics-log-and-usage.md)
- A timing event holds only numbers, booleans and enums; the debug source reference is stripped from release builds. A
  video's first byte is the first body read playback receives, and only socket reads count as bandwidth.
  [0227](../adr/0227-media-start-timing-and-startup-bench.md) [0274](../adr/0274-video-byte-delivery.md)
- A video start no extractor could read records its response's status, media type and body kind; the source key goes
  only to the log, and resets when a player takes a new playlist.
  [0265](../adr/0265-rejected-video-responses-say-what-they-were.md)

## Threading and lifetime

- `AppHttpClients`, `VideoPlaybackInfrastructure`, the pools, both spools and `MediaAdmission.shared` belong to the
  application and outlive any screen. The spool's slow work runs in its own scope, and every entry point that takes its
  state lock runs on the IO dispatcher, so the main thread never waits behind a directory listing.
- Lock order: the spool's state lock, its admission-transfer map, then admission's lock. An entry's own lock never nests
  with the state lock. A lease follows its role unconfined, so a role change reaches admission inside its own batch.
- The GIF frame index runs on the IO dispatcher and each GIF's decoder only on that GIF's own lane; the diagnostics
  log writes, reads and clears on one thread.
- Speculative video transfers run in the infrastructure's scope and end with the demand for them; the newest grid on
  screen decides what they fetch. `ViewerLoadControl` state lives on its player's playback thread.
- A network read that blocks a thread under a coroutine cancels its OkHttp call when cancelled. [0346](../adr/0346-blocking-reads-cancel-their-calls.md)

## Saved data

- Disposable and never backed up: Coil's image cache (512 MB), the shared video cache, the GIF spool (512 MiB, 256
  files, reused for a day) and the ugoira spool (512 MiB, 128 files) with its frame lists. A clear loses only downloads.
- Spool part files are named by key, entry generation and transfer; a doomed file is dated 0 so none is adopted later.
- Offline ugoira copies keep the archive and its timing sidecar together; they are user data no clear touches.
- Recent hosts sit in preferences, read lazily; the IPv6 judgement and the timing ring stay in memory. The diagnostics
  log and crash files are bounded and redacted, and stored lengths are only a cache.

## More decisions

- Also decided in records linked above: IPv6 memory and stalled-page rescue [0102](../adr/0102-app-http-clients.md);
  start buffer, scrubbing and separate audio [0119](../adr/0119-video-player-tuning.md); stream types and subtitle
  sniffing [0116](../adr/0116-stream-playback-requests.md)
- Tests: the loopback stream fixture and playback errors in journeys [0109](../adr/0109-media-kit-device-and-fixture-tests.md)

## Code map

- `media-kit/src/main/kotlin/com/theoriacodex/app/network/`: `AppHttpClients`, `warmRecentHosts`, `ConnectionMemory`,
  `StalledPageRescue`, `withCancellableCalls`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/`: `NetworkMonitor`, `isMediaNetworkMetered`,
  `previewMediaDeliveryPlan`, `mediaDeliveryPlan`, `MediaCacheMaintenance`, `UndecodableImageEviction`,
  `MediaDurationCoordinator`, `FileBackedGifDecoder`, `PreparedGifFiles`, `AnimatedWebPDecoder`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/`: `mediaKind`, `withVideoQuality`, `feedPreviewLocation`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/`: `MediaSpool.open`, `MediaSpool.clear`,
  `MediaSpool.discard`, `SpoolLease`, `SpoolState`, `SpoolView`, `SpoolTransfer`, `SpoolEntry.finish`, `spoolEvictions`,
  `SpoolGifFetcher`, `awaitPreparedGif`, `SPOOL_STALL_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/admission/`: `MediaAdmission`, `MediaAdmission.shared`,
  `MediaAdmission.demand`, `AdmissionTransfer`, `AdmissionRole`, `MEDIA_ADMISSION_TURNS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/`: `StreamingGifDecoder`, `KotlinGifDecoder`,
  `GifBlockWalker`, `GifFrameIndex`, `GifLimits`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/`: `VideoPlaybackInfrastructure.bind`,
  `VideoCacheDatabaseProvider`, `ViewerLoadControl`, `FeedPreviewPlayerPool.acquire`,
  `FeedPreviewPlayerPool.stopForViewer`, `ReusableVideoSlotPool`, `ViewerVideoPlayerPool`, `BoundedLockCache`,
  `PlaybackClaim`, `videoHttpClient`, `AbandoningHttpDataSource`, `VideoHostConnections`, `usesSharedCache`,
  `StreamMediaSourceFactory`, `viewerPlayback`, `feedPreviewPlayback`, `VideoTransfers`, `InFlightVideoHead`,
  `ProgressiveVideoHttp`, `IdleChunkSession`, `requiresLazyMediaResolution`, `VideoConnectionWarmer`,
  `FeedVideoLookahead`, `loadStreamedViewerGif`, `PixivUgoiraClient`, `withUgoiraAuthRetry`, `copyArchiveForOffline`,
  `checkUgoiraArchiveStructure`, `UgoiraZipIndex`, `viewerPageDecodeBounds`, `encodeUgoiraMp4`, `ViewerRegionImage`, `viewerSharpWindow`, `readViewerImageSize`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/`: `DiagnosticLogStore`, `DiagnosticReporter`,
  `NetworkUsage`, `MediaStart`, `MediaStartListener`, `MediaTimingLog`, `MediaTimingEvent`, `SniffingDataSource`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `TheoriaApplication.newImageLoader`, `IMAGE_DISK_CACHE_MAX_BYTES`

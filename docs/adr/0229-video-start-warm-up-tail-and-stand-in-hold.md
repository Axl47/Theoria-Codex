# 0229. Video opens on a warmed playback connection, a trailing movie box is prefetched, and a stand-in clip waits briefly for its full video

Status: Accepted

## Context

OkHttp reuses a pooled connection only for a request whose address matches, and the address includes the protocol list. Video plays through `videoHttpClient`, which is HTTP/1.1 only (ADR 0118), so connections opened by `AppHttpClients.warmRecentHosts`, images or sources (HTTP/2 capable) are never reused for video, and every Viewer open paid a fresh TCP and TLS handshake. The Viewer also stops feed previews when it opens (ADR 0117), which cancels their calls and drops their connections.

An MP4 that stores its `moov` box after `mdat` makes the extractor read the head, seek to the end for the box, then seek back. The neighbour prefetch cached only the head, so opening such a file still made the tail request on a cold connection.

A post whose listing carries a stand-in video (a preview clip, as KVS-style listings do: no `full` media, the clip in `media`, resolution required) plays that clip while the Viewer resolves the post, then rebinds the player on the full video when resolution returns: the old binding is recycled, a new one prepared, and it resumes at the clip's saved position. Each such open pays a player teardown and a second start.

## Decision

- `VideoPlaybackInfrastructure.warm` sends one `Range: bytes=0-0` GET for the stream's own address and headers through the same client the player uses, so the connection it leaves idle has the player's address and redirects, cookies, site authorization and the User-Agent apply as they would to playback. The body is read to its end when it is small (`WARM_UP_DRAIN_LIMIT_BYTES`), which returns the connection to the pool; a server that ignores the range and starts a large body gets its call cancelled instead. Warm-ups never run on a metered network, skip a stream whose first byte is already in the shared cache, run at most `MAX_WARM_UPS_IN_FLIGHT` at once and drop the rest, and warm an origin at most once per `WARM_UP_REPEAT_MS`, reserving the origin atomically so two callers never both warm it. The warm-up client shares playback's connection pool and configuration but has its own dispatcher, so a warm-up never holds a slot playback calls queue for. A body of unknown length (chunked) counts as small only when it ends within the limit. They run in the infrastructure's own scope, so a caller leaving never cancels one half-way, which would drop the connection it opened.
- Warm-ups are asked for in two places: a feed card's press (`LocalFeedCardPress`, fired by the card's click press interaction, which Compose emits only once the touch is not a scroll) through `ViewerOpenWarmup`, which warms the post's first page (`postMediaItems`, the page the Viewer opens on) when it is a video, at the user's video quality, and never a stand-in clip the Viewer will replace; a press starts no provider work, and the Viewer's neighbour prefetch for a remote stream it cannot prefetch (a manifest, or a stream outside the shared cache). A card becoming visible does not warm: a visible card autoplays, its own first request is the warm-up, and a second one would only open a parallel connection beside it.
- After the neighbour prefetch caches the head of a progressive file, `cachedTrailingMovieSpan` walks the cached top-level MP4 boxes (`mp4TrailingMovieStart`); when `mdat` ends before the file does and no `moov` came first, the span from the end of `mdat` to the end of the file is cached too when it is at most `MP4_TRAILING_MOVIE_MAX_BYTES`, through the same bounded-lock writer and headers. Opening the file then reads head and tail from the cache. A server that ignored the head's range (`RANGES_IGNORED_METADATA`) is never asked for the tail, and the tail goes through a client (`partialContentOnly`, playback's pool and interceptors with its own dispatcher) whose outermost interceptor refuses any final answer to a range request other than `206`, after the media-key retry has had its turn, so a server that answers the tail with the whole file fails before its body is read rather than downloading and discarding everything before the tail.
- `AbandoningHttpDataSource` keeps cancelling a half-read response (ADR 0118). With the tail cached, the extractor's seek to the movie box and back is answered by the cache and opens no connection; where it is not (feed cards, files beyond the cap) the half-read head is several megabytes, which a drain would time out on and drop anyway.
- A Viewer page whose post lists a stand-in video (`listsStandInVideo`) shows its loading preview, the poster the player would show anyway, for up to `STAND_IN_CLIP_HOLD_MS` (400 ms) before binding the player (`rememberStandInClipHold` in `ViewerMediaContent`). Navigation, the open animation and the Viewer's own resolution start at once; only which video binds waits. When resolution replaces the post within the hold, the post no longer lists a stand-in and the player binds once, on the full video. When resolution fails or takes longer, the clip starts as it does without the hold and the full video rebinds later, as before. A post with final media is never held, so the hold costs nothing elsewhere. It is decided from the post's media, never from source names.
- 400 ms is a guess, chosen to cover a fast provider round trip while bounding the wait a slow one adds before the clip starts. Typical demand-to-resolve time for stand-in-clip posts is unmeasured; tune the constant once 0a's `MEDIA_TIMING` telemetry reports it.
- `PostResolutionFlights` keeps sharing only requests in flight, as before; nothing is reused after a request ends. A short-lived cache of resolved posts, keyed by post and the login it was resolved under, was built and dropped. No key the app can read names the account a result came from. Built-in source requests carry the WebView cookie jar for every built-in host with a clearance agent (`SiteCookieBridge.keepsCookies`), and those cookies change inside the WebView, where the app cannot observe them; Custom Site adapters capture their keys when built and are rebuilt asynchronously after a change. A cache would serve one login's result to another or after logout. Without it, a press cannot pre-resolve a post, so a press only warms connections.
- The warm-up and tail prefetch apply to every HTTP video, Custom Sites and extensions included. Series episodes resolve through `SeriesReader`, never `PostResolutionFlights`, and keep their own progressive resolution.

## Consequences

A press pays one small request per origin per half minute. A stand-in clip whose resolution takes longer than the hold starts 400 ms later than before and still rebinds once (the residual restart); one that resolves within it starts on the full video with a single binding. Sharing the warmed connection depends on the warm-up and playback clients keeping the same address; giving the video client a different protocol list, proxy or socket factory from `warm`'s client would quietly bring back cold opens. Raising `MP4_TRAILING_MOVIE_MAX_BYTES` spends more data on neighbours that are never shown.

The host tests' `mp4-fixture/trailing-moov.mov` is a 30 s 440 Hz sine as 8 kHz mono 16-bit PCM in a QuickTime file, written by ffmpeg without faststart so its 649-byte `moov` follows a 480 KB `mdat`, long enough that the extractor seeks rather than reads through. `StreamFixtureServer`'s `keepAlive` serves several requests per connection and counts connections, and `acceptDelayMs` charges each new connection a handshake-like delay before its first response (ADR 0109).

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoConnectionWarmer.kt`: `VideoConnectionWarmer`, `MAX_WARM_UPS_IN_FLIGHT`, `WARM_UP_REPEAT_MS`, `WARM_UP_DRAIN_LIMIT_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `warm`, `prefetch`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoHttpDataSource.kt`: `partialContentOnly`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/Mp4TrailingMovie.kt`: `mp4TrailingMovieStart`, `cachedTrailingMovieSpan`, `MP4_TRAILING_MOVIE_MAX_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerOpenWarmup.kt`: `ViewerOpenWarmup`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/LazyMediaResolution.kt`: `listsStandInVideo`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedCardPress.kt`: `LocalFeedCardPress`, `rememberFeedCardPresses`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaContent.kt`: `rememberStandInClipHold`, `STAND_IN_CLIP_HOLD_MS`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPlatformPrefetcher.kt`: `prefetchViewerVideoMedia`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaAppLocals.kt`: `rememberFeedCardPress`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `playback reuses the connection its warm-up opened, which a client offering other protocols cannot warm (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `a metered network never warms a connection (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `prefetch also caches the movie box a file keeps after its media, so opening it never asks for the tail (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `a tail the server answers with the whole file is refused before its body is read (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `a tail range is judged on the answer after the site key retry, not the refusal before it (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `two warm-ups of one origin in the same millisecond open one connection (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `the box walk finds a movie box only after the media data, reading sizes in both widths and refusing impossible ones (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerOpenWarmupTest.kt`: `a press never warms a stand-in clip the Viewer will replace, and warms a final video at the user's quality (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerOpenWarmupTest.kt`: `a press warms only a video the Viewer opens on, never one later in a gallery (ADR 0229)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/StandInClipHoldTest.kt`: `a stand-in clip waits for its full video up to the hold, then starts as before (ADR 0229)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/StandInClipHoldTest.kt`: `a resolution inside the hold releases it at once (ADR 0229)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/StandInClipHoldTest.kt`: `a final video is never held (ADR 0229)`
- Left to prose: that a press warms before the Viewer's first request and that a visible card's warm-up would only duplicate its own connection are timing on a real network, measured in the 0c host harness rather than held by a test; that no cache key can name the account is the reason no cache exists.

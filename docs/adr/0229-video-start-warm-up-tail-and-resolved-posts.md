# 0229. Video opens on a warmed playback connection, a trailing movie box is prefetched, and resolved posts are reused briefly per credential scope

Status: Accepted

## Context

OkHttp reuses a pooled connection only for a request whose address matches, and the address includes the protocol list. Video plays through `videoHttpClient`, which is HTTP/1.1 only (ADR 0118), so connections opened by `AppHttpClients.warmRecentHosts`, images or sources (HTTP/2 capable) are never reused for video, and every Viewer open paid a fresh TCP and TLS handshake. The Viewer also stops feed previews when it opens (ADR 0117), which cancels their calls and drops their connections.

An MP4 that stores its `moov` box after `mdat` makes the extractor read the head, seek to the end for the box, then seek back. The neighbour prefetch cached only the head, so opening such a file still made the tail request on a cold connection.

A post whose listing carries a stand-in video (a preview clip, as KVS-style listings do) plays that clip while the Viewer resolves the post, then rebinds the player on the full video when resolution returns: the old binding is recycled, a new one prepared, and it resumes at the clip's saved position. `PostResolutionFlights` only shared requests already in flight, so nothing resolved before the open (a press, the feed, an earlier visit) could be used by it.

## Decision

- `VideoPlaybackInfrastructure.warm` sends one `Range: bytes=0-0` GET for the stream's own address and headers through the same client the player uses, so the connection it leaves idle has the player's address and redirects, cookies, site authorization and the User-Agent apply as they would to playback. The body is read to its end when it is small (`WARM_UP_DRAIN_LIMIT_BYTES`), which returns the connection to the pool; a server that ignores the range and starts a large body gets its call cancelled instead. Warm-ups never run on a metered network, skip a stream whose first byte is already in the shared cache, run at most `MAX_WARM_UPS_IN_FLIGHT` at once and drop the rest, and warm an origin at most once per `WARM_UP_REPEAT_MS`, reserving the origin atomically so two callers never both warm it. A body of unknown length (chunked) counts as small only when it ends within the limit. They run in the infrastructure's own scope, so a caller leaving never cancels one half-way, which would drop the connection it opened.
- Warm-ups are asked for in two places: a feed card's press (`LocalFeedCardPress`, fired by the card's click press interaction, which Compose emits only once the touch is not a scroll) through `ViewerOpenWarmup`, which warms the video the Viewer will play at the user's video quality: the resolved post's when one is known or arrives, never a stand-in clip the Viewer will replace, and the Viewer's neighbour prefetch for a remote stream it cannot prefetch (a manifest, or a stream outside the shared cache). A card becoming visible does not warm: a visible card autoplays, its own first request is the warm-up, and a second one would only open a parallel connection beside it.
- After the neighbour prefetch caches the head of a progressive file, `cachedTrailingMovieSpan` walks the cached top-level MP4 boxes (`mp4TrailingMovieStart`); when `mdat` ends before the file does and no `moov` came first, the span from the end of `mdat` to the end of the file is cached too when it is at most `MP4_TRAILING_MOVIE_MAX_BYTES`, through the same bounded-lock writer and headers. Opening the file then reads head and tail from the cache.
- `AbandoningHttpDataSource` keeps cancelling a half-read response (ADR 0118). With the tail cached, the extractor's seek to the movie box and back is answered by the cache and opens no connection; where it is not (feed cards, files beyond the cap) the half-read head is several megabytes, which a drain would time out on and drop anyway.
- `PostResolutionFlights` keeps a resolved post for `RESOLVED_TTL_MS`, at most `RESOLVED_CAPACITY` posts, keyed by post and served only while the credential scope computed when it was stored still matches. `resolvedPostCredentialScope` hashes the credential store's write revision, which every source login, logout, token refresh and saved-site key moves, with the cookies of the post's saved site; a source that keeps credentials the app cannot see (an extension source that is not a saved site) gets no scope and is never cached. Built-in sources' clearance cookies are not identity and stay out of the scope. The scope is sampled before a request and requests under different scopes never share a flight or a resolution started ahead; a result is stored only when the scope sampled after its request still matches and no `forget` ran meanwhile, so a login, logout or failed open during the request keeps it out. `ViewerRouteWorkflow.recoverMedia` forgets the post before recovering, so a failed open never reuses the result that failed. Only finished resolutions are stored; nothing progressive passes through.
- `ViewerOpenWarmup` starts the resolution a press implies (`requiresLazyMediaResolution`) with `resolveAhead`. When the selected post lists a stand-in video (`listsStandInVideo`: no full media, a remote video in `media`, resolution required), `ViewerRouteWorkflow.preparePostsForLaunch` starts that resolution itself, joining a press's if one is running, since a quick tap can deliver its press only with the click, and waits for it up to `VIEWER_LAUNCH_RESOLUTION_JOIN_MS`. When the full post is known by then, the session opens on it and its video binds once; otherwise the open goes ahead on the listing as before and the resolution keeps running into the cache. Any other post uses a cached resolution only and never waits, so booru and gallery opens are not delayed.
- These decide from the post's media and the credentials the app holds, never from source names: the warm-up and tail prefetch apply to every HTTP video, Custom Sites and extensions included, and the resolved cache to every source resolving through `PostResolutionFlights`. Series episodes resolve through `SeriesReader`, not `PostResolutionFlights`, so progressive episode resolution is never cached here.

## Consequences

A press pays one small request per origin per half minute and, for a post needing resolution, the resolution the open would make anyway. An open that resolves slower than the join still shows the listing's clip first and rebinds once. Sharing the warmed connection depends on the warm-up and playback clients keeping the same address; giving the video client a different protocol list, proxy or socket factory from `warm`'s client would quietly bring back cold opens. Raising `MP4_TRAILING_MOVIE_MAX_BYTES` spends more data on neighbours that are never shown.

The host tests' `mp4-fixture/trailing-moov.mov` is a 30 s 440 Hz sine as 8 kHz mono 16-bit PCM in a QuickTime file, written by ffmpeg without faststart so its 649-byte `moov` follows a 480 KB `mdat`, long enough that the extractor seeks rather than reads through. `StreamFixtureServer`'s `keepAlive` serves several requests per connection and counts connections, and `acceptDelayMs` charges each new connection a handshake-like delay before its first response (ADR 0109).

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoConnectionWarmer.kt`: `VideoConnectionWarmer`, `MAX_WARM_UPS_IN_FLIGHT`, `WARM_UP_REPEAT_MS`, `WARM_UP_DRAIN_LIMIT_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `warm`, `prefetch`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/Mp4TrailingMovie.kt`: `mp4TrailingMovieStart`, `cachedTrailingMovieSpan`, `MP4_TRAILING_MOVIE_MAX_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerOpenWarmup.kt`: `ViewerOpenWarmup`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/PostResolutionFlights.kt`: `PostResolutionFlights`, `resolvedPostCredentialScope`, `RESOLVED_TTL_MS`, `RESOLVED_CAPACITY`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedCardPress.kt`: `LocalFeedCardPress`, `rememberFeedCardPresses`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPlatformPrefetcher.kt`: `prefetchViewerVideoMedia`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/sourceauth/VersionedSourceCredentialsStore.kt`: `revision`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRouteWorkflow.kt`: `preparePostsForLaunch`, `joinKnownResolution`, `recoverMedia`, `VIEWER_LAUNCH_RESOLUTION_JOIN_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/LazyMediaResolution.kt`: `listsStandInVideo`
- `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`: `keepsOwnCredentials`, `savedSite`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `playback reuses the connection its warm-up opened, which a client offering other protocols cannot warm (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `a metered network never warms a connection (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `prefetch also caches the movie box a file keeps after its media, so opening it never asks for the tail (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `the box walk finds a movie box only after the media data, reading sizes in both widths and refusing impossible ones (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/PostResolutionFlightsTest.kt`: `a resolved post is reused within its time, never across credential scopes, and is forgotten on request (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/PostResolutionFlightsTest.kt`: `a sign-out or a failed open during a resolution keeps its result out of the cache (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/PostResolutionFlightsTest.kt`: `callers under different credential scopes never share a resolution (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/PostResolutionFlightsTest.kt`: `the credential scope follows the site's cookies and leaves out a source that keeps its own credentials (ADR 0229)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/source/PostResolutionFlightsTest.kt`: `a resolution started ahead is joined by a later open for a bounded time and starts nothing itself (ADR 0229)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/sourceauth/VersionedSourceCredentialsStoreTest.kt`: `every credential write moves the revision and a no-op write does not (ADR 0229)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerProviderWorkTest.kt`: `a stand-in clip opens on the full video when it resolves in time, joins a press, and a failed open forgets it (ADR 0229)`
- Left to prose: that a press warms before the Viewer's first request and that a visible card's warm-up would only duplicate its own connection are timing on a real network, measured in the 0c host harness rather than held by a test.

# 0262. A video start that no extractor could read records what the response was

Status: Accepted

## Context

The release export showed two feed videos failing with `failure=PARSE loaded=16078`: a complete 2xx response that none of Media3's extractors recognised, twice, with the same size. The export could not say what the bytes were, so nobody could tell an HTML verification page from a GIF behind a `.mp4` address. The same error had come in bursts before. ADR 0227 keeps the Media timing section free of anything that identifies what was watched, so a status line cannot simply be copied into it.

## Decision

- A start that fails with a parse error (`MediaFailure.PARSE`) or an I/O error (`MediaFailure.IO`, which is how a response cut short reads) adds three values to its timing record: the HTTP status, the response's media type as `MediaResponseType` (video, octet stream, HTML, JSON, text, image, archive, other) and what its first bytes looked like as `MediaBodyKind` (HTML, XML, JSON, text, GIF, JPEG, PNG, WebP, ZIP, video, empty, unknown). They are an `Int` and two enums, so ADR 0227's rule that an event holds only numbers, booleans and enums still holds. Nothing else about the response is kept in a release build.
- The same failure writes one Failure log entry (area `playback`) with the source key, the surface, the start path, the status, the media type as text (media type only, no parameters, and only when it matches the shape of one) and the body kind. The source key is the one the log already prints for failed images; it reaches the player through `noteMediaSource`, which the feed calls after it acquires a player and the Viewer calls with its demand. It is reset when a player takes a new playlist, so a pooled player never reports an earlier post's source. Source keys stay out of the timing record, as ADR 0227 requires.
- The status and media type come from the HTTP data source: `AbandoningHttpDataSource` exposes them through `MediaTransport`, and the listener reads them when a network transfer that starts at byte 0 begins. A response served from the shared cache has neither, so its record shows no status and its start path says `CACHE` or `PREFETCH`.
- The first bytes come from `SniffingDataSource`, a wrapper around the data source a player's item uses (cache and network alike, so the kind is known for cached bytes too). On each open at position 0 it copies the first 32 bytes it reads into a buffer made for that open, classifies them once, reports the kind and drops the buffer. After those 32 bytes a read costs one null check; the prefix is never kept and a start that succeeds records nothing. Reads that start past byte 0 are not sniffed.
- Nothing routes a bad response into the browser verification flow. That flow rests on a host's challenge outage and the request that was refused, and a media request answered with HTML from a content host cannot yet be tied to either. The export now says which case it was; what to do for each kind is the backlog issue filed with this change.

## Consequences

The next export answers "what was the response" without a debugger, for the feed and the Viewer, every source. A cached bad response is visible as such, which also shows when a poisoned cache entry makes a retry fail again. The sniffer decides from a prefix, so a page that begins with something unusual reads as `UNKNOWN` or `TEXT`; the body-kind list can grow without touching the record format's meaning. `MediaStartListener` and `bind` now know about `SniffingDataSource`; a start without a listener (queued episodes, prefetch, frame samples) is not sniffed.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaResponse.kt`: `MediaResponse`, `MediaResponseType`, `MediaBodyKind`, `SniffingDataSource`, `bodyKindOf`, `mediaTypeOf`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `MediaTransport.responseStatus`, `MediaStartListener.reportUnreadable`, `noteMediaSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStart.kt`: `MediaStart.responseHeadSeen`, `MediaStart.responseBodySeen`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaTiming.kt`: `MediaTimingEvent.responseStatus`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoHttpDataSource.kt`: `AbandoningHttpDataSource.responseStatus`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `VideoPlaybackInfrastructure.bind`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `rememberFeedPreviewPlayerState`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayer.kt`: `ViewerVideoTiming`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/RejectedVideoResponseTest.kt`: `an HTML page served as a video says so in the record and the failure log, without its address (ADR 0262)`, `a GIF behind a video address and a cut-short movie are told apart from a page (ADR 0262)`, `the cache serves the same bytes again and the record says it came from the cache (ADR 0262)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaResponseTest.kt`: `the first bytes decide what a response body was (ADR 0262)`, `a content type is kept as its media type only, and only when it looks like one (ADR 0262)`, `the sniffer reports once per open from the first bytes and stays out of the way afterwards (ADR 0262)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaTimingTest.kt`: `a media timing event has no field that can hold a source, post, address or file name (ADR 0227)`

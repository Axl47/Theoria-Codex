# 0273. Check progressive video bytes before sharing them

Status: Accepted

## Context

The feed can start one file in memory, serve it from disk, fill gaps during playback or read ahead. All these paths can write the same cache entry. A range of the right length can start at the wrong byte. Media3 1.11.1 also treats a short upstream read as the end of the file and saves that position. A host can legitimately limit each response to fewer bytes than requested.

## Decision

This amends [0269](0269-cold-start-first-screen-video-prefetch-and-head-adoption.md) on head adoption and [0270](0270-feed-video-connection-reuse-and-idle-chunk-completion.md) on short responses and idle completion. The request size policy in [0272](0272-feed-video-refill-and-range-growth.md) stands.

- Use the same progressive HTTP reader for early heads, playback, idle completion and look-ahead, including trailing movie data. Preserve site headers and the shared client. Request identity encoding and ICY metadata consistently. This applies to every source, including Custom Sites.
- Require a single 206 interval starting at the requested offset and within the request and any stated total. Check framing and bytes delivered. Stop an idle drain at that response boundary. The foreground reader alone asks for another interval when needed. It continues until the requested bytes are filled or the host declares the file end, including a 416 at exactly that position.
- Reject a misplaced range. Playback can retry once without a Range header and skip the prefix of a whole-file response. A 200 always starts at zero. Only a declared file size can update cache length, including Content-Length on a complete 200. Suppress Media3's independent length inference at the cache boundary.
- A partial speculative response needs a strong ETag. A weak tag, date or matching size cannot establish byte identity. Without a strong tag, leave that work to foreground playback. A complete response that fits the budget needs no join. Ordinary untagged playback can still make range requests, so undetectable changes at an unversioned URL remain possible.
- Keep the strong tag with the cache entry and send If-Range on continuations, including those inside a single Media3 open. Check the returned tag and total before delivering bytes. A change invalidates the old spans after the writer closes. Signal a non-retryable input error so Media3 cannot resume the old extractor at the same position. An active feed player starts over once for the item.

## Consequences

A capped host needs more requests. A host ignoring or misplacing ranges can resend the prefix. Unversioned hosts can lose speculative work. A file change can restart a visible video. Complete cache hits do not contact the host to check freshness. Stream manifests and local files keep their existing readers.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttp.kt`: `ProgressiveVideoHttp`, `videoRange`, `VideoChangedException`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `RangeRecordingDataSource`, `DeclaredLengthCache`, `VersionedVideoSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `InFlightVideoHead`, `AdoptingHttpDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/IdleCompletingHttpDataSource.kt`: `IdleChunkSession`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FeedPreviewPlayerPool`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `a complete 200 head needs no second request and sends the same headers as playback and lookahead (ADR 0273)`, `unversioned partial heads are left for foreground playback (ADR 0273)`, `a changed validator discards the old cached prefix and the next load starts at zero (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttpTest.kt`: `partial ranges must agree with the request and framing (ADR 0273)`, `weak or missing validators cannot authorize reuse of a prefix (ADR 0273)`, `a chunked body must deliver exactly its declared interval (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoConnectionReuseTest.kt`: `a capped host fills each feed range without truncating the cache (ADR 0273)`
- Left to prose: Run `scripts/media_bench_device.py run --scenarios feedHttpResponses --label http --rate-mbps 64 --ttfb-ms 150` on hardware. Check all six cards after a loop and compare the cached files with the expected clips on capped, range-ignoring, shifted and changing hosts.

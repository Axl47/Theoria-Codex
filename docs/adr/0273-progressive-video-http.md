# 0273. Check progressive video bytes before sharing them

Status: Accepted

## Context

The feed can start one file in memory, serve it from disk, fill gaps during playback or read ahead. All these paths can write the same cache entry. A range of the right length can start at the wrong byte. Media3 1.11.1 also treats a short upstream read as the end of the file and saves that position. A host can legitimately limit each response to fewer bytes than requested.

## Decision

This amends [0269](0269-cold-start-first-screen-video-prefetch-and-head-adoption.md) on head adoption and [0270](0270-feed-video-connection-reuse-and-idle-chunk-completion.md) on short responses and idle completion. The request size policy in [0272](0272-feed-video-refill-and-range-growth.md) stands.

- Use the same progressive HTTP reader for early heads, playback, idle completion and look-ahead, including trailing movie data. Preserve site headers and the shared client. Request identity encoding and ICY metadata consistently. This applies to every source, including Custom Sites.
- Require a single 206 interval starting at the requested offset and within the request and any stated total. Check framing and bytes delivered. Stop an idle drain at that response boundary. The foreground reader alone asks for another interval when needed. It continues until the requested bytes are filled or the host declares the file end, including a 416 at exactly that position.
- Reject a misplaced range. Playback can try a fresh GET without a range. Once a host has returned a whole file, subsequent cache gaps skip the range request but still check any stable validator. On an uncached seek where a server ignores or misplaces ranges, fill the cache from the start so later Viewer seeks can read locally. If framing still fails validation, use the uncached Media3 reader. Accept the nonstandard encoding label `none` as identity. Chunked framing takes precedence over Content-Length.
- A 200 always starts at zero. Use the stated size, or the actual byte count at the clean end of a chunked 200. A bounded prefix cannot establish that end. A 416 after a partial response with no total can end the read without assigning a file size. Block Media3's independent length inference at the cache boundary.
- Speculation and foreground playback share the same version policy. Prefer a strong ETag. Otherwise use Last-Modified if the server's Date is at least a minute later, using the download rule from [0233](0233-media-spool.md). If neither is available, allow reuse with a consistent stated total. A partial speculative response with neither a validator nor a total is unusable. Discarding every untagged prefix wastes the connection and forces a second request even for files that still match the cached size.
- Store the validator with the cache entry and send If-Range on continuations. A missing or changed validator, or an incompatible size, invalidates the old spans. Close the writer before invalidating. Explicitly clear the size, validator and redirect because a second lock can keep metadata alive. Mark this entry for whole responses. The fresh load skips adoption, bounded ranges and unstable validators. This also avoids splicing a real replacement of equal length.
- If the extractor has consumed bytes, it must start over. Stop Media3 retries at the old position. The feed, Viewer and scrub preview prepare the item from zero. A parser error here would misidentify the change as an unsupported container.

## Consequences

A capped host needs more requests. A server without reliable ranges can make the first seek wait for a whole file. Files exceeding the cache budget can be evicted. A version change can briefly interrupt playback. Length alone cannot detect same-size replacements on unversioned hosts. Complete cache hits do not check freshness. Stream manifests and local files keep their existing readers.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttp.kt`: `ProgressiveVideoHttp`, `videoRange`, `VideoChangedException`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `RangeRecordingDataSource`, `DeclaredLengthCache`, `VersionedVideoSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `InFlightVideoHead`, `AdoptingHttpDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/IdleCompletingHttpDataSource.kt`: `IdleChunkSession`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FeedPreviewPlayerPool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/HttpValidator.kt`: `strongValidator`, `strongETag`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoMediaSources.kt`: `ProgressiveLoadPolicy`, `restartChangedVideo`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `a complete 200 head needs no second request and sends the same headers as playback and lookahead (ADR 0273)`, `unversioned heads are reused when the total stays the same (ADR 0273)`, `a changed validator discards the old cached prefix and the next load starts at zero (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttpTest.kt`: `partial ranges must agree with the request and framing (ADR 0273)`, `a partial head with neither a validator nor a total cannot be reused (ADR 0273)`, `a sufficiently old modification date validates an otherwise untagged range (ADR 0273)`, `none encoding denotes unencoded video (ADR 0273)`, `a chunked body must deliver exactly its declared interval (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoConnectionReuseTest.kt`: `a capped host fills each feed range without truncating the cache (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoFallbackTest.kt`: `different edge tags restart with one full response despite a held cache lock (ADR 0273)`, `a disappearing tag restarts without joining the unverified suffix (ADR 0273)`, `a terminal 416 without a usable size stops unknown totals without inventing a length (ADR 0273)`, `a clean chunked 200 overrides an extraneous length and completes the cache (ADR 0273)`, `untrusted whole responses play through the uncached reader (ADR 0273)`, `after a shifted range the next cache gap asks for a whole file directly (ADR 0273)`, `a misplaced Viewer seek fills the cache once for later seeks (ADR 0273)`
- Left to prose: Run `scripts/media_bench_device.py run --scenarios feedHttpResponses --label http --rate-mbps 64 --ttfb-ms 150`. Check all six cards and complete cache copies on all eight hosts. Compare cold start, feed switch and prefetched entry with `--extra mediaBenchLargeClips=true` and `--variant-extra NAME=mediaBenchETag=false`. Use `--extra feedEnterDwellMs=2000` to include prefetch misses.

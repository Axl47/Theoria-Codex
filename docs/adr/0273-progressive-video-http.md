# 0273. Check progressive video bytes before sharing them

Status: Accepted

## Context

The feed can start one file in memory, serve it from disk, fill gaps during playback or read ahead. All these paths can write the same cache entry. A range of the right length can start at the wrong byte. Media3 1.11.1 also treats a short upstream read as the end of the file and saves that position. A host can legitimately limit each response to fewer bytes than requested.

## Decision

This amends [0269](0269-cold-start-first-screen-video-prefetch-and-head-adoption.md) on head adoption and [0270](0270-feed-video-connection-reuse-and-idle-chunk-completion.md) on short responses and idle completion. The request size policy in [0272](0272-feed-video-refill-and-range-growth.md) stands.

- Use the same progressive HTTP reader for early heads, playback, idle completion and look-ahead, including trailing movie data. Preserve site headers and the shared client. Request identity encoding and ICY metadata consistently. This applies to every source, including Custom Sites.
- Require a single 206 interval starting at the requested offset and within the request and any stated total. Check framing and bytes delivered. Stop an idle drain at that response boundary. The foreground reader alone asks for another interval when needed. It continues until the requested bytes are filled or the host declares the file end, including a 416 at exactly that position.
- A 200 starts at zero. When a server ignores a range, read that response directly. If a 206 starts at the wrong byte, reject it and retry once without a range. In either case skip just the prefix before the requested position and deliver the next bytes immediately. Do not fill the file to satisfy a seek. Remember an ignored range to avoid repeating it on the next gap. A normal whole-file GET says nothing about range support.
- An interrupted loader stops waiting for its answer at once. Media3 interrupts the current load to seek and starts the next only when that load has ended, so a blocking OkHttp `execute`, which ignores the interrupt, cost a seek the whole remaining wait. The call is cancelled and a late response closed. On an API 36 emulator with 800 ms to headers, a seek made 60 ms after another took about 1,690 ms to play when blocked, against 970 ms in 2.3.0.
- Accept `Content-Encoding: none` as identity and give chunked framing precedence over Content-Length. A 200 with untrusted framing can fall back at open to Media3's ordinary reader outside the cache. Record a complete 200's declared length or the byte count at a clean chunked end. A bounded prefix or an unsized 416 cannot establish a file size. A specific request for the trailing MP4 index still requires the interval to be at the end of the document, as in [0229](0229-video-start-warm-up-tail-and-stand-in-hold.md).
- Use each response's own total to identify its end. The shared cache retains the largest stated size. Media3's `SimpleCache.commitFile` rejects a write extending beyond the stored size, so shrinking it could break an outstanding writer. An earlier, larger size can leave a shorter file looking incomplete. A size difference never triggers invalidation, a seek or a player restart.

## Accepted risk and evidence

We accept that one cache key can join ranges from different versions of a file (audit finding 15). The cache identifies a progressive video by URL and source headers, as in previous releases. Use a speculative prefix on the same terms as a foreground response. Neither path checks validators or tries to detect replacements. If a site changes a file in place, the combined bytes may no longer decode. Swapping in a different MP4 after the first response reproduced this on hardware. The old sample table did not describe the replacement data. The feed detached the failed players without restarting them.

We tried comparing tags during playback. Invalidation could race a writer committing older bytes. Restarting lost the playback position, and repeated changes could cause repeated restarts. Forcing a whole-file cache fill also made a seek wait for the entire transfer. These costs outweighed the protection from changes at a stable URL.

On 2026-12-12 we requested byte zero twice on one public URL per reachable source. Danbooru, AIBooru, Iwara, Hitomi, Paheal, Rule34Gen and the Sakugabooru Custom Site returned matching strong ETags. The Rule34Video preview returned no ETag. All eight had usable Last-Modified dates. Gelbooru and Rule34.xxx required credentials. The public Safebooru sample yielded no eligible URL. This small survey cannot establish long-term stability.

## Consequences

A capped host needs more requests. On a host that cannot serve a correct range, another uncached seek may transfer the prefix again. Manifests, local files and download validation keep their existing behavior.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttp.kt`: `ProgressiveVideoHttp`, `videoRange`, `OpenFallbackDataSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `RangeRecordingDataSource`, `DeclaredLengthCache`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `InFlightVideoHead`, `AdoptingHttpDataSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/IdleCompletingHttpDataSource.kt`: `IdleChunkSession`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStartPathTest.kt`: `a seek leaves a request the host has not answered at once, in the feed and the Viewer (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `a complete 200 head needs no second request and sends the same headers as playback and lookahead (ADR 0273)`, `partial heads are reused without a validator (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ProgressiveVideoHttpTest.kt`: `partial ranges must agree with the request and framing (ADR 0273)`, `none encoding denotes unencoded video (ADR 0273)`, `a chunked body must deliver exactly its declared interval (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoConnectionReuseTest.kt`: `a capped host fills each feed range without truncating the cache (ADR 0273)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoFallbackTest.kt`: `capped responses use their own end even when the stated total changes (ADR 0273)`, `a terminal 416 without a usable size stops unknown totals without inventing a length (ADR 0273)`, `a clean chunked 200 overrides an extraneous length and completes the cache (ADR 0273)`, `untrusted whole responses play through the uncached reader (ADR 0273)`, `after a shifted range the next cache gap asks for a whole file directly (ADR 0273)`, `a shifted Viewer seek reads only through the requested byte of the whole response (ADR 0273)`
- Left to prose: Run `scripts/media_bench_device.py run --scenarios feedHttpResponses viewerHttpSeek --label http --rate-mbps 64 --ttfb-ms 150`. Require six playing cards and matching cache copies on capped, ignored, shifted, untagged and none-encoded hosts. Rotating or missing tags must keep playing. For an incompatible replacement count each terminal error separately and require the player to detach and stay idle. Compare seek-to-playing times on ignored and shifted ranges. Compare cold, switch and prefetched starts with `--extra mediaBenchLargeClips=true` and `--variant-extra NAME=mediaBenchETag=false`. Use `--extra feedEnterDwellMs=2000` to include misses.

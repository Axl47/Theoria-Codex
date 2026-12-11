# 0264. Pooled feed players keep and reuse their decoder across rebinds

Status: Accepted

## Context

`FeedPreviewPlayerPool.acquire` called `stop()` and `clearMediaItems()` whenever it rebound a recycled player to another video. In Media3 1.11.1, `ExoPlayer.stop()` calls `ExoPlayerImplInternal.resetInternal(resetRenderers = true)` (when `foregroundMode` is false), which calls `MediaCodecRenderer.onReset()` and releases the hardware `MediaCodec`. Rebinding a warm recycled player therefore destroyed its running hardware decoder (`flush` + release, ~10-15 ms) and forced the next video to allocate, configure and start a brand-new hardware decoder (`MediaCodec::Init`, `configure`, `start`, 34-71 ms on the owner's Samsung S24+), even when the incoming stream used the same codec family and fit within the decoder's adaptive bounds.

## Decision

- When `FeedPreviewPlayerPool.acquire` rebinds a slot whose player has no error (`playerError == null`) and is still prepared (`playbackState != Player.STATE_IDLE`), it replaces the stream directly with `player.setMediaSource(mediaSource, true)` without calling `stop()` or `clearMediaItems()`. In Media3 1.11.1, replacing the playlist item on a prepared player runs `disableRenderers()` (`MediaCodecRenderer.onDisabled()`, which flushes and retains the codec) instead of `reset()` (`releaseCodec()`), resets the position to 0, releases the previous `MediaSource` (and its cache lock), synchronously delivers `onMediaItemTransition(PLAYLIST_CHANGED)` so `MediaStartListener` closes the previous record and opens a fresh one before `acquire` returns, and lets `MediaCodecVideoRenderer.canReuseCodec` reuse the hardware decoder across compatible streams while falling back to recreation automatically when codec MIME type, rotation, color info or max resolution differ.
- Because a warm slot is already prepared and already holds its decoder (bounded at rest by `FEED_PREVIEW_MAX_WARM_IDLE_PLAYERS = 2`), `setMediaSource` begins loading immediately without waiting on the paced prepare queue; freshly created, cooled, or Viewer-stopped (`STATE_IDLE`) players still route through `startPrepare(slotLease, paced)` so fling protection ([0262](0262-feed-players-start-at-once-when-the-feed-stands-still.md)) is unchanged.
- An errored player (`playerError != null`) still calls `stop()` and `clearMediaItems()` before binding the replacement so a failed decoder is torn down cleanly, and `coolingRunnable` and `stopForViewer()` keep calling `stop()` so idle decoders past the warm bound and feed decoders behind an open Viewer are still released ([0117](0117-video-cache-bounded-locks.md), [0119](0119-video-player-tuning.md)).
- The decision lives in `FeedPreviewPlayerPool`, so it applies equally to every video source, Custom Sites included.

## Consequences

On the owner's Samsung S24+ (Android 17, 64 Mbps loopback, 150 ms connect, 100 ms TTFB, 5 alternating runs per variant of `feedScroll`), entering cards whose head was prefetched dropped from 265 ms to 158 ms median active-to-first-frame (and `feed_scroll_ttff_ms` from 606 ms to 501 ms), and returning to scrolled-past cards dropped from 609 ms to 512 ms across all 5 runs. Perfetto traces confirmed zero `createCodec`, `configureCodec` or `startCodec` calls on the rebound players.

Two tradeoffs remain: compatible resolution reuse relies on `MediaCodecVideoRenderer`'s default per-stream `codecMaxValues` (a larger video after a smaller one recreates the decoder as before), and the pool only gains from warm reuse when a recycled slot is available before the next card acquires.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FeedPreviewPlayerPool.acquire`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/MediaBufferingBenchmarkTest.kt`: `feedScroll`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/FeedPrefetchedEnterBenchmarkTest.kt`: `feedPrefetchedEnter`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedPreviewPrepareTest.kt`: `rebinding a warm recycled feed player keeps it out of IDLE and records a new media start (ADR 0264)`, `rebinding a stopped feed player still paces its prepare while moving (ADR 0264)`, `rebinding an errored feed player stops and clears it before preparing the replacement (ADR 0264)`
- Left to prose: actual hardware decoder reuse (`MediaCodec.flush` without `createCodec`) and latency reduction depend on Android's hardware `MediaCodec` and are verified on the phone via Perfetto traces and `scripts/media_bench_device.py`.

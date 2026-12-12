# 0272. Keep feed videos buffered through repeated range requests

Status: Accepted

## Context

[0270](0270-feed-video-connection-reuse-and-idle-chunk-completion.md) shortened feed downloads so a paused player could finish a response and return its HTTP/1.1 connection to the pool. It also let the byte target override playback time. At 16 Mbps, 1 MiB represents about 0.52 seconds of video. Media3 could start too early and later stop loading with too little to resume. After four seconds stuck buffering without loading, Media3 dropped the player to idle.

Even when a player kept loading, a 512 KiB response followed by another 150 ms wait delivered only about 7.4 Mbps on a 10 Mbps connection. A larger playback buffer alone cannot sustain an 8 Mbps clip at that rate.

## Decision

This amends the feed time, continuation size and idle drain limits in [0270](0270-feed-video-connection-reuse-and-idle-chunk-completion.md).

- Give time priority for both local and network playback. Media3 uses the startup threshold before first play and the rebuffer threshold after an underrun. Use the latter as the minimum buffer too. Keep loading whenever Media3 says playback cannot start, including on a paused card preparing to resume. This last check matters because Media3 1.11.1 can decline to load under heap pressure even with time priority enabled. Once ready, paused cards coast and playing cards use the normal load decision with the same 1 MiB target.
- Limit a feed cache miss to its byte offset clamped between the initial and maximum sizes. Sequential reads request 1, 1, 2, then at most 4 MiB at a time. Cache hits and seeks need no history. Keep the extractor's independent 512 KiB progress check. Other bounded readers pass equal bounds and keep fixed ranges. A server ignoring ranges still uses the existing fallback.
- Keep completing only eligible idle responses on unmetered links. Match the maximum drain to the largest request. One drain can fetch at most the unread portion of that response, hold at most 4 MiB of packed payload and use one 16 KiB scratch array while reading. Six such drains can hold 24 MiB plus 96 KiB of scratch. A recycled player keeps its drain until the pool stops it, so more than six can be held at once. This is a per-response limit. There is no global player cap, and the player allocator, adopted heads, codecs and transport have separate costs.

The time rule applies to every feed source, including Custom Sites. Range growth applies to progressive playback through the shared bounded cache. Viewer, prefetch and segmented stream request sizing are unchanged.

## Consequences

A dense clip can use more than 1 MiB of player memory and wait longer before motion starts. A file whose audio trails its video by a long stretch buffers video past the byte target until the trailing track reaches the playback threshold, so its player memory follows the file's layout. A longer range can transfer more unplayed data on a fast scroll. Measure both with synthetic clips on hardware. The opt-in `feedBitrateSweep` in `scripts/media_bench_device.py` measures post-first-frame buffering and records whether every card started and stayed active. Count stopped cards separately because a player that failed contributes no more buffering time.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `FeedPreviewLoadControl`, `FEED_PREVIEW_REBUFFER_MS`, `FEED_LOAD_CHECK_INTERVAL_BYTES`, `playbackDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `BoundedLockCache`, `FEED_INITIAL_CACHE_CHUNK_BYTES`, `FEED_MAX_CACHE_CHUNK_BYTES`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/IdleCompletingHttpDataSource.kt`: `IdleCompletingHttpDataSourceFactory`, `IdleChunkSession`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoConnectionReuseTest.kt`: `feed ranges grow to 4 MiB while load checks stay at 512 KiB (ADR 0270, 0272)`, `feed previews load until playback can start or resume even at the byte target and coast once ready (ADR 0270, 0272)`
- Left to prose: actual stalls, connection reuse and scroll bytes depend on network timing, hardware and simultaneous autoplay.

# 0311. While feed videos fill the link, the next row gets connections instead of bytes

Status: Accepted

## Context

The look-ahead of [0263](0263-feed-video-lookahead-prefetch.md) downloads only while every feed player is idle. When the visible videos fill the link it never runs, so a card that scrolls on pays for a new connection before its first byte. On the owner's phone against the loopback bench (16 Mbps shared, 150 ms per new connection, four runs each, alternating builds), warming two connections cut the time from a card becoming active to its first frame from 666 to 527 ms on the slower of the two entering cards, and scroll to first frame from 1004 to 868 ms, with no added rebuffers or bytes. One connection helped only one of the two cards (569 ms on the slower).

## Decision

- When the window has held still for `FEED_VIDEO_LOOKAHEAD_SETTLE_MS` and the look-ahead may not download, the first `FEED_VIDEO_WARM_CARDS` cards of the window get a connection warm-up (the single-byte request of [0229](0229-video-start-warm-up-tail-and-stand-in-hold.md)), one request each. The requests overlap, so on a busy host each normally gets its own socket.
- A card is warmed once while it stays in the window. Players turning busy and idle again does not repeat it, and a warm-up that did not go through is tried again, including a stream the idle look-ahead could not warm.
- This warm-up skips the warmer's once-per-origin repeat window: each row that scrolls on takes the sockets opened for it, so the next row needs its own. It does not record the origin and takes none of the warmer's in-flight permits, so it never costs a press or Viewer warm-up; the look-ahead bounds it instead.
- The warm-up is a speculative transfer like any other ([0275](0275-speculative-video-transfers.md)): nothing on a metered network, cancelled when its card leaves the first `FEED_VIDEO_WARM_CARDS`, the feed closes, the Viewer opens or playback takes the card's key. Only a download of that key replaces it: a press keeps it in flight, and a stream that scrolls on keeps it too.
- Every source gets it: the card's request and headers decide the host, and a stream the cache cannot hold is warmed the same way.

## Consequences

A scrolled row costs up to two requests of one byte each while the link is busy, and up to two connections that may go unused if the host closes them first or the user stops scrolling. A visible card's next range request can take a warmed socket, which leaves its own socket free instead. A host that ignores ranges answers with the whole file, which the warmer cancels, so that host gains nothing.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedVideoLookahead.kt`: `FeedVideoLookahead`, `FEED_VIDEO_WARM_CARDS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoTransfers.kt`: `warmNextRow`, `VideoDemand`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoConnectionWarmer.kt`: `warm`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `runTransfer`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedVideoLookaheadTest.kt`: `while players are busy each card of the next row is warmed once and nothing is downloaded (ADR 0311)`, `a stream warmed while players were idle is not warmed again when they turn busy (ADR 0311)`, `only the next row is ever warming, however the window shifts (ADR 0311)`, `a stream whose idle warm-up did not go out is warmed when players turn busy (ADR 0311)`, `only a download replaces a next-row warm-up, and a stream that scrolls on keeps it (ADR 0311)`, `a warm-up that did not go out is tried again, and a fling cancels the ones in flight (ADR 0311)`, `no next-row warm-up starts on a metered network or for a feed that is gone (ADR 0311)`, `random window, player, network and Viewer changes never leave a transfer running where none may (ADR 0311)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoTransfersTest.kt`: `next-row warm-ups take no permit and leave no repeat window, so other warm-ups still go out (ADR 0311)`, `a next-row warm-up asks for one byte each time and stores nothing (ADR 0311)`
- Left to prose: that two warm connections pay for themselves is a timing, measured with `scripts/media_bench_device.py run --scenarios feedScroll --rate-mbps 16 --connect-ms 150`.

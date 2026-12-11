# 0262. Feed video cards just ahead of the screen prefetch their start into the shared video cache

Status: Accepted

## Context

A feed video card makes its first request only once it is on screen and active, so every start pays DNS, TCP, TLS and a first response before any video arrives: 420-1100 ms on the owner's phone, 55-65% of each recorded start. The Viewer avoids this for neighbouring pages by caching each neighbour's head and trailing movie box ([0229](0229-video-start-warm-up-tail-and-stand-in-hold.md)); the feed preloaded images for upcoming cards and nothing for videos.

Media3's cache allows one writer per range. A reader that does not block and finds its range held reads around the cache from upstream and checks the cache again every 100 KB; a writer that blocks waits until the holder closes. A paused feed player whose buffer is full keeps its data source open, so it holds its chunk's lock ([0117](0117-video-cache-bounded-locks.md)) for as long as it stays bound.

## Decision

- `FeedVideoLookaheadEffect` (beside the image preload in `AdaptivePostGrid`) keeps one window per feed: the `FEED_VIDEO_LOOKAHEAD_CARDS` grid items past the last visible one, or before the first one while the first visible index is falling (`FeedScrollDirection`), nearest first (`feedLookaheadIndices`). A visible card is never in it: visible is what makes a card active.
- `FeedVideoLookahead` (one per process, owned by `VideoPlaybackInfrastructure`) cancels a card's prefetch the moment it leaves the window and starts new cards only after the window has held still for `FEED_VIDEO_LOOKAHEAD_SETTLE_MS`. Every change restarts that wait, so a fling, whose window moves every frame, prefetches nothing, and a card that stays in the window is never fetched twice while it stays.
- A card that comes on screen while its prefetch runs leaves the window, which cancels the prefetch: the bytes already written are committed and the lock is released before the card's player first reads (the activation delay and prepare queue sit in between), so the player plays the committed head from the cache and requests only the rest. Joining was rejected because playback would then wait on speculative work; letting both run downloads the overlap twice, the player's copy on a second connection.
- The look-ahead never waits for another writer: its prefetch (`prefetch(waitForWriters = false)`) goes through `YieldingCache`, which turns the waiting lock call into an immediate `RangeHeldByAnotherWriter`, and leaves that range, and the trailing span, to whoever holds it. The exception is a plain `IOException` on purpose: a `CacheException` would make `CacheDataSource` (with `FLAG_IGNORE_CACHE_ON_ERROR`) read the rest from upstream without caching it.
- Each card is one `DISTANT_PREFETCH` admission step ([0234](0234-media-download-priority-admission.md)) covering its head and trailing span, so it waits behind the Viewer's next-swipe prefetch and never delays on-screen work; playback never asks admission. The Viewer acquiring a stream stops the look-ahead along with the feed previews (`onViewerStreamAcquired`), so nothing of the feed competes with the open page.
- Cost: a head of `FEED_VIDEO_PREFETCH_BYTES`, enough for a typical moov and the feed's start buffer, plus a trailing movie span within `MP4_TRAILING_MOVIE_MAX_BYTES` from the shared prefetch, for at most `FEED_VIDEO_LOOKAHEAD_CARDS` cards, two at a time by admission turns. Nothing runs on a metered network, as with the image preload and warm-ups. A card that comes on screen downloads those bytes anyway; one never shown costs its head and tail.
- Memory: bytes go to the disk cache only. The look-ahead holds one job per wanted card and each running step one transfer buffer, so nothing grows with the feed.
- What to fetch is decided from the post's media, never from source names: the card's own video (`resolveCardVideoRef`), at `feedPreviewLocation` for the current network, with the source's request headers (`feedCardVideoRequest`), which is the request and cache key `FeedPreviewPlayerPool.acquire` binds. A progressive web file the shared cache holds is prefetched; a manifest or other remote stream gets the existing connection warm-up; a local file nothing; an ugoira card nothing. A card whose preview follows watch history to another gallery item is not mirrored and would waste one head.
- A prefetch that committed bytes marks its key as prefetched even when it was cancelled, so a start that reads a handed-over head is recorded as `PREFETCH`.

## Consequences

The bench measures this with `feedScroll` and `feedScrollTrailingMoov` (`scripts/media_bench_device.py`): the two cards that scroll on start from the cache. Raising the window or the head spends more on cards a user never reaches; shortening the settle wait prefetches cards a fling passes. The window follows grid indices, not geometry, so in a staggered grid it can include a card a little further down than the next one to appear.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedVideoLookahead.kt`: `FeedVideoLookahead`, `FEED_VIDEO_LOOKAHEAD_CARDS`, `FEED_VIDEO_PREFETCH_BYTES`, `FEED_VIDEO_LOOKAHEAD_SETTLE_MS`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `feedVideoLookahead`, `onViewerStreamAcquired`, `prefetch`, `videoCacheDataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `YieldingCache`, `RangeHeldByAnotherWriter`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedVideoLookaheadEffect.kt`: `FeedVideoLookaheadEffect`, `feedLookaheadIndices`, `feedCardVideoRequest`, `FeedScrollDirection`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `resolveCardVideoRef`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostStaggeredGrid.kt`: `AdaptivePostGrid`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/MediaBufferingBenchmarkTest.kt`: `feedScroll`, `feedScrollTrailingMoov`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedVideoLookaheadTest.kt`: `cards start only once the window holds still, so a fling past them prefetches nothing (ADR 0262)`, `a card that comes on screen leaves the window and hands over at once, while cards still ahead keep theirs (ADR 0262)`, `a feed prefetch waits behind the Viewer's next swipe for a turn (ADR 0262)`, `metered networks prefetch nothing, streams the cache cannot hold get a warm-up, and local files nothing (ADR 0262)`, `stopping cancels every running prefetch and every pending start (ADR 0262)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedVideoPrefetchTest.kt`: `a card that comes on screen mid-prefetch plays the committed head from the cache, never asks for it again, and records PREFETCH (ADR 0262)`, `a feed prefetch never waits for a range another writer is filling, and fetches nothing for it (ADR 0262)`, `opening the Viewer stops the feed's look-ahead at once (ADR 0262)`, `a feed prefetch also caches a movie box kept after the media (ADR 0262)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoLookaheadWindowTest.kt`: `the window is the next cards past the screen in the scroll direction, nearest first, inside the feed (ADR 0262)`, `the scroll direction follows the first visible card and holds while it stays put (ADR 0262)`, `a card's look-ahead asks for the very request the card will play, at the network's rendition (ADR 0262)`
- Left to prose: that the head and window sizes pay for themselves is a timing on a real link, measured on the phone with the media bench rather than held by a test.

# 0275. Give each speculative video transfer one owner

Status: Accepted

## Context

A feed can predict the first screen, place a card, anticipate a scroll and receive a press for the same clip. Separate jobs could each decide to fetch it. A player could then spend a second waiting for a cache writer or wait indefinitely for a head stuck in name resolution. Cancelling a coroutine alone could leave its socket reading.

## Decision

One registry in the playback infrastructure reserves the original URL and request headers under the existing video cache key. It tracks open readers, one speculative operation and any paused response eligible to lend its socket. A head keeps its reservation through the local write and optional movie tail. Look-ahead continues writing partial spans directly. A drain can only borrow its own paused response. Starting another reader cannot close it. Only one response per key can be on loan at a time. Separate audio and subtitles do not claim the main video. It delays the next look-ahead fetch until it returns the socket. It leaves the settled window and any fetch already in progress alone. The six-card prediction limit never limits playback.

A grid publishes visibility, placed cards and adjacent cards under one token. Moving the adjacent window does not resubmit visible cards. A visible head is attempted once per appearance while eligibility stays the same, and the card’s own player covers a miss. A running fetch that becomes visible can finish under the grid's visible demand. The Viewer destination and any active Viewer player independently suspend feed work. A press captures its token before resolving quality, so an old press cannot restart on return. Viewer neighbours keep their own admission and byte budgets. The Viewer chooses quality on mobile data and may prefetch a neighbouring video there. A network change does not revoke that prefetch. It waits for a busy key to become free and rechecks the cache. Both a failure and a skip settle a neighbour in the Viewer, so either would lose the opportunity to finish filling it. Playback still takes priority over the neighbour. A Viewer connection warm-up belongs to its requesting job and is cancelled with it. Warm-ups still require an unmetered network. Denying a follow-up request releases the origin cooldown.

The Viewer returns a player before its loader necessarily stops. Returning the player retires the lease, so a queued loop cannot claim the clip again. A Viewer warm-up uses the same cancellable reservation as a neighbour download if the previous reader is still closing. A transfer releases its key before publishing success to the next caller.

For feed work and connection warm-ups, ask Android whether the active network is metered before dispatching a request, on each follow-up exchange and when borrowing a paused response. [Android checks the active network and treats missing capabilities as metered](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java#3298). The callback includes network identity so even a switch between two unmetered networks revokes old work. Losing permission or withdrawing demand cancels the attached call, including a blocked read. A call already claimed by playback stays with its player.

Reads of an open response check local cancellation. An open HTTP/1.1 socket stays on its network. Losing Wi-Fi breaks that socket. Continuing over mobile data would require a new connection. We accept two limits. A connection queued before a network change may still complete on the new network. If the same network becomes metered, reads can continue until the callback arrives. Each drain can read at most the remainder of one bounded response (up to 4 MiB). Each early head or look-ahead head can read up to the remainder of its 1 MiB budget. A movie index has its own bounded request. DNS and sockets keep the shared client's routing.

Playback has two wait rules.

1. Register before the cache lookup and keep the key through reopens and fallback. Revoke competing work, cancel its call and proceed immediately. This also applies to seeks, local commits and closing a borrowed response. Independent players may read the same clip.
2. One player can take a matching byte-zero head. It has 1,200 ms from claim to the first useful byte. The waiting player measures that deadline independently of the network thread. Before exposing headers it can cancel and open normally once. After exposing headers it reports a load error so the reader can revalidate. It never joins two bodies across a failure.

## Consequences

Checking Android on every read delayed socket reuse. On the S24+ with six readers, 256 checks took a median 220.5 ms per worker using active network and capabilities, or 53.5 ms using the direct metering query. A slow feed switch showed roughly 250 checks per outgoing drain, taking 80–85 ms. After the 40 ms wait, incoming heads opened new sockets at 234–240 ms from the switch. The outgoing sockets returned at 249–258 ms. With a 3.5 s dwell, even the direct query on each read raised median new connections from 0 to 1.5 and first frame from 303 to 501 ms over six matched runs.

The separate head and job indexes, independent tail launch, look-ahead handover, active drainer set, cache latch and wait for upstream close are gone. A late completion cannot remove a replacement. If playback arrives while the finished memory head is being written to disk, Media3 can read up to about 100 KB over the network before checking the cache again. The connection reuse wait and recycle nudge remain. [Range growth](0272-feed-video-refill-and-range-growth.md), [response validation](0273-progressive-video-http.md) and [delivery timing](0274-video-byte-delivery.md) still apply.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoTransfers.kt`: `VideoTransfers`, `FeedVideoWindow`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/BoundedVideoCache.kt`: `PlaybackClaim`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `InFlightVideoHead`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/NetworkMonitor.kt`: `allowsVideoPrefetch`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoTransfersTest.kt`: `a refused head is cancelled before the replacement GET (ADR 0275)`, `expiry after headers is a load error and cannot splice a new body (ADR 0275)`, `a paused reader is revoked while the next read is blocked (ADR 0275)`, `a fresh denial prevents borrowing while the callback still allows it (ADR 0275)`, `a speculative dispatch after a metering change never reaches the network (ADR 0275)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/MediaNetworkMeteredTest.kt`: `video dispatch sees metering before the callback arrives (ADR 0275)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedVideoLookaheadTest.kt`: `a drain gates the next fetch without restarting the settled window (ADR 0275)`

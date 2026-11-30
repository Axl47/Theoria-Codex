# 0226. The Viewer's current GIF gets the bandwidth: neighbour GIFs wait for it, and it adds range requests to its download

Status: Accepted

## Context

A Viewer GIF shows nothing until its whole file has arrived, because `Movie` (ADR 0169) and `ImageDecoder` both need the complete file. Short GIFs can be large: two Gelbooru GIFs of about five seconds each were 20 MB and 52 MB. One image host's throughput over a single connection swung between about 0.6 and 13 MB/s from run to run, so on a slow run a single connection took up to 89 s, while four parallel ranges of the same file took 5 to 8 s. On the phone, neighbour GIFs prefetched at the same time as the current page shared its bandwidth.

## Decision

- A neighbour GIF's prefetch starts only once the current media is ready or has failed, a failed post lookup included (`launchPrefetch`, `currentMediaSettled`). From then on its download takes a turn per chunk at its live role (ADR 0233, 0234), ranked with every other prefetch, and before asking for each turn it waits again while the current page is neither ready nor failed (`awaitCurrentSettled`, passed to its spool lease as the hold). The link is shared, so a neighbour that kept downloading while a newly opened page loads would take bandwidth from that page even though the page itself never waits for a turn. The hold waits on the page instead of holding an admission turn: a Viewer-level turn held around the download let a farther image take the turn the GIF gave back between chunks. The same rule ends the session-first-media wait (`noteFirstMediaShown`), so a series chapter's cover never counts as its first page, and a GIF neighbour does not also wait for that. The hold follows whichever page is current, so skimming past a slow page frees its neighbours as soon as the new page settles. The hold pauses a download between chunks and never cancels it; a download in flight continues when its page becomes current (`runGifPrefetch`), turns `ACTIVE` and stops waiting, and that page's load joins it (ADR 0233). Two cases would otherwise hold neighbours for as long as the user stays on a page: a page that finished loading while the user was still swiping to it now counts as ready once it becomes current (`reduceMediaReady`), and a GIF download that runs out of time fails the load instead of leaving it spinning (`GIF_DOWNLOAD_TIMEOUT_MS`). Other ways a page can stay neither ready nor failed remain (a load that fails during the swipe onto it, a post lookup that failed before the page was selected), so no neighbour GIF waits longer than `VIEWER_GIF_HOLD_MAX_MS` at a time. Images, videos and ugoira keep the session-first-media wait of ADR 0170.
- The current page's GIF adds range requests to its download; prefetched neighbours and a page only swiping into view stay on one request. `ViewerGifPlayer` passes whether its page is active as a live flow (`loadRemoteViewerGifBytes`'s `current`), which becomes the load's role (`viewerGifPageRole`): `ACTIVE` while current and `NEXT_SWIPE` otherwise, because a page the pager has composed but not opened is the next swipe and ranks with the neighbour prefetches, not with on-screen work; it is on screen only during the swipe that makes it current. The spool (ADR 0233) gives an entry more connections while any of its readers is `ACTIVE`. A page that becomes current while its prefetch runs therefore joins that download and adds ranges to it, instead of waiting for it to end (#671). Ranges never multiply connections against a host's rate limit: they need an HTTP/1.1 answer with `Accept-Ranges: bytes`, a length and a strong validator (ADR 0232), so a host without ranges costs no extra request, and HTTP/2 is left out because its ranges would share the first answer's single connection and gain nothing.
- Ranges carry `If-Range` with the first answer's strong ETag, or its Last-Modified, and are checked as ADR 0232 and 0233 describe, so two versions of a file are never stitched together.
- Range requests are marked `withoutRateLimitRecording`, and `recordingRateLimits` ignores a 429 on them. A host that refuses extra connections then pauses the extra ranges for a while, instead of marking the whole site rate-limited.
- Each request runs as a blocking call inside the coroutine that owns it (`withResponse`), and cancelling that coroutine cancels the call. Every request of a download is a child of its entry's transfer, and the last reader leaving cancels the transfer (ADR 0233), so nothing is still writing once every page and prefetch that wanted the file has gone.
- Each GIF is its own spool entry, so the current GIF never waits behind an unrelated neighbour's download.
- The spool never evicts the current page's GIF (`markCurrentViewerGifs`) until another page becomes current, nor any entry a reader or a transfer is using. `ViewerGifPlayer` marks it whenever its page is active, so a GIF that finished loading during the swipe onto its page is covered too, and the mark stays while an image or video page is current, so a swipe back stays instant. The spool holds about two of the largest GIFs (`SpoolBudget` against `MAX_VIEWER_GIF_BYTES`), counting bytes still arriving, and evicts the least recently used file first, so neighbour warms written after the current GIF would otherwise evict it.

## Consequences

The current GIF's wait no longer grows with how many neighbour GIFs are queued, and a host that serves ranges is less exposed to one slow connection. Nothing here helps when the network itself is slow: only playing a GIF while it downloads would, which needs a streaming GIF decoder. A host that limits connections per client sees up to `SpoolBudget.maxConnections` at once from the current page.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `launchPrefetch`, `awaitCurrentSettled`, `runGifPrefetch`, `queuePrefetch`, `currentMediaSettled`, `VIEWER_GIF_HOLD_MAX_MS`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `reduceMediaReady`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/OfflineMediaAcquisition.kt`: `withResponse`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/spool/MediaSpool.kt`: `SpoolBudget`, `SpoolEntry.updateConnections`
- `media-kit/src/main/kotlin/com/theoriacodex/app/network/AppHttpClients.kt`: `recordingRateLimits`, `withoutRateLimitRecording`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifPlayer.kt`: `ViewerGifLoadEffect`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifBytes.kt`: `markCurrentViewerGifs`, `viewerGifPageRole`, `loadRemoteViewerGifBytes`, `warmRemoteViewerGif`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `a neighbor GIF waits until the current media shows or fails, while other neighbors start at once (ADR 0226)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `a neighbor GIF already downloading keeps going when its page becomes current (ADR 0226)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `a neighbor GIF stops waiting once the hold limit passes, even if the current page never settles (ADR 0226)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `a downloading neighbour GIF's next turn waits while a newly opened page loads, and goes on once it settles (ADR 0226)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerStateBoundaryTest.kt`: `a page that showed while the user was swiping to it counts as shown once it becomes current (ADR 0226)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifCurrentPageTest.kt`: `only the current GIF page adds range requests to its download, not one swiping into view (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifTransportTest.kt`: `warming a neighbor GIF asks for the whole file in one request, even from a host that takes ranges (ADR 0226)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a page promoted mid-prefetch joins the running download, which keeps its connection while growing ranges fetch ahead (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a host without ranges, a strong validator or a length, or one on HTTP 2, stays on one connection even for the open page (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a 429 on an extra range backs off without failing the stream or marking the site rate limited (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a 429 after the stream has stalled holds every new range until the backoff ends (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `cancelling the last consumer cancels the stream and every range (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `the budget evicts the oldest idle file, counts a file still arriving and never evicts the current page (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a speculative turn granted after its hold applies again gives the turn back and waits before it sends a request (ADR 0226, 0233)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolTest.kt`: `a speculative lease whose hold applies before its first turn leaves the turn to other downloads while it waits (ADR 0226, 0233, 0234)`


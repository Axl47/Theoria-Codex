# 0322. Viewer pages and visible prefetch follow the network until a rendition is played

Status: Accepted

## Context

A Viewer video page chose its rendition once, from the metered state when it was first composed. An adjacent page
composed on a metered network kept the Data saver rendition after Wi-Fi returned, while the Viewer prefetcher, which
reads the network when it runs, fetched the larger one; the page then played the rendition nobody had fetched. In
the feed, a card that leased its player on the Data saver rendition keeps it after Wi-Fi returns (ADR 0302), but
visible prefetch asked for the head of the larger rendition, which that card does not play until its lease ends.

## Decision

A Viewer page reads the published metered state (`rememberMediaNetworkMetered`, shared with feed cards) and picks
its rendition from it whenever the page is not the current one. The current page keeps the rendition it had when it
became current, so a network change never restarts the video being watched; a quality change picks again from the
network of that moment. The Viewer prefetch planner puts the same state in each `ViewerPrefetchRequest`, the
prefetcher chooses its rendition from it instead of asking the network again, and the prefetch ledger counts a
target as done per metered state, so a network change warms the rendition the page will now play.

A feed card that holds a player on its Data saver rendition records its larger rendition in the grid's
`FeedViewport.dataSaverHolds` for as long as it holds it, and visible prefetch leaves those out. The decision reads
only the renditions a post's media offers, so every source with more than one rendition takes part.

## Consequences

An adjacent page composed on a metered network switches to the larger rendition when Wi-Fi returns, dropping any
Data saver bytes its preloading player had buffered, and the prefetcher warms that larger rendition. A page swiped
away after a network change picks again for the new network. Each network change also re-runs image prefetches,
which find their files already cached. Visible prefetch fetches nothing for a card until it lets go
of its Data saver player.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/MediaNetworkPolicy.kt`: `rememberMediaNetworkMetered`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayer.kt`: `rememberViewerPlayback`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPrefetchPlanner.kt`: `viewerPrefetchAction`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPrefetchCoordinator.kt`: `ViewerPrefetchTarget`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPlatformPrefetcher.kt`: `prefetchViewerMedia`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedCardActivation.kt`: `rememberCardVideoPlayback`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedVisibleVideoPrefetchEffect.kt`: `feedVisibleVideoRequests`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerNetworkRenditionTest.kt`: `an adjacent page follows the network and the playing page keeps its rendition (ADR 0322)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerNetworkRenditionTest.kt`: `any order of network changes and swipes plays the rendition of the network last seen off screen (ADR 0322)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelPrefetchTest.kt`: `a network change warms the next video again for the rendition its page will play (ADR 0322)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardNetworkRenditionTest.kt`: `visible prefetch skips a card that still plays its Data saver rendition after Wi-Fi returns (ADR 0322)`

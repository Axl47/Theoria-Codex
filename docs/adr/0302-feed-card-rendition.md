# 0302. A feed card's video rendition follows the network while it holds no player

Status: Accepted

## Context

A card remembered its video location by its media alone, so a card composed on a metered network kept the Data
saver rendition after Wi-Fi returned, and the look-ahead, which runs only on unmetered networks, fetched heads the
card never played. Changing the rendition takes the card's player away and leases it again.

## Decision

A card picks its rendition from the metered state of the moment and recomputes it when the application publishes a
change (`mediaNetworkMeteredChanges`). While the card holds a pooled player, release grace included, it keeps the
request that player was leased with (`FeedVideoActivation.holdPlayback`), even when the network changed between the
composition that chose it and the lease. A video with one rendition reads no network state.

## Consequences

No player is taken away because the network changed, so a Viewer round trip within the release grace keeps the
card's player and position. On a change to metered, a playing card finishes on the larger rendition. The cards the
look-ahead fetches hold no player, so they agree with it.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedCardActivation.kt`: `rememberCardVideoPlayback`, `FeedVideoActivation`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `rememberFeedPreviewPlayerState`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardNetworkRenditionTest.kt`: `a card follows the network until it holds a player (ADR 0302)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardNetworkRenditionTest.kt`: `any order of network changes and leases never moves a held player's rendition (ADR 0302)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardNetworkRenditionTest.kt`: `a preview keeps the rendition it leased exactly while it holds a player (ADR 0302)`

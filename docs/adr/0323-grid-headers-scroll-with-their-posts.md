# 0323. Grid headers scroll with their posts as one leading item

Status: Accepted

## Context

The Creator page pinned its app bar, account header, bio, tabs and tag chips above the grid, which took 35–40% of
a portrait screen, and an expanded bio could push the grid off it. Collapsing the whole header with
`ScrollChromeBox` (ADR 0218) was rejected for everything below the bar: that box only hides as much as fits, so a
header taller than the screen could not be scrolled past, and a drag on the header itself scrolls nothing.

## Decision

- `FeedGrid` takes an optional `header`, laid out as one full-line item before the posts with a fixed key. One item,
  whatever it holds, so a saved grid position means the same post whether or not the account details, tabs or
  chips have loaded.
- Every grid-index consumer reads lists aligned with the grid's items, so the header is a leading null slot in the
  `posts` and shelf id lists `AdaptivePostGrid` receives (as the new-since divider is a gap at its split), and
  `rememberFeedPageDemand(gridHasHeader = true)` offsets the indices it maps to canonical posts and its end check.
  Preloading, visible-video prefetch, lookahead and Viewer return need no change of their own.
- The Creator page's bar alone collapses with `ScrollChromeBox` and `hidesOnScroll`; the account header, bio, tabs
  (portrait), the landscape bio and the tag chips are the grid's header. Loading, failure and empty states show the
  same header above their tile.

## Consequences

The header leaves the composition once scrolled far enough, so its own state (an expanded bio) must be saveable;
lazy items keep saveable state per key. Switching tabs from deep in a feed needs a scroll back to the top, as on
the series page. A second leading item would have to go through the same offset.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostStaggeredGrid.kt`: `FeedGrid`, `TwoColumnProjectedPostStaggeredGrid`, `FEED_GRID_HEADER_ITEMS`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/RelatedFeedPresentation.kt`: `rememberFeedPageDemand`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/creator/CreatorProfileScreen.kt`: `CreatorProfileScreen`, `CreatorHeader`, `CreatorBar`

## Guarded by

- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/AccountCreatorScreenTest.kt`: `the account header, bio and tabs scroll away with the grid (ADR 0323)`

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
- Every grid-index consumer that looks up a post reads lists aligned with the grid's items, so the header is a
  leading null slot in the `posts` and shelf id lists `AdaptivePostGrid` receives (as the new-since divider is a gap
  at its split). Preloading, visible-video prefetch, lookahead and Viewer return need no change of their own. Page
  demand maps raw grid indices, so a header, like the divider, makes it estimate one post early; its prefetch
  ratio absorbs that, and a flag kept in step by hand at two call sites was rejected.
- The Creator page's bar alone collapses with `ScrollChromeBox` and `hidesOnScroll`, not the series page's overlay
  bar, so the grid's viewport always equals what is visible and every card on screen autoplays (ADR 0218). The bar
  binds to the grid's top only while the grid is shown; a tile state releases it and the bar returns.
- The account header, bio, tabs (portrait), the bio (landscape, where the old Bio toggle went once the bio stopped
  costing pinned space) and the tag chips are the grid's header; Continue loading and the paging failure row are its
  footer (`FeedGrid(footer = ...)`), where paging stopped. Failure and empty states show the same header, status and
  tile in one scrolling column bound to the bar; the loading state stays unscrolled so its spinner stays centred.

## Consequences

The header leaves the composition once scrolled far enough, so its state must be saveable (lazy items keep
saveable state per key) or held by the screen, as the tag chips' trail starts are. Switching tabs from deep in a feed needs a scroll back to the top, as on
the series page. A second leading item would have to go through the same offset.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostStaggeredGrid.kt`: `FeedGrid`, `TwoColumnProjectedPostStaggeredGrid`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/creator/CreatorProfileScreen.kt`: `CreatorProfileScreen`, `CreatorHeader`, `CreatorBar`, `CreatorGrid`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/creator/CreatorTagChips.kt`: `CreatorTrailStarts`

## Guarded by

- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/AccountCreatorScreenTest.kt`: `the account header, bio and tabs scroll away with the grid (ADR 0323)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/AccountCreatorScreenTest.kt`: `the bar hides on scroll down and returns when the feed turns empty (ADR 0323)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/AccountCreatorScreenTest.kt`: `a tag chip that found no posts stays marked after the header scrolls away and back (ADR 0323)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/CreatorHeaderScrollJourneyTest.kt`: `theCreatorHeaderScrollsAwayWithItsPostsAndTheBarComesBackOnScrollUp_adr_0323`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/CreatorHeaderScrollJourneyTest.kt`: `aRotationKeepsTheCreatorPageScrolledPastItsHeader_adr_0323`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/FeedSimultaneousAutoplayJourneyTest.kt`: `everyAnimatedCardUnderTheCreatorPageHeaderAdvancesInTheSameWindow_adr_0323`

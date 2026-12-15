# 0131. Returning from the Viewer moves the feed as little as possible and keeps the originating post in place

Status: Accepted

## Context

Closing the Viewer must land on the post it left without reshuffling the staggered grid, covering heavy startup work, or rerunning a changing feed. User decision 2026-11-16: keep the feed where it was rather than centring the card.

## Decision

- `viewerReturnRevealScroll` scrolls only as far as needed for the card to be fully visible: 0 if visible, align start if larger than the viewport, else the nearer edge, pinned by `arrivedFrom`. The visible span excludes content padding; floating controls do not count as covering.
- An offscreen card is reached by relative scrolls, not `scrollToItem`, which lines every column up and forces a later reshuffle; direction comes from index order (`viewerReturnScrollDirection`); a far target (over `MAX_VIEWER_RETURN_SCROLL_STEPS`) falls back to a jump. Lazy lists jump to an offscreen item first.
- Shelf and carousel returns need both axes positioned (`shelfPositioned`); Recents' timeline matches by post since viewing regroups rows.
- A grid, shelf or column that does not hold the returning post (a queued post from elsewhere, or one from More like this) scrolls to the fallback the Viewer names, the stream post that stands for it (ADR 0282), and reports no position, so no card is targeted and the Viewer leaves by the slide-down. One that holds the post ignores the fallback.
- The fallback travels beside `ViewerReturnRequest`, on the transition: the request is the identity of the card being returned to, and cards compare it whole.
- While closing media settles (`mediaSettling`), the returning feed holds its heaviest startup work; hide policies resume only after the Viewer route is disposed (`retainPostsUntilViewerCloses`).
- The restoration request carries the exact bounded launch order so sorting and filtering are captured without rerunning the feed; `ViewerSessionIdentity` rejects late work from a replaced session.

Rejected: returning to the stream post alone, because the feed may hold the returning post after paging further than the Viewer knows, and because the closing animation would shrink that post's media into another post's card.

## Consequences

The return effect is shared by every grid, shelf and column.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReturnContract.kt`: `viewerReturnRevealScroll`, `scrollWithinColumnsTo`, `ViewerReturnTransition`, `ViewerReturnGridEffect`, `ViewerReturnShelfEffect`, `ViewerReturnColumn`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerRestoration.kt`: `ViewerRestorationRequest`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerSessionIdentity.kt`: `ViewerSessionIdentity`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerReturnFallbackTest.kt`: `Back from a post the grid does not hold scrolls to the post it followed and keeps the slide-down exit (ADR 0131)`, `a grid that holds the returning post targets its card, not the fallback (ADR 0131)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSavedReturnTest.kt`: `a Saved shelf that does not hold the returning post scrolls to the post it followed (ADR 0131)`
- `app/src/test/java/com/theoriacodex/app/recents/RecentsViewerReturnTest.kt`: `Back from a post Recents does not hold scrolls to the row of the post it followed (ADR 0131)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerRouteRestorationUiTest.kt`: `Back on a queued post hands the return the post it followed (ADR 0131)`
- Left to prose: the minimal scroll, its direction, the two-axis wait and the settling hold are covered by untagged tests in `ViewerReturnTransitionTest`, which would hold their guards; how little the feed visibly moves is judged on a device.

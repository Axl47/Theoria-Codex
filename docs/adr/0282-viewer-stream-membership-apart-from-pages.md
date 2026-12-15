# 0282. The Viewer stores the stream's membership and order apart from its pages

Status: Accepted

## Context

The Viewer's pages are an append-only cache: actions such as `SelectPage` carry a page's index, so a page never moves once added. Posts the opening feed did not supply live in the same list, as queue extras (a queued post from elsewhere) and related extras (More like this). The stream was implied, as every page that is not an extra in page order, so nothing could answer "is this post in the stream?". A queued post that a later page of the feed contained was dropped by the live-page filter because it already had a page, so it stayed an extra, and it vanished from the Viewer as soon as its queue entry was used elsewhere.

## Decision

- `ViewerUiState.stream` is the ordered list of the post ids the opening feed supplies, each once. A session starts with the feed's posts, and `appendPosts` adds each id it does not hold yet, in the feed's order.
- `appendPosts` answers two questions apart. A post needs a page only if no page has its id; pages stay append-only and never move. A post joins the stream if its id is not in it; if it already has a page as an extra, it is promoted: it leaves both extras sets and takes the position the feed gives it. Once a Viewer has recorded a shown order, a joining post the shown order does not hold yet is added at its end, so a queued post that was already played stays where it was shown.
- Every reader of the stream reads that list: the pager order and the strip (`viewerPostNavigation`), the anchor test of More like this (`includeRelatedPosts`), and the saved state (`forOriginalNavigation`), whose pages are the stream's pages in stream order. The extras sets stay as the record of why a page outside the stream exists, which the anchor rules need, and never overlap the stream: a session that continues drops from the carried related extras every id its new stream holds.
- `streamAnchor` is the one answer to which stream post stands for the current post: the post itself when the stream holds it, the post a queued extra followed, or the branch's anchor for a related extra. The strip's paging, the saved state and the Viewer's return (ADR 0131) all read it.
- The live-page filters in the route and the view model (`newViewerPosts`) compare against the stream, not the pages, and remain a cheap pre-filter; the reducer is what guarantees one page and one stream slot per post.

Rejected: moving the page to its feed position, because an in-flight `SelectPage` index would then point at another post; and promoting the page where it sits, because the post would stay where the queue added it rather than where the feed has it.

## Consequences

A queued post the feed later supplies has one page, sits at the feed's position, and stays when its queue entry goes. Order and paging stay linear in the loaded posts, since every reader maps the stream through one id-to-index map. A hand-built `ViewerUiState` with pages but no stream has no stream posts at all, so the retained closing state carries the stream along with the pages.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `ViewerUiState.stream`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `createViewerUiState`, `appendPosts`, `includeRelatedPosts`, `continuing`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPostNavigation.kt`: `viewerPostNavigation`, `streamAnchor`, `forOriginalNavigation`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSessionCoordinator.kt`: `newViewerPosts`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `appendSessionPosts`, `clearSession`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerLifecycle.kt`: `closingPresentation`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRoute.kt`: `appendLiveSourcePosts`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerQueueOrderTest.kt`: `a queued post that a later page of the stream contains joins the stream there and stays when it leaves the queue (ADR 0282)`, `a queued post that was already played stays where it was shown when the stream later supplies it (ADR 0282)`, `a waiting queued post the stream supplies is listed once in a related branch's strip (ADR 0282)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerQueuePlacementPropertyTest.kt`: `random queueing, removing, playing, jumping, paging, pages holding queued posts, hiding and new sessions keep one order with the queue next, played posts where they were shown and every page in the stream or its extras (ADR 0260, 0282)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerPostNavigationTest.kt`: `the stream anchor is the post itself, the post a queued post followed, or a branch's anchor (ADR 0282)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerViewModelTest.kt`: `exit cancels work and clears authority while retaining paused selected media (ADR 0282)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerLiveSourceAppendTest.kt`: `a live page that contains a queued post hands it to the Viewer, which keeps one page for it (ADR 0282)`

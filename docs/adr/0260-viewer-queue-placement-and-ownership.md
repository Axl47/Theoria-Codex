# 0260. The Viewer queue is an app-run list placed by the move rule and consumed once by the Viewer on top

Status: Accepted

## Context

"Play next" and "Add to queue" can be pressed on any grid or feed, while zero, one or several Viewers are open (a covered Viewer under another one, or one behind the app's pause). The pager and post navigation key pages by post id, so a post may appear only once in the order, and a queued post the user already watched must stay where it was shown instead of jumping when the queue changes.

## Decision

- `ViewerQueue` is one in-memory list for the app run, shared through the app container; it is never persisted and holds each post id once. Play next puts an entry first, Add to queue last; queueing a post already queued moves it.
- The order a Viewer has shown is history; only the view moves pending entries. The history (`ViewerQueueState.shown`, read through `inShownOrder` as `ViewerPostNavigation.history`) holds every post once, waiting posts included at their own slots, with any stream post it has never recorded placed after the furthest of its stream predecessors; pages appended later join it at the end. The stream is stored apart from the pages ([0282](0282-viewer-stream-membership-apart-from-pages.md)): a queued post from outside that a later page of the stream contains joins the stream at the feed's position and is no longer outside it. When the owner plays a pending post, the reducer records that history with the played post right after the post it followed. The Viewer's order is the history without the pending ids, which follow the current post in queue order (`withQueue`). With nothing recorded yet, the history is simply the stream. Building it is linear in the loaded posts, because it runs on the main thread several times per action. A played post therefore never moves among the posts already shown unless it is queued again; a post taken off the queue returns to where it was shown, or to its stream slot if it was never shown, and a post from outside the stream that was never shown leaves the order; a queued post outside the stream comes back to the stream post shown before it (`queueAnchor`). More like this on such a post hangs the related branch from that same stream post and starts the branch with the queued post, so the related posts follow it and the stream goes on after the post it followed.
- The queue belongs to the profile it was filled in: it remembers that profile's id and empties only when another profile becomes active (`ViewerQueue.belongTo`), not on a rename or an unlock, so one profile's picks never play in another's Viewer. Queueing the post a Viewer already shows takes it off the queue in place, since it is already playing.
- Only the Viewer on top owns the queue: not hidden and not a series (`queueOwner`). A covered or stopped Viewer takes no pending posts, and the posts it already played stay where it played them; a Viewer in picture-in-picture is still on top and keeps the queue.
- When the owner selects a pending post, the reducer records the shown order (or keeps it in place when the post was already current), and its reduction carries a `ConsumeQueue` effect naming exactly the entries it took, which the view model applies to `ViewerQueue` after releasing its lock, so a collector reporting back at once sees one consistent order. A post queued again after playing becomes pending again; the view moves it while it waits, and its recorded place is kept for when it is taken off the queue. The record lives in memory with the session and resets with it.

- Undo inserts the removed item ahead of the next surviving entry from its original position. Entry IDs keep moves and consumption independent. Switching profiles invalidates Undo.

## Consequences

The queue lasts for the app session. Up next shows the pending entries and offers moves and removal. The thumbnail strip and Channel use the swipe order, including posts from outside the feed. While exploring related posts, the strip keeps the original feed and puts the pending queue after the last strip post at or before the current one (`stripPostId`): the branch anchor, or the queued post a branch was opened on. Anchoring on the branch's stream post instead would list waiting posts before the queued post already watched. Pagination still uses source positions.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/UpNextSheet.kt`: `UpNextSheet`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreenChrome.kt`: `ViewerBottomStack`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerQueue.kt`: `ViewerQueue`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerQueueState.kt`: `queueOwner`, `consumingCurrent`, `queueChanged`, `queueAnchor`, `inShownOrder`, `withQueue`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `appendPosts`, `includeRelatedPosts`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `followQueue`, `onAction`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPostNavigation.kt`: `viewerPostNavigation`, `stripPosts`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerQueueOrderTest.kt`: `a played queue entry keeps the order linear in a twenty thousand post feed (ADR 0260)`, `a queued post plays right after the current one and is skipped at its old place (ADR 0260)`, `playing a queued post keeps it where it was shown, and the rest of the queue follows it (ADR 0260)`, `a hidden Viewer does not own the queue, so its order stays the stream (ADR 0260)`, `a queued post whose lookup failed is played and skipped in its place, and the Channel goes on with the stream (ADR 0260)`, `playing again the post a queued run followed keeps the run in that post's place and goes on with the stream (ADR 0260)`, `queueing again the post a played post followed moves only that post, and the played post stays where it was shown (ADR 0260)`, `More like this on a queued post from outside the stream follows that post and hangs from the stream post it followed (ADR 0260)`, `a related branch opened on a queued post saves the stream post it followed as the place to come back to (ADR 0260)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerPostNavigationTest.kt`: `a post queued behind a queued post a branch hangs from waits right after that post in the strip (ADR 0260)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerQueuePlacementPropertyTest.kt`: `random queueing, removing, playing, jumping, paging, pages holding queued posts, hiding and new sessions keep one order with the queue next, played posts where they were shown and every page in the stream or its extras (ADR 0260, 0282)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerQueueOwnerTest.kt`: `a queued post is played once, by the Viewer on top, even with two Viewers open (ADR 0260)`, `playing a queued post while the queue reports back at once leaves one consistent order (ADR 0260)`, `a queued post that needs a lookup is looked up as soon as it becomes the next post (ADR 0260)`, `a Viewer without a session leaves the shared queue alone (ADR 0260)`, `a Viewer hidden before its session arrives stays hidden and does not own the queue (ADR 0260)`
- `ui-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostMenuQueueTest.kt`: `a queued post is never offered for adding again (ADR 0260)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerQueueJourneyTest.kt`: `queuedPostsPlayInOrderRightAfterTheOpenedPostAndLeaveTheQueue_adr_0260`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/UpNextJourneyTest.kt`: `theQueueIsReorderedAndARemovalUndoneFromAPostMenu_adr_0260`

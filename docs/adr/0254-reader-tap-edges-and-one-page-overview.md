# 0254. The reader turns pages by tapping its edges and offers the overview on one-page chapters

Status: Accepted

## Context

Reading a series or a multi-page gallery in paged mode needed a swipe for every page (#317). A tap is not a safe turn on its own: a drag that never locks a direction leaves a tap behind, the system Back gesture starts on the same edges, a zoomed page would be lost to a stray tap, and a finger on the controls means "hide them", not "turn".

## Decision

- **Where a tap turns.** `viewerTapAction` (pure) turns only for a still image on a series chapter or a gallery with several pages, read left to right or right to left, never a single feed image (`viewerTapTurnable`: a series chapter, or a gallery with two or more resolved pages; it decides only from pages on screen, never from a declared count or resolution state, so a gallery still resolving or failed turns nothing until a second page arrives), a page known to be motion (video, GIF, animated, not yet confirmed still, or any image whose decoded drawable animates, including a fallback the animated-WebP player hands back as still; an unknown kind counts as still) or a vertical column. The outer columns of `viewerGestureColumn` turn toward their side (right to left swaps them); the centre toggles the controls. Every other case toggles the controls and never turns: the page is zoomed, the controls were visible when the finger went down, a second finger touched, the finger travelled at least the touch slop, or the down was inside the system back-gesture insets.
- **Tracking.** `viewerTapTracking` is a non-consuming Initial-pass tracker that records each gesture's down position, farthest travel (a second finger counts as infinite), whether the controls were visible and the back-gesture insets, because `onPress` sees no motion and a diagonal flick stays unlocked and unconsumed. `detectTapGestures` still owns tap, double tap and long press, so a double tap zooms and a long press holds or opens info without turning. The tracker includes historical samples and the lift position. The turn binds the press to the confirmed tap (a press farther than the slop from it only toggles), re-checks that the page is still active, and does nothing when auto-hide already hid the controls a press began with; the tap fires only after the double-tap timeout.
- **Same path as a swipe.** `ViewerSwipeController.turn` picks the target a swipe would and settles to it. At a gallery's last page the trailing tap does what a swipe does: the next chapter, or the limit feedback. TalkBack, where taps never toggle, gets "Next page" and "Previous page" custom actions on the active page wherever tap zones apply, and they call the same navigation whatever the controls show.
- **One-page overview.** `viewerOverviewAvailable` is the single predicate (more than one page, or a series chapter with exactly one resolved page and nothing pending) behind both the selection's `overviewAvailable` and the reducer's overview state, so the dock never shows an overview toggle that does nothing, and a one-page chapter can switch reading mode (ADR 0173).

## Consequences

Reading with the controls hidden turns by tap; with them shown the first tap only hides them, so the first turn after a toggle costs one more tap. A tap turn lands a double-tap timeout after the lift. Two-page spreads, if added, must route through the same `turn` and spot tracking. Revisiting the edge width means `viewerGestureColumn`, which the seek and level gestures share. Chapter cards and missing-chapter numbers (#296) were cut from this change after review and remain open.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTapZones.kt`: `viewerTapAction`, `ViewerTapTracker`, `viewerTapTracking`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaGestures.kt`: `viewerMediaGestures`, `mediaAccessibilityActions`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSwipeController.kt`: `turn`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaOverview.kt`: `viewerOverviewAvailable`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a tap lands on the action its row of the gesture table names, in both reading directions (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a tap on a side turns the page toward it, and the centre only toggles the chrome (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a tap while the chrome is shown only hides it, and so does a tap on a zoomed page (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a double tap, a swipe, a zoomed pan, a diagonal flick and a long press never turn by tap (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a page that is not a turnable still offers no tap zones (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerOverviewTest.kt`: `a series' one-page chapter offers the overview to the dock and the reducer alike, a loading one does not (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a page behind an extensionless address still turns by tap and by TalkBack (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a move that first passes the touch slop on the lift does not turn (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a press that is not the confirmed tap only toggles the chrome (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a press that began with the chrome shown never shows it again (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnOfferTest.kt`: `a page offers tap and TalkBack turns only when it has several pages and its media stands still (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerImageSessionTest.kt`: `a decoded animation counts as motion, including a fallback the animated player reports as still (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `the chrome counts as shown for a tap while the timeline stage still lags behind it (ADR 0254)`
- Left to prose: hardware behaviour (TalkBack announcements, the system back-gesture insets on a real device) and the emulator journey `SeriesReaderJourneyTest` (tap turn, chrome-shown tap, the one-page overview) run only on a device, where tests cannot carry a tag.

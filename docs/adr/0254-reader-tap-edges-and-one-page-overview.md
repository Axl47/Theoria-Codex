# 0254. Still chapter and gallery pages turn by tapping their edges, and one-page chapters offer the overview

Status: Accepted

## Context

Reading a series chapter in paged mode needed a swipe for every page (#317). A tap is not a safe turn on its own: a drag that never locks a direction leaves a tap behind, the system Back gesture starts on the same edges, a zoomed page would be lost to a stray tap, and a finger on the controls means "hide them", not "turn".

## Decision

- **Where a tap turns.** `viewerTapAction` (pure) turns only for a still image on a series chapter, or on a post outside a series that shows two or more resolved pages (`viewerTapTurnable` counts the pages on screen, never the declared count or the resolution state), read left to right or right to left, never a page known to be motion or a vertical column. Feed media can swap a still rendition for an animated one and back, so motion is what the page last decoded: every successful decode, the animated-WebP player's included, records whether its drawable animates. The renderer branch that decoded it holds that verdict (`ViewerImageRenderer`, `rememberDecodedMotion`) and the page only mirrors it, so it lasts exactly as long as the decoder: metadata that keeps the same renderer keeps it, while a retried or recycled page, or media that needs another renderer, starts over. Before a decode (video, GIF, or an image still loading) a page counts as motion when its kind is animated; an unknown kind counts as still. `ViewerImageSession.stills` only decides the timeline band and top gap. The outer columns of `viewerGestureColumn` turn toward their side (right to left swaps them); the centre toggles the controls. Every other case toggles the controls and never turns: the page is zoomed, the controls were visible when the finger went down, a second finger touched, the finger travelled at least the touch slop, or the down was inside the system back-gesture insets.
- **Tracking.** `viewerTapTracking` is a non-consuming Initial-pass tracker that records each gesture's down position, farthest travel (a second finger counts as infinite), whether the controls were visible and the back-gesture insets, because `onPress` sees no motion and a diagonal flick stays unlocked and unconsumed. `detectTapGestures` still owns tap, double tap and long press, so a double tap zooms and a long press holds or opens info without turning. The tracker includes historical samples and the lift position. The turn binds the press to the confirmed tap (a press farther than the slop from it only toggles), re-checks that the page is still active, and does nothing when the controls changed between the press and the confirmed tap: auto-hide hid them, or the press itself stopped a Channel and showed them; the tap fires only after the double-tap timeout.
- **Same path as a swipe.** `ViewerSwipeController.turn` picks the target a swipe would and settles to it. At the last page the trailing tap does what a swipe does: the next chapter or post, or the limit feedback. TalkBack, where taps never toggle, gets "Next page" and "Previous page" custom actions on the active page wherever tap zones apply, and they call the same navigation whatever the controls show.
- **One-page overview.** `viewerOverviewAvailable` is the single predicate (more than one page, or a series chapter with exactly one resolved page and nothing pending) behind both the selection's `overviewAvailable` and the reducer's overview state, so the dock never shows an overview toggle that does nothing, and a one-page chapter can switch reading mode (ADR 0173).

## Consequences

Reading with the controls hidden turns by tap; with them shown the first tap only hides them, so the first turn after a toggle costs one more tap. A tap turn lands a double-tap timeout after the lift. Two-page spreads, if added, must route through the same `turn` and spot tracking. Revisiting the edge width means `viewerGestureColumn`, which the seek and level gestures share. The page between chapters and its missing-chapter numbers are [0312](0312-a-transition-page-ends-each-chapter.md).

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTapZones.kt`: `viewerTapAction`, `ViewerTapTracker`, `viewerTapTracking`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaGestures.kt`: `viewerMediaGestures`, `mediaAccessibilityActions`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSwipeController.kt`: `turn`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaPage.kt`: `ViewerMediaPage`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerImageRenderer.kt`: `ViewerImageRenderer`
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
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a press that began with the chrome shown never shows it again (ADR 0254)`, `a press that made the chrome show does nothing more (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnOfferTest.kt`: `tap and TalkBack turns are offered on a still page of a chapter or a multi-page gallery (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `a still sample upgraded to an animation stops offering page turns (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `an animated sample replaced by a still offers page turns again (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `a still cover resolved into a GIF drops the cover's verdict (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `refreshed metadata on the shown picture keeps its motion verdict (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `a type that arrives for the shown picture keeps its motion verdict (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnRenditionTest.kt`: `the offer follows the shown picture through any run of replacements (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `the chrome counts as shown for a tap while the timeline stage still lags behind it (ADR 0254)`
- Left to prose: hardware behaviour (TalkBack announcements, the system back-gesture insets on a real device) and the emulator journeys `SeriesReaderJourneyTest` (tap turn, chrome-shown tap, the one-page overview) and `ViewerReadingModeJourneyTest` (tap turns in a feed gallery) run only on a device, where tests cannot carry a tag.

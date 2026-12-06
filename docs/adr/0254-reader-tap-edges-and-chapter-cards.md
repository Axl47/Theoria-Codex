# 0254. The reader turns pages by tapping its edges and says where a chapter ends

Status: Accepted

## Context

Reading a series or a multi-page gallery in paged mode needed a swipe for every page, and moving between chapters gave no sign that a chapter had ended, that another was missing from the listing, or that the series had ended (#296, #317). A tap is not a safe turn on its own: a drag that never locks a direction leaves a tap behind, the system Back gesture starts on the same edges, a zoomed page would be lost to a stray tap, and a finger on the controls means "hide them", not "turn".

## Decision

- **Where a tap turns.** `viewerTapAction` (pure) turns only for a still image on a series chapter or a gallery with several pages, read left to right or right to left, never a single feed image (feed posts need two or more resolved pages, or a count of two or more declared while the rest still resolves; a series chapter always qualifies), a page known to be motion (video, GIF, animated, not yet confirmed still, or a still-kind image the decoder turned out to animate; an unknown kind counts as still) or a vertical column. The outer columns of `viewerGestureColumn` turn toward their side (right to left swaps them); the centre toggles the controls. Every other case toggles the controls and never turns: the page is zoomed, the controls were visible when the finger went down, a second finger touched, the finger travelled at least the touch slop, or the down was inside the system back-gesture insets.
- **Tracking.** `viewerTapTracking` is a non-consuming Initial-pass tracker that records each gesture's down position, farthest travel (a second finger counts as infinite), whether the controls were visible and the back-gesture insets, because `onPress` sees no motion and a diagonal flick stays unlocked and unconsumed. `detectTapGestures` still owns tap, double tap and long press, so a double tap zooms and a long press holds or opens info without turning. The tracker includes historical samples and the lift position. The turn binds the press to the confirmed tap (a press farther than the slop from it only toggles), re-checks that the page is still active, and does nothing when auto-hide already hid the controls a press began with; the tap fires only after the double-tap timeout.
- **Same path as a swipe.** `ViewerSwipeController.turn` picks the target a swipe would and settles to it. At a gallery's last page the trailing tap does what a swipe does: the next chapter, or the limit feedback. TalkBack, where taps never toggle, gets "Next page" and "Previous page" custom actions on the active page wherever tap zones apply, and they call the same navigation whatever the controls show.
- **Missing chapters.** `missingChapters(previous, next)` is the whole numbers strictly between two chapter numbers (12 to 15 is 13..14, 12 to 12.5 none, 12.5 to 14 is 13, 12 to 14.5 is 13..14), none when either number is missing, negative (Mihon's `-1` means unnumbered) or the order is wrong. It returns ranges, so a listed number in the middle splits one (13, 15–16), and when more than 50 numbers would be named (`MAX_MISSING_CHAPTERS`) it names none, because date-like numbering is not a sequence; the work is bounded by the listing, with bounds checked before any integer conversion. `SeriesReader.session` computes it for each chapter against the one before it in the session and removes any whole number the series lists anywhere (collected once into a sorted set), so a reordered listing never calls a listed chapter missing; a remaining hole inside the range names nothing. The Viewer receives it as `ViewerSeries.Reading.missingBefore`.
- **Paged chapter card.** `ViewerChapterTransitions` watches the selection and starts a card only for a move from a chapter's last page, with its pages known, into the adjacent next chapter, by swipe, tap or auto-advance. A jump from the strip, scrubber or overview (`jump`) starts none, nor does skipping chapters or a backward move. The card shows "Finished" with the chapter's title, "Next" with the next title and, when `missingBefore` has the next chapter, "Missing chapter 13" or "Missing chapters 13–14". It waits while the next chapter's pages load and appears once they arrive or fail, lasts `VIEWER_CHAPTER_CARD_MS` or until the next touch-down (lifting the finger that committed the crossing keeps it), never consumes touches, and is a polite live region. It sits above the dock, or above the strip and scrubber while the controls show, and is held back, not dropped, while the overview, picture-in-picture, opening, returning or dismissing covers the Viewer. A crossing belongs to its Viewer session, is kept through the next chapter's resolution, including restoring its saved page, and ends on later navigation or dismissal; it needs the origin to be paged too. A jump's marker is spent on the next change of chapter in either reading mode, so it can never hide a later crossing. A forward swipe or tap on the last page of the last chapter, with no pages pending, shows "Finished" and "No next chapter" the same way. A vertical reader gets neither card.
- **Vertical.** The Next card names the missing chapters too, the last chapter's column ends on a "No next chapter" card, and a push up there does nothing (ADR 0168 amended).
- **One-page overview.** `viewerOverviewAvailable` is the single predicate (more than one page, or a series chapter with exactly one resolved page and nothing pending) behind both the selection's `overviewAvailable` and the reducer's overview state, so the dock never shows an overview toggle that does nothing, and a one-page chapter can switch reading mode (ADR 0173).

## Consequences

Reading with the controls hidden turns by tap; with them shown the first tap only hides them, so the first turn after a toggle costs one more tap. A tap turn lands a double-tap timeout after the lift. Two-page spreads, if added, must route through the same `turn` and spot tracking. Revisiting the edge width means `viewerGestureColumn`, which the seek and level gestures share.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTapZones.kt`: `viewerTapAction`, `ViewerTapTracker`, `viewerTapTracking`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaGestures.kt`: `viewerMediaGestures`, `mediaAccessibilityActions`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSwipeController.kt`: `turn`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransition.kt`: `ViewerChapterTransitions`, `viewerChapterCard`, `ViewerChapterTransitionCard`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGallery.kt`: `VerticalGalleryEndCard`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaOverview.kt`: `viewerOverviewAvailable`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/ChapterGaps.kt`: `missingChapters`
- `app/src/main/java/com/theoriacodex/app/series/SeriesReader.kt`: `session`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a tap lands on the action its row of the gesture table names, in both reading directions (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a tap on a side turns the page toward it, and the centre only toggles the chrome (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a tap while the chrome is shown only hides it, and so does a tap on a zoomed page (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a double tap, a swipe, a zoomed pan, a diagonal flick and a long press never turn by tap (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a page that is not a turnable still offers no tap zones (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `only a forward step from a chapter's last page into the next chapter starts a card (ADR 0254)`, `the chapter reached by a swipe finishing its own load keeps the card, and a vertical reader gets none (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a jump from the strip, scrubber or overview starts no card, and the next swipe still does (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `the card waits while the next chapter loads and appears once its pages arrive or fail (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a forward turn past the last page of the last chapter says the series ends, and only then (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a swipe from a chapter's last page shows the card with the missing chapter, which then fades (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a swipe past the last chapter says there is no next chapter (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `the Next card names the chapters missing before it (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerOverviewTest.kt`: `a series' one-page chapter offers the overview to the dock and the reducer alike, a loading one does not (ADR 0254)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/series/ChapterGapsTest.kt`: `the whole numbers strictly between two chapters are missing (ADR 0254)`, `a missing number needs both chapters to be numbered and in order (ADR 0254)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/series/ChapterGapsTest.kt`: `a number the series lists elsewhere is never reported missing, and holes split the range (ADR 0254)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/series/ChapterGapsTest.kt`: `numbering that is not a sequence names nothing and never allocates per number (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `a crossing survives its destination restoring a saved page beyond the first (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `leaving a vertical chapter into a paged one shows no card (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `over any history of moves, jumps, mode switches, sessions and hiding, a real crossing shows one card and a jump shows none (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChapterTransitionTest.kt`: `lifting the finger held through a crossing keeps the card, and the next touch-down dismisses it (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a page behind an extensionless address still turns by tap and by TalkBack (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `a move that first passes the touch slop on the lift does not turn (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a press that is not the confirmed tap only toggles the chrome (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapZonesTest.kt`: `a press that began with the chrome shown never shows it again (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTurnOfferTest.kt`: `a page offers tap and TalkBack turns only when it has several pages and its media stands still (ADR 0254)`, `a decoded animation counts as motion for a media its kind calls still (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTapEdgeGesturesTest.kt`: `the chrome counts as shown for a tap while the timeline stage still lags behind it (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSwipeAnimationTest.kt`: `two TalkBack page turns during one settle advance two pages (ADR 0254)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/series/ChapterGapsTest.kt`: `arbitrary numbering never throws and only names listed-free numbers between the chapters (ADR 0254)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesReaderTest.kt`: `a session hands the Viewer the chapters missing before each one, never naming a number the series lists (ADR 0254)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `the last chapter ends on a no-next-chapter card and a push up there opens nothing (ADR 0168, 0254)`
- Left to prose: hardware behaviour (TalkBack announcements, the system back-gesture insets on a real device) and the emulator journey `SeriesReaderJourneyTest` (tap turn, chrome-shown tap, the missing-chapter card, the one-page overview, the end of the series) run only on a device, where tests cannot carry a tag.

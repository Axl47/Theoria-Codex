# 0288. The Viewer's closing is one fact in the reducer's state

Status: Accepted

## Context

Two unrelated values covered the Viewer's exit. A flag on the screen said a dismissal had been asked for, and the shared return transition said the media was on its way back to its card. The flag was reset whenever the session changed, and clearing the session is a step of the dismissal itself, so between that step and the return the Viewer could be neither. The hold on Back ([0208](0208-viewer-holds-back-while-closing.md)) ended there and dropped the Back it was keeping.

[0208](0208-viewer-holds-back-while-closing.md) closed that gap for the ordinary exit by never suspending between the two steps. It stayed open for a Viewer with no card to return to, which never gets a return. Going to search, opening a creator whose feed the Viewer is using, and opening a post over the Viewer clear the session without asking for a dismissal, so they never set the flag and a Back pressed during their exit acted on the next screen.

## Decision

`ViewerUiState.closing` says the Viewer is on its way out. Only the reducer's package writes it:

| Event | `closing` afterwards |
| --- | --- |
| `PrepareDismiss` with a session | true; a second one changes nothing |
| `clearSession(retainPresentation = true)`, from any caller | true (`closingPresentation`) |
| `ReplaceSession` with the session already shown | unchanged |
| `ReplaceSession` with another session | false |
| `clearSession()` without keeping the picture | false, the state is empty |
| Anything else | unchanged |

A clear that keeps the picture always counts as closing, because every caller takes the Viewer off the Back stack in the same call. The picture stays up only until the Viewer leaves.

The screen reads the fact from its frame: `ViewerFrame.closing`, and `ViewerFrame.leaving` for closing or returning. The effect that sends `Dismiss` runs only while a session exists, so it stops once the route has acted.

The screen learns a new state at its next composition, and two things can happen before that: the pull-down that asked for the dismissal ends and would spring back, and a second Back commits and must be held ([0165](0165-viewer-back-hold-and-return-transition.md)). Input handlers therefore ask `ViewerControls.dismissing`, which is also true from the moment `requestDismiss` sends `PrepareDismiss`. `ViewerScreenState.dismissAsked` remembers that until the fact or the session changes. It is not observable state and draws nothing.

The route does not finish a pop that a closing Viewer is still waiting for, and `ViewerEffect.Dismiss` is not state the route reads. `handleViewerEffect` clears the session and pops in one call that cannot be interrupted, and a repeated `Dismiss` is ignored by the reducer without a session and by the route when its session is no longer current.

## Consequences

A path that clears the session is covered without knowing about Back. A Viewer recreated while it closes, such as by a rotation, sends `Dismiss` again and finishes.

Both recoveries become necessary if `ViewerRouteEffectCallbacks.onDismiss` starts to suspend, or if effects are collected somewhere that can drop them. A caller that clears the session, keeps the picture and leaves the Viewer on the Back stack would leave it deaf to Back, and must not use `closingPresentation`.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `ViewerUiState.closing`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerLifecycle.kt`: `prepareDismiss`, `closingPresentation`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreenState.kt`: `ViewerFrame.closing`, `ViewerFrame.leaving`, `ViewerControls.requestDismiss`, `ViewerControls.dismissing`, `ViewerScreenState.dismissAsked`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `clearSession`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPostPager.kt`: `viewerGestureHandler`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerFrameEffects.kt`: `ViewerBackHandlers`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRoute.kt`: `handleViewerEffect`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerLifecycleTest.kt`: `closing starts with PrepareDismiss and ends only with a new session (ADR 0288)`, `a session delivered again while closing keeps the Viewer closing (ADR 0288)`, `the picture kept for a leaving Viewer is closing, paused, and keeps its stream (ADR 0288)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `a pull that closes the Viewer leaves the media where it was let go (ADR 0288)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerClosingBackTest.kt`: `a second Back before the screen has drawn the closing Viewer is held, not dropped (ADR 0288)`
- Left to prose: that every caller keeping the picture also pops the Viewer. Each does so through its own navigation call, checked by the return and quick-Back journeys on the emulator.

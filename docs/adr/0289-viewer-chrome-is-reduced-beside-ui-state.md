# 0289. Whether the Viewer's controls show is reduced beside its UI state, not inside it

Status: Accepted

## Context

Whether the controls show was a field of `ViewerUiState`, so every tap that showed or hid them published a whole new state. The screen built its frame from a copy that always said "shown" and passed the real value around it, which kept the pages still, but the Viewer's own body read the value and recomposed on every toggle. Each toggle also ran the view model's save step, which encoded the window of post ids again to find nothing had changed.

## Decision

`ViewerChromeState` holds the fact. It is a second, small state next to `ViewerUiState`, produced by the same step and held by the same view model (`ViewerViewModel.chrome`).

It is not in `ViewerUiState`, because almost everything in the Viewer reads that state and almost nothing draws differently when the controls come and go. It is not on the screen either: the rules that move it belong to the reducer, a rotation would lose it, and the reducer needs it to close a panel that lives in the controls.

`reduceViewer` performs a whole step: it reduces the Viewer state, then derives the controls from the state before, the action and the state after (`following`). The view model, the tests and the benchmark fixture all call it, so they cannot differ. Delivering a session takes up to three reductions in the view model, which passes them as `finish`, so the controls are derived once, from the first state and the last.

| When | Controls afterwards |
| --- | --- |
| `ToggleChrome`, `SetChromeVisible` with a session | flipped, or as asked |
| A slideshow or Channel starts | hidden |
| A slideshow or Channel stops, for any reason, also in the step that started it | shown |
| `SetLocked(false)` | shown |
| `StartClip`, when the reducer accepts it | shown |
| Another session starts | shown, or hidden when it starts as a Channel |
| The same session is delivered again | unchanged |
| The session is cleared and its picture kept ([0288](0288-viewer-closing-is-reducer-state.md)) | hidden |
| The session is cleared without its picture | shown, the default |
| Anything else | unchanged |

`reduceViewerState` still takes the value as an input for one rule: hiding the controls closes a panel inside them. When no panel closes it returns the same state object, so a toggle publishes nothing and saves nothing.

The controls are not saved. They survive a rotation because the view model does, and come back shown after the process was killed.

`ViewerScreen` takes the state as a `State` object, and neither it nor its body reads it while composing. `rememberViewerChromeVisible` combines it with TalkBack, the lock, a clip, picture-in-picture, the opening, the return and the pull-down in one derived state. `ViewerChromeInsets` is the only wrapper that reads that value, for the two insets that depend on it. The parameter has no default, so a new caller cannot forget it and show controls that never move.

Two values that change together travel in two flows. The view model writes both back to back under its lock, the controls first. On the main thread both collectors run before the next frame composes, so no frame mixes them; two tests check this frame by frame for a slideshow starting and an unlock. An action sent from another thread could land a frame between the two writes. The rules are in the step, so the next frame is right, and with the controls written first a starting slideshow still never shows them.

## Consequences

A toggle costs the controls and nothing above them. A new rule about the controls goes in `following`, not at the place that causes it. A fixture that hosts `ViewerScreen` must step both states through `reduceViewer`.

If the frame tests ever see a mixed frame, the view model should publish one flow of the pair and the route split it with two derived states. Skipping would stay the same, because an unchanged `ViewerUiState` is the same object.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerChromeState.kt`: `ViewerChromeState`, `reduceViewer`, `following`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `reduceViewerState`, `closingChromePanel`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `ViewerViewModel.chrome`, `clearSession`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `ViewerScreen`, `rememberViewerChromeVisible`, `ViewerChromeInsets`, `rememberViewerChromeStage`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRoute.kt`: `ViewerRoute`
- `app/src/benchmarkRelease/java/com/theoriacodex/app/benchmark/BenchmarkFixtureActivity.kt`: `BenchmarkViewerFixture`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChromeToggleSkipTest.kt`: `a chrome toggle recomposes neither the Viewer screen nor its loaded body (ADR 0289)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChromeOwnerTest.kt`: `a chrome toggle publishes no new Viewer state (ADR 0289)`, `the controls a rotated Viewer shows are the ones it had (ADR 0289)`, `a session that starts as a Channel opens without the controls (ADR 0289)`, `a cleared session hides the controls over the picture it keeps and resets them without one (ADR 0289)`, `starting a slideshow never shows a frame with the slideshow running and the controls up (ADR 0289)`, `unlocking never shows a frame unlocked with the controls still hidden (ADR 0289)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerChromeStateTest.kt`: `showing and hiding the controls leaves the Viewer state alone (ADR 0289)`, `hiding the controls closes a panel that lives in them (ADR 0289)`, `a slideshow hides the controls when it starts, not while it runs (ADR 0289)`, `a slideshow that stops for any reason brings the controls back (ADR 0289)`, `a slideshow that starts and stops in one step leaves the controls showing (ADR 0289)`, `unlocking shows the controls and locking leaves them as they were (ADR 0289)`, `a clip shows the controls only when it can start (ADR 0289)`, `another session starts with the controls shown unless it starts as a Channel (ADR 0289)`, `the same session delivered again leaves the controls as they were (ADR 0289)`, `without a session no action moves the controls (ADR 0289)`
- Left to prose: that the benchmark fixture steps both states. Pull requests do not compile it; the release part on `main` does.

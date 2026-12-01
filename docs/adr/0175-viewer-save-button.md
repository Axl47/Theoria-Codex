# 0175. The Viewer's Save button saves to the top suggestion, never to a stale post's target, and cleans up its fan with the dock

Status: Accepted

## Context

The dock's Save button saves in one tap, offers Undo, and opens a hold-and-slide fan of other Codices. Suggestions are scored by walking the library, so they arrive after the post changes, and the dock can disappear (tap on media, picture-in-picture) mid-gesture.

## Decision

- The Viewer ranks suggestions, not the button: `ViewerSaveRanking` observes the current post and its neighbours whether or not the dock is showing, so paging to a ranked neighbour shows its target on the first frame. A new set of wanted posts is taken up after it holds for `SUGGESTION_SETTLE_MS` (250 ms), so flicking past posts ranks nothing, and newly wanted neighbours start only once the current post is ranked (those already taken up resume with the screen). A post that is no longer wanted stops being observed, its suggestions are dropped, and it waits for the pause again if it comes back.
- The Viewer observes nothing in picture-in-picture or below `STARTED`, apart from the loader's own short reuse window; what was already ranked stays. Tags that arrive after a post was ranked rank it again while the old answer stays up. Series have no Save button and rank nothing.
- `ViewerSaveRankings` belongs to `ViewerSaveContext`, so a new search starts empty and never shows the previous search's target. While a post has no suggestions the button shows the last current post's (`ViewerSaveRankings.of`), never an old answer for the same post. Suggestions are requested with one more entry than the fan shows because the button saves to the top one and the fan shows the next ones (`SAVE_MENU_CODICES + 1`, `drop(1)`). The fan lists suggestions only when they are this post's; otherwise only New and More.
- `viewerSaveButtonState`: a save of this post within `VIEWER_SAVED_UNDO_MS` (4 s) shows Saved (a clock read just before the save landed counts too). Until the suggestions are this post's (`ready`), the button shows the previous post's target so it does not flicker, but a tap opens the picker instead of saving, and whether the post is in every Codex is the previous post's answer until this one's arrive. Suggestions never include Likes, so with no target and the post in no Codex the profile has no Codex yet, and a tap names a new one.
- Once the post is in a Codex (`savedIn`, the best-scoring Codex holding it), the button shows a check and that Codex's name in the accent colour, never a check beside a Codex the post is not in. A tap still saves to the top suggestion, which then sits after the name as its cover with a plus; with no suggestion left, a tap opens the picker.
- Undo targets the record the button shows, not whichever save landed last, and runs undispatched so the removal is under way before the dock can leave and cancel its scope. A failed quick save falls back to the picker, which reports its own errors.
- `viewerSaveGestures` is keyed to the post and its `ViewerSaveContext`, so paging or a new search mid-hold cancels the gesture and closes the fan instead of saving to a target ranked for another post or search. The fan state is cleared when the button leaves composition or the gesture is cancelled, so nothing the dock opened outlives it. The button owns its pointer input, leaving the media's gestures untouched.
- `ViewerSaveFanState` lives in `ViewerScreenState` outside the dock, so the chrome auto-hide can see `holdsChrome` (fan open or Saved/Undo showing).
- The dock's test tag sits inside the cleared semantics, or clearing would drop it.

## Consequences

Any new save surface in the Viewer should key its gestures to the post and read suggestions through the `postId` check.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSaveButton.kt`: `ViewerSaveButton`, `ViewerSaveContext`, `ViewerSaveFanState`, `viewerSaveGestures`, `ViewerSaveHold`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSaveRankings.kt`: `ViewerSaveRankings`, `ViewerSaveRanking`, `SUGGESTION_SETTLE_MS`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/SaveSuggestionsByPost.kt`: `SaveSuggestionsByPost`, `ObserveSaveSuggestions`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreenChrome.kt`: `ViewerDockSaveRanking`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSaveButtonModel.kt`: `viewerSaveButtonState`, `savedIn`, `next`, `tapCommand`, `viewerSaveFanTargets`, `viewerSaveFanRelease`, `VIEWER_SAVED_UNDO_MS`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreenState.kt`: `ViewerScreenState.saveFan`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSaveButtonModelTest.kt`: `once saved the button names the Codex holding the post and keeps the next suggestion apart as the tap target (ADR 0175)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSaveRankingTest.kt`: `neighbours are ranked with the dock gone, so paging to one saves to its own Codex at once (ADR 0175)`, `the Viewer ranks the post on screen and its neighbours while its controls are hidden (ADR 0175)`, `neighbours wait until the current post is ranked (ADR 0175)`, `paging past posts faster than the settle pause ranks none of them (ADR 0175)`, `a post that stopped being ranked waits for the settle pause again (ADR 0175)`, `a neighbour that appears while the post stays current is ranked, and one left behind is dropped (ADR 0175)`, `returning to a post that stopped being ranked never saves to its old suggestion (ADR 0175)`, `a new search never saves to the Codex ranked for the previous one (ADR 0175)`, `tags that arrive after ranking rank the post again without blanking the button (ADR 0175)`, `nothing is ranked in picture-in-picture or while the screen is stopped (ADR 0175)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSaveButtonTest.kt`: `a search replaced mid-hold closes the fan without saving to the old search's Codex (ADR 0175)`
- Left to prose: post keying and fan cleanup predate this section and are covered by untagged tests in `ViewerSaveButtonModelTest.kt` and `ViewerSaveButtonTest.kt`.

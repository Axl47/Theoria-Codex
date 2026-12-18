# 0178. Viewer session state survives live updates of the same session, and series entries follow their own rules

Status: Accepted

## Context
The Viewer's pages grow while open (feed pagination, related shelf), and the owner outlives Activity and renderer attachment. Series sessions (chapters and episodes) differ from ordinary posts. Replacing state naively would reopen hidden chrome, end a slideshow, or reset a user's episode choices.

## Decision
- `replaceSession` in the reducer: a replacement for the same session keeps chrome visibility, a running slideshow, lock and fill-screen (only for a watched series), episode choices and the related branch. A different session starts from defaults.
- `ViewerSession.posts` are the launch payload and never change; the live list is `ViewerUiState.pages`. `onToggleLike` is a transient launch-owner action (cold restoration never invents a related-shelf owner); `saveQuery` is the applied query captured for contextual save ranking and is never inferred from another live route. A session rebuilt after process death takes it back from the recent search recorded under the session's own query hash, and has none without one.
- `ViewerSeries`: every rule for episodes hangs off `Watching` (or off media having streams where the rule is about media, as for prefetch). A series' entries are never collected: the top bar names the entry in place of the source, Like and Save are hidden, and the info sheet holds only Start over. `ViewerUiState.series` is kept by the presentation a closing Viewer retains so every rule reads one source after the session ended.
- `startingPlaybackMode`: a watched series always starts in `NEXT` mode (an episode goes on to the next one, never loops); otherwise the app's setting applies.
- A launch media index past the listing's media (for example a gallery link opened from its cover) waits as pending for the resolution (`toNewViewerPageState`).
- The Viewer's saved state holds only the compact identity and current selection; posts are process-local and ExoPlayer, decoders and launchers stay in renderers. `ViewerControlsState.slideshow` is session-only and never saved.
- `ViewerControlsState.locked` blocks media gestures and chrome while watching episodes and survives episode advance; `fillScreen` is kept separate from track choices so toggling never re-applies tracks.
- `ViewerRelatedBranch`/`includeRelatedPosts`: adding branch posts never changes which pages belong to the original feed, which the bottom strip shows. The original feed is `ViewerUiState.stream`, stored apart from the pages ([0282](0282-viewer-stream-membership-apart-from-pages.md)). `appendPosts` builds pages only for the appended posts, so a feed page costs what it adds.
- `recordVisiblePost` retains one-shot visibility admission and its write across renderer/Activity reattachment; a partial best-effort write must not become a duplicate lifetime event on reattachment, so `runCatchingPreservingCancellation` is used.
- The bottom strip asks the source for more posts (`ViewerAction.LoadMore`) at most once per original-feed size, and only while the source has more and no load is running (`rememberViewerLoadMore`).
- Slideshow: the hold is timed by `delay` and only drawn by an animation, so disabled system animations cannot shorten it; time spent in the background or with the screen off does not count, and the hold restarts on return (`ViewerSlideshowControl`).
- Post enrichment can fail independently of a working media URL, so on the current page a recoverable resolution failure whose selected media is already ready is recorded on the page but raises no media error (`resolutionFailed`).
- Each media keeps how its current load turned out: `ready`, or `failure`, the error its renderer reported; never both. A renderer reports a failure once, and a neighbouring page's often arrives while the swipe to it is still moving, so `reduceMediaFailed` keeps it on the media it names whether or not that media is selected, and `showingSelectedOutcome` shows it, with playback stopped, every time that media is selected. The failure goes when the media reports ready, when Retry raises its generation, and when the Viewer moves to another of its streams (`chooseStream`, `withLateStreams`). A page rebuilt from a lookup's answer or a new session starts without one.
- Selecting a page whose lookup failed for good shows that error again, with two limits. Media that is already ready stays uncovered, as `reduceMediaReady` drops the same error once the media shows: a saved post deleted at its source often still has a working file. Only the post's own image counts: an image that failed and fell back to the post's preview (`MediaDeliveryCandidate.previewFallback`, reported as `MediaReady.previewFallback`) is ready but leaves the lookup error shown, since the preview is not the file the lookup was for. Playback is not stopped, so that file plays when it is ready. A lookup that can be retried is not shown on selection, because `requestCurrentPageResolution` asks again when the page is reached.
- A page that left composition and comes back loads again under the same generation, and only the GIF renderer announces a new attempt, so the kept failure shows until that attempt reports ready; when it does, playback resumes unless the user explicitly paused it. Showing "failed, Retry" for a load that did fail was accepted over a loading report from every renderer.
- `ViewerAction.ResolutionCompleted.recovered`: the lookup asked again for media that failed while its page showed it; the load continues on the new media, so each media keeps its load generation (what a Retry started and what the load has tried) and a current page keeps its playback controls (paused stays paused).

## Consequences
Pagination and related-shelf loads never disturb what the user sees. Series behaviour is concentrated in `ViewerSeries`. Adding session-scoped controls means deciding whether they survive a live update in `replaceSession`.

## Applies to
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `replaceSession`, `appendPosts`, `includeRelatedPosts`, `toNewViewerPageState`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerPageOutcome.kt`: `reduceMediaFailed`, `reduceMediaReady`, `showingSelectedOutcome`, `resolutionFailed`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `ViewerMediaState.failure`, `ViewerControlsState`, `ViewerUiState.series`, `ViewerRelatedBranch`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerAction.kt`: `ResolutionCompleted`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSessionCoordinator.kt`: `ViewerSession`, `ViewerSeries`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`: `startingPlaybackMode`, `recordVisiblePost`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSlideshowControl.kt`: `ViewerSlideshowControl`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `rememberViewerLoadMore`

## Guarded by

- `app/src/test/java/com/theoriacodex/app/ui/routes/ViewerRestorationWorkflowTest.kt`: `a rebuilt search Viewer takes back the search its saves are ranked by (ADR 0178)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/PostMediaTest.kt`: `a Viewer plan names the candidates that only show the post's preview (ADR 0178)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerPageOutcomeTest.kt`: `a page that failed to load before it was selected shows its error once selected (ADR 0178)`, `swiping away from a failed page and back shows the failure again (ADR 0178)`, `a page that failed and then loaded shows no error when selected (ADR 0178)`, `a failure from an older load is not kept (ADR 0178)`, `Retry forgets the kept failure (ADR 0178)`, `choosing another episode stream forgets the old stream's failure (ADR 0178)`, `streams that join late keep a page's failure unless the Viewer switches to one of them (ADR 0178)`, `a page whose lookup failed for good shows that again when selected later (ADR 0178)`, `a lookup that failed for good neither covers nor pauses media that loads without it (ADR 0178)`, `a lookup that can be retried is not shown as failed on selection (ADR 0178)`, `only the post's own image clears its lookup error, never the preview it fell back to (ADR 0178)`, `a reselected failed video resumes playback when its reload reports ready, unless the user paused it (ADR 0178)`

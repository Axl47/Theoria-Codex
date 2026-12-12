# Viewer

The fullscreen pager a post opens into, one level per Viewer on the back stack: a pure reducer holds each level's
state, pages and gestures render it, and effects go back to the route. Players, the spool and GIF decoding are
[media.md](media.md); the cards it opens from and returns to are [feed.md](feed.md); destinations and the stack
around it are [shell.md](shell.md); series streams and chapters as they resolve are [series.md](series.md).

## Owns

- Each level's state: its launch session, the reducer and the ViewModel that runs it (`ViewerSession`,
  `reduceViewerState`, `ViewerViewModel`), and the route that claims the launch (`ViewerRoute`).
- Paging: the post and page pagers, the vertical reader, tap zones, the post strip, page scrubber and overview.
- Gestures and chrome: the recognizer, brightness and volume, staged chrome, the dock, Save, the accent, and the info
  sheet with the session's comments (`PostCommentsController`).
- Lookups and prefetch for the current page and its neighbours.
- Video pages: stream choice and recovery, tracks and subtitles, resume positions and frames, scrub previews, the
  media session, picture-in-picture, rotation and keep-screen-on; for episodes, progress and the next episode.
- Trails (fork levels over a Viewer), the queue, Play Next and the Channel.
- Leaving: the held Back, the dismiss drag and the return of media to its card.
- Not owned: player pools, the spool and decoders ([media.md](media.md)); adapters ([sources.md](sources.md)); the
  extension host and stream lookups ([series.md](series.md)); Codices and saving ([library.md](library.md)); the
  navigation stack ([shell.md](shell.md)); settings storage ([persistence.md](persistence.md)).

## Flow

1. Every caller launches through `launchViewer`, which leaves the session in one retained slot for the destination.
2. `ViewerRoute` claims that payload once, or after process death restores the saved ordered window, and binds the
   live feed the session may extend (`ViewerRouteLiveSourceState`).
3. `ViewerViewModel.onAction` runs `reduceViewerState` under its lock with the current time, publishes the state and
   saves its identity, then handles effects: lookups and queue consumption in the ViewModel, route effects in order
   through `handleViewerEffect`. Prefetch requests skip the reducer.
4. Each page hosts a renderer (image, GIF, animated WebP, video) that reports readiness, completion and failure back
   as actions (`viewerRendererEvents`).
5. A selection change looks up the current page, then its neighbours (`reconcileResolutionLookahead`), and queues
   their prefetch (`ViewerNavigationEffects`).
6. Dismiss pops without suspending; the media returns to its card while both destinations stay alive, and a Back
   pressed meanwhile is held and replayed once the Viewer is gone.

## Invariants

### State and launch

- The reducer is pure and is handed the time, so dwell and Channel rules run on virtual time in tests.
  [0259](../adr/0259-viewer-channel-advance-rules.md) [0217](../adr/0217-viewer-auto-advance-dwell.md)
- A replacement for the same session keeps chrome, the Channel, lock, fill-screen, episode choices and the related
  branch; another session starts from defaults. [0178](../adr/0178-viewer-session-state-rules.md)
- `ViewerSession.posts` is the launch payload and never changes; the live list is the state's pages, and appending
  builds pages only for the new posts. [0178](../adr/0178-viewer-session-state-rules.md)
- A cold rebuild is the saved ordered window, never a fresh feed; a live feed extends the session only while it
  shows the launch's query, filtered off the main thread. [0205](../adr/0205-viewer-route-session-and-effects.md)
- Route effects run in order against the state at delivery, one from another session is dropped (`isCurrentFor`), and
  manual retries finish in order. [0205](../adr/0205-viewer-route-session-and-effects.md)
- Every launch goes through `launchViewer` and states whether it saves context and reuses a Viewer on top; a trail
  fork saves none. [0197](../adr/0197-viewer-launch-and-trail.md) [0180](../adr/0180-viewer-trail-forks.md)

### Paging and gestures

- One recognizer above the pagers (`viewerGestures`) owns every one-finger gesture, with a fixed order of
  direction-lock rules. [0168](../adr/0168-viewer-gesture-recognizer.md)
- A release at 400 dp/s or more goes where it moves, a slower one commits past the commit fraction, and selection
  commits when the settle ends or a press catches it. [0179](../adr/0179-viewer-swipe-and-vertical-gallery.md)
- A vertical gallery selects only on scrolls the reader makes; the Viewer's own moves are instant.
  [0179](../adr/0179-viewer-swipe-and-vertical-gallery.md)
- An edge tap turns only a still page of a series chapter read horizontally, along the swipe's path
  (`ViewerSwipeController.turn`). [0254](../adr/0254-reader-tap-edges-and-one-page-overview.md)
- Reading mode is the gallery's, else the global one; one page reads left to right except a series' one-page
  chapter; Vertical needs still pages (`readingModeOf`). [0173](../adr/0173-viewer-reading-modes-and-navigation.md)
- One predicate decides whether a post has an overview (`viewerOverviewAvailable`), for dock and reducer alike.
  [0254](../adr/0254-reader-tap-edges-and-one-page-overview.md)
- A change of post eases the strip's slot widths and centering together; the page scrubber turns the page once,
  on release, and loads previews only once the finger rests. [0172](../adr/0172-viewer-page-strip-and-scrubber.md)

### Chrome

- Chrome shows in stages a frame apart and hides at once, with no fade-out; only a tap opens it.
  [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- `ViewerFrame` and `ViewerControls` stay the same objects across a toggle and read visibility through state
  (`ViewerFrame.chromeVisible`), so a toggle recomposes only its readers.
  [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- The accent is one producer read only while drawing; neighbours' tints come from the image cache, never the network.
  [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- The Viewer, not the button, ranks Save's suggestions per post, and a save never goes to a target ranked for
  another post or search. [0175](../adr/0175-viewer-save-button.md)

### Lookups and prefetch

- Prefetch warms the page's own request; only neighbours one page away are decoded into memory.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md)
- Speculative work (prefetch, neighbour lookups, first comment pages) waits for the first media to show, or 1.5 s.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md) [0076](../adr/0076-post-comments-controller.md)
- Lookups go current page first, then adjacent posts; while a series is watched, only the episode on screen and,
  near its end, the next (`viewerNextEpisodeLeadMs`). [0170](../adr/0170-viewer-image-loading-and-prefetch.md)
  [0228](../adr/0228-episode-fast-start.md)
- A stream the shared cache does not keep (an episode, HLS, DASH) never loads ahead of a swipe; the media decides
  (`readsAheadFreely`), not the source. [0181](../adr/0181-viewer-video-surface-rules.md)
- Readiness belongs to one media key and load generation, so a gallery's cover swaps for page one in place.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md)

### Video pages

- A page picks its stream once, reading the metered-network check then; the poster stands in only for a start at 0.
  [0181](../adr/0181-viewer-video-surface-rules.md)
- Subtitles draw in a Viewer-owned view outside the video frame, so zoom never clips them.
  [0181](../adr/0181-viewer-video-surface-rules.md)
- A decoder error retries in place once, an episode stream asks for fresh links once per ask, and a load falls back
  at most three times, never off a stream picked by hand (`ViewerVideoRecovery`).
  [0167](../adr/0167-viewer-episode-playback.md)
- The user's track choice applies to every followed episode player; only Off turns subtitles off.
  [0167](../adr/0167-viewer-episode-playback.md)
- The media session belongs to the current Viewer: play and pause only, no repeat or item moves, closed below started.
  [0167](../adr/0167-viewer-episode-playback.md) [0228](../adr/0228-episode-fast-start.md)
- Scrub previews come from a paused video-only player, only for single-file progressive streams.
  [0176](../adr/0176-viewer-scrub-preview-player.md)
- Every Viewer GIF renders on one shared thread into two alternating bitmaps; the shown one is never written.
  [0169](../adr/0169-viewer-gif-frame-rendering.md)
- Only `viewerKeepsScreenOn` keeps the screen on, from whether a player actually plays, never the reducer's intent.
  [0211](../adr/0211-viewer-owns-keep-screen-on.md)
- Content never rotates the Viewer; rotate and the rotation lock are the only manual controls.
  [0174](../adr/0174-viewer-rotation-pip-and-system-controls.md)
- Brightness carries across Viewers for the app session; a remembered volume returns for video only.
  [0171](../adr/0171-viewer-level-controls.md)

### Episodes

- A watched session keeps every episode's position, and a player reports only once it has reached its start; a
  start within 5 s of the end starts over. [0177](../adr/0177-viewer-episode-resume-positions.md)
- Progress is reported on an interval and at every stop, only while a series is watched.
  [0167](../adr/0167-viewer-episode-playback.md)
- Streams join as they resolve; a joining server keeps the player, fresh links replace it (`ViewerVideoKey`).
  [0228](../adr/0228-episode-fast-start.md)
- The next episode buffers in the current player's playlist only when it has no saved position, and its page claims
  the parked player within 2 s (`ViewerEpisodeHandoff`). [0228](../adr/0228-episode-fast-start.md)
- Subtitle size is a saved setting; the delay lasts the session and shifts only the text renderer's clock.
  [0224](../adr/0224-subtitle-size-and-delay.md)

### Play Next, Channel and queue

- Outside episodes, Play Next holds every post for the slideshow interval and moves on only at the end of a
  play-through; a move backwards holds it until a forward one. [0217](../adr/0217-viewer-auto-advance-dwell.md)
- The Channel advances on one deadline at a time, tied to a visit; it skips what cannot play and stops when the user
  acts. [0259](../adr/0259-viewer-channel-advance-rules.md)
- The queue is one in-memory list per app run and profile, consumed only by the Viewer on top; posts already shown
  keep their order. [0260](../adr/0260-viewer-queue-placement-and-ownership.md)

### Trails

- A level runs at most one fork, cancels it when the user pages away, and opens it only over the post it was asked
  from (`stillOver`). [0180](../adr/0180-viewer-trail-forks.md)
- Removing a step replays the later tag steps one at a time through the ordinary fork path.
  [0217](../adr/0217-trail-steps-removed-and-added-by-hand.md)

### Leaving

- A Back pressed while the Viewer closes is held at overlay priority and replayed once, after the Viewer leaves
  composition. [0165](../adr/0165-viewer-back-hold-and-return-transition.md)
  [0208](../adr/0208-viewer-holds-back-while-closing.md)
- Dismissal never suspends: the route clears the session, pops and begins the return without yielding.
  [0208](../adr/0208-viewer-holds-back-while-closing.md)
- Both destinations stay alive while media returns, and a covered level's playback stops as it is covered.
  [0165](../adr/0165-viewer-back-hold-and-return-transition.md) [0197](../adr/0197-viewer-launch-and-trail.md)
- A closing Viewer keeps presenting its last session, so pages, players and positions stay put for the return.
  [0165](../adr/0165-viewer-back-hold-and-return-transition.md) [0177](../adr/0177-viewer-episode-resume-positions.md)

## Threading and lifetime

- One `ViewerViewModel` per level, in that destination's ViewModel store. `ViewerViewModel.onAction` reduces under
  its lock and runs effects after releasing it, so a collector reporting back sees one consistent state.
- Lookups, prefetch and comment pages run in the ViewModel's scope and end with the level. An episode's recovery
  lookup runs in its player's coroutine, so leaving the page cancels it; an image's runs in the route's scope.
- Route effects run in the route's composition scope; work a dismissal need not wait for runs in the shell's scope.
- A fork runs in its level's scope (`ViewerTrailForks`), through hidden chrome or a closed sheet, until the level
  closes or the user pages away.
- GIF frames render on one shared thread; scrub previews are driven from the main thread.
- `ViewerVideoPositionStore` sits in the ViewModel store, so a level covered by a fork resumes its videos.
- `ViewerQueue` lives in the app container for the app run; `ViewerSessionLevels` lives as long as the process.
- `ViewerCoveredLifecycle` caps a covered level at created; a destroyed host always wins.

## Saved data

- Each level saves only its compact identity and selection (`ViewerSavedStateKeys`): session id, query hash, stream
  key, the ordered window of post ids, the selected post and media index. Posts, players and decoders are
  process-local, and the Channel is never saved.
- Each trail entry saves its ancestors' labels and entry ids, and any step replay still pending.
- The rotation lock, playback mode, subtitle size and default video quality are settings
  ([persistence.md](persistence.md)); subtitle size is written only when it is not 100 %.
- Episode progress goes to the series store ([series.md](series.md)); visible posts and media progress go to History,
  without offline locations, and a trail's History origin is kept by name.
- Not saved: the queue, brightness and volume, the subtitle delay, resume frames.

## More decisions

- Related shelves and recommendation branches: [0077](../adr/0077-related-shelf.md)
- Info sheet targets and series entries' sheets: [0173](../adr/0173-viewer-reading-modes-and-navigation.md)
- Comment loading, kept replies and linked comments: [0076](../adr/0076-post-comments-controller.md)
- Launch callers: creator pages, shared links, For You, statistics posts: [0197](../adr/0197-viewer-launch-and-trail.md)
- Rotation hold, lock placement and picture-in-picture params:
  [0174](../adr/0174-viewer-rotation-pip-and-system-controls.md)
- Resume frames and quality: [0181](../adr/0181-viewer-video-surface-rules.md); stream order and track defaults:
  [0167](../adr/0167-viewer-episode-playback.md)
- Scrub frame matching and release seeks: [0176](../adr/0176-viewer-scrub-preview-player.md)
- Subtitle tuning panel and the delayed text renderer: [0224](../adr/0224-subtitle-size-and-delay.md)
- Trail queries, chips, step menus and the add sheet: [0180](../adr/0180-viewer-trail-forks.md),
  [0217](../adr/0217-trail-steps-removed-and-added-by-hand.md)

## Code map

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/`: `reduceViewerState`, `ViewerUiState`,
  `ViewerAction`, `ViewerControlsState`, `ViewerChannel`, `ViewerDwell`, `ViewerQueueState`, `ViewerEpisodeChoice`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerViewModel.kt`, `ViewerSessionCoordinator.kt`:
  `ViewerViewModel`, `ViewerViewModel.onAction`, `ViewerSavedStateKeys`, `reconcileResolutionLookahead`,
  `viewerNextEpisodeLeadMs`, `ViewerSession`, `ViewerSession.posts`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`, `ViewerScreenState.kt`,
  `ViewerFrameEffects.kt`: `ViewerLoadedScreen`, `ViewerFrame`, `ViewerFrame.chromeVisible`, `ViewerControls`,
  `ViewerNavigationEffects`, `ViewerHeldBackHandler`, `viewerKeepsScreenOn`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerRendererContract.kt`, `ViewerImageRenderer.kt`,
  `ViewerGifFrameRenderer.kt`: `viewerRendererEvents`, `ViewerImageRenderer`, `ViewerGifFrameRenderer`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSwipeController.kt`, `ViewerSwipeNavigation.kt`,
  `ViewerVerticalGallery.kt`, `ViewerReadingMode.kt`: `ViewerSwipeController.turn`, `viewerSwipeDecision`,
  `ViewerVerticalGallery`, `readingModeOf`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaGestures.kt`, `ViewerTapZones.kt`,
  `ViewerLevelControls.kt`, `ViewerMediaOverview.kt`: `viewerGestures`, `viewerTapAction`, `ViewerSessionLevels`,
  `viewerOverviewAvailable`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPostStrip.kt`, `ViewerPageScrubber.kt`,
  `ViewerSaveButton.kt`, `ViewerInfoSheet.kt`: `ViewerStripMotion`, `ViewerPageScrubber`, `ViewerSaveButton`,
  `PostInfoSheet`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPrefetchPlanner.kt`,
  `ViewerPlatformPrefetcher.kt`: `planAdjacentViewerPrefetch`, `prefetchViewerMedia`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayer.kt`, `ViewerVideoRecovery.kt`,
  `ViewerVideoPositions.kt`, `ViewerNextEpisode.kt`: `ViewerVideoPlayer`, `ViewerVideoRecovery`, `ViewerVideoKey`,
  `ViewerVideoPositions`, `ViewerVideoPositionStore`, `ViewerNextEpisode`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ScrubPreviewPlayer.kt`, `ViewerRotation.kt`,
  `ViewerAutoPictureInPicture.kt`: `ScrubPreviewPlayer`, `ViewerRotationState`, `ViewerAutoPictureInPicture`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerChannelEffects.kt`, `ViewerQueue.kt`,
  `ViewerTrailForks.kt`, `ViewerReturnTransition.kt`: `ViewerChannelEffects`, `ViewerQueue`, `ViewerTrailForks`,
  `ViewerReturnLifetime`, `ViewerCoveredLifecycle`
- `app/src/main/java/com/theoriacodex/app/ui/routes/`, `trails/`, `TheoriaViewerLaunch.kt`: `ViewerRoute`,
  `ViewerRouteLiveSourceState`, `handleViewerEffect`, `isCurrentFor`, `openTrail`, `stillOver`, `ViewerLevel`,
  `launchViewer`
- `app-logic/src/main/kotlin/com/theoriacodex/app/comments/`: `PostCommentsController`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/`: `ViewerEpisodeHandoff`, `readsAheadFreely`

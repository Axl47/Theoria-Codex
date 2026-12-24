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
3. `ViewerViewModel.onAction` runs `reduceViewer` under its lock with the current time, publishes the Viewer state and
   the controls' state and saves the level's identity, then handles effects: lookups and queue consumption in the
   ViewModel, route effects in order through `handleViewerEffect`. Prefetch requests skip the reducer.
4. Each page hosts a renderer (image, GIF, animated WebP, video) that reports readiness, completion and failure back
   as actions (`viewerRendererEvents`).
5. A selection change looks up the current page, then its neighbours (`reconcileResolutionLookahead`), and queues
   their prefetch (`ViewerNavigationEffects`).
6. Dismiss pops without suspending; the media returns to its card while both destinations stay alive, and a Back
   pressed meanwhile is held and replayed once the Viewer is gone.
7. Settled media pagers never select; `ViewerSwipeController` commits. Their pages are `ViewerUnits`, not media. [0328](../adr/0328-spreads-pair-only-still-portrait-pages.md) [0342](../adr/0342-a-spread-is-read-and-fetched-as-one-screen.md)

## Invariants

### State and launch

- The reducer is pure and is handed the time, so every automatic advance runs on virtual time in tests.
  [0259](../adr/0259-viewer-channel-advance-rules.md)
  [0281](../adr/0281-play-next-advances-on-the-channels-visit-clock.md)
- A replacement for the same session keeps chrome, the Channel, lock, fill-screen, episode choices and the related
  branch; another session starts from defaults. [0178](../adr/0178-viewer-session-state-rules.md)
- `ViewerSession.posts` is the launch payload and never changes. Pages only grow and never move; which posts the feed
  supplies, and their order, is `ViewerUiState.stream`, so a queued post the feed later lists takes the feed's place
  for it without a second page. [0178](../adr/0178-viewer-session-state-rules.md)
  [0282](../adr/0282-viewer-stream-membership-apart-from-pages.md)
- A media's load failure stays on that media, selected or not, until it reports ready, Retry runs or another stream is
  chosen; media that is already ready is never covered by a failed lookup, and only a changed file starts over after a
  refresh. [0178](../adr/0178-viewer-session-state-rules.md) [0259](../adr/0259-viewer-channel-advance-rules.md)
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
- A vertical gallery selects only on scrolls the reader makes; the Viewer's own moves are instant; a page lays out at its file's
  size once on the device. [0179](../adr/0179-viewer-swipe-and-vertical-gallery.md) [0345](../adr/0345-vertical-pages-lay-out-at-their-files-size.md)
- An edge tap turns only a still page of a series chapter or multi-page gallery read horizontally, along the swipe's
  path (`ViewerSwipeController.turn`); still means the last decoded rendition does not animate. [0254](../adr/0254-reader-tap-edges-and-one-page-overview.md)
- A paged chapter ends on one transition page the selection never enters; it records and prefetches nothing.
  [0312](../adr/0312-a-transition-page-ends-each-chapter.md)
- Reading mode is the gallery's, else the global one; one page reads left to right except a series' one-page
  chapter; Vertical needs still pages (`readingModeOf`). Page layout is the series', else the gallery's. [0173](../adr/0173-viewer-reading-modes-and-navigation.md), [0328](../adr/0328-spreads-pair-only-still-portrait-pages.md)
- One predicate decides whether a post has an overview (`viewerOverviewAvailable`), for dock and reducer alike.
  [0254](../adr/0254-reader-tap-edges-and-one-page-overview.md)
- A change of post eases the strip's slot widths and centering together; the page scrubber turns the page once,
  on release, and loads previews only once the finger rests. [0172](../adr/0172-viewer-page-strip-and-scrubber.md)

### Chrome

- Chrome shows in stages a frame apart and hides at once, with no fade-out.
  [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- `ViewerChromeState` says whether the controls show. `reduceViewer` derives it beside the Viewer state: starting a
  slideshow or Channel hides them, and any stop, an unlock or a clip shows them.
  [0289](../adr/0289-viewer-chrome-is-reduced-beside-ui-state.md)
- One clock hears all input (`ViewerActivityClock`) and restarts the wait before the controls hide and the idle release
  of the screen; it never opens hidden controls. A new window over the Viewer must feed it.
  [0211](../adr/0211-viewer-owns-keep-screen-on.md) [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- `ViewerFrame` and `ViewerControls` stay the same objects across a toggle and only `ViewerFrame.chromeVisible` reads
  visibility, so a toggle recomposes only its readers. [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
  [0289](../adr/0289-viewer-chrome-is-reduced-beside-ui-state.md)
- The accent is one producer read only while drawing; neighbours' tints come from the image cache, never the network.
  [0166](../adr/0166-viewer-chrome-layout-and-selection.md)
- The Viewer, not the button, ranks Save's suggestions per post, and a save never goes to a target ranked for
  another post or search. [0175](../adr/0175-viewer-save-button.md)

### Lookups and prefetch

- Prefetch warms the page's own request at the location the page reads first; only neighbours one page away are decoded into memory.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md)
- Speculative work (prefetch, neighbour lookups, first comment pages) waits for the first media to show, or 1.5 s.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md) [0076](../adr/0076-post-comments-controller.md)
- Lookups go current page first, then adjacent posts; while a series is watched, only the episode on screen and,
  near its end, the next (`viewerNextEpisodeLeadMs`). [0170](../adr/0170-viewer-image-loading-and-prefetch.md)
  [0228](../adr/0228-episode-fast-start.md)
- A chapter whose pages are pending is looked up by the resolver alone: its failed cover asks no media recovery.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md)
- A stream the shared cache does not keep (an episode, HLS, DASH) never loads ahead of a swipe; the media decides
  (`readsAheadFreely`), not the source. [0181](../adr/0181-viewer-video-surface-rules.md)
- Readiness belongs to one media key and load generation, so a gallery's cover swaps for page one in place.
  [0170](../adr/0170-viewer-image-loading-and-prefetch.md)

### Video pages

- A page's stream follows the network until the page is current, then stays while it plays; the poster stands in only
  for a start at 0, never for an episode, which spins on black from its lookup on. [0181](../adr/0181-viewer-video-surface-rules.md), [0322](../adr/0322-renditions-follow-the-network-until-played.md)
- Subtitles draw outside the video frame, so zoom never clips them. Dialogue rests 4 % of the video up and lifts
  above the controls or Unlock; a cue its file places stays there. [0181](../adr/0181-viewer-video-surface-rules.md)
- A decoder error retries in place once, an episode stream asks for fresh links once per ask, and a load falls back
  at most three times, never off a stream picked by hand (`ViewerVideoRecovery`).
  [0167](../adr/0167-viewer-episode-playback.md)
- The user's track choice applies to every followed episode player, and to each item as it is prepared, so a queued
  episode starts on it; only Off turns subtitles off. [0167](../adr/0167-viewer-episode-playback.md) [0343](../adr/0343-track-choice-applies-as-items-are-prepared.md)
- The media session belongs to the current Viewer: play and pause only, no repeat or item moves, closed below started.
  [0167](../adr/0167-viewer-episode-playback.md) [0228](../adr/0228-episode-fast-start.md)
- Scrub previews come from a paused video-only player, only for single-file progressive streams.
  [0176](../adr/0176-viewer-scrub-preview-player.md)
- Each decoded GIF draws on its own serial lane into two alternating bitmaps; the shown one is never written.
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
- The next episode buffers behind the current one, if it has no saved position. The player rolls on into it only when
  the reducer would go there (`rollsOn`); the next page claims the player within 2 s and shows the old page's last picture until its own first frame. [0228](../adr/0228-episode-fast-start.md)
- Subtitle size is a saved setting; the delay lasts the session and shifts only subtitles: the text renderer's clock,
  and, for a subtitle rendition inside an HLS or DASH stream, where that rendition loads from.
  [0224](../adr/0224-subtitle-size-and-delay.md)

### Play Next, Channel and queue

- Play Next runs on the Channel's visit clock: a clip or animation leaves at the end of the first loop that ends at
  least the slideshow interval after it was ready, a still rests, and what fails is skipped.
  [0281](../adr/0281-play-next-advances-on-the-channels-visit-clock.md)
- A move backwards or a run of failures holds Play Next until a forward move; a pause stops its clock until the user
  resumes. [0281](../adr/0281-play-next-advances-on-the-channels-visit-clock.md)
- An advance has one deadline at a time, tied to a visit; a panel or a finger down suspends it, and a Channel stops
  when the user acts; the press that stops it does nothing else. A spread is one stay. [0259](../adr/0259-viewer-channel-advance-rules.md)
  [0281](../adr/0281-play-next-advances-on-the-channels-visit-clock.md)
- The queue is one in-memory list per app run and profile, consumed only by the Viewer on top, whose Up next chip opens
  the same sheet as a post's menu, as a panel. A played post keeps its place, and the feed goes on after it.
  [0260](../adr/0260-viewer-queue-placement-and-ownership.md)

### Trails

- A level runs at most one fork, cancels it when the user pages away, and opens it only over the post it was asked
  from (`stillOver`). [0180](../adr/0180-viewer-trail-forks.md)
- Removing a step replays the later tag steps one at a time through the ordinary fork path.
  [0329](../adr/0329-trail-steps-removed-and-added-by-hand.md)
- Open in Search pushes a search entry of its own, which keeps its query and scroll in its saved state, so Back returns
  to the Viewer and Home keeps its search. [0329](../adr/0329-trail-steps-removed-and-added-by-hand.md)

### Leaving

- A Back pressed while the Viewer closes is held at overlay priority and replayed once, after the Viewer leaves
  composition. [0165](../adr/0165-viewer-back-hold-and-return-transition.md)
  [0208](../adr/0208-viewer-holds-back-while-closing.md)
- `ViewerUiState.closing` is the one fact that the Viewer is leaving: only the reducer writes it, and only another
  session ends it. A clear that keeps the picture must also take the Viewer off the Back stack.
  [0288](../adr/0288-viewer-closing-is-reducer-state.md)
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
- GIF frames render on a lane per decoded GIF; scrub previews are driven from the main thread.
- `ViewerVideoPositionStore` sits in the ViewModel store, so a level covered by a fork resumes its videos.
- `ViewerQueue` lives in the app container for the app run; `ViewerSessionLevels` lives as long as the process.
- A covered level is capped at created; a destroyed host always wins. [0350](../adr/0350-app-owned-back-stack.md)

## Saved data

- Each level saves only its compact identity and selection (`ViewerSavedState`): session id, query hash, stream key,
  the ordered window of post ids, the selected post and media index, and an episode's position. Posts, players and
  decoders are process-local, and neither the Channel nor the controls' visibility is saved.
- Each trail entry saves its ancestors' labels and entry ids, and any step replay still pending.
- The rotation lock, playback mode, subtitle size and default video quality are settings
  ([persistence.md](persistence.md)); subtitle size is written only when it is not 100 %.
- Episode progress goes to the series store ([series.md](series.md)); visible posts and media progress go to History,
  without offline locations, and a trail's History origin is kept by name.
- Not saved: the queue, brightness and volume, the subtitle delay, resume frames.

## More decisions

- Related shelves and recommendation branches: [0077](../adr/0077-related-shelf.md)
- Also decided in records linked above: info sheet targets [0173](../adr/0173-viewer-reading-modes-and-navigation.md);
  linked comments [0076](../adr/0076-post-comments-controller.md); launch callers
  [0197](../adr/0197-viewer-launch-and-trail.md); picture-in-picture params
  [0174](../adr/0174-viewer-rotation-pip-and-system-controls.md); resume frames and quality
  [0181](../adr/0181-viewer-video-surface-rules.md); stream order and track defaults
  [0167](../adr/0167-viewer-episode-playback.md); scrub frame matching
  [0176](../adr/0176-viewer-scrub-preview-player.md); trail chips and menus [0180](../adr/0180-viewer-trail-forks.md)
  [0329](../adr/0329-trail-steps-removed-and-added-by-hand.md)

## Code map

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/`: `reduceViewer`, `reduceViewerState`,
  `ViewerUiState`, `ViewerUiState.stream`, `ViewerUiState.closing`, `ViewerChromeState`, `ViewerAction`,
  `ViewerControlsState`, `ViewerChannel`, `ViewerQueueState`, `ViewerEpisodeChoice`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/`: `ViewerViewModel`, `ViewerViewModel.onAction`,
  `ViewerSavedState`, `ViewerPrefetchCoordinator`, `reconcileResolutionLookahead`, `viewerNextEpisodeLeadMs`,
  `ViewerSession`, `ViewerSession.posts`, `viewerPostNavigation`, `ViewerLoadedScreen`, `ViewerFrame`,
  `ViewerFrame.chromeVisible`, `ViewerControls`, `ViewerNavigationEffects`, `ViewerActivityClock`,
  `viewerKeepsScreenOn`, `viewerRendererEvents`, `ViewerImageRenderer`, `ViewerGifFrameRenderer`,
  `ViewerSwipeController.turn`, `viewerSwipeDecision`, `ViewerChapterCard`, `ViewerVerticalGallery`, `readingModeOf`, `viewerGestures`,
  `viewerTapAction`, `ViewerSessionLevels`, `viewerOverviewAvailable`, `ViewerStripMotion`, `ViewerPageScrubber`, `ViewerUnits`,
  `ViewerSaveButton`, `PostInfoSheet`, `viewerPrefetchAction`, `prefetchViewerMedia`, `ViewerVideoPlayer`,
  `ViewerVideoRecovery`, `ViewerVideoKey`, `ViewerVideoPositions`, `ViewerVideoPositionStore`, `ViewerNextEpisode`, `rollsOn`,
  `ScrubPreviewPlayer`, `ViewerRotationState`, `ViewerAutoPictureInPicture`, `ViewerChannelEffects`, `ViewerQueue`,
  `ViewerUpNextChip`, `ViewerTrailForks`, `ViewerReturnLifetime`, `ViewerSharpLayer`, `ViewerSharpWindows`
- `app/src/main/java/com/theoriacodex/app/ui/routes/`, `trails/`, `TheoriaViewerLaunch.kt`: `ViewerRoute`,
  `ViewerRouteLiveSourceState`, `handleViewerEffect`, `isCurrentFor`, `openTrail`, `stillOver`, `ViewerLevel`, `launchViewer`
- `app-logic/src/main/kotlin/com/theoriacodex/app/comments/`: `PostCommentsController`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/`: `ViewerEpisodeHandoff`, `playsNextEpisode`, `readsAheadFreely`

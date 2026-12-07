# 0259. A Channel advances on reducer deadlines tied to a visit, skips what cannot play, and stops when the user acts

Status: Accepted

## Context

A lean-back Channel plays a Codex, Smart Codex, For You lane or Saved Search through the Viewer, moving on by itself across stills, GIFs, animated WebP, ugoira and videos. The slideshow it grew from stalled on media that never loaded, never completed or failed, stopped at the end of the loaded page of a live feed, and let late player callbacks act on whatever post was current when they arrived: a post id, load generation and timestamp cannot tell a revisit, a gate closing and reopening, or a stopped Channel apart.

## Decision

- The Channel is the Viewer's slideshow (`ViewerControlsState.slideshow`); Play Next keeps ADR 0217. Its facts are reducer state (`ViewerChannel`), and `reduceViewerState` takes the time, so the rules are pure and tested on virtual time.
- `ViewerUiState.visit` is a monotonic number the reducer raises once per effective change of what the Channel may act on: session, selected media, load generation, Channel on or off, and, while the Channel runs, the gate opening or closing (`settled`). A deadline carries the visit it was computed for, and a deadline from another visit never moves the page. A completion carries only what its renderer is built with, the media key and load generation, because a renderer cannot know visits; it counts only when that media is current and ready, the gate is open, and the current visit's ready-anchored dwell has passed. Media that stops being ready, as when a lookup replaces the file, drops that anchor and takes a new one when the new file is ready. An end that does not count replays a one-shot that is still playing.
- The gate is open when no `ViewerBlocker` is set (the Viewer hidden: paused outside picture-in-picture, stopped, uncomposed, under App Lock or a covering level; a finger down), no panel is open and the overview is closed. `HIDDEN` is set synchronously on `ON_PAUSE` outside picture-in-picture, on `ON_STOP` and on dispose, and cleared on the first frame at which the Viewer is resumed, or started in picture-in-picture, read again on that frame (`ViewerChannelEffects`). A Channel keeps playing in the picture-in-picture window, and the Viewer there keeps the queue. A closed gate has no deadline, and a completion behind it replays.
- One deadline at a time (`channelDeadline`), driven by `ViewerChannelEffects`' clock sending `AdvanceDue`: media not ready skips after `VIEWER_CHANNEL_LOAD_MS` from its selection (a reload or a lost frame does not renew it); a still, or an animation that decoded as a still (`DecodedStill`, sent by the image renderer when an animated candidate yields a still frame), finishes `VIEWER_SLIDESHOW_IMAGE_MS` after it is ready; an animation finishes at the end of the first loop that ends at least that long after it was ready, with no loop cap (videos repeat in the player and finish on a loop report); a clip with a known length that stops reporting is skipped at twice its length plus `VIEWER_CHANNEL_STALL_SLACK_MS`, and one without a known length finishes after `VIEWER_CHANNEL_UNTIMED_MS`. Any error on the current media, which renderers report only after their own recovery is spent, and a failed lookup skip at once.
- A finished visit moves to the next page of the post, or the next post in queue order; a failed lookup skips the whole post. With nothing next, a live feed that can still grow is asked again and waited on for `VIEWER_CHANNEL_WAIT_MS` (`SourceChanged`, reported after the same snapshot's posts are appended); otherwise, or after `VIEWER_CHANNEL_MAX_FAILURES` failures in a row, the Channel stops and shows the controls, with no message.
- The user always wins: pressing the media, touching the timeline, pausing, starting a Back gesture (a cancelled one leaves it stopped), dismissing and a new session stop the Channel and show the controls; a finger down suspends it and letting go restarts the current dwell. Starting a Channel restarts animated media from its first frame, so a resumed tail never counts as a pass.

## Consequences

A Channel never depends on a renderer to complete: every state has a deadline or waits on the user. Stated limit: a completion emitted during an earlier visit of the same media and generation is indistinguishable from a fresh one. It can move the page only if it is delivered after the user left the post, came back, and stayed through the full dwell; every renderer delivers within one main-thread dispatch, so this needs a frozen main thread. The result is one advance after at least the dwell floor; touch still wins, and nothing sticks or leaks. A clip without a known length is cut after two minutes. Folding Play Next onto the same visit model would delete ADR 0217's separate dwell clock.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerChannel.kt`: `ViewerChannel`, `ViewerBlocker`, `channelDeadline`, `advanceDue`, `completeChannelPlayback`, `settled`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `reduceViewerState`, `completePlayback`, `setSlideshow`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerChannelEffects.kt`: `ViewerChannelEffects`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerRendererContract.kt`: `viewerRendererEvents`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRoute.kt`: `appendLiveSourcePosts`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerChannelInterleavingTest.kt`: `random interleavings never move the page on a stale or blocked event (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerChannelRulesTest.kt`: `media that never gets ready is skipped thirty seconds after it was chosen, even after a moment of readiness (ADR 0259)`, `media a lookup replaces gets its own five seconds from when the new file is ready (ADR 0259)`, `a one second GIF replays until five seconds and leaves at the end of that loop (ADR 0259)`, `an animation that decoded as a still moves on five seconds after it is ready (ADR 0259)`, `media that cannot play is skipped at once and five failures in a row stop the Channel (ADR 0259)`, `the end of a live feed waits for the next page, takes it once, and stops after thirty seconds (ADR 0259)`, `the user always wins - pause, dismiss and a new session stop it, a hidden Viewer has no deadline (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerPageEventsTest.kt`: `a page's completion carries only what its renderer was built with, so A to B to A never moves A before its own dwell (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChannelLeakTest.kt`: `a Channel ends with the players it started with across advances, failures, swipes and Back (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChannelPictureInPictureTest.kt`: `picture-in-picture keeps a Channel running and the queue owned, whichever arrives first, and closing the window hides it at once (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChannelBackTest.kt`: `starting a Back gesture stops the Channel, and cancelling it leaves the Channel stopped with the controls showing (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerControlsTest.kt`: `touching the timeline stops a Channel (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerWebPRestartTest.kt`: `a restart resets a running WebP in place without the stop that reports an end, and starts a stopped one only while playing (ADR 0259)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChannelTapTest.kt`: `a tap on a running Channel stops it and leaves the controls showing (ADR 0259)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerChannelJourneyTest.kt`: `aChannelCrossesStillsGifVideoAndWebpSkipsABrokenImageGivesAStillPosterFiveSecondsThenStopsAndEndsWithThePlayersItStartedWith_adr_0259`
- Left to prose: device callback order around pause and picture-in-picture, checked by the device journey's logs.

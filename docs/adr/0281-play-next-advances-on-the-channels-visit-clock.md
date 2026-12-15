# 0281. Play Next advances on the Channel's visit clock

Status: Accepted

## Context

Two mechanisms moved the Viewer on by itself. The Channel's (ADR 0259) is complete: every state has a deadline or waits on the user, measured from when media is ready, on a clock the reducer owns. Play Next kept the older dwell of the superseded `0217-viewer-auto-advance-dwell.md`: five seconds counted from the last selection or touch, driven by UI timestamps carried in a `RestartDwell` action and in each completion, plus a second timer in composition that switched video repeat off once the dwell had passed. It had no answer for media that fails, never loads or never ends, so one broken clip stopped Play Next for good, and it moved on behind an open panel.

## Decision

Play Next is a second user of the Channel's visit model. The rules in `ViewerChannel.kt` ask whether the Viewer is advancing (`advancing`: a Channel runs, or `playsNext`: the playback mode is Next post outside a Channel and outside episode watching) and whether advancing is open (`advanceOpen`: the Channel's gate, and for Play Next also not held), instead of whether the slideshow is on. The only time the reducer uses is the `nowMs` the view model passes in; completions carry no time.

| Situation | Channel | Play Next |
|---|---|---|
| Still picture | Next after `VIEWER_SLIDESHOW_IMAGE_MS` | Rests: Play Next acts only where the current media can play |
| Clip, GIF, animated WebP, ugoira | Leaves at the end of the first loop that ends at least `VIEWER_SLIDESHOW_IMAGE_MS` after it was ready | Same |
| Animation that decoded as a still | Next after `VIEWER_SLIDESHOW_IMAGE_MS` | Same |
| Clip that errors after the player's own recovery | Skipped at once | Same |
| Clip not ready after `VIEWER_CHANNEL_LOAD_MS`, clip that stops reporting, clip of unknown length after `VIEWER_CHANNEL_UNTIMED_MS` | Skipped or finished | Same |
| Finger down | Suspended; letting go restarts the minimum stay | Same, through the same `TOUCHING` blocker |
| Panel or overview open | Suspended | Same |
| User swipes back | Goes on from there | Holds (`playNextHeld`), the pause badge shows, and a forward move re-arms it and starts a new failure run |
| User pauses | The Channel stops | The clip pauses and clears any pending end-of-feed advance; Play Next stays armed and has no deadline while paused, a pause checked before the wait, not-ready, failure and still rules, so arriving posts, media becoming ready, or a pending media failure never advance or resume it until the user resumes or retries |
| Nothing next, the feed can still grow | Asks for the next page and waits up to `VIEWER_CHANNEL_WAIT_MS` | Same |
| Nothing next | The Channel stops and shows the controls | The last clip stops as completed |
| `VIEWER_CHANNEL_MAX_FAILURES` failures in a row | The Channel stops | Play Next holds, with the pause badge |
| Episodes (`ViewerSeries.Watching`) | Never a Channel | Outside this model: the next episode starts when one ends, with no minimum stay and no repeat |

- Both stops clear the finished visit, since `settled` repeats until the state stops changing and a finished visit left in place would advance by itself when a page arrived minutes later. A failure run that reached the cap ends with its visit, so it never carries into a Channel started from a held Play Next, or into Play Next taking over a stopped Channel.
- Every Play Next video repeats inside the player (`repeatsVideo`, read by `ViewerFrame.videoRepeats` into `ViewerVideoCommands`), and the reducer decides at each loop report, exactly as for a Channel; GIFs and animated WebP keep the restart request, since their repeat count is part of the image request. Animated WebP honours restart requests on its active page: a running one is reset in place, since starting a running decoder stops it and reports an end, and a stopped one starts only while playback is on.
- A touch reaches the reducer straight from the pointer handler (`rememberViewerTouch`) as the `TOUCHING` blocker while the Viewer is advancing; a reduction that leaves the Viewer not advancing drops transient blockers, so switching Play Next off with a finger down leaves none behind. The idle screen-sleep clock still follows `viewerActivity`. Visits, blockers and the hold change on every touch, so the Viewer frame ignores the transient ones as it ignores chrome visibility (`ignoringTransientControls`), keeping pages and overlays from recomposing.
- A move the user makes backwards holds Play Next and any forward move re-arms it (`movedByUser`), with positions compared in one queue order (`queuePosition`); automatic advances never change the hold. While held, clips loop and the playback settings button, its Next choice and the slideshow button carry a pause badge (`autoAdvanceHeld`, `ViewerPausedBadge`), with no text. The deadline is published to the screen only while a Channel runs, so Play Next never draws the slideshow button's countdown ring.

## Consequences

One set of rules and one timer decide every automatic advance, and each Play Next rule is a reducer rule tested on virtual time. The last clip of a queue stops paused at its first frame, where the old dwell left it on its last frame: keeping that picture would need a timer in the UI, which is what this removes; the fallback, if it reads wrong, is to let the end of the queue hold (the clip keeps looping with the pause badge) instead of completing. Play Next now skips clips that fail and waits behind open panels; the first is what #884 asked for, the second follows from sharing the gate. Changing the minimum stay changes the Channel's still time with it.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerSlideshow.kt`: `playsNext`, `advancing`, `advanceOpen`, `repeatsVideo`, `autoAdvanceHeld`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerChannel.kt`: `channelDeadline`, `advanceDue`, `completeChannelPlayback`, `channelMediaReady`, `pauseAdvance`, `resumeAdvance`, `settled`, `holdAdvance`, `endAdvance`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `ViewerControlsState.playNextHeld`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `completePlayback`, `movedByUser`, `queuePosition`, `setSlideshow`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerFrameEffects.kt`: `viewerActivity`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `rememberViewerTouch`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreenState.kt`: `ignoringTransientControls`, `ViewerFrame.videoRepeats`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerChannelEffects.kt`: `ViewerChannelEffects`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerRendererContract.kt`: `viewerRendererEvents`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayer.kt`: `ViewerVideoCommands`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPausedBadge.kt`: `ViewerPausedBadge`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerAnimatedWebPPlayer.kt`: `ViewerAnimatedWebPPlayer`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerPlayNextRulesTest.kt`: `Play Next skips a clip that cannot play and goes on with the next post (ADR 0281)`, `a one second clip replays until five seconds after it was ready and leaves at that loop's end (ADR 0281)`, `a clip the player loops itself leaves at the first loop past five seconds, without a restart request (ADR 0281)`, `Play Next rests on a still picture and on media that cannot play (ADR 0281)`, `an animation that decoded as a still leaves five seconds after it is ready (ADR 0281)`, `a finger down, an open panel and the overview suspend Play Next, and reopening restarts the five seconds (ADR 0281)`, `a post reached by swiping back never moves on, and a forward swipe re-arms (ADR 0281)`, `pausing a clip keeps it paused when it reports ready again (ADR 0281)`, `the last clip stops as completed and a page that arrives later does not move it (ADR 0281)`, `the end of a live feed waits for the next page and takes it once (ADR 0281)`, `pausing while waiting for the next page cancels the pending advance so arriving posts stay paused (ADR 0281)`, `pausing while a clip is loading prevents a later media failure from skipping it (ADR 0281)`, `five failures in a row hold Play Next, and a forward swipe starts a new run (ADR 0281)`, `a clip not ready after thirty seconds is skipped, and one that stops reporting or has no known length moves on as in a Channel (ADR 0281)`, `turning Play Next off with a finger down leaves no blocker behind (ADR 0281)`, `an episode moves to the next episode when it ends, with no floor and no repeat (ADR 0281)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/state/ViewerChannelInterleavingTest.kt`: `random interleavings in a Channel and in Play Next never move the page on a stale or blocked event (ADR 0259, 0281)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTouchDwellTest.kt`: `a finger going down blocks advancing once, and letting go unblocks it once (ADR 0281)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerFrameTest.kt`: `a Play Next video repeats in the player, and an episode does not (ADR 0281)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerChromeToggleSkipTest.kt`: `a touch in Play Next leaves the pages and the overlay host alone (ADR 0281)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerPlaybackSettingsTest.kt`: `the settings button carries a pause badge only while auto-advance is held (ADR 0281)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/VideoStreamPlaybackTest.kt`: `a repeating post starts over on its own, without buffering or asking the server again (ADR 0281)`
- Left to prose: that each player replays from the start on a restart request is checked on a device, since host tests do not decode media; how Play Next feels on a phone is the owner's check.

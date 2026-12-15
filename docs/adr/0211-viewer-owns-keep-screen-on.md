# 0211. The Viewer owns keep-screen-on

Status: Accepted

## Context

`PlayerView`s inflated from `media-kit`'s `player_view_texture.xml` set `android:keepScreenOn`, and Android keeps a window awake while any visible view asks. A paused or finished Viewer video, and any feed with an autoplaying card on screen, therefore held the screen on indefinitely, alongside the Viewer's own reading and slideshow rules.

## Decision

`viewerKeepsScreenOn` is the only code that decides it during normal use, and the Viewer's backdrop applies Compose's `Modifier.keepScreenOn()` while it holds. It keeps the screen on while a Viewer video's player is actually playing (`Player.isPlaying`, counted through `LocalViewerPlayingVideos`) and the Viewer is at least started, so picture-in-picture counts; and, as before, while a slideshow runs or a chapter is read without 10 idle minutes, only while the Viewer is resumed. Player views never request it themselves.

The video rule reads the player, not the reducer's play intent: ExoPlayer pauses on its own for audio-focus loss, when the Viewer pauses outside picture-in-picture, and on errors, and none of those reach the intent. A renderer that is unmounted, such as behind the page overview, stops counting with it. A long buffering stall lets the screen sleep on the system timeout.

A looping clip is a Viewer video whose player has already started it over on its own: the player reported a media item transition for a repeat (`MEDIA_ITEM_TRANSITION_REASON_REPEAT`), which only `REPEAT_MODE_ONE` produces for a single video; period changes inside a multi-period stream do not count. Repeat mode follows `ViewerUiState.loopsPlayback`, the one loop rule the renderer and the reducer's completion handling share: Loop playback mode, outside a slideshow, and never while watching a series, so episodes and their long-form controls never count. Loop is the default mode, so waiting for the first repeat keeps a long video playing through its first pass as before. The decision reads the media's own playback, not its source. A playing looping clip holds the screen like reading does: while the Viewer is at least started, until 10 minutes pass with no input, post change or page change, on the same idle clock and constant as reading (`VIEWER_IDLE_RELEASE_MS`). The clock runs whenever the Viewer is started, not only while the clip plays, so a buffering stall or brief audio-focus loss does not grant a fresh 10 minutes. `CountViewerPlayingVideo` therefore counts looping clips apart from other videos in `ViewerPlayingVideos`. A video that plays once, and any episode, keeps the screen on for as long as it actually plays. GIFs and animated WebP never request it.

Input is counted by one `ViewerActivityClock`. Three timers restart when it ticks: this 10-minute rule (through `viewerActivity`), the 5 seconds before the controls hide (`ViewerChromeAutoHideEffect`), and the 5 seconds before the playback menu closes. Each used to keep its own counter that heard only part of the input, so the controls could hide from someone using a keyboard, a mouse or the picture itself. No single place hears everything, so three feed the clock:

- `ViewerHostActivity.onUserInteraction` hears keys, touches, the mouse wheel and the hover events of TalkBack's explore-by-touch. Android calls it only for input to the activity's own window, and not when a finger lifts, so it is not enough alone.
- The backdrop's touch handler (`rememberViewerTouch`) also hears a finger lift.
- `Modifier.feedsViewerActivity` sits on every window the Viewer opens over itself: dialogs, sheets and dropdowns. A new one needs it too.

The clock ticks on every input anywhere in the app, so `ticks` is read only inside effects (`snapshotFlow`) and never during composition. TalkBack's swipe to the next item sends the app no event, so it does not count.

The modifier counts requests per Compose owner, unlike `View.keepScreenOn`. During a trail transition two Viewers are composed under the same owner and the incoming one can request at started; a plain view flag would be cleared by the outgoing Viewer's disposal.

Feed cards autoplay muted as previews, so they never hold the screen on: nothing in the feed asked for it beyond the shared layout attribute.

The only other setters are the debug journey and benchmark fixture activities, which keep test runs awake.

## Consequences

A feed left open now sleeps on the system timeout while its cards keep playing. A new surface that plays video for the user to watch must route its request through the Viewer's effect, or a shared owner extracted from it, rather than a view attribute.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerFrameEffects.kt`: `viewerKeepsScreenOn`, `viewerActivity`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `ViewerBackdrop`, `rememberViewerTouch`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerActivityClock.kt`: `ViewerActivityClock`, `feedsViewerActivity`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerHostActivity.kt`: `onUserInteraction`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerAccessibility.kt`: `ViewerChromeAutoHideEffect`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `loopsPlayback`
- `media-kit/src/main/res/layout/player_view_texture.xml`

## Guarded by

- `scripts/tests/test_check_architecture.py`: `test_reports_keep_screen_on_outside_the_viewer_adr_0211`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerActivityClockTest.kt`: `touching the picture restarts the wait before the controls hide (ADR 0211)`, `the playback menu closes 5 s after the last activity anywhere (ADR 0211)`, `a key or wheel event sent to the host activity counts as activity (ADR 0211)`, `a touch inside the info dialog counts as activity (ADR 0211)`, `a touch inside the info side panel counts as activity (ADR 0211)`
- Left to prose: when `viewerKeepsScreenOn` holds is covered by `ViewerKeepScreenOnTest`, whose tests are not yet tagged for this record.

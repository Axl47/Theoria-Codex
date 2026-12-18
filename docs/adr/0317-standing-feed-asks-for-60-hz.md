# 0317. A standing feed asks for 60 Hz while its videos play

Status: Accepted

## Context

Feed cards draw video through a `TextureView` ([0307](0307-feed-cards-stay-on-textureview.md)), so every new
video frame makes the app redraw. Eleven unsynchronized 30 fps clips leave hardly any vsync without a new frame,
so a feed nobody touches drew about 117 frames a second and kept the display at 120 Hz.

The owner's phone (Galaxy S24+, Android 17) reports no adaptive refresh support, and requesting 60 Hz on each
card's `TextureView` (`View.requestedFrameRate`) changed nothing. Its display offers separate 120, 80, 60, 48 and
30 Hz modes. The window-level preference that selects a mode, `WindowManager.LayoutParams.preferredRefreshRate`,
is public and works there; `preferredMaxDisplayRefreshRate` is hidden from apps.

Measured on 2026-12-18 on that phone with the feed-surface harness from 0307 (11 cards, local synthetic 1080p30
clips, debug build, 30 s standing then 30 s of swipes with 0.7 s pauses), medians of eight runs per build over three
turns, builds alternating. The phone was on its charger, so battery current could not be read:

| | No request | 60 Hz request |
| --- | --- | --- |
| Standing: app frames per second | 117 | 60 |
| Standing: display presents per second | 118 | 61 |
| Standing: GPU busy | 27% | 16% |
| Standing: SurfaceFlinger CPU, ticks per second | 36 | 25 |
| Standing: display composer CPU, ticks per second | 13.0 | 8.7 |
| Standing: video frames per second, all cards | 332 | 331 |
| Swiping: late app frames per second | 13.2 | 13.9 |
| Swiping: app frames per second | 101 | 99 |
| First three swipes after standing: late app frames (two runs) | 91, 73 | 92, 82 |
| Dropped video frames, either phase | 0 | 0 |

A 30 Hz request, in three of those runs, brought the standing feed to 30 frames a second and the GPU to 9% busy.

## Decision

While at least one feed card's video plays and its feed stands still (`FeedMotion` not moving), the activity's
window sets `preferredRefreshRate` to `StandingFrameRate.STANDING_FEED_FRAME_RATE` (60 Hz). Any touch in the
window clears it on the down event, before a drag can become a scroll, and so does any other input (mouse wheel,
keyboard) and the window losing focus to a sheet, dialog, menu, the notification shade or another app, whose
touches never reach this window. It returns only after `StandingFrameRate.TOUCH_QUIET_MS` without input and with
focus back. One controller per window, created at the first hold, counts the cards' holds and sees input and
focus by wrapping the window's `Window.Callback`. It holds the window only weakly, so a recreated activity is not
kept alive, and holds are taken and released on the main thread.

60 Hz rather than 30 Hz: 30 Hz saved more in the table, but a 60 fps clip or a GIF faster than 30 fps would lose
frames, and the request does not know what the cards play.

## Consequences

A standing feed draws half the frames and the GPU and compositor work drops by about a third to a half. Feed
videos keep every frame. Battery drain was not measured; 0307's `SurfaceView` runs, where the display fell to
30 Hz, drew about half the current, which suggests most of the saving follows the refresh rate.

Scrolling always runs at the display's full rate: the request is cleared on touch and the feed moving releases
every hold. The first swipes after a standing spell are no later than without the request; over long swiping the
late-frame rates overlap from run to run (no request 264 to 445 late frames in 30 s, 60 Hz 256 to 474). Other animations that run with no touch while feed videos play are drawn at 60 Hz.

The request is a whole-window preference: if something else replaces the window's callback after the controller
wraps it, touches stop clearing the request early, and scrolling still clears it once the feed starts moving.

Revisit if a supported phone gains adaptive refresh, where a per-view frame-rate category could replace the
window preference.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/StandingFrameRate.kt`: `StandingFrameRate`, `StandingFrameRateHold`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `SearchVideoPreview`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/StandingFrameRateTest.kt`: `the window asks for 60 Hz while any card holds and lets go when the last one ends (ADR 0317)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/StandingFrameRateTest.kt`: `a touch lifts the request at once and it returns after a quiet second (ADR 0317)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/StandingFrameRateTest.kt`: `another window taking focus lifts the request until a quiet second after it returns (ADR 0317)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/StandingFrameRateTest.kt`: `holds, input, focus and time in any order leave the request matching them (ADR 0317)`
- Left to prose: whether the display actually changes rate, and what that costs, can only be measured on a phone.

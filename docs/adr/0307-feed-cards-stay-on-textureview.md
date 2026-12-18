# 0307. Feed video cards stay on TextureView

Status: Accepted

## Context

With a `TextureView`, every new video frame makes the app redraw. A `SurfaceView` hands frames to the system compositor instead, so it looked like a large smoothness and memory win for a feed where every visible card plays.

Both were measured on 2026-12-18 on the owner's phone (Galaxy S24+, Android 17) with the real card grid and player pool: 11 cards playing local synthetic 1080p30 clips, in a debug build, 30 s standing and then 30 s of repeated swipes with 0.7 s pauses, on battery, medians of three alternated runs. Late frames are counted per second of the whole swiping sequence, since only the `TextureView` feed keeps drawing through the pauses.

| | TextureView | SurfaceView |
| --- | --- | --- |
| Standing: battery current | 1040 mA | 563 mA |
| Standing: app graphics memory, sampled peak | 752 MB | 77 MB |
| Standing: GPU memory, whole device | 1256 MB | 1252 MB |
| Standing: display refresh | 120 Hz | 30 Hz |
| Swiping: late app frames | 15 per second | 25 per second |
| Swiping: battery current | 1120 mA | 1558 mA |

The players' sampled decoder counters reported no dropped video frames. A screenshot on an emulator also showed video in a `SurfaceView` staying opaque while the Compose layer around it was drawn at 0.4 alpha.

## Decision

Feed cards render video through a `TextureView`, as the Viewer does.

## Consequences

While cards play, a standing feed redraws at nearly the display's full rate and drew almost twice the current of the `SurfaceView` feed. In exchange, swiping had fewer late frames and drew less, fades apply to video, and the video buffers are charged to the app.

The memory the app gives up with a `SurfaceView` is not freed: GPU memory across the device was about the same. Smaller decoded video is what shrinks it.

Requesting 60 Hz on each card's `TextureView` (`View.requestedFrameRate`) left the display at 120 Hz in one run.

Revisit for a `SurfaceView` setup that follows a parent's fade and scrolls with no more late frames than `TextureView`.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ExoVideoComponents.kt`: `createTexturePlayerView`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `PreparedSearchVideoPreview`

## Guarded by

- Left to prose: the choice rests on frame times and battery current measured on a phone, which no host test can observe.

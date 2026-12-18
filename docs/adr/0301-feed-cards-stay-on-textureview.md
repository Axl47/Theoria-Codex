# 0301. Feed video cards stay on TextureView

Status: Accepted

## Context

A `TextureView` makes the app draw a frame for every video frame of every playing card. A `SurfaceView` hands frames to the system compositor instead, so it looked like a large smoothness and memory win for a feed where every visible card plays.

Both were measured on 2026-12-18 on the owner's phone (Galaxy S24+, Android 17) with the real card grid and player pool: 11 cards playing local synthetic 1080p30 clips, in a debug build, 30 s standing and then 30 s of swiping, on battery, medians of three alternated runs.

| | TextureView | SurfaceView |
| --- | --- | --- |
| Standing: battery current | 1040 mA | 563 mA |
| Standing: app graphics memory | 734 MB | 75 MB |
| Standing: GPU memory, whole device | 1256 MB | 1252 MB |
| Standing: display refresh | 120 Hz | 30 Hz |
| Swiping: late app frames | 16% | 48% |
| Swiping: median frame time (two runs) | 8.6 ms | 18.9 ms |
| Swiping: battery current | 1120 mA | 1558 mA |

No run dropped a video frame. A screenshot check on an emulator also showed that video in a `SurfaceView` ignores the alpha of a Compose layer around it, so it stays opaque through a fade.

## Decision

Feed cards render video through a `TextureView`, as the Viewer does.

## Consequences

The feed keeps redrawing at the display's full rate while cards play, and a standing feed drains about twice what it could. Scrolling stays smooth, fades apply to video, and the card's memory is charged to the app.

The memory the app gives up with a `SurfaceView` is not freed: the decoders' buffers exist either way. Smaller decoded video is what shrinks them.

Requesting 60 Hz on a card's `TextureView` (`View.requestedFrameRate`) left the display at 120 Hz in one run, so the standing saving needs another way of lowering the refresh rate.

Revisit if Android stops charging a `SurfaceView` extra time on scrolled frames and applies parent alpha to it.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ExoVideoComponents.kt`: `createTexturePlayerView`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `PreparedSearchVideoPreview`

## Guarded by

- Left to prose: the choice rests on frame times and battery current measured on a phone, which no host test can observe.

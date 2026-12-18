# 0169. GIFs render off the main thread through android.graphics.Movie into two alternating bitmaps

Status: Accepted

## Context

GIF scrubbing and speed control need to jump to any time. `Movie` is deprecated, but it is the API here that seeks to an arbitrary time. A `Movie` is not thread-safe, and decoding in the draw pass would block the main thread.

## Decision

- `ViewerGifFrameRenderer` and `ViewerGifPlayer` keep `Movie` (`@file:Suppress("DEPRECATION")`) because it seeks to any time.
- Each decoded GIF, a `Movie` or a `StreamedViewerGif`, has its own decode lane (`ViewerGifLane`, one task at a time on `Dispatchers.Default`), so all calls on it are serialized, even when a page and its scrub preview render the same instance, and a long draw on one GIF, such as a far seek, does not delay another's (#747; one shared render thread made the next page's first frame wait for the whole seek). Only the newest requested position is rendered, so scrubbing builds no backlog.
- ADR 0238's `StreamedViewerGif` is the second kind of frame source and uses its own lane and the same two buffers: the renderer maps a position to a frame (`frameAt`) and draws only when the frame changes. A frame source that cannot draw yet (a frame past the download's frontier) returns null, the target goes back to `spare` untouched, and `refresh()` renders again when more frames arrive. The streaming decoder is not thread-safe either, and it is called only from its lane.
- Two bitmaps alternate (`GIF_RENDER_BUFFERS = 2`). `shown` belongs to the main thread; `spare`, `renderedFrame` and `buffersCreated` belong to the lane, which also drops the decoder after `close()`. A bitmap is drawn into only after the main thread has replaced it with a newer frame, so the bitmap on screen is never written. When both buffers are out, `publish()` reschedules the render.

## Consequences

Replacing `Movie` means replacing seek-anywhere support; ADR 0238's streaming decoder seeks through snapshots instead. Any new GIF consumer must decode on the GIF's lane.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifFrameRenderer.kt`: `ViewerGifFrameRenderer`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifPlayer.kt`: `ViewerGifCanvas`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifLane.kt`: `ViewerGifLane`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifDecodeLaneTest.kt`: `a draw that has not finished holds up only its own GIF (ADR 0169)`, `the picture and the preview of one Movie share its lane, and another Movie has its own (ADR 0169)`, `renderers of one GIF never draw at once, in any order of requests, refreshes and closes (ADR 0169)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifFrameRendererTest.kt`: `a frame that cannot be drawn yet is retried on refresh, and positions inside one frame draw it once (ADR 0169, 0238)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/StreamedViewerGifTest.kt`: `at the end of the file playback loops to frame 1 from the spool without a gap, and seeks reach any frame (ADR 0169, 0238)`, `while downloading a seek reaches every arrived frame and stops at the frontier (ADR 0169, 0238)`

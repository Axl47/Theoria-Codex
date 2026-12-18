# 0336. Local Viewer GIFs play on the streaming decoder

Status: Accepted

## Context

ADR 0238 put remote Viewer GIFs on the streaming decoder and left saved and `content://` GIFs on Android's `Movie`.
Two players then had to agree on one timeline, so `Movie`'s input is re-timed in memory, and a local file was read
whole, walked and copied before its first frame.

## Decision

A local file or `content://` GIF opens as a stream whose bytes have all arrived: one complete `SpoolView` over the
file, read at each position from the file (or, for `content://`, from its bytes, read whole within the limits as
before). It plays through the same `streamDecoded` path as a remote GIF, so it gets the streamed player, its
timeline and its first-frame and readiness reports. `Movie` plays a local GIF only when the streaming decoder
rejects it, from bytes walked under `GifLimits`, as for a remote GIF. A file over `MAX_VIEWER_GIF_BYTES` is
rejected before either decoder opens it and goes to Coil, as before.

## Consequences

Saved and remote GIFs share one player and one timeline; `Movie`'s re-timing now serves only rejected files. A
playing local GIF keeps its load running, like a remote one, until the page leaves. A `content://` GIF still
holds its bytes in memory while it plays.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerLocalGif.kt`: `localViewerGifStream`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifStream.kt`: `loadLocalViewerGif`, `CompleteViewerGif`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerMediaLoading.kt`: `loadGifMovie`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLocalGifLimitsTest.kt`: `local GIFs past the size or canvas ceiling are rejected before Movie sees them, and a valid one plays on the streaming decoder (ADR 0231, ADR 0336)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifHandOverTest.kt`: `a local GIF the streaming decoder rejects shows the loading preview and spinner until the complete-file decoder paints its first frame, then removes both (ADR 0238, ADR 0336)`

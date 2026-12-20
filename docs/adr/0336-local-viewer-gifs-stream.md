# 0336. Local Viewer GIFs play on the streaming decoder

Status: Accepted

## Context

ADR 0238 put remote Viewer GIFs on the streaming decoder and left saved and `content://` GIFs on Android's `Movie`.
Two players then had to agree on one timeline, so `Movie`'s input is re-timed in memory, and a local file was read
whole, walked and copied before its first frame.

## Decision

`openViewerGifStream` opens a location that is not http(s) as a stream whose bytes have all arrived: one complete
`SpoolView`, read from one file handle held for the whole load (or, for `content://`, from its bytes, read whole
within the limits as before). `loadStreamedViewerGif` then plays it exactly as a remote GIF, so it gets the streamed
player, its timeline and its first-frame and readiness reports. `Movie` plays a local GIF only when the streaming
decoder rejects it, from bytes walked under `GifLimits` through the same handle (a copy, for `content://`). A file
over `MAX_VIEWER_GIF_BYTES` is rejected before either decoder opens it, and one past the other `GifLimits` is
rejected by the streaming decoder's frame index before `Movie` sees it; both go to Coil, as before.

## Consequences

Saved and remote GIFs share one player and one timeline; `Movie`'s re-timing now serves only rejected files. What a
local GIF does now matches a remote one: its length is shared and Play once or Next completes after its last frame
is first drawn; a neighbouring page indexes one frame and reports ready only once it is current; and a file whose
later frame is damaged plays up to that frame, then shows the loading state while `Movie` or Coil takes over,
where before `Movie` took it from the start. A playing local GIF keeps its load and file handle until the page
leaves, so deleting the saved copy meanwhile does not stop it. A `content://` GIF still holds its bytes in memory
while it plays. Viewer prefetch reports a saved GIF warm by its file length instead of decoding it through Coil,
whose cache the player never reads.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerLocalGif.kt`: `openLocalViewerGif`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifStream.kt`: `openViewerGifStream`, `CompleteViewerGif`

## Guarded by

- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerLocalGifTimingJourneyTest.kt`: `aLocalGifRecordsItsFirstFrameAndFirstMotionThroughTheStreamingDecoder_adr_0336`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLocalGifLimitsTest.kt`: `local GIFs past the size or canvas ceiling are rejected before Movie sees them, and a valid one plays on the streaming decoder (ADR 0231, 0336)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifHandOverTest.kt`: `a local GIF the streaming decoder rejects shows the loading preview and spinner until the complete-file decoder paints its first frame, then removes both (ADR 0238, 0336)`
- `feature-viewer/src/androidTest/kotlin/com/theoriacodex/app/viewer/ViewerGifPlayerDeviceTest.kt`: `aSavedLoopingGifPlaysAndLoopsAtThePaceMovieGaveIt_adr_0336`, `aSavedPlayOnceGifFinishesOnceAndOnItsLastFrame_adr_0336`, `aSavedGifsFinalFrameWithAZeroDelayIsStillDrawn_adr_0336`, `aSavedGifsFinalFrameWithNoGraphicControlBlockIsStillDrawn_adr_0336`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLocalGifTest.kt`: `a content GIF plays on the streaming decoder and never reaches the fallback (ADR 0336)`, `a content GIF past the limits and a missing file are refused before any decoder opens them (ADR 0336)`, `a saved GIF the streaming decoder rejects reaches the fallback with its whole file (ADR 0336)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerLocalGifPrefetchTest.kt`: `a saved GIF the player streams from its file is reported warm by its length and never decoded by Coil (ADR 0336)`

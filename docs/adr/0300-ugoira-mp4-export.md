# 0300. An ugoira export converts each frame once and never waits on the encoder between frames

Status: Accepted

## Context

Saving an ugoira as MP4 feeds a constant 30 fps encoder, so a frame held for 100 ms is queued three times. Each repeat redid the colour conversion, and after every queued frame the export waited up to 10 ms for encoder output that was not ready yet. When this was measured, export decoded every frame at full resolution under a 192 MiB limit, so the usual export is Pixiv's 600x600 "medium" archive with around a hundred frames.

Measured on the API 36 emulator (Android's software encoder, ahead-of-time compiled debuggable test APK, synthetic frames held 100 ms, five alternating runs of each after a warm-up, medians):

| Animation | Before | After | Converting before | Waiting on output before |
|---|---|---|---|---|
| 600x600, 100 frames | 7.53 s | 0.93 s | 2.8 s | 4.4 s |
| 1920x1080, 24 frames | 5.39 s | 0.75 s | 4.0 s | 1.3 s |

Both versions produced the same decoded frames, byte for byte, and files that differ only in the header's creation times. Decoding the source frames takes about 0.2 s and was left alone. An encoder in phone hardware answers sooner and a release build converts faster, so the phone's gain will differ.

## Decision

- `UgoiraYuvFrame.convert` turns a source frame into Y, U and V bytes once, and every repeat of that frame copies those bytes into the encoder's input image. The formula is limited-range BT.601 with chroma taken from the top-left pixel of each 2x2 block; it cannot leave 16..240, so it needs no clamp.
- `UgoiraPlane.copyTo` follows the encoder's row and pixel strides. It sets the buffer's position and uses the relative bulk `put`, because Android's absolute bulk `put` copies into a direct buffer one byte at a time (5.7 ms against 0.3 ms for a 600x600 frame). An interleaved chroma row is read, changed and written back whole, which leaves the other chroma plane's bytes as they were.
- Between frames the export takes whatever output is ready without waiting, every time it asks for an input buffer. It waits only for an input buffer, and for output after the end of the stream. Taking output inside that input loop is required: an encoder whose output is full frees no input.
- Cancellation is checked before every attempt to get an input buffer, retries included.
- The export holds one decoded frame at a time. It uses the offline copy when there is one and it reads clean; otherwise it waits at most two minutes for the spool's complete archive, measured from the start of each pass and shared by that pass's download attempts, as an offline copy does; encoding has no deadline. A pass that retries after a damaged cached archive starts its own two minutes, and its first pass only read a complete file, so at most one pass waits on a download. It then reads the archive once: each frame is inflated, checked against its size and checksum, and decoded by the same step playback uses (`UgoiraFrameDecoding`, which also holds the archive-wide expanded-byte limit), lent to the encoder (`forEachUgoiraExportFrame`), and recycled when the encoder's turn with it ends. So a long animation needs no more decoded memory than a short one, and a frame cannot be used after its turn.
- A frame that fails its checksum, its limits or its decode fails the export at once (`AnimationSourceFailure`): the destination deletes the pending row and does not retry into its private folder, which it still does for its own failures. Encoder failures count as the destination's, because the muxer writes straight into the destination's file. A damaged cached archive is then discarded and downloaded again, and the export runs once more; a damaged offline copy is left as it is and the export runs from the downloaded archive (#1200). This replaced a full checking pass before the encode (#1135).
- The export succeeds only after `MediaMuxer.stop()` finishes the MP4 index. The output owns that call and releases the muxer even if it fails. Kotlin's `use` keeps any earlier encoding error or cancellation as the primary failure. This lets the destination discard the pending file and keeps cancellation from triggering a second encode.

## Consequences

The export waits for the whole archive before it decodes, where it used to decode while the archive arrived, and a slow download that takes longer than two minutes fails it with "The animation took too long to download." It is otherwise limited by the encoder. Going further means a different encoder setup or fewer encoded frames, such as storing each source frame once with its own duration, which would change the files people get.

Rejected: an input `Surface`. It removes the conversion but needs an EGL context to set each frame's timestamp, and the colour conversion then belongs to the device's driver, so the output could no longer be compared byte for byte.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/UgoiraMp4Export.kt`: `encodeUgoiraMp4`, `saveUgoiraMp4`, `forEachUgoiraExportFrame`, `UgoiraYuvFrame`, `UgoiraPlane.copyTo`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraFrames.kt`: `UgoiraFrameDecoding`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/AnimationExportDestination.kt`: `AnimationSourceFailure`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/AnimationExportDestinationTest.kt`: `failed MP4 finalization discards both the pending row and the private fallback (ADR 0300)`, `cancellation survives failed MP4 finalization and deletes the pending row (ADR 0300)`, `an unreadable source fails the export once, in the private fallback too (ADR 0300)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraExportTest.kt`: `an export cancelled, failed or cleared at any frame publishes all of it or nothing and keeps a good archive (ADR 0300)`, `a damaged saved copy exports from the downloaded archive and is left as it is (ADR 0300)`, `an export that waits too long for its archive fails without a destination (ADR 0300)`, `encoding a damaged cached archive does not use up the new download's wait (ADR 0300)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/UgoiraLongExportDeviceTest.kt`: `anAnimationTooLargeToHoldDecodedIsSavedWithEveryFrame_adr_0300`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/UgoiraMp4ExportTest.kt`: `planar and interleaved encoder layouts get limited range BT 601 and keep their padding (ADR 0300)`
- `media-kit/src/androidTest/kotlin/com/theoriacodex/app/viewer/UgoiraMp4ExportDeviceTest.kt`: `anExportHoldsEachFrameForItsDelayInItsOwnColours_adr_0300`, `anExportCancelledWhileEncodingStops_adr_0300`
- Left to prose: that no wait happens between frames is a matter of speed, which no test on a shared runner can time reliably.

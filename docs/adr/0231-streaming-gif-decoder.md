# 0231. GIFs decode in pure Kotlin from a growing byte prefix, with bounded memory and seek snapshots

Status: Accepted

## Context

A Viewer GIF shows nothing until its whole file has arrived (ADR 0226), because `Movie` (ADR 0169) and `ImageDecoder` both need the complete file. Large GIFs of 20 to 60 MB then wait 20 to 30 seconds or more for frame 1. Playing while downloading needs a decoder that works from whatever prefix of the file has arrived and picks up again when more arrives. The app has no NDK code. Wuffs decodes LZW quickly but leaves disposal and compositing to its caller, so adopting it would add a native build and still leave that work in C.

The decoder has two future callers: the paged Viewer, which plays frames on a timer, loops and scrubs to any time (ADR 0169), and a disk spool that downloads into a file whose committed bytes only ever grow at the end. Neither exists in this form yet, so the decoder ships on its own and is not wired into the app.

## Decision

- `StreamingGifDecoder` is the interface; `streamingGifDecoder` builds the pure-Kotlin `KotlinGifDecoder` behind it. It reads bytes through `GifInput`, a positional read the caller backs with its spool file, and uses no Android types, so it runs in host tests. A native decoder could later sit behind the same interface. Replacing this one is worth it only if phone profiling shows it cannot keep up with 10 MB/s of compressed input.
- The caller passes the committed byte count to every `advance`. The decoder never reads at or past that count. `GifBlockWalker` consumes a fixed-size structure (header, colour table, image descriptor, extension sub-block) only once all of it has arrived. It hands LZW data out as far as the watermark goes, so a frame can stop in the middle of a sub-block or a code: `GifLzwRasterizer` keeps its bit accumulator and table state between calls. At the watermark, `advance` returns `GifStep.NeedMoreData` having consumed nothing it cannot resume from. Each call returns at most one frame, so its work is bounded by the bytes available plus one canvas.
- Pixels stay in the decoder's own ARGB canvas, packed like Android's `ARGB_8888` `setPixels`. After `advance` returns `GifStep.Frame`, the canvas holds that composited frame until the next `advance` or `seek`, and `copyPixels` copies it into an `IntArray` the caller owns. The previous frame's disposal is applied at the start of the next `advance`, never before the caller has copied.
- Looping: `GifStep.End` comes only from the trailer, or from a complete input that stops exactly between frames. Before the file is complete, the decoder stops at the frontier with `NeedMoreData` and never wraps. The caller decides on `End` whether to `seek(0)`. `loopCount` reports the NETSCAPE2.0 or ANIMEXTS1.0 value as written: null when absent, 0 for forever, otherwise the number of extra plays (the browser reading).
- Scrubbing: `seek` accepts frame 0 or any frame already decoded. The decoder snapshots the full canvas as it stands before a new frame is drawn, after the previous frame's disposal, together with the byte position of that frame's first block. A seek restores the nearest earlier snapshot, or a cleared canvas for frame 0, and decodes forward without output until it reaches the target. Snapshots start every frame. When they reach `GifLimits.maxSnapshotBytes`, every other one is dropped and the interval doubles, so they stay roughly even across the file and their arrays are reused. `frameAt` maps a playback position to a decoded frame.
- Memory and work are bounded by `GifLimits`, checked before anything is allocated: the canvas (`maxCanvasPixels`, which also caps each frame's declared area, so a tiny canvas cannot drive billions of hidden pixels), one restore-previous backup that is allocated only when a frame uses disposal 3, the snapshots (`maxSnapshotBytes`), and one delay per frame (`maxFrames`). LZW tables are fixed 4096-entry arrays that every frame reuses, and decoding allocates nothing per pixel. A 50 MB GIF therefore holds at most two canvases and the snapshot budget, whatever its length.
- Corrupt input throws `GifDecodeException` with a `Reason`: not a GIF, corrupt structure or LZW stream, truncated inside a block once the input is complete, a limit exceeded, or no frames. Phase 2 falls back to `Movie` on any of these. A decoder that has thrown is not used again.
- Where GIF readers disagree, the decoder follows browsers: a delay of 10 ms or less plays at 100 ms; disposal 2 clears the frame's rectangle to transparent, not to the background colour; disposal 3 on the first frame restores to a cleared canvas; disposal values 4 to 7 act as no disposal; frame rectangles are clipped to the canvas; colour indices past the colour table's end draw opaque black; a frame whose LZW data ends early or has no end code keeps the pixels it decoded, and LZW decoding stops at the frame's last pixel, skipping the rest of that frame's data, as Firefox does; and a missing trailer ends at the last whole frame. Out of spec, a frame with neither a local nor a global colour table, an LZW minimum code size outside 2 to 8, or a canvas of zero width or height fails as corrupt rather than guessing.
- `extractFirstGifFramePrefix` walks the same `GifBlockWalker` up to the end of frame 1's image data and returns those bytes plus a `0x3B` trailer. That makes a one-frame GIF a native decoder can show at once. It returns null until frame 1 has fully arrived, never returns a partial frame, and never scans past its `maxBytes` cap.

## Consequences

The decoder can sit in front of `Movie` without changing what users see: anything it rejects can fall back to the complete-file path. The test reference is `javax.imageio`, which returns raw frames and raw metadata. The tests build reference canvases from ImageIO's frames using the rules above, so delays, disposal and clipping are checked against those rules, not against ImageIO's behaviour. ImageIO also misplaces the rows of interlaced frames 2 to 4 rows tall; those are checked against the fixture's own pixels, and random fixtures for the ImageIO comparison avoid them. Track 0d's in-file frame-delay patcher walks GIF blocks separately; the two walkers should become one `GifBlockWalker` once both have landed. Wiring this into the Viewer (Phase 2) must keep ADR 0169's single render thread, since the decoder, like `Movie`, is not thread-safe.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoder.kt`: `StreamingGifDecoder`, `GifInput`, `GifStep`, `GifLimits`, `GifDecodeException`, `streamingGifDecoder`, `frameAt`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/KotlinGifDecoder.kt`: `KotlinGifDecoder`, `KotlinGifDecoder.advance`, `KotlinGifDecoder.seek`, `KotlinGifDecoder.takeSnapshot`, `KotlinGifDecoder.applyPendingDisposal`, `KotlinGifDecoder.recordDelay`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/GifBlockWalker.kt`: `GifBlockWalker`, `GifBlockWalker.next`, `GifBlockWalker.ensure`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/GifLzwRasterizer.kt`: `GifLzwRasterizer`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/gif/GifFirstFramePrefix.kt`: `extractFirstGifFramePrefix`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `whole-file, byte-by-byte and random-chunk decoding match ImageIO pixel for pixel (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `the decoder never reads past the committed watermark, even inside a sub-block or an LZW code (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `deferred clear codes and full code tables decode like ImageIO (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `interlaced frames of every height follow the four GIF passes, including the 2 to 4 rows ImageIO gets wrong (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `GIF87a files without extensions decode (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `delays of 10 ms or less play at 100 ms like browsers, and the loop count comes from NETSCAPE2_0 (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `seeking to any decoded frame from the bounded snapshots renders the same canvas as playing through (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `seeking back while the file is still downloading resumes at the frontier without a gap (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `frames outside the canvas are clipped and a missing trailer ends at the last whole frame (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/StreamingGifDecoderTest.kt`: `frameAt maps a playback position onto the decoded frames (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifMalformedInputTest.kt`: `corrupt structure fails with a typed reason (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifMalformedInputTest.kt`: `LZW data that ends early, lacks an end code or overflows the frame keeps the pixels it decoded, like browsers (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifMalformedInputTest.kt`: `declared limits stop huge canvases and frame floods before they allocate (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifMalformedInputTest.kt`: `a file that ends early stops at the last whole frame or fails as truncated, never past it (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifMalformedInputTest.kt`: `seeded mutations of valid files decode or fail cleanly without hanging or crashing (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifFirstFramePrefixTest.kt`: `the first-frame prefix appears only once frame 1 has fully arrived and decodes to exactly that frame (ADR 0231)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/gif/GifFirstFramePrefixTest.kt`: `a GIF that ends before any frame or whose first frame is too large fails with a typed reason (ADR 0231)`
- Left to prose: decode throughput on a phone, which only `GifDecodeBenchmarkTest` measured on a host; run it with `THEORIA_GIF_BENCH=1`.

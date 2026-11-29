# 0227. Media starts are timed into a report section that cannot hold a source or address, and the loopback bench models connection costs

Status: Accepted

## Context

Making GIFs, videos and episodes start sooner needs two kinds of numbers: what real phones see, and repeatable loopback runs that separate one cost from another. The diagnostics report (ADR 0103) is shared by the user, so anything recorded there must be safe to hand over without trusting a redaction pass to catch a source name, post id or address. The loopback bench (ADR 0109) had one shared token bucket and a fixed time to first byte, so it could not show the cost of opening a connection, a CDN that caps each connection, a 50 MB GIF, an MP4 whose `moov` comes last, or a slow episode hoster.

## Decision

- `MediaStart` follows one start of one item from demand to its end: resolve, first byte, ready, first frame, first motion, stalls (count and time while the user wants playback), bytes, container, transport, start path and failure class. Its end writes one `MediaTimingEvent` into `MediaTimings.log`, a fixed-size ring (`MediaTimingLog`) kept only in memory: recording is one small object per start and never touches disk or the main thread, and the oldest events fall out. A start that ends before its first frame is recorded with no first frame.
- `MediaTimingEvent` holds only numbers, booleans and enums, so no release build can put a source, post, address, file name or credential in it. The optional `MediaDebugRef` (source key and post) is a separate field of `MediaTimingRecord`, filled only when `debugDiagnosticsEnabled` (a build constant, as in ADR 0103) and the log's own switch are both on. The report's Media timing section is one line per record and passes through the report's redaction like every section.
- Videos are timed by a `MediaStartListener` that each feed and Viewer player carries from creation: a playlist change starts a timing, `STATE_IDLE`, an error, release or the next playlist change ends it. First motion is the first moment after the first frame while the player is playing. Bytes count only the item's first pass (from network or cache), since a looping clip's player reads several loops ahead. Viewer GIFs are timed by `ViewerGifPlayer`: demand when its load starts, ready when the `Movie` is decoded, first frame when the renderer first shows a frame and first motion when it shows one at a later position. Code that knows more than the player (when the user asked and when the post resolved, an episode rather than a video, the post) adds it with `Player.noteMediaDemand` right after leasing the player; the metered flag comes from the check passed to `MediaTimingLog.useMeteredCheck`. Protocol is `HTTP` or `LOCAL` until the HTTP stack reports its version.
- The same starts emit async trace slices with one cookie per start: `TheoriaViewerDemandToFirstFrame` for Viewer video and `TheoriaGifDemandToLoaded`, `TheoriaGifDemandToFirstFrame` and `TheoriaGifDemandToFirstMotion` for Viewer GIFs. A slice whose milestone never came ends inside a `TheoriaMediaStartAbandoned` section, which `scripts/trace_player_frames.py` uses to report it as abandoned rather than shown. Video slices start when the player is given its item, not at the user's tap.
- `BenchMediaServer` can charge a connect cost once per new connection (standing in for TCP and TLS set-up) and cap each connection on its own, beside the existing link cap shared by every connection; `BenchMediaServer.fromArguments` reads both from the instrumentation arguments that `scripts/media_bench_device.py` passes (`--connect-ms`, `--connection-mbps`), and both are off by default so earlier rounds stay comparable.
- `MediaStartupBenchmarkTest` holds the start-up scenarios, each run once per process: `gifSmallFirstFrame` and `gifLargeFirstFrame` (50 MB solid-colour GIFs whose first frame is a few hundred bytes or a 2.3 MB literal frame) through the Viewer's own GIF download and `Movie` decode, `mp4Faststart` and `mp4TrailingMoov` (one ffmpeg encode with and without `+faststart`), and `hlsDelayedHoster` (the same HLS stream from the normal server and from one whose every response is late by `--hoster-delay-ms`). Video scenarios warm the codecs from a separate server so its connections cannot be reused. They report first byte, first frame, first motion, first-loop stall, requests, wasted bytes and peak resident memory under scenario and metric names that later rounds keep. The script writes the GIFs itself (frames written as literal 9-bit codes, a clear code every `LITERAL_RUN` pixels, so a file's size depends only on its pixel count), and checks each MP4's top-level box order when it makes it; the test checks it again before playing.

## Consequences

The report shows real-device start-up without anything that identifies what was watched, and adding a text field to `MediaTimingEvent` fails a test. Events live only until the process ends, so a report built after a restart has none from before it. Loopback numbers still show where time goes, not what a phone on a real network sees. The GIF scenarios call the Viewer's current download and decode directly, so a new GIF pipeline must change them to measure itself.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaTiming.kt`: `MediaTimingEvent`, `MediaDebugRef`, `MediaTimingRecord`, `MediaTimingLog`, `MediaTimings`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStart.kt`: `MediaStart`, `MediaTraceWriter`, `MediaStartSlices`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `MediaStartListener`, `noteMediaDemand`, `mediaFailureOf`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/DiagnosticReporter.kt`: `DiagnosticSection`, `DiagnosticReporter`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ExoVideoComponents.kt`: `MediaTraceSections`, `mediaStartSlices`, `AndroidMediaTraceWriter`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVideoPlayerPool.kt`: `ViewerVideoPlayerPool`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FeedPreviewPlayerPool`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifPlayer.kt`: `ViewerGifPlayer`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerGifFrameRenderer.kt`: `ViewerGifFrameRenderer`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/BenchMediaServer.kt`: `BenchMediaServer`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/MediaStartupBenchmarkTest.kt`: `MediaStartupBenchmarkTest`, `topLevelBoxes`
- `scripts/media_bench_device.py`: `solid_gif`, `literal_lzw`, `compressed_lzw`, `mp4_top_level_boxes`, `generate_startup_media`
- `scripts/trace_player_frames.py`: `PRESENTATIONS`, `classify_presentations`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaTimingTest.kt`: `the media timing log keeps only the newest events (ADR 0227)`, `a media timing event has no field that can hold a source, post, address or file name (ADR 0227)`, `debug references reach the report only when debug diagnostics are on (ADR 0227)`, `a start measures every milestone from the earliest demand and closes unreached trace slices as abandoned (ADR 0227)`, `a metered check fills the flag and a failing check leaves it unknown (ADR 0227)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaStartListenerTest.kt`: `a viewer playback is timed from its demand to first frame and motion, with stalls, first-pass bytes and transport (ADR 0227)`, `a new item ends the previous playback before its first frame and an error ends with its class (ADR 0227)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/DiagnosticReporterTest.kt`: `the media timing section carries timings but no source, post, address or file name, and debug references are redacted (ADR 0103, 0227)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerGifFrameRendererTest.kt`: `each shown frame reports its position, which times the GIF's first frame and first motion (ADR 0227)`
- `scripts/tests/test_trace_player_frames.py`: `test_viewer_and_gif_starts_are_abandoned_only_inside_the_media_start_section_adr_0227`
- `scripts/tests/test_media_bench_device.py`: `test_both_shapes_decode_to_solid_frames_and_grow_past_the_target_adr_0227`, `test_only_the_large_shape_puts_a_full_literal_frame_first_adr_0227`, `test_top_level_boxes_follow_sizes_including_64_bit_and_to_end_of_file_adr_0227`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/BenchMediaServerDeviceTest.kt`: `aNewConnectionWaitsOutTheConnectCostOnceAndKeepAliveRequestsSkipIt_adr_0227`, `thePerConnectionCapLimitsEachConnectionOnItsOwnWhileTheLinkCapIsShared_adr_0227`
- Left to prose: that ffmpeg's own output keeps `moov` where asked is checked when the fixtures are made and by a test that needs ffmpeg, which CI lacks; that R8 removes the debug reference from release builds shows only in a release build; that the pools attach the listener and `ViewerGifPlayer` reports its milestones shows only on a device, in the benchmark's telemetry check; that every new scenario reports valid metrics shows only in a bench run on a device.

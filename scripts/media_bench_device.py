#!/usr/bin/env python3
"""Run the media buffering benchmark on a device and summarize it.

    scripts/media_bench_device.py run --serial R5CWC0SXR3A --label baseline [--runs 3]
    scripts/media_bench_device.py run --serial R5CWC0SXR3A --label ab --skip-build \
        --variant base=build/media-bench/apks/base --variant head=build/media-bench/apks/head
    scripts/media_bench_device.py record --round 0 build/media-bench/baseline/results.json

`run` generates the test media (ffmpeg for video, this script for the GIFs), builds the debug and test APKs, proves both are the isolated debug
lane (`scripts/verify_device_apk.py`) before installing them, copies the media into the debug app's
`cache/media-bench` (through `run-as`), and runs each `MediaBufferingBenchmarkTest`, `MediaStartupBenchmarkTest` and
`FeedStandingStartBenchmarkTest` scenario once per run in a fresh app process. `feedStandingStart` composes a real feed
grid of six video cards and times each from being placed to its first frame, so it includes the activation wait that
the pool-level scenarios skip. The tests serve that media from a throttled loopback server inside the
app process: a link cap shared by every connection (`--rate-mbps`), a fixed time to first byte (`--ttfb-ms`), and
optionally a connect cost paid once per new connection (`--connect-ms`, standing in for TCP and TLS set-up) and a cap
on each connection on its own (`--connection-mbps`, like a CDN that throttles per connection). The
summary is the median of every metric across runs. With `--variant NAME=DIR` (APK pairs saved from earlier
builds), each run installs and measures every variant in turn, swapping their order every run, so variants share
the phone's thermal and network conditions; one results file is written per variant. `record` writes a summary into
the local, gitignored `.docs/exec/media-buffering-metrics.json` as one round entry.

Only `com.theoriacodex.debug` and its test package are installed; no provider media is involved.
"""

from __future__ import annotations

import argparse
import json
import os
import statistics
import struct
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MEDIA = ROOT / "build" / "media-bench" / "media"
METRICS_FILE = ROOT / ".docs" / "exec" / "media-buffering-metrics.json"
APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
DEBUG_PACKAGE = "com.theoriacodex.debug"
BUFFERING_CLASS = "com.theoriacodex.app.viewer.MediaBufferingBenchmarkTest"
STARTUP_CLASS = "com.theoriacodex.app.viewer.MediaStartupBenchmarkTest"
STANDING_CLASS = "com.theoriacodex.app.viewer.FeedStandingStartBenchmarkTest"
PREFETCHED_ENTER_CLASS = "com.theoriacodex.app.viewer.FeedPrefetchedEnterBenchmarkTest"
RUNNER = "com.theoriacodex.debug.test/androidx.test.runner.AndroidJUnitRunner"
SCENARIO_CLASSES = {
    **{name: BUFFERING_CLASS for name in (
        "feedToViewer", "viewerSeekAndScrub", "viewerInstantDrag", "galleryPaging", "viewerSwipe", "feedScroll",
        "feedScrollTrailingMoov")},
    **{name: STARTUP_CLASS for name in (
        "gifSmallFirstFrame", "gifLargeFirstFrame", "gifOrdinary", "mp4Faststart", "mp4TrailingMoov", "hlsDelayedHoster")},
    "feedStandingStart": STANDING_CLASS,
    "feedPrefetchedEnter": PREFETCHED_ENTER_CLASS,
}
SCENARIOS = tuple(SCENARIO_CLASSES)
OPT_IN_SCENARIOS = ("gifOrdinary", "feedScrollTrailingMoov", "feedStandingStart", "feedPrefetchedEnter")
UI_SCENARIOS = ("feedStandingStart", "feedPrefetchedEnter")
GIF_STARTUP_SCENARIOS = ("gifSmallFirstFrame", "gifLargeFirstFrame", "gifOrdinary")
STARTUP = MEDIA / "startup"
GIF_TARGET_BYTES = 50_000_000
GIF_WIDTH, GIF_HEIGHT = 1920, 1080
ORDINARY_GIF_WIDTH, ORDINARY_GIF_HEIGHT, ORDINARY_GIF_TARGET_BYTES = 480, 270, 5_000_000
GIF_DELAY_CS = 10  # MediaStartupBenchmarkTest's GIF_FRAME_DELAY_MS
LITERAL_RUN = 250  # literal codes between clear codes: stays well below the 512 entries that widen codes to 10 bits
DEVICE_MEDIA = "cache/media-bench"
STATUS_PREFIX = "INSTRUMENTATION_STATUS: mediaBench="

# name -> (unit, what one sample measures). Lower is better unless the name says otherwise.
METRICS = {
    "feed_preview_ttff_ms": ("ms", "feed card lease to first rendered frame, median of 4 simultaneous cards"),
    "viewer_ttff_from_feed_ms": ("ms", "Viewer lease to first frame for a clip a feed card was playing"),
    "viewer_time_to_playing_from_feed_ms": ("ms", "Viewer lease to isPlaying for that clip"),
    "viewer_rebuffer_count": ("count", "rebuffers while the clip loops twice in the Viewer"),
    "viewer_rebuffer_ms": ("ms", "time spent rebuffering while the clip loops twice"),
    "clip_bytes_per_view_mb": ("MB", "bytes served for the clip: feed autoplay plus two Viewer loops (file 7.3 MB)"),
    "clip_duplicate_mb": ("MB", "bytes of that clip served more than once (re-downloaded ranges)"),
    "feed_bytes_after_viewer_open_mb": ("MB", "bytes the other three feed clips kept downloading after the Viewer opened"),
    "feed_return_all_playing_ms": ("ms", "Viewer closed: four cards lease again until all four are playing"),
    "feed_resume_after_short_viewer_ms": ("ms", "Viewer opened and closed within the release grace: stopped cards resume until all play"),
    "viewer_ttff_cold_ms": ("ms", "Viewer lease to first frame for a 90 s video nothing had loaded"),
    "seek_to_resume_ms": ("ms", "seek past the buffer to playing again, median of 4 seeks"),
    "seek_to_resume_max_ms": ("ms", "slowest of those 4 seeks"),
    "viewer_time_to_playing_cold_ms": ("ms", "Viewer lease to isPlaying for that 90 s video"),
    "seek_rebuffer_count": ("count", "stalls while playing through the seek and scrub session (4 seeks, two drags and a release), seeks excluded"),
    "seek_rebuffer_ms": ("ms", "time spent in those stalls"),
    "scrub_first_frame_ms": ("ms", "drag start to its first preview frame, past the buffer, through the page's scrub previews"),
    "scrub_frame_ms": ("ms", "moving to a target past the buffer to its preview frame, median of the drag's 3 targets"),
    "scrub_bytes_mb": ("MB", "bytes downloaded to show those 3 preview frames"),
    "seek_after_scrub_ms": ("ms", "release seek to the last previewed position until playing"),
    "scrub_second_drag_first_frame_ms": ("ms", "a second drag on the same page, after the release seek settles, to its first frame"),
    "seek_after_cold_scrub_ms": ("ms", "a third drag rests between two keyframes where nothing has loaded (41.4 s) and releases: release seek until playing"),
    "long_bytes_mb": ("MB", "bytes served for the 90 s video over the seek and scrub session"),
    "long_duplicate_mb": ("MB", "bytes of the 90 s video served more than once"),
    "gallery_open_to_first_page_ms": ("ms", "Viewer session start to page 1 decoded at screen size"),
    "page_load_p50_ms": ("ms", "page becomes current to decoded, median while reading 40 pages at 1.2 s each"),
    "page_load_p90_ms": ("ms", "90th percentile of the same"),
    "pages_ready_ahead": ("pages", "of the next 10 pages, how many are on disk when a page opens (higher is better)"),
    "skim_shown_pct": ("%", "pages shown within 200 ms while skimming 35 pages (higher is better)"),
    "skim_shown_p50_ms": ("ms", "median time to show the skimmed pages that made it"),
    "peak_memory_delta_mb": ("MB", "peak Java plus native heap growth while paging"),
    "peak_memory_mb": ("MB", "peak Java plus native heap while paging"),
    "gallery_bytes_mb": ("MB", "bytes served for gallery pages over the session"),
    "gallery_duplicate_mb": ("MB", "gallery page bytes served more than once"),
    "swipe_ttff_ms": ("ms", "swipe start to the neighbour video's first frame (three 90 s videos, 20 s on the middle one)"),
    "swipe_time_to_playing_ms": ("ms", "swipe start until the neighbour video plays"),
    "swipe_rebuffer_count": ("count", "rebuffers in the 3 s after the swipe"),
    "swipe_target_bytes_before_mb": ("MB", "bytes of the swiped-to video downloaded before the swipe (prefetch)"),
    "swipe_unvisited_neighbour_mb": ("MB", "bytes of the neighbour never visited"),
    "swipe_session_mb": ("MB", "bytes of all three videos over the swipe session"),
    "feed_scroll_ttff_ms": ("ms", "scroll start to the first frame of the two cards that came on screen (slower of the two via median())"),
    "feed_scroll_all_playing_ms": ("ms", "scroll start until all four visible cards play"),
    "feed_scrolled_past_mb": ("MB", "bytes the two scrolled-past clips (2 s on screen) downloaded in the 8 s after leaving it"),
    "feed_scroll_back_playing_ms": ("ms", "scrolling back until the two returning cards play again"),
    "feed_scroll_visible_ttff_ms": ("ms", "feed open to the first frame of the four visible cards, median, while the look-ahead starts beside them"),
    "feed_scroll_session_mb": ("MB", "bytes of all eight clips over the scroll session, the look-ahead's unplayed clips included"),
    "feed_scroll_entered_prefetch_starts": ("count", "of the two cards that scroll on, how many started from the look-ahead's bytes (path PREFETCH)"),
    "feed_scroll_entered_active_ttff_ms": ("ms", "batch activation of the two entering cards to first rendered frame (slower of the two via median())"),
    "feed_scroll_entered_recorded_ttff_ms": ("ms", "firstFrame of the two cards that scroll on as the app's timing records report it (slower of the two via median())"),
    "feed_scroll_entered_first_byte_ms": ("ms", "first byte of the two cards that scroll on as their timing records report it (slower of the two via median())"),
    "feed_scroll_entered_prefetched_mb": ("MB", "bytes of the two clips that scroll on, downloaded before the scroll (the look-ahead's head and tail)"),
    "feed_scroll_prefetch_unplayed_mb": ("MB", "bytes of the two clips the look-ahead wanted after the scroll and never showed (cost of stopping there)"),
    "feed_scroll_visible_rebuffers": ("count", "rebuffers of the four visible cards between their start and the scroll, while the look-ahead ran beside them"),
    "peak_rss_mb": ("MB", "peak resident memory of the app process while paging"),
    "feed_standing_ttff_ms": ("ms", "standing first screen of six composed 1080p video cards: card placed to its first frame, median"),
    "feed_standing_last_frame_ms": ("ms", "first card placed until the last of the six shows its first frame"),
    "feed_standing_lease_ms": ("ms", "card placed until its player is on its PlayerView (activation wait plus lease), median"),
    "feed_standing_request_ms": ("ms", "card placed until its first request reaches the server, median"),
    "feed_standing_recorded_ttff_ms": ("ms", "firstFrame of the same cards as the app's own timing records report it, median"),
    "feed_standing_longest_frame_ms": ("ms", "longest main-thread frame interval from setContent until 1 s after the last first frame"),
    "feed_standing_slow_frames": ("count", "frame intervals over twice the median interval in that window"),
    "feed_standing_rebuffering": ("count", "cards rebuffering 1 s after the last first frame; each must resume playing"),
    "feed_prefetched_enter_ttff_ms": ("ms", "real Compose feed grid scrolling onto prefetched 1080p cards: card placed to first frame, median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_active_ttff_ms": ("ms", "real Compose feed grid scrolling onto prefetched 1080p cards: card active to first frame, median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_scroll_ttff_ms": ("ms", "real Compose feed grid scroll start to entering cards' first frame, median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_lease_ms": ("ms", "card active until its player is observed attached on its PlayerView (pre-draw/frame scan), median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_recorded_ttff_ms": ("ms", "firstFrame of entering cards as the app's own timing records report it, median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_first_byte_ms": ("ms", "firstByte of entering cards as the app's own timing records report it, median (slower of two on a 2-column grid)"),
    "feed_prefetched_enter_prefetch_starts": ("count", "entering cards that started from prefetched cache bytes (path PREFETCH)"),
    "feed_prefetched_enter_reused_players": ("count", "entering cards that reused an ExoPlayer previously attached to an earlier card"),
    "feed_prefetched_enter_prefetched_mb": ("MB", "bytes of entering cards already in the disk cache before scroll"),
    "feed_prefetched_enter_longest_frame_ms": ("ms", "longest main-thread frame interval from scroll until 1 s after entering cards show"),
    "feed_prefetched_enter_slow_frames": ("count", "frame intervals over twice the median interval in that window"),
    "hls_hoster_delay_ms": ("ms", "extra time to first byte of every response from the delayed hoster"),
}
METRICS |= {
    name.replace("feed_scroll", "feed_tail_scroll"): (unit, f"feedScrollTrailingMoov, the same with clips that keep moov after mdat: {what}")
    for name, (unit, what) in list(METRICS.items()) if name.startswith("feed_scroll")
}
# MediaStartupBenchmarkTest: one cold start per scenario in a fresh process, codecs warmed on another server first.
for _prefix, _what in (
    ("gif_small_first", "50 MB GIF whose first frame is a few hundred bytes"),
    ("gif_large_first", "50 MB GIF whose first frame is a 2.3 MB literal frame"),
    ("gif_ordinary", "5 MB 480x270 GIF about 3.4 s long, whose download is faster than its playback"),
):
    METRICS |= {
        f"{_prefix}_first_byte_ms": ("ms", f"{_what}: request to the first response leaving the server"),
        f"{_prefix}_client_first_byte_ms": ("ms", f"{_what}: request to the first bytes the app's GIF download committed to its file"),
        f"{_prefix}_ready_ms": ("ms", f"{_what}: request to the whole file downloaded through the Viewer's GIF download"),
        f"{_prefix}_first_frame_ms": ("ms", f"{_what}: request to frame 1 drawn by the Viewer's GIF path, from the partial file once frame 1 has arrived (ADR 0235)"),
        f"{_prefix}_complete_first_frame_ms": ("ms", f"{_what}: request to frame 1 drawn from the complete file, the Viewer's first frame before ADR 0235"),
        f"{_prefix}_prefix_frame": ("flag", f"{_what}: 1 when frame 1 was drawn from the partial file"),
        f"{_prefix}_first_motion_ms": ("ms", f"{_what}: request to frame 2 drawn, due one frame delay after frame 1"),
        f"{_prefix}_first_loop_stall_ms": ("ms", f"{_what}: time the first loop waited at the download frontier (ADR 0238); before it, total lateness of every frame in a loop played from the complete file"),
        f"{_prefix}_stall_count": ("count", f"{_what}: times the first loop waited at the download frontier (ADR 0238)"),
        f"{_prefix}_decode_mb_per_s": ("MB/s", f"{_what}: compressed MB per second decoding every frame of the downloaded file through the streaming decoder into a bitmap (higher is better)"),
        f"{_prefix}_wasted_mb": ("MB", f"{_what}: bytes served beyond the file's size"),
        f"{_prefix}_requests": ("count", f"{_what}: HTTP requests"),
        f"{_prefix}_peak_rss_mb": ("MB", f"{_what}: peak resident memory of the app process"),
        f"{_prefix}_peak_heap_delta_mb": ("MB", f"{_what}: peak Java plus native heap growth"),
    }
for _prefix, _what in (
    ("mp4_faststart", "10 s 1080p MP4 with moov before mdat"),
    ("mp4_trailing_moov", "the same MP4 with moov after mdat"),
):
    METRICS |= {
        f"{_prefix}_first_byte_ms": ("ms", f"{_what}: demand to the first response leaving the server"),
        f"{_prefix}_ttff_ms": ("ms", f"{_what}: demand to first rendered frame"),
        f"{_prefix}_first_motion_ms": ("ms", f"{_what}: demand to the first frame at a later position"),
        f"{_prefix}_first_loop_stall_ms": ("ms", f"{_what}: rebuffering before the first loop ends"),
        f"{_prefix}_requests": ("count", f"{_what}: HTTP requests until the first loop ends"),
        f"{_prefix}_wasted_mb": ("MB", f"{_what}: bytes served more than once"),
        f"{_prefix}_peak_rss_mb": ("MB", f"{_what}: peak resident memory of the app process"),
    }
for _prefix, _what in (("hls", "20 s HLS stream, 2 s segments"), ("hls_delayed_hoster", "the same stream from a delayed hoster")):
    METRICS |= {
        f"{_prefix}_ttff_ms": ("ms", f"{_what}: demand to first rendered frame"),
        f"{_prefix}_first_motion_ms": ("ms", f"{_what}: demand to the first frame at a later position"),
        f"{_prefix}_first_byte_ms": ("ms", f"{_what}: demand to the first response leaving the server"),
        f"{_prefix}_stall_ms": ("ms", f"{_what}: rebuffering in the 6 s after its first frame, counting a stall still open at the end"),
        f"{_prefix}_requests": ("count", f"{_what}: HTTP requests until those 6 s end"),
        f"{_prefix}_wasted_mb": ("MB", f"{_what}: bytes served more than once"),
        f"{_prefix}_peak_rss_mb": ("MB", f"{_what}: peak resident memory of the app process"),
    }
# viewerInstantDrag: one 1 s instant-seek drag (a move every 16 ms) per stretch of the 90 s video, resting and released.
for _kind, _where in (
    ("buffered", "forward within the buffer"),
    ("watched", "back into the watched first seconds"),
    ("unbuffered", "forward past the buffer, to 90%"),
):
    METRICS |= {
        f"instant_{_kind}_drag_frames": ("frames", f"frames shown while dragging {_where} (higher is better)"),
        f"instant_{_kind}_drag_gap_ms": ("ms", f"longest wait for a new frame while dragging {_where}"),
        f"instant_{_kind}_rest_ms": ("ms", f"last move {_where} to a frame of the target's keyframe group"),
        f"instant_{_kind}_release_ms": ("ms", f"release {_where} to the frame at the target"),
        f"instant_{_kind}_mb": ("MB", f"bytes downloaded for the drag {_where} and its release"),
    }


def generate_media() -> None:
    """Deterministic H.264/AAC clips and JPEG pages, generated once into the build directory."""
    MEDIA.mkdir(parents=True, exist_ok=True)
    gallery = MEDIA / "gallery"
    gallery.mkdir(exist_ok=True)
    jobs = []
    (MEDIA / "tail").mkdir(exist_ok=True)
    for index, hue in zip(range(1, 9), (0, 90, 180, 270, 135, 315, 30, 210)):
        jobs.append((MEDIA / f"clip_{index}.mp4", video_args(15, hue, keyframe_seconds=1)))
        jobs.append((MEDIA / "tail" / f"clip_{index}.mp4", trailing_moov(video_args(15, hue, keyframe_seconds=1))))
    for index, hue in zip(range(1, 4), (45, 225, 300)):
        jobs.append((MEDIA / f"long_{index}.mp4", video_args(90, hue, keyframe_seconds=2)))
    for output, args in jobs:
        if not output.exists():
            run(["ffmpeg", "-loglevel", "error", "-y", *args, str(output)])
    if not (gallery / "page_080.jpg").exists():
        run([
            "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1280x1808:r=1:d=80",
            "-vf", "noise=alls=10:allf=t", "-q:v", "4", "-start_number", "1", str(gallery / "page_%03d.jpg"),
        ])
    generate_startup_media()


def generate_startup_media() -> None:
    """MediaStartupBenchmarkTest's fixtures: two 50 MB GIFs, an MP4 faststart/trailing-moov pair and an HLS stream."""
    (STARTUP / "hls").mkdir(parents=True, exist_ok=True)
    for name, large_first in (("gif_small_first.gif", False), ("gif_large_first.gif", True)):
        if not (STARTUP / name).exists():
            (STARTUP / name).write_bytes(solid_gif(GIF_WIDTH, GIF_HEIGHT, GIF_TARGET_BYTES, large_first)[0])
    if not (STARTUP / "gif_ordinary.gif").exists():
        (STARTUP / "gif_ordinary.gif").write_bytes(solid_gif(ORDINARY_GIF_WIDTH, ORDINARY_GIF_HEIGHT, ORDINARY_GIF_TARGET_BYTES, False)[0])
    for name, flags in (("faststart.mp4", ["-movflags", "+faststart"]), ("trailing_moov.mp4", [])):
        output = STARTUP / name
        if not output.exists():
            run(["ffmpeg", "-loglevel", "error", "-y", *trailing_moov(video_args(10, 60, keyframe_seconds=1)), *flags, str(output)])
        boxes = mp4_top_level_boxes(output.read_bytes())
        if (boxes.index("moov") < boxes.index("mdat")) != (name == "faststart.mp4"):
            raise RuntimeError(f"{name} has top-level boxes {boxes}")
    if not (STARTUP / "hls" / "index.m3u8").exists():
        run([
            "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=30:d=20",
            "-f", "lavfi", "-i", "sine=f=440:d=20", "-vf", "noise=alls=8:allf=t",
            "-c:v", "libx264", "-preset", "veryfast", "-b:v", "3M", "-g", "60", "-keyint_min", "60",
            "-sc_threshold", "0", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k",
            "-f", "hls", "-hls_time", "2", "-hls_playlist_type", "vod",
            "-hls_segment_filename", str(STARTUP / "hls" / "segment_%03d.ts"), str(STARTUP / "hls" / "index.m3u8"),
        ])


def mp4_top_level_boxes(data: bytes) -> list[str]:
    """The four-character types of an MP4's top-level boxes, in file order."""
    boxes, position = [], 0
    while position + 8 <= len(data):
        size, kind = struct.unpack(">I4s", data[position:position + 8])
        if size == 1:
            size = struct.unpack(">Q", data[position + 8:position + 16])[0]
        elif size == 0:
            size = len(data) - position
        boxes.append(kind.decode("latin-1"))
        if size < 8:
            break
        position += size
    return boxes


def solid_gif(width: int, height: int, target_bytes: int, large_first: bool) -> tuple[bytes, int]:
    """An animated GIF of solid-colour frames that grows past target_bytes; returns it and where frame 1 ends.

    Frame 1 is either LZW-compressed (a few hundred bytes) or written as literal codes like every later frame
    (9 bits a pixel), so the two shapes differ only in how far into the file the first frame reaches.
    """
    palette = b"".join(bytes(((i * 37) % 256, (i * 91) % 256, (i * 151) % 256)) for i in range(256))
    out = bytearray(b"GIF89a" + struct.pack("<HHBBB", width, height, 0xF7, 0, 0) + palette)
    out += b"\x21\xFF\x0BNETSCAPE2.0\x03\x01\x00\x00\x00"
    first_frame_end, frame, pixels = 0, 0, width * height
    while frame == 0 or len(out) < target_bytes:
        index = frame % 256
        out += b"\x21\xF9\x04\x04" + struct.pack("<H", GIF_DELAY_CS) + b"\x00\x00"
        out += b"\x2C" + struct.pack("<HHHHB", 0, 0, width, height, 0)
        data = literal_lzw(index, pixels) if frame or large_first else compressed_lzw(bytes([index]) * pixels)
        out += b"\x08" + b"".join(bytes((len(data[i:i + 255]),)) + data[i:i + 255] for i in range(0, len(data), 255))
        out += b"\x00"
        frame += 1
        first_frame_end = first_frame_end or len(out)
    out += b"\x3B"
    return bytes(out), first_frame_end


class _Bits:
    def __init__(self) -> None:
        self.out, self.value, self.count = bytearray(), 0, 0

    def write(self, code: int, size: int) -> None:
        self.value |= code << self.count
        self.count += size
        while self.count >= 8:
            self.out.append(self.value & 0xFF)
            self.value >>= 8
            self.count -= 8

    def flush(self) -> bytes:
        if self.count:
            self.out.append(self.value & 0xFF)
        return bytes(self.out)


def literal_lzw(index: int, pixels: int) -> bytes:
    """8-bit LZW data that spells every pixel as its own 9-bit code, with a clear code every LITERAL_RUN pixels."""
    clear, end = 256, 257
    period = LITERAL_RUN * 8  # eight runs of 251 nine-bit codes end on a byte boundary, so the bytes repeat
    chunk = _Bits()
    for _ in range(8):
        chunk.write(clear, 9)
        for _ in range(LITERAL_RUN):
            chunk.write(index, 9)
    tail, remaining = _Bits(), pixels % period
    while remaining:
        run_length = min(LITERAL_RUN, remaining)
        tail.write(clear, 9)
        for _ in range(run_length):
            tail.write(index, 9)
        remaining -= run_length
    tail.write(end, 9)
    return chunk.flush() * (pixels // period) + tail.flush()


def compressed_lzw(pixels: bytes) -> bytes:
    """Standard GIF LZW with an 8-bit minimum code size: codes widen when the next entry needs another bit."""
    clear, end = 256, 257
    bits = _Bits()
    table: dict[tuple[int, int], int] = {}
    next_code, size = end + 1, 9
    bits.write(clear, size)
    current = pixels[0]
    for pixel in pixels[1:]:
        code = table.get((current, pixel))
        if code is not None:
            current = code
            continue
        bits.write(current, size)
        if next_code == 4096:
            bits.write(clear, size)
            table.clear()
            next_code, size = end + 1, 9
        else:
            if next_code >= 1 << size:
                size += 1
            table[(current, pixel)] = next_code
            next_code += 1
        current = pixel
    bits.write(current, size)
    bits.write(end, size)
    return bits.flush()


def video_args(seconds: int, hue: int, keyframe_seconds: int) -> list[str]:
    gop = str(30 * keyframe_seconds)
    return [
        "-f", "lavfi", "-i", f"testsrc2=s=1920x1080:r=30:d={seconds}",
        "-f", "lavfi", "-i", f"sine=f=440:d={seconds}",
        "-vf", f"noise=alls=8:allf=t,hue=h={hue}",
        "-c:v", "libx264", "-preset", "veryfast", "-b:v", "4M", "-maxrate", "4M", "-bufsize", "4M",
        "-g", gop, "-keyint_min", gop, "-sc_threshold", "0", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart",
    ]


def trailing_moov(args: list[str]) -> list[str]:
    """The same encode without faststart, so ffmpeg writes moov after mdat."""
    return [arg for arg in args if arg not in ("-movflags", "+faststart")]


def run(command: list[str], **kwargs) -> subprocess.CompletedProcess:
    return subprocess.run(command, check=True, cwd=ROOT, **kwargs)


def adb(serial: str, *args: str, capture: bool = False) -> str:
    result = subprocess.run(["adb", "-s", serial, *args], check=True, text=True, capture_output=capture)
    return result.stdout if capture else ""


def build() -> None:
    run(["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest", "--console=plain", "-q"])


def install(serial: str, apk_dir: Path | None = None) -> None:
    app_apk = apk_dir / APP_APK.name if apk_dir else APP_APK
    test_apk = apk_dir / TEST_APK.name if apk_dir else TEST_APK
    for apk, package in ((app_apk, DEBUG_PACKAGE), (test_apk, f"{DEBUG_PACKAGE}.test")):
        run([sys.executable, "scripts/verify_device_apk.py", str(apk), "--package", package])
        try:
            adb(serial, "install", "-r", "-t", str(apk))
        except subprocess.CalledProcessError:
            # A streamed install occasionally fails without a reason; one retry keeps a long session going.
            adb(serial, "install", "-r", "-t", str(apk))


def push_media(serial: str) -> None:
    """Copy the media into the debug app's cache once; a manifest of names and sizes detects changes."""
    files = sorted(path for path in MEDIA.rglob("*") if path.is_file())
    manifest = "\n".join(f"{path.relative_to(MEDIA)} {path.stat().st_size}" for path in files)
    remote = subprocess.run(
        ["adb", "-s", serial, "shell", f"run-as {DEBUG_PACKAGE} cat {DEVICE_MEDIA}/manifest.txt"],
        text=True, capture_output=True,
    ).stdout.strip()
    if remote == manifest:
        return
    (MEDIA / "manifest.txt").write_text(manifest)
    archive = subprocess.Popen(["tar", "-c", "-C", str(MEDIA), "."], stdout=subprocess.PIPE)
    subprocess.run(
        ["adb", "-s", serial, "exec-in", "run-as", DEBUG_PACKAGE, "sh", "-c",
         f"rm -rf {DEVICE_MEDIA} && mkdir -p {DEVICE_MEDIA} && tar -x -C {DEVICE_MEDIA}"],
        stdin=archive.stdout, check=True,
    )
    archive.wait()
    (MEDIA / "manifest.txt").unlink()


def instrument(serial: str, scenario: str, args: argparse.Namespace, variant_extras: dict[str, str]) -> dict:
    extras = ["-e", "mediaBenchSwipeWatchMs", str(args.swipe_watch_ms)] if args.swipe_watch_ms is not None else []
    extras += [item for key, value in variant_extras.items() for item in ("-e", key, value)]
    command = [
        "shell", "am", "instrument", "-w", "-r",
        "-e", "class", f"{SCENARIO_CLASSES[scenario]}#{scenario}",
        "-e", "mediaBench", "true",
        "-e", "mediaBenchRateMbps", str(args.rate_mbps),
        "-e", "mediaBenchTtfbMs", str(args.ttfb_ms),
        "-e", "mediaBenchConnectMs", str(args.connect_ms),
        "-e", "mediaBenchConnectionMbps", str(args.connection_mbps),
        "-e", "mediaBenchHosterDelayMs", str(args.hoster_delay_ms),
        *extras,
        RUNNER,
    ]
    if scenario in UI_SCENARIOS:
        # The scenario shows an activity over the lock screen, which cannot turn a dozing screen on by itself.
        adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
    try:
        output = adb(serial, *command, capture=True)
    except subprocess.CalledProcessError:
        # A dropped USB connection ends adb with 255; run the scenario again rather than lose the session.
        output = adb(serial, *command, capture=True)
    payloads = [line[len(STATUS_PREFIX):] for line in output.splitlines() if line.startswith(STATUS_PREFIX)]
    if not payloads:
        tail = "\n".join(output.splitlines()[-40:])
        raise RuntimeError(f"{scenario} reported no result:\n{tail}")
    result = json.loads(payloads[-1])
    check_conditions(scenario, result, args, variant_extras.get("mediaBenchRanges") != "false")
    check_motion_start(scenario, result, variant_extras.get("gifMotionStart"))
    return result


def check_conditions(scenario: str, result: dict, args: argparse.Namespace, ranges: bool) -> None:
    requested = {"rateMbps": args.rate_mbps, "ttfbMs": args.ttfb_ms,
                 "connectMs": args.connect_ms, "connectionMbps": args.connection_mbps}
    reported = result.get("conditions")
    if reported is not None and reported.pop("ranges", True) != ranges:
        raise RuntimeError(f"{scenario}: the test ran with ranges={not ranges}; rebuild the test APK")
    if reported is None and (args.connect_ms or args.connection_mbps or not ranges):
        raise RuntimeError(f"{scenario}: the installed test APK does not report the conditions it ran under; rebuild it")
    if reported is not None and reported != requested:
        raise RuntimeError(f"{scenario}: the test ran under {reported}, not the requested {requested}")


def check_motion_start(scenario: str, result: dict, requested: str | None) -> None:
    if requested is None or scenario not in GIF_STARTUP_SCENARIOS:
        return
    played = result.get("metrics", {}).get("diagnostics", {}).get("motionStart")
    if played != requested:
        raise RuntimeError(f"{scenario}: the GIF played with motion start {played}, not the requested {requested}; rebuild the test APK")


def summarize(samples: list[dict]) -> dict:
    summary = {}
    for name, (unit, method) in METRICS.items():
        values = [sample[name] for sample in samples if isinstance(sample.get(name), (int, float))]
        if values:
            summary[name] = {
                "value": round(statistics.median(values), 2),
                "unit": unit,
                "n": len(values),
                "values": values,
                "method": method,
            }
    return summary


def git_head() -> str:
    return subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True, capture_output=True).stdout.strip()


def command_run(args: argparse.Namespace) -> None:
    generate_media()
    if not args.skip_build:
        build()
    variants = {name: Path(path) for name, path in (item.split("=", 1) for item in args.variant)}
    variant_extras: dict[str, dict[str, str]] = {name: {} for name in variants or {"current": None}}
    for item in args.variant_extra:
        name, key, value = item.split("=", 2)
        if name not in variant_extras:
            raise SystemExit(f"--variant-extra names unknown variant {name}")
        variant_extras[name][key] = value
    if not args.skip_install:
        # The media goes into the app's own cache through run-as, so an app must be installed before the push.
        install(args.serial, next(iter(variants.values()), None))
    push_media(args.serial)
    samples = {name: {scenario: [] for scenario in args.scenarios} for name in variants or {"current": None}}
    for run_index in range(1, args.runs + 1):
        # The phone warms through a run, so whichever variant goes second is a little slower: swap every run.
        order = list(samples) if run_index % 2 else list(reversed(samples))
        for name in order:
            if name in variants:
                install(args.serial, variants[name])
            for scenario in args.scenarios:
                result = instrument(args.serial, scenario, args, variant_extras[name])
                samples[name][scenario].append(result["metrics"])
                printable = {k: v for k, v in result["metrics"].items() if k not in ("server", "diagnostics")}
                print(f"run {run_index} {name} {scenario}: {json.dumps(printable)}", flush=True)
    for name, variant_samples in samples.items():
        out = ROOT / "build" / "media-bench" / args.label / ("" if name == "current" else name)
        out.mkdir(parents=True, exist_ok=True)
        per_run = [
            {k: v for scenario_runs in variant_samples.values() for k, v in scenario_runs[index].items()}
            for index in range(args.runs)
        ]
        results = {
            "label": args.label if name == "current" else f"{args.label}/{name}",
            "commit": git_head() if name == "current" else str(variants[name]),
            "device": adb(args.serial, "shell", "getprop", "ro.product.model", capture=True).strip(),
            "network": {"rate_mbps": args.rate_mbps, "ttfb_ms": args.ttfb_ms, "connect_ms": args.connect_ms,
                        "connection_mbps": args.connection_mbps, "hoster_delay_ms": args.hoster_delay_ms,
                        "transport": "in-process loopback"},
            "swipe_watch_ms": args.swipe_watch_ms,
            "variant": name,
            "instrumentation_extras": variant_extras[name],
            "runs": args.runs,
            "interleaved_with": [other for other in samples if other != name],
            "summary": summarize(per_run),
            "samples": variant_samples,
        }
        (out / "results.json").write_text(json.dumps(results, indent=2) + "\n")
        print(f"wrote {out / 'results.json'}")
        for metric, entry in results["summary"].items():
            print(f"  {metric:38s} {entry['value']:>10} {entry['unit']:6s} n={entry['n']} {entry['values']}")


def conditions(network: dict) -> str:
    parts = [f"{network['rate_mbps']} Mbit/s shared", f"{network['ttfb_ms']} ms TTFB"]
    if network.get("connect_ms"):
        parts.append(f"{network['connect_ms']} ms per new connection")
    if network.get("connection_mbps"):
        parts.append(f"{network['connection_mbps']} Mbit/s per connection")
    return ", ".join([*parts, network["transport"]])


def command_record(args: argparse.Namespace) -> None:
    results = json.loads(args.results.read_text())
    history = json.loads(METRICS_FILE.read_text()) if METRICS_FILE.exists() else []
    history = [entry for entry in history if entry.get("round") != args.round]
    network = results["network"]
    interleaved = results.get("interleaved_with") or []
    method_prefix = f"interleaved run by run with {', '.join(interleaved)}; " if interleaved else ""
    history.append({
        "round": args.round,
        "commit": args.commit or results["commit"],
        "device": results["device"],
        "conditions": conditions(network),
        "metrics": {
            name: {
                "value": entry["value"],
                "unit": entry["unit"],
                "n": entry["n"],
                "method": f"{method_prefix}median of {entry['n']} runs; {entry['method']}",
            }
            for name, entry in results["summary"].items()
        },
    })
    history.sort(key=lambda entry: entry["round"])
    METRICS_FILE.parent.mkdir(parents=True, exist_ok=True)
    METRICS_FILE.write_text(json.dumps(history, indent=2) + "\n")
    print(f"recorded round {args.round} in {METRICS_FILE.relative_to(ROOT)}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    run_parser = commands.add_parser("run")
    run_parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"), required="ANDROID_SERIAL" not in os.environ)
    run_parser.add_argument("--label", required=True)
    run_parser.add_argument("--runs", type=int, default=3)
    run_parser.add_argument("--scenarios", nargs="+", choices=SCENARIOS, default=[s for s in SCENARIOS if s not in OPT_IN_SCENARIOS],
                            help=f"default: every scenario except {', '.join(OPT_IN_SCENARIOS)}, which older APKs lack")
    run_parser.add_argument("--rate-mbps", type=float, default=16.0)
    run_parser.add_argument("--ttfb-ms", type=int, default=100)
    run_parser.add_argument("--connect-ms", type=int, default=0, help="cost of each new connection (TCP and TLS set-up)")
    run_parser.add_argument("--connection-mbps", type=float, default=0.0, help="cap on each connection; 0 is uncapped")
    run_parser.add_argument("--hoster-delay-ms", type=int, default=1500, help="hlsDelayedHoster's extra time to first byte")
    run_parser.add_argument("--swipe-watch-ms", type=int, help="how long viewerSwipe plays the middle video (default 20000)")
    run_parser.add_argument("--variant-extra", action="append", default=[], metavar="NAME=KEY=VALUE",
                            help="an instrumentation argument for one variant, e.g. head-instant=gifMotionStart=INSTANT "
                                 "or head-single=mediaBenchRanges=false (a server without range support)")
    run_parser.add_argument("--skip-build", action="store_true")
    run_parser.add_argument("--skip-install", action="store_true")
    run_parser.add_argument("--variant", action="append", default=[], metavar="NAME=DIR",
                            help="interleave saved APK pairs (app-debug.apk, app-debug-androidTest.apk) per run")
    record_parser = commands.add_parser("record")
    record_parser.add_argument("--round", type=int, required=True)
    record_parser.add_argument("--commit")
    record_parser.add_argument("results", type=Path)
    args = parser.parse_args()
    {"run": command_run, "record": command_record}[args.command](args)


if __name__ == "__main__":
    main()

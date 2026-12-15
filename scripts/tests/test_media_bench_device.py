from __future__ import annotations

import argparse
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import media_bench_device as bench


def lzw_decode(data: bytes, min_size: int = 8) -> bytes:
    """A reference GIF LZW decoder, written independently of the encoders under test."""
    clear, end = 1 << min_size, (1 << min_size) + 1
    table: list[bytes] = []
    size, position, previous, out = min_size + 1, 0, None, bytearray()

    def reset() -> None:
        table[:] = [bytes([i]) for i in range(clear)] + [b"", b""]

    reset()
    while True:
        code = int.from_bytes(data[position // 8:position // 8 + 3].ljust(3, b"\0"), "little") >> (position % 8)
        code &= (1 << size) - 1
        position += size
        if code == clear:
            reset()
            size, previous = min_size + 1, None
            continue
        if code == end:
            return bytes(out)
        if code < len(table):
            entry = table[code]
            if previous is not None and len(table) < 4096:
                table.append(previous + entry[:1])
        else:
            entry = previous + previous[:1]
            table.append(entry)
        out += entry
        previous = entry
        if len(table) >= 1 << size and size < 12:
            size += 1


def frames(gif: bytes) -> list[tuple[int, bytes]]:
    """(end offset, decoded indices) of every image in a GIF with a global colour table and no local ones."""
    assert gif[:6] == b"GIF89a" and gif[-1:] == b"\x3B"
    position, result = 13 + 3 * 256, []
    while gif[position] != 0x3B:
        introducer = gif[position]
        if introducer == 0x21:
            position += 2
        else:
            assert introducer == 0x2C and gif[position + 9] == 0
            position += 10
            min_size = gif[position]
            position += 1
        data = bytearray()
        while gif[position]:
            data += gif[position + 1:position + 1 + gif[position]]
            position += 1 + gif[position]
        position += 1
        if introducer == 0x2C:
            result.append((position, lzw_decode(bytes(data), min_size)))
    return result


class SolidGifTest(unittest.TestCase):
    width, height, target = 64, 32, 40_000

    def test_both_shapes_decode_to_solid_frames_and_grow_past_the_target_adr_0227(self) -> None:
        for large_first in (False, True):
            gif, first_end = bench.solid_gif(self.width, self.height, self.target, large_first)
            decoded = frames(gif)
            self.assertGreaterEqual(len(gif), self.target)
            self.assertGreater(len(decoded), 2)
            self.assertEqual(first_end, decoded[0][0])
            for index, (_, pixels) in enumerate(decoded):
                self.assertEqual(bytes([index % 256]) * (self.width * self.height), pixels)

    def test_only_the_large_shape_puts_a_full_literal_frame_first_adr_0227(self) -> None:
        literal_frame = self.width * self.height * 9 // 8
        _, small_end = bench.solid_gif(self.width, self.height, self.target, large_first=False)
        _, large_end = bench.solid_gif(self.width, self.height, self.target, large_first=True)
        self.assertLess(small_end, 13 + 3 * 256 + 19 + 8 + 10 + 200)
        self.assertGreater(large_end, literal_frame)

    def test_compressed_frames_widen_codes_and_restart_the_table_when_it_fills(self) -> None:
        pixels = bytes((i * 7 + i // 13) % 256 for i in range(20_000))
        self.assertEqual(pixels, lzw_decode(bench.compressed_lzw(pixels)))


class Mp4BoxTest(unittest.TestCase):
    @staticmethod
    def box(kind: bytes, payload: bytes = b"") -> bytes:
        return struct.pack(">I", 8 + len(payload)) + kind + payload

    def test_top_level_boxes_follow_sizes_including_64_bit_and_to_end_of_file_adr_0227(self) -> None:
        large = struct.pack(">I4sQ", 1, b"mdat", 24) + b"x" * 8
        data = self.box(b"ftyp", b"isom") + large + self.box(b"moov", b"m" * 4) + struct.pack(">I4s", 0, b"free") + b"tail"
        self.assertEqual(["ftyp", "mdat", "moov", "free"], bench.mp4_top_level_boxes(data))

    @unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
    def test_the_generated_pair_differs_only_in_where_moov_sits(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            boxes = {}
            for name, flags in (("faststart.mp4", ["-movflags", "+faststart"]), ("trailing.mp4", [])):
                output = Path(directory) / name
                subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=10:d=1",
                                "-c:v", "libx264", "-pix_fmt", "yuv420p", *flags, str(output)], check=True)
                boxes[name] = bench.mp4_top_level_boxes(output.read_bytes())
        self.assertLess(boxes["faststart.mp4"].index("moov"), boxes["faststart.mp4"].index("mdat"))
        self.assertLess(boxes["trailing.mp4"].index("mdat"), boxes["trailing.mp4"].index("moov"))


class ScenarioTest(unittest.TestCase):
    def test_every_scenario_names_its_test_class_and_the_conditions_name_every_cost(self) -> None:
        self.assertEqual(bench.STARTUP_CLASS, bench.SCENARIO_CLASSES["mp4TrailingMoov"])
        self.assertEqual(bench.BUFFERING_CLASS, bench.SCENARIO_CLASSES["feedToViewer"])
        network = {"rate_mbps": 16.0, "ttfb_ms": 100, "connect_ms": 150, "connection_mbps": 4.0, "transport": "loopback"}
        self.assertEqual("16.0 Mbit/s shared, 100 ms TTFB, 150 ms per new connection, 4.0 Mbit/s per connection, loopback",
                         bench.conditions(network))

    def test_a_result_is_refused_unless_it_ran_under_the_requested_conditions_adr_0227(self) -> None:
        args = argparse.Namespace(rate_mbps=16.0, ttfb_ms=100, body_hold_ms=0, connect_ms=150, connection_mbps=8.0)
        bench.check_conditions("mp4Faststart", {"conditions": {"rateMbps": 16, "ttfbMs": 100, "connectMs": 150, "connectionMbps": 8}}, args, ranges=True)
        bench.check_conditions("mp4Faststart", {"conditions": {"rateMbps": 16, "ttfbMs": 100, "connectMs": 150, "connectionMbps": 8, "ranges": False}}, args, ranges=False)
        with self.assertRaises(RuntimeError):
            bench.check_conditions("mp4Faststart", {"conditions": {"rateMbps": 16, "ttfbMs": 100, "connectMs": 0, "connectionMbps": 0}}, args, ranges=True)
        with self.assertRaises(RuntimeError):
            bench.check_conditions("mp4Faststart", {"conditions": {"rateMbps": 16, "ttfbMs": 100, "connectMs": 150, "connectionMbps": 8, "ranges": True}}, args, ranges=False)
        with self.assertRaises(RuntimeError):
            bench.check_conditions("mp4Faststart", {"metrics": {}}, args, ranges=True)
        defaults = argparse.Namespace(rate_mbps=16.0, ttfb_ms=100, body_hold_ms=0, connect_ms=0, connection_mbps=0.0)
        bench.check_conditions("feedToViewer", {"metrics": {}}, defaults, ranges=True)
        with self.assertRaises(RuntimeError):
            bench.check_conditions("feedToViewer", {"metrics": {}}, defaults, ranges=False)

        defaults.body_hold_ms = 300
        with self.assertRaises(RuntimeError):
            bench.check_conditions("feedColdStart", {"metrics": {}}, defaults, ranges=True)

    def test_a_gif_result_is_refused_unless_it_played_the_requested_motion_start_adr_0227(self) -> None:
        played = {"metrics": {"diagnostics": {"motionStart": "INSTANT"}}}
        bench.check_motion_start("gifOrdinary", played, "INSTANT")
        bench.check_motion_start("gifOrdinary", {"metrics": {}}, None)
        bench.check_motion_start("feedScroll", {"metrics": {}}, "INSTANT")
        for result in ({"metrics": {}}, {"metrics": {"diagnostics": {}}}, played):
            with self.assertRaises(RuntimeError):
                bench.check_motion_start("gifLargeFirstFrame", result, "PACE_ONLY")


if __name__ == "__main__":
    unittest.main()

from __future__ import annotations

from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
import zlib


ROOT = Path(__file__).resolve().parents[2]
FIXTURES_SCRIPT = ROOT / "scripts/vision_fixtures.py"
ACTIVITY = ROOT / "app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/VisionAcceptanceActivity.kt"


def activity_constant(name: str) -> int:
    match = re.search(rf"^(?:private|internal) const val {name} = (\d+)$", ACTIVITY.read_text(encoding="utf-8"), re.MULTILINE)
    if match is None:
        raise AssertionError(f"{name} is no longer a plain integer constant in {ACTIVITY.name}")
    return int(match.group(1))


def grey(png: bytes) -> bool:
    """Whether every pixel is grey, for the unfiltered 8-bit RGB PNG vision_fixtures.py writes."""
    width = int.from_bytes(png[16:20], "big")
    start = png.index(b"IDAT") + 4
    pixels = zlib.decompress(png[start:start + int.from_bytes(png[start - 8:start - 4], "big")])
    stride = 1 + width * 3
    rows = (pixels[offset:offset + stride] for offset in range(0, len(pixels), stride))
    return all(row[1::3] == row[2::3] == row[3::3] for row in rows)


class VisionFixturesTest(unittest.TestCase):
    def test_line_drawings_fill_three_quarters_of_the_library_and_the_untagged_candidate_adr_0206(self) -> None:
        fixtures, colour_from = activity_constant("FIXTURES"), activity_constant("COLOUR_FROM")
        with tempfile.TemporaryDirectory() as directory:
            subprocess.run([sys.executable, str(FIXTURES_SCRIPT), directory], check=True, capture_output=True)
            drawn = [grey(picture.read_bytes()) for picture in sorted(Path(directory).glob("fixture-*.png"))]
        self.assertEqual([index < colour_from or index == fixtures for index in range(fixtures + 1)], drawn)
        self.assertEqual(3 * fixtures, 4 * colour_from)


if __name__ == "__main__":
    unittest.main()

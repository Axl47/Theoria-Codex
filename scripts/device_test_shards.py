#!/usr/bin/env python3
"""Splits the emulator lane's test classes across runners by how long each class takes (ADR 0286).

Subcommands:
  exclude <k>/<n>        Prints the classes parts other than the k-th run, comma-separated, for
                         AndroidJUnitRunner's notClass argument.
  record <reports dir>   Rewrites scripts/device_test_seconds.json from downloaded connected-test reports:
                         gh run download <run> -p 'connected-tests-api-*' -D <reports dir>/<run>

Each part leaves out what the others run instead of naming what it runs, so a class this script does not find
runs on every part rather than on none. A class without a recorded time counts as DEFAULT_SECONDS.
"""

from __future__ import annotations

import argparse
import collections
import json
import pathlib
import re
import statistics
import sys
import xml.etree.ElementTree as ElementTree

ROOT = pathlib.Path(__file__).resolve().parents[1]
SECONDS = ROOT / "scripts/device_test_seconds.json"
# The instrumentation owners in verify_debug_device.sh.
MODULES = ("app", "core-data-android", "media-kit", "feature-viewer")
# core-data-android compiles sharedTest into its device tests too.
SOURCE_SETS = ("androidTest", "sharedTest")
DEFAULT_SECONDS = 20.0
PACKAGE = re.compile(r"^package ([\w.]+)", re.MULTILINE)
TEST_CLASS = re.compile(r"^(?:(?:public|internal|final) )*class (\w+(?:Test|Bench))\b", re.MULTILINE)


def test_classes(root: pathlib.Path) -> list[str]:
    found = set()
    for module in MODULES:
        for folder in SOURCE_SETS:
            for path in (root / module / "src" / folder).rglob("*"):
                if path.suffix in (".kt", ".java"):
                    text = path.read_text(encoding="utf-8")
                    if package := PACKAGE.search(text):
                        found.update(f"{package.group(1)}.{name}" for name in TEST_CLASS.findall(text))
    return sorted(found)


def split(classes: list[str], seconds: dict[str, float], count: int) -> list[list[str]]:
    """Longest first, each to the part with the least work so far; the same on every runner."""
    parts: list[list[str]] = [[] for _ in range(count)]
    loads = [0.0] * count
    for name in sorted(classes, key=lambda name: (-seconds.get(name, DEFAULT_SECONDS), name)):
        target = loads.index(min(loads))
        parts[target].append(name)
        loads[target] += seconds.get(name, DEFAULT_SECONDS)
    return parts


def excluded(classes: list[str], seconds: dict[str, float], shard: str) -> list[str]:
    match = re.fullmatch(r"([1-9]\d*)/([1-9]\d*)", shard)
    if match is None or int(match.group(1)) > int(match.group(2)):
        raise ValueError(f"The part must be k/n with 1 <= k <= n, not {shard!r}.")
    own = set(split(classes, seconds, int(match.group(2)))[int(match.group(1)) - 1])
    return [name for name in classes if name not in own]


def recorded_seconds(reports: pathlib.Path) -> dict[str, float]:
    """Each class's median over the runs and API levels in `reports`, where one of those is split across parts."""
    runs: dict[str, dict[str, float]] = collections.defaultdict(lambda: collections.defaultdict(float))
    for path in reports.rglob("androidTest-results/connected/**/*.xml"):
        part = next(name for name in path.parts if name.startswith("connected-tests-api-"))
        run = str(path).split(part)[0] + part.rsplit("-part-", 1)[0]
        for case in ElementTree.parse(path).iter("testcase"):
            runs[case.get("classname", "")][run] += float(case.get("time", 0))
    return {name: round(statistics.median(times.values()), 1) for name, times in sorted(runs.items())}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("exclude").add_argument("shard")
    commands.add_parser("record").add_argument("reports", type=pathlib.Path)
    arguments = parser.parse_args(argv)
    if arguments.command == "record":
        seconds = recorded_seconds(arguments.reports)
        if not seconds:
            print(f"{arguments.reports} holds no connected-test results.", file=sys.stderr)
            return 1
        SECONDS.write_text(json.dumps(seconds, indent=2) + "\n", encoding="utf-8")
        print(f"Recorded {len(seconds)} classes, {sum(seconds.values()):.0f} s in all.")
        return 0
    try:
        print(",".join(excluded(test_classes(ROOT), json.loads(SECONDS.read_text(encoding="utf-8")), arguments.shard)))
    except ValueError as error:
        print(error, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())

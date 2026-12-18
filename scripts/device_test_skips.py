#!/usr/bin/env python3
"""Device-test skips are reported per Device Validation job and audited across jobs (ADR 0286).

A JUnit assumption ends a test as skipped, which keeps its job green, so a check that stops running would
otherwise go unnoticed.

Subcommands:
  summarize --api <level> --part <k> [--root <repo>]
      Reads the job's connected-test JUnit XML, writes a table of its skips to $GITHUB_STEP_SUMMARY, saves
      build/reports/ci-emulator/skips-api-<level>-part-<k>.json, and fails when any skip is not intended. JUnit
      records no reason, so each comes from the assumption the test runner logged in the job's logcat.
  audit <reports dir> --api <level> [--api <level> ...]
      Fails when a test outside INTENDED_SKIPS was skipped on every API level, when a level has no report, or
      when an intended skip lacks its reason or an API_SKIPS entry its issue number.
"""

from __future__ import annotations

import argparse
import json
import os
import pathlib
import re
import sys
import xml.etree.ElementTree as ElementTree
from typing import Iterable

RESULTS = "*/build/outputs/androidTest-results/connected/**/*.xml"
LOGCAT = pathlib.Path("build/reports/ci-emulator/debug/logcat.txt")
REPORTS = pathlib.Path("build/reports/ci-emulator")
NO_REASON = "no reason recorded"
ASSUMPTION = re.compile(r"TestRunner: assumption failed: (.+)\(([^()]+)\)\s*$")
VIOLATION = re.compile(r"AssumptionViolatedException: ?(.*)$")
ISSUE = re.compile(r"#\d+")

MEDIA_BENCH = "Opt-in benchmark: runs only with -e mediaBench true"
SERIES_LIVE = "Live provider test: runs only with -e extensionSourceLive true"
INTENDED_SKIPS = {
    "com.theoriacodex.app.viewer.FeedBitrateBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.FeedColdStartBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.FeedPrefetchedEnterBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.FeedStandingStartBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.MediaBufferingBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.MediaStartupBenchmarkTest": MEDIA_BENCH,
    "com.theoriacodex.app.viewer.UgoiraStreamingDeviceBench": "Opt-in benchmark: runs only with -e ugoiraBench",
    "com.theoriacodex.app.media.spool.SpoolLockBenchDeviceTest": "Opt-in benchmark: runs only with -e spoolLockBench true",
    "com.theoriacodex.app.media.OfflineCatalogLoadDeviceTest": "Opt-in benchmark: runs only with -e offlineCatalogBench true",
    "com.theoriacodex.app.media.PostDownloadProcessRecoveryDeviceTest":
        "Two-phase test: scripts/verify_transfer_recovery_device.py runs its write and read phases",
    "com.theoriacodex.app.source.HitomiLiveTransportDeviceTest":
        "Live provider test: runs only with -e theoriaLiveHitomi true",
    "com.theoriacodex.app.live.AnimeSeriesLiveTest": SERIES_LIVE,
    "com.theoriacodex.app.live.AnimeViewerLiveTest": SERIES_LIVE,
    "com.theoriacodex.app.live.ExtensionReposLiveTest": SERIES_LIVE,
    "com.theoriacodex.app.live.ExtensionSourceLiveTest": SERIES_LIVE,
    "com.theoriacodex.app.live.ExtensionsLiveTest": SERIES_LIVE,
    "com.theoriacodex.app.live.LibrarySnapshotExportTest":
        "Owner tool: exports the library only with -e theoriaExportLibrary true",
    "com.theoriacodex.app.live.LiveDataUsageSessionTest": "Live provider test: runs only with -e theoriaLiveDataUsage true",
    "com.theoriacodex.app.live.LiveLatencyBenchmarkTest": "Live provider test: runs only with -e theoriaLiveLatency true",
}
API_SKIPS: dict[str, dict[str, str]] = {}


def test_class(test: str) -> str:
    return test.split("#", 1)[0]


def is_intended(test: str, api: str) -> bool:
    scoped = API_SKIPS.get(api, {})
    return test_class(test) in INTENDED_SKIPS or test in scoped or test_class(test) in scoped


def read_results(root: pathlib.Path) -> tuple[list[str], list[str]]:
    ran, skipped = set(), set()
    for path in sorted(root.glob(RESULTS)):
        for case in ElementTree.parse(path).iter("testcase"):
            test = f"{case.get('classname')}#{case.get('name')}"
            (skipped if case.find("skipped") is not None else ran).add(test)
    return sorted(ran), sorted(skipped - ran)


def skip_reasons(logcat: pathlib.Path) -> dict[str, str]:
    reasons: dict[str, str] = {}
    if not logcat.is_file():
        return reasons
    pending = None
    with logcat.open(encoding="utf-8", errors="replace") as lines:
        for line in lines:
            if "TestRunner: assumption failed: " in line:
                match = ASSUMPTION.search(line)
                pending = f"{match.group(2)}#{match.group(1)}" if match else None
            elif pending and "AssumptionViolatedException" in line:
                match = VIOLATION.search(line)
                reasons[pending] = (match.group(1).strip() if match else "") or NO_REASON
                pending = None
    return reasons


def summarize(root: pathlib.Path, api: str, part: str, summary: pathlib.Path | None) -> int:
    ran, skipped = read_results(root)
    reasons = skip_reasons(root / LOGCAT)
    report = {
        "api": api,
        "part": part,
        "ran": ran,
        "skipped": [{"test": test, "reason": reasons.get(test, NO_REASON)} for test in skipped],
    }
    destination = root / REPORTS / f"skips-api-{api}-part-{part}.json"
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    unintended = [entry for entry in report["skipped"] if not is_intended(entry["test"], api)]
    if summary is not None:
        with summary.open("a", encoding="utf-8") as output:
            output.write(summary_table(report, len(unintended)))
    print(f"API {api}, part {part}: {len(ran)} ran, {len(skipped)} skipped, {len(unintended)} not intended.")
    for entry in unintended:
        print(f"Not intended: {entry['test']}: {entry['reason']}")
    if unintended:
        print(f"::error title=Device tests skipped::{len(unintended)} device tests skipped on API {api}, "
              f"part {part}, are not intended skips; see the job summary.")
        return 1
    return 0


def summary_table(report: dict, unintended: int) -> str:
    skipped = report["skipped"]
    total = len(report["ran"]) + len(skipped)
    lines = [f"### Skipped device tests: API {report['api']}, part {report['part']}", ""]
    if not skipped:
        return "\n".join(lines + [f"None of {total} tests skipped.", "", ""])
    lines += [f"{len(skipped)} of {total} tests skipped, {unintended} not intended.", "",
              "| Test | Reason | Intended |", "| --- | --- | --- |"]
    for entry in sorted(skipped, key=lambda entry: (is_intended(entry["test"], report["api"]), entry["test"])):
        intended = "yes" if is_intended(entry["test"], report["api"]) else ""
        name = f"{test_class(entry['test']).rsplit('.', 1)[-1]}.{entry['test'].split('#', 1)[1]}"
        lines.append(f"| `{name}` | {entry['reason'].replace('|', '/')} | {intended} |")
    return "\n".join(lines + ["", ""])


def table_problems(intended: dict[str, str], scoped: dict[str, dict[str, str]]) -> list[str]:
    problems = [f"Intended skip {name} needs a reason." for name, reason in intended.items() if not reason.strip()]
    return problems + [f"Intended skip {name} on API {api} must cite its issue as #<number>."
                       for api, names in scoped.items() for name, reason in names.items() if not ISSUE.search(reason)]


def audit(reports: Iterable[dict], levels: list[str], intended: dict[str, str]) -> list[str]:
    reports = list(reports)
    problems = []
    ran, skipped = set(), {}
    for level in levels:
        own = [report for report in reports if str(report["api"]) == level]
        if not any(report["ran"] or report["skipped"] for report in own):
            problems.append(f"API {level} has no skip report with any device test in it.")
    for report in reports:
        ran.update(report["ran"])
        for entry in report["skipped"]:
            skipped.setdefault(entry["test"], set()).add(f"API {report['api']}: {entry['reason']}")
    for test in sorted(set(skipped) - ran):
        if test_class(test) not in intended:
            problems.append(f"{test} was skipped on every API level ({'; '.join(sorted(skipped[test]))}).")
    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    summarize_command = commands.add_parser("summarize")
    summarize_command.add_argument("--api", required=True)
    summarize_command.add_argument("--part", required=True)
    summarize_command.add_argument("--root", type=pathlib.Path, default=pathlib.Path("."))
    audit_command = commands.add_parser("audit")
    audit_command.add_argument("reports", type=pathlib.Path)
    audit_command.add_argument("--api", action="append", required=True)
    args = parser.parse_args(argv)
    if args.command == "summarize":
        summary = os.environ.get("GITHUB_STEP_SUMMARY")
        return summarize(args.root, args.api, args.part, pathlib.Path(summary) if summary else None)
    found = sorted(args.reports.rglob("skips-api-*.json"))
    problems = table_problems(INTENDED_SKIPS, API_SKIPS) + audit(
        (json.loads(path.read_text(encoding="utf-8")) for path in found), args.api, INTENDED_SKIPS)
    for problem in problems:
        print(problem)
    if problems:
        print(f"::error title=Skip audit failed::{len(problems)} problems; see the job log.")
        return 1
    print(f"Skip audit passed for API {', '.join(args.api)} across {len(found)} reports.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

from __future__ import annotations

import contextlib
import io
import json
import os
import pathlib
import re
import sys
import tempfile
import unittest
from unittest import mock

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parents[1]
REPOSITORY_ROOT = SCRIPTS_DIR.parent
sys.path.insert(0, str(SCRIPTS_DIR))

import device_test_skips as skips  # noqa: E402

PLAYBACK = "com.theoriacodex.app.viewer.StreamPlaybackDeviceTest"
BENCH = "com.theoriacodex.app.viewer.MediaBufferingBenchmarkTest"
DECODER = "This emulator's c2.goldfish.h264.decoder cannot decode"


def report(api: str, ran: list[str], skipped: list[str], part: str = "1") -> dict:
    return {"api": api, "part": part, "ran": ran, "skipped": [{"test": test, "reason": DECODER} for test in skipped]}


def results_xml(cases: list[tuple[str, str, bool]]) -> str:
    body = "".join(
        f'<testcase name="{name}" classname="{owner}" time="0.1">{"<skipped />" if skipped else ""}</testcase>'
        for owner, name, skipped in cases
    )
    return f'<?xml version="1.0" encoding="UTF-8"?><testsuites><testsuite name="s">{body}</testsuite></testsuites>'


ANDROID_17_MEDIA_KIT_RESULTS = """<?xml version='1.0' encoding='UTF-8' ?>
<testsuites tests="2" failures="0" errors="0" skipped="2" time="0.611" timestamp="2026-12-13T09:00:00" hostname="localhost">
  <testsuite name="com.theoriacodex.app.media.spool.SpoolLockBenchDeviceTest" tests="1" failures="0" errors="0" skipped="1" time="0.011" timestamp="2026-12-13T09:00:00" hostname="localhost">
    <properties>
      <property name="device" value="test(AVD) - 17" />
      <property name="flavor" value="" />
      <property name="project" value=":media-kit" />
    </properties>
    <testcase name="goodNetworkFling" classname="com.theoriacodex.app.media.spool.SpoolLockBenchDeviceTest" time="0.01">
      <skipped />
    </testcase>
  </testsuite>
  <testsuite name="com.theoriacodex.app.viewer.EpisodeDownloadDeviceTest" tests="1" failures="0" errors="0" skipped="1" time="0.607" timestamp="2026-12-13T09:00:00" hostname="localhost">
    <properties>
      <property name="device" value="test(AVD) - 17" />
      <property name="flavor" value="" />
      <property name="project" value=":media-kit" />
    </properties>
    <testcase name="anEncryptedPlaylistWithSeparateAudioDownloadsThenPlaysAndSeeksOfflineWithItsSubtitle_adr_0255" classname="com.theoriacodex.app.viewer.EpisodeDownloadDeviceTest" time="0.43">
      <skipped />
    </testcase>
  </testsuite>
</testsuites>
"""
ANDROID_17_LOGCAT = """\
12-13 08:59:57.434  6594  6607 E TestRunner: assumption failed: goodNetworkFling(com.theoriacodex.app.media.spool.SpoolLockBenchDeviceTest)
12-13 08:59:57.434  6594  6607 E TestRunner: ----- begin exception -----
12-13 08:59:57.434  6594  6607 E TestRunner: org.junit.AssumptionViolatedException: Pass -e spoolLockBench true to run the spool lock bench
12-13 08:59:57.434  6594  6607 E TestRunner: \tat org.junit.Assume.assumeTrue(Assume.java:68)
12-13 08:59:57.896  6594  6607 E TestRunner: assumption failed: anEncryptedPlaylistWithSeparateAudioDownloadsThenPlaysAndSeeksOfflineWithItsSubtitle_adr_0255(com.theoriacodex.app.viewer.EpisodeDownloadDeviceTest)
12-13 08:59:57.896  6594  6607 E TestRunner: ----- begin exception -----
12-13 08:59:57.896  6594  6607 E TestRunner: org.junit.AssumptionViolatedException: This emulator's c2.goldfish.h264.decoder cannot decode
12-13 08:59:57.896  6594  6607 E TestRunner: \tat org.junit.Assume.assumeTrue(Assume.java:68)
"""


def summarize_job(api: str, results: str, logcat: str) -> tuple[int, str, str, dict]:
    with tempfile.TemporaryDirectory() as directory:
        root = pathlib.Path(directory)
        path = root / "media-kit/build/outputs/androidTest-results/connected/debug/TEST-test.xml"
        path.parent.mkdir(parents=True)
        path.write_text(results, encoding="utf-8")
        (root / skips.LOGCAT).parent.mkdir(parents=True)
        (root / skips.LOGCAT).write_text(logcat, encoding="utf-8")
        summary = root / "summary.md"
        with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(summary)}), \
                contextlib.redirect_stdout(io.StringIO()) as output:
            status = skips.main(["summarize", "--api", api, "--part", "1", "--root", directory])
        saved = json.loads((root / f"build/reports/ci-emulator/skips-api-{api}-part-1.json").read_text(encoding="utf-8"))
        return status, output.getvalue(), summary.read_text(encoding="utf-8"), saved


def logcat_assumption(owner: str, name: str, message: str) -> str:
    stamp = "12-13 08:57:24.659  5170  5185 E TestRunner: "
    return (f"{stamp}assumption failed: {name}({owner})\n{stamp}----- begin exception -----\n"
            f"{stamp}org.junit.AssumptionViolatedException: {message}\n{stamp}\tat org.junit.Assume.assumeTrue\n")


class DeviceTestSkipsTest(unittest.TestCase):
    def test_a_test_skipped_on_every_api_level_fails_the_audit_adr_0286(self) -> None:
        test = f"{PLAYBACK}#aLoopingVideoKeepsPlayingAfterASeek"
        problems = skips.audit([report("36", ["other#runs"], [test]), report("37.0", [], [test])],
                               ["36", "37.0"], skips.INTENDED_SKIPS)
        self.assertEqual(1, len(problems))
        self.assertIn(test, problems[0])
        self.assertIn("API 36", problems[0])
        self.assertIn("API 37.0", problems[0])

    def test_a_test_that_ran_on_one_api_level_passes_the_audit_adr_0286(self) -> None:
        test = f"{PLAYBACK}#aLoopingVideoKeepsPlayingAfterASeek"
        bench = f"{BENCH}#buffering"
        problems = skips.audit([report("36", [test], [bench], part="2"), report("37.0", ["other#runs"], [test, bench])],
                               ["36", "37.0"], skips.INTENDED_SKIPS)
        self.assertEqual([], problems)

    def test_a_missing_api_report_fails_the_audit_adr_0286(self) -> None:
        problems = skips.audit([report("36", ["other#runs"], []), report("37.0", [], [])], ["36", "37.0"], {})
        self.assertEqual(["API 37.0 has no skip report with any device test in it."], problems)

    def test_an_intended_skip_needs_a_reason_adr_0286(self) -> None:
        self.assertEqual([], skips.table_problems({BENCH: "Opt-in benchmark"}, {}))
        self.assertEqual([f"Intended skip {BENCH} needs a reason."], skips.table_problems({BENCH: " "}, {}))
        self.assertEqual([], skips.table_problems(skips.INTENDED_SKIPS, skips.API_SKIPS))

    def test_a_skip_scoped_to_one_api_level_is_intended_only_there_and_cites_its_issue_adr_0286(self) -> None:
        test = f"{PLAYBACK}#aLoopingVideoKeepsPlayingAfterASeek"
        results = results_xml([(PLAYBACK, "aLoopingVideoKeepsPlayingAfterASeek", True)])
        with mock.patch.dict(skips.API_SKIPS, {"37.0": {test: "Fails on the Android 17 image (#999)"}}):
            self.assertEqual(0, summarize_job("37.0", results, "")[0])
            self.assertEqual(1, summarize_job("36", results, "")[0])
        self.assertEqual([f"Intended skip {test} on API 37.0 must cite its issue as #<number>."],
                         skips.table_problems({}, {"37.0": {test: "Fails on the Android 17 image"}}))

    def test_every_intended_skip_names_a_device_test_class_adr_0286(self) -> None:
        sources = [path.read_text(encoding="utf-8") for path in REPOSITORY_ROOT.glob("*/src/androidTest/**/*.kt")]
        scoped = [skips.test_class(name) for names in skips.API_SKIPS.values() for name in names]
        for name in [*skips.INTENDED_SKIPS, *scoped]:
            package, simple = name.rsplit(".", 1)
            with self.subTest(name=name):
                self.assertTrue(any(f"package {package}\n" in source and re.search(rf"\bclass {simple}\b", source)
                                    for source in sources))

    def test_a_skipped_test_is_listed_with_its_reason_and_api_level_adr_0286(self) -> None:
        results = results_xml([
            (PLAYBACK, "aLoopingVideoKeepsPlayingAfterASeek", True),
            (PLAYBACK, "anHlsEpisodePlays", False),
            (BENCH, "buffering", True),
        ])
        logcat = logcat_assumption(PLAYBACK, "aLoopingVideoKeepsPlayingAfterASeek", DECODER)
        _, _, table, saved = summarize_job("37.0", results, logcat)

        self.assertIn("### Skipped device tests: API 37.0, part 1", table)
        self.assertIn(f"| `StreamPlaybackDeviceTest.aLoopingVideoKeepsPlayingAfterASeek` | {DECODER} |  |", table)
        self.assertIn(f"| `MediaBufferingBenchmarkTest.buffering` | {skips.NO_REASON} | yes |", table)
        self.assertEqual([f"{PLAYBACK}#anHlsEpisodePlays"], saved["ran"])
        self.assertEqual({f"{PLAYBACK}#aLoopingVideoKeepsPlayingAfterASeek": DECODER, f"{BENCH}#buffering": skips.NO_REASON},
                         {entry["test"]: entry["reason"] for entry in saved["skipped"]})

    def test_an_unlisted_skip_fails_its_own_job_adr_0286(self) -> None:
        status, output, table, _ = summarize_job("37.0", ANDROID_17_MEDIA_KIT_RESULTS, ANDROID_17_LOGCAT)
        download = "EpisodeDownloadDeviceTest.anEncryptedPlaylistWithSeparateAudioDownloadsThenPlaysAndSeeksOfflineWithItsSubtitle_adr_0255"

        self.assertEqual(1, status)
        self.assertIn("::error title=Device tests skipped::1 device tests skipped on API 37.0, part 1, are not intended skips", output)
        self.assertIn(f"| `{download}` | {DECODER} |  |", table)
        self.assertIn("| `SpoolLockBenchDeviceTest.goodNetworkFling` | Pass -e spoolLockBench true to run the spool lock bench | yes |", table)

    def test_the_audit_reads_every_downloaded_report_and_exits_with_its_verdict(self) -> None:
        test = f"{PLAYBACK}#aLoopingVideoKeepsPlayingAfterASeek"
        with tempfile.TemporaryDirectory() as directory:
            for api, ran in (("36", []), ("37.0", ["other#runs"])):
                path = pathlib.Path(directory, f"connected-tests-api-{api}-part-1/build/reports/ci-emulator/skips-api-{api}-part-1.json")
                path.parent.mkdir(parents=True)
                path.write_text(json.dumps(report(api, ran, [test])), encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()) as output:
                self.assertEqual(1, skips.main(["audit", directory, "--api", "36", "--api", "37.0"]))
        self.assertIn(f"{test} was skipped on every API level", output.getvalue())
        self.assertIn("::error title=Skip audit failed::", output.getvalue())


if __name__ == "__main__":
    unittest.main()

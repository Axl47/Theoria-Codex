"""Run the real probe script against fake tools; no SDK, APK or device is used."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
TEST_CLASS = "com.theoriacodex.app.journeys.SomeJourneyTest"
# The status codes AndroidJUnitRunner reports for a started, passed, failed and assumption-skipped test.
STARTED, PASSED, FAILED, SKIPPED = 1, 0, -2, -4


def report(*codes: int, finished: bool = True) -> str:
    lines = [f"INSTRUMENTATION_STATUS_CODE: {code}" for code in codes]
    lines += ["INSTRUMENTATION_CODE: -1"] if finished else ["INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"]
    return "\n".join(lines) + "\n"


PASS = report(STARTED, PASSED)
FAIL = report(STARTED, PASSED, STARTED, FAILED)


class RepeatDeviceTestTest(unittest.TestCase):
    def setUp(self) -> None:
        self.repo = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory(prefix="theoria probe ")))
        scripts = self.repo / "scripts"
        scripts.mkdir()
        for name in ("repeat_device_test.sh", "device_validation_common.sh"):
            shutil.copyfile(ROOT / "scripts" / name, scripts / name)
        (self.repo / "gradle").mkdir()
        shutil.copyfile(ROOT / "gradle/libs.versions.toml", self.repo / "gradle/libs.versions.toml")
        self.calls = self.repo / "calls.log"
        (scripts / "verify_device_apk.py").write_text(
            "import os, sys\nopen(os.environ['FAKE_CALLS'], 'a').write('verify ' + ' '.join(sys.argv[1:]) + '\\n')\n"
            "sys.exit(int(os.environ.get('FAKE_VERIFY_STATUS', '0')))\n")
        self.executable("gradlew", 'echo "gradle $*" >> "$FAKE_CALLS"\n')
        self.executable("adb", '''\
if [[ "$1" == devices ]]; then
  printf 'List of devices attached\\n%s\\tdevice\\n' "$FAKE_SERIAL"
  exit 0
fi
[[ "$1 $2" == "-s $FAKE_SERIAL" ]] || exit 9
echo "adb ${*:3}" >> "$FAKE_CALLS"
case "${*:3}" in
  "shell getprop ro.kernel.qemu") echo "$FAKE_QEMU" ;;
  "shell getprop debug.theoria.providers") echo blocked ;;
  "shell getprop ro.build.version.sdk") echo 37 ;;
  "shell dumpsys window windows") echo '  Window #0 Window{3c4d u0 StatusBar}:' ;;
  "shell am instrument "*) cat "$FAKE_REPORTS/$(grep -c 'am instrument' "$FAKE_CALLS")" ;;
esac
''')

    def executable(self, name: str, body: str) -> None:
        path = self.repo / name
        path.write_text("#!/bin/bash\n" + body)
        path.chmod(0o755)

    def probe(self, *reports: str, owner: str = "app", test_class: str = TEST_CLASS, count: str | None = None,
              **environment: str) -> subprocess.CompletedProcess[str]:
        directory = self.repo / "reports"
        directory.mkdir()
        for number, text in enumerate(reports, 1):
            (directory / str(number)).write_text(text)
        env = {name: value for name, value in os.environ.items() if name != "ANDROID_SERIAL"}
        env |= {"ADB": str(self.repo / "adb"), "FAKE_CALLS": str(self.calls), "FAKE_REPORTS": str(directory),
                "FAKE_SERIAL": "emulator-5554", "FAKE_QEMU": "1"} | environment
        return subprocess.run(["bash", str(self.repo / "scripts/repeat_device_test.sh"), owner, test_class, count or str(len(reports))],
                              env=env, capture_output=True, text=True)

    def called(self, prefix: str) -> list[str]:
        return [line for line in self.calls.read_text().splitlines() if line.startswith(prefix)] if self.calls.exists() else []

    def test_every_iteration_runs_and_failures_are_counted(self) -> None:
        completed = self.probe(PASS, FAIL, PASS)
        self.assertEqual(1, completed.returncode, completed.stderr)
        self.assertEqual("passed 2 of 3", completed.stdout.splitlines()[-1])
        self.assertEqual([f"adb shell am instrument -w -r -e class {TEST_CLASS} "
                          "com.theoriacodex.debug.test/androidx.test.runner.AndroidJUnitRunner"] * 3, self.called("adb shell am instrument"))
        pulled = self.called("adb pull")
        self.assertEqual(1, len(pulled), pulled)
        self.assertRegex(pulled[0], r"/com\.theoriacodex\.debug/files/journey-diagnostics build/reports/device-probe/[^/]+/2/$")
        reports = sorted(path.parent.name for path in self.repo.glob("build/reports/device-probe/*/*/instrumentation.txt"))
        self.assertEqual(["1", "2", "3"], reports)

    def test_a_probe_passes_only_when_every_iteration_does(self) -> None:
        completed = self.probe(PASS, PASS)
        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertEqual("passed 2 of 2", completed.stdout.splitlines()[-1])

    def test_an_iteration_that_skipped_crashed_or_ran_nothing_is_not_a_pass(self) -> None:
        completed = self.probe(report(STARTED, PASSED, STARTED, SKIPPED), report(STARTED, PASSED, STARTED, finished=False), report(), "")
        self.assertEqual(1, completed.returncode, completed.stderr)
        self.assertEqual("passed 0 of 4", completed.stdout.splitlines()[-1])

    def test_every_apk_is_verified_before_the_first_install(self) -> None:
        self.probe(PASS)
        steps = [line for line in self.calls.read_text().splitlines() if line.startswith(("gradle", "verify", "adb install"))]
        app, test = "app/build/outputs/apk/debug/app-debug.apk", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
        self.assertEqual(["gradle :app:assembleDebug :app:assembleDebugAndroidTest --console=plain",
                          f"verify {app} --package com.theoriacodex.debug", f"verify {test} --package com.theoriacodex.debug.test",
                          f"adb install -r -t {app}", f"adb install -r -t {test}"], steps)

    def test_an_apk_that_fails_verification_is_never_installed(self) -> None:
        self.assertNotEqual(0, self.probe(PASS, owner="viewer", FAKE_VERIFY_STATUS="1").returncode)
        self.assertEqual(1, len(self.called("verify")))
        self.assertEqual([], self.called("adb install"))

    def test_a_physical_device_is_refused_adr_0286(self) -> None:
        completed = self.probe(PASS, FAKE_SERIAL="physical-phone", FAKE_QEMU="")
        self.assertEqual(2, completed.returncode, completed.stderr)
        self.assertIn("not an emulator", completed.stderr)
        self.assertEqual(["adb shell getprop ro.kernel.qemu"], self.calls.read_text().splitlines())

    def test_bad_arguments_are_refused_before_any_build_or_device_access(self) -> None:
        for change in ({"owner": "all"}, {"test_class": "SomeJourneyTest; reboot"}, {"test_class": "SomeJourneyTest"}, {"count": "0"}, {"count": "ten"}):
            with self.subTest(change=change):
                completed = self.probe(**{"count": "1"} | change)
                shutil.rmtree(self.repo / "reports")
                self.assertEqual(2, completed.returncode, completed.stderr)
                self.assertIn("Usage:", completed.stderr)
                self.assertFalse(self.calls.exists())


if __name__ == "__main__":
    unittest.main()

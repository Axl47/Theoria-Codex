"""Run the real target selector against a fake adb; no device is used."""
import os
import pathlib
import re
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts" / "device_target.sh"
VERSIONS = (ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8")
OLDEST, LATEST = (int(re.search(rf'^{name} = "(\d+)"', VERSIONS, re.MULTILINE).group(1)) for name in ("androidMinSdk", "androidCompileSdk"))
PHONE = "adb-PHONE._adb-tls-connect._tcp"


class DeviceTargetTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.calls = self.directory / "calls.log"
        adb = self.directory / "adb"
        adb.write_text('''#!/bin/bash
if [[ "$1" == devices ]]; then printf 'List of devices attached\\n%b\\n' "$FAKE_DEVICES"; exit 0; fi
echo "$2 ${*:3}" >> "$FAKE_CALLS"
case "${*:3}" in
  "shell getprop debug.theoria.providers") echo "${FAKE_PROVIDERS:-}" ;;
  "shell id -u") if [[ -f "$FAKE_CALLS.root" ]]; then echo 0; else echo 2000; fi ;;
  root) [[ -n "${FAKE_NO_ROOT:-}" ]] || touch "$FAKE_CALLS.root" ;;
  unroot) if [[ -n "${FAKE_UNROOT_FLAKES:-}" && ! -e "$FAKE_CALLS.flaked" ]]; then touch "$FAKE_CALLS.flaked"; exit 1; fi
          rm -f "$FAKE_CALLS.root" ;;
  "shell set -e"*) [[ -f "$FAKE_CALLS.root" ]] || exit 1 ;;
  "shell getprop ro.kernel.qemu") if [[ "$2" == emulator-* ]]; then printf '1\\r\\n'; else echo; fi ;;
  "shell getprop ro.build.version.sdk") printf '%s\\r\\n' "$FAKE_SDK" ;;
  "shell dumpsys window windows") if [[ -n "${FAKE_DIALOG:-}" ]]; then echo 'Window{1a2b u0 Application Not Responding: com.android.systemui}'; fi ;;
esac
''')
        adb.chmod(0o755)

    def target(self, *devices: str, prepare: bool = False, **environment: str) -> subprocess.CompletedProcess[str]:
        env = {name: value for name, value in os.environ.items() if name not in ("ANDROID_SERIAL", "CI", "THEORIA_LIVE_PROVIDERS")}
        env |= {"ADB": str(self.directory / "adb"), "FAKE_CALLS": str(self.calls), "FAKE_SDK": str(LATEST),
                "FAKE_DEVICES": "\\n".join(device if "\\t" in device else f"{device}\\tdevice" for device in devices)} | environment
        return subprocess.run(["bash", str(SCRIPT), *(["--prepare"] if prepare else [])], env=env, capture_output=True, text=True)

    def assert_refused(self, completed: subprocess.CompletedProcess[str], *reasons: str) -> None:
        self.assertEqual(2, completed.returncode, completed.stderr)
        self.assertEqual("", completed.stdout)
        for reason in reasons:
            self.assertIn(reason, completed.stderr)

    def test_the_single_emulator_is_printed_even_with_a_phone_connected_adr_0286(self) -> None:
        completed = self.target(PHONE, "emulator-5554", FAKE_SDK=str(OLDEST))
        self.assertEqual((0, "emulator-5554\n"), (completed.returncode, completed.stdout), completed.stderr)
        self.assertEqual(f"sdk={OLDEST}\n", completed.stderr)
        phone = [line for line in self.calls.read_text().splitlines() if line.startswith(PHONE)]
        self.assertEqual([f"{PHONE} shell getprop ro.kernel.qemu"], phone)

    def test_two_emulators_need_android_serial_adr_0286(self) -> None:
        self.assert_refused(self.target("emulator-5554", "emulator-5556"), "emulator-5554", "emulator-5556", "ANDROID_SERIAL")
        self.assertEqual("emulator-5556\n", self.target("emulator-5554", "emulator-5556", ANDROID_SERIAL="emulator-5556").stdout)

    def test_a_phone_named_by_android_serial_is_refused_adr_0286(self) -> None:
        self.assert_refused(self.target(PHONE, "emulator-5554", ANDROID_SERIAL=PHONE), f"{PHONE} (not an emulator)")

    def test_an_api_level_outside_the_support_window_is_refused_adr_0286(self) -> None:
        for level in (OLDEST - 1, LATEST + 1, ""):
            with self.subTest(level=level):
                self.assert_refused(self.target("emulator-5554", FAKE_SDK=str(level)), f"'{level}'", f"{OLDEST} to {LATEST}")

    def test_no_emulator_says_what_was_connected_adr_0286(self) -> None:
        self.assert_refused(self.target(PHONE, "emulator-5554\\toffline"), f"{PHONE} (not an emulator)", "emulator-5554 (offline)")
        self.assert_refused(self.target(), "nothing")
        self.assert_refused(self.target("emulator-5554", ANDROID_SERIAL="emulator-5556"), "emulator-5556")

    def test_prepare_prints_no_serial_while_an_error_dialog_stays_open_adr_0286(self) -> None:
        self.assert_refused(self.target("emulator-5554", prepare=True, FAKE_DIALOG="stuck"), "restart the emulator")
        prepared = self.target("emulator-5554", prepare=True)
        self.assertEqual((0, "emulator-5554\n"), (prepared.returncode, prepared.stdout), prepared.stderr)
        self.assertIn("emulator-5554 shell settings put global hide_error_dialogs 1", self.calls.read_text())

    def provider_calls(self, **environment: str) -> list[str]:
        self.calls.write_text("")
        completed = self.target("emulator-5554", prepare=True, **environment)
        self.assertEqual(0, completed.returncode, completed.stderr)
        return self.calls.read_text().splitlines()

    def test_prepare_cuts_apps_off_from_providers_and_leaves_adbd_as_it_found_it_adr_0286(self) -> None:
        calls = self.provider_calls()
        self.assertIn("emulator-5554 root", calls)
        self.assertIn("emulator-5554 unroot", calls)
        self.assertTrue(any("if [ blocked = blocked ]" in line for line in calls), calls)
        self.assertNotIn("emulator-5554 root", self.provider_calls(FAKE_PROVIDERS="blocked"))
        self.assertNotIn("emulator-5554 root", self.provider_calls(CI="true"))

    def test_live_providers_are_an_explicit_choice_adr_0286(self) -> None:
        self.assertNotIn("emulator-5554 root", self.provider_calls(THEORIA_LIVE_PROVIDERS="1"))
        calls = self.provider_calls(THEORIA_LIVE_PROVIDERS="1", FAKE_PROVIDERS="blocked")
        self.assertTrue(any("if [ live = blocked ]" in line for line in calls), calls)
        self.assertIn("emulator-5554 root", self.provider_calls(FAKE_PROVIDERS="changing"))
        self.assertIn("emulator-5554 root", self.provider_calls(THEORIA_LIVE_PROVIDERS="1", FAKE_PROVIDERS="changing"))

    def test_an_adbd_restart_that_fails_once_is_tried_again_adr_0286(self) -> None:
        self.assertEqual(2, self.provider_calls(FAKE_UNROOT_FLAKES="1").count("emulator-5554 unroot"))

    def test_prepare_prints_no_serial_when_adb_cannot_become_root_adr_0286(self) -> None:
        self.assert_refused(self.target("emulator-5554", prepare=True, FAKE_NO_ROOT="1"), "adb root")


if __name__ == "__main__":
    unittest.main()

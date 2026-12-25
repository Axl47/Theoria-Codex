from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/verify_release_acceptance_device.sh"
VERIFIER = ROOT / "scripts/verify_device_apk.py"
CERTIFICATE = b"test-only certificate bytes"


class ReleaseAcceptancePreflightTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.apk = self.directory / "candidate with spaces.apk"
        self.apk.write_bytes(b"Test inputs are inspected exclusively by the fake SDK tools")
        self.keystore = self.directory / "debug.keystore"
        self.keystore.write_bytes(CERTIFICATE)
        self.adb_log = self.directory / "adb.jsonl"
        self.environment = dict(os.environ)
        self.environment.update({
            "ANDROID_DEBUG_KEYSTORE": str(self.keystore),
            "PREFLIGHT_ADB_LOG": str(self.adb_log),
            "PREFLIGHT_METADATA": json.dumps({
                "package": "com.theoriacodex.acceptance", "debuggable": "false",
                "version": "0.10.0-acceptance", "signature": hashlib.sha256(CERTIFICATE).hexdigest(),
            }),
        })
        program = textwrap.dedent('''\
            #!/usr/bin/env python3
            import json, os, pathlib, sys
            kind = pathlib.Path(sys.argv[0]).name
            values = json.loads(os.environ["PREFLIGHT_METADATA"])
            if kind == "adb":
                arguments = sys.argv[1:]
                with open(os.environ["PREFLIGHT_ADB_LOG"], "a") as output:
                    output.write(json.dumps(arguments) + "\\n")
                if values.get("phone"):
                    print("List of devices attached\\nphone\\tdevice" if arguments == ["devices"] else "")
                    sys.exit(0)
                if not values.get("device"):
                    sys.exit(42)
                if arguments == ["devices"]:
                    print("List of devices attached\\nemulator-5554\\tdevice")
                    sys.exit(0)
                command = arguments[2:] if arguments[:1] == ["-s"] else arguments
                passed = pathlib.Path(os.environ["PREFLIGHT_ADB_LOG"] + ".passed")
                extras = {command[i + 1]: command[i + 2] for i, word in enumerate(command) if word == "--es"}
                if command == ["shell", "getprop", "ro.kernel.qemu"]:
                    print("1")
                elif command == ["shell", "getprop", "debug.theoria.providers"]:
                    print("blocked")
                elif command == ["shell", "getprop", "ro.build.version.sdk"]:
                    print("36")
                elif command[:3] == ["shell", "am", "start"]:
                    if extras:
                        passed.write_text("PASS:" + extras["token"] + ":" + extras["phase"])
                    print("Status: ok")
                elif command == ["shell", "dumpsys", "package", "dexopt"]:
                    print("  [com.theoriacodex.acceptance]")
                    print("      arm64: [status=" + values.get("compiled", "speed-profile") + "] [reason=install]")
                elif command[:2] == ["shell", "dumpsys"]:
                    print("versionName=" + values["version"])
                elif command[:2] == ["shell", "pidof"]:
                    print("4242")
                elif command[:4] == ["shell", "cmd", "jobscheduler", "get-job-state"]:
                    print("waiting")
                elif command[:2] == ["logcat", "-d"] and passed.exists():
                    print(passed.read_text())
                sys.exit(0)
            if values.get("fail_tool") == kind:
                sys.exit(1)
            if kind == "apkanalyzer":
                if sys.argv[1:3] != ["manifest", "print"]:
                    sys.exit(3)
                extra = '<meta-data android:name="listener" android:value="SideEffectRunListener"/>' if values.get("listener") else ''
                runner = '<instrumentation android:name="androidx.test.runner.AndroidJUnitRunner" android:targetPackage="com.theoriacodex"/>' if values.get("production_target") else ''
                debuggable = '' if values["debuggable"] is None else ' android:debuggable="' + values["debuggable"] + '"'
                print('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="' + values["package"]
                      + '" android:versionName="' + values["version"] + '"><application' + debuggable + '>' + extra
                      + '</application>' + runner + '</manifest>')
            elif kind == "apksigner":
                prefix = "V2 Signer:" if values.get("versioned_signer") else "Signer #1"
                print(prefix + " certificate SHA-256 digest: " + values["signature"])
            elif kind == "keytool":
                sys.stdout.buffer.write(b"test-only certificate bytes")
        ''')
        for name in ["adb", "apkanalyzer", "apksigner", "keytool"]:
            path = self.directory / name
            path.write_text(program)
            path.chmod(0o755)
            self.environment[name.upper()] = str(path)

    def invoke(self, **changes: str | None) -> subprocess.CompletedProcess[str]:
        values = json.loads(self.environment["PREFLIGHT_METADATA"])
        values.update(changes)
        env = {**self.environment, "PREFLIGHT_METADATA": json.dumps(values)}
        return subprocess.run(["bash", str(SCRIPT), str(self.apk)], env=env, capture_output=True, text=True)

    def test_wrong_package_signer_or_lane_never_reaches_adb(self) -> None:
        cases = [
            {"package": "com.theoriacodex"}, {"package": "com.theoriacodex.debug"},
            {"debuggable": "true"}, {"debuggable": "unknown"}, {"debuggable": "-1"}, {"version": "0.10.0"},
            {"signature": "ab" * 32}, {"signature": ""},
            {"fail_tool": "apkanalyzer"}, {"fail_tool": "apksigner"}, {"fail_tool": "keytool"},
            {"listener": "true"}, {"production_target": "true"},
        ]
        for case in cases:
            with self.subTest(case=case):
                result = self.invoke(**case)
                self.assertNotEqual(0, result.returncode)
                self.assertNotEqual(42, result.returncode)
                self.assertFalse(self.adb_log.exists(), result.stdout + result.stderr)

    def test_absent_debuggable_attribute_means_a_non_debuggable_lane(self) -> None:
        result = self.invoke(debuggable=None)
        self.assertEqual(42, result.returncode, result.stdout + result.stderr)

    def test_missing_apk_never_reaches_adb(self) -> None:
        self.apk.unlink()
        self.assertNotEqual(0, self.invoke().returncode)
        self.assertFalse(self.adb_log.exists())

    def test_verified_candidate_reaches_only_the_fake_device_boundary(self) -> None:
        result = self.invoke()
        self.assertEqual(42, result.returncode, result.stdout + result.stderr)
        self.assertIn("Verified before device access", result.stdout)
        commands = [json.loads(line) for line in self.adb_log.read_text().splitlines()]
        self.assertEqual([["devices"]], commands)

    def test_a_physical_device_is_refused_before_installing_adr_0286(self) -> None:
        self.environment.pop("ANDROID_SERIAL", None)
        result = self.invoke(phone="true")
        self.assertEqual(2, result.returncode, result.stdout + result.stderr)
        self.assertIn("phone (not an emulator)", result.stderr)
        commands = [json.loads(line) for line in self.adb_log.read_text().splitlines()]
        self.assertEqual([["devices"], ["-s", "phone", "shell", "getprop", "ro.kernel.qemu"]], commands)

    def test_every_package_command_names_only_the_acceptance_package_adr_0250(self) -> None:
        lines = SCRIPT.read_text().replace("\\\n", " ").splitlines()
        self.assertIn('readonly package_name="com.theoriacodex.acceptance"', lines)
        barrier = "adb_run shell am wait-for-broadcast-barrier --flush-broadcast-loopers --flush-application-threads > /dev/null"
        commands = [line for line in lines if re.search(r"\bshell (pm|am|cmd)\b", line) and line.strip() != barrier]
        self.assertTrue(all(any(f"shell {tool} " in line for line in commands) for tool in ["pm", "am", "cmd"]))
        launcher = 'output="$(adb_run shell am start -W "$@")"'
        launches = [line for line in lines if re.match(r"\s*assert_clean_launch\s", line)]
        for line in [line for line in commands if line.strip() != launcher] + launches:
            with self.subTest(line=line.strip()):
                self.assertIn('"$package_name', line)
                self.assertNotIn("com.theoriacodex", line)

    def test_versioned_apksigner_output_still_requires_the_matching_certificate(self) -> None:
        result = self.invoke(versioned_signer="true", signature="ab" * 32)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(self.adb_log.exists())
        result = self.invoke(versioned_signer="true")
        self.assertEqual(42, result.returncode, result.stdout + result.stderr)

    def test_data_phases_write_then_read_in_fresh_processes_under_one_new_token_adr_0200(self) -> None:
        tokens: list[str] = []
        for _ in range(2):
            self.adb_log.unlink(missing_ok=True)
            result = self.invoke(device="true")
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            commands = [json.loads(line) for line in self.adb_log.read_text().splitlines()]
            launches = [
                (index, command)
                for index, command in enumerate(commands)
                if "--es" in command and any("ReleaseDataAcceptanceActivity" in arg for arg in command)
            ]
            self.assertEqual(["write", "read"], [command[command.index("phase") + 1] for _, command in launches])
            for index, _ in launches:
                previous = commands[index - 1]
                previous_cmd = previous[2:] if previous[:1] == ["-s"] else previous
                self.assertEqual(["shell", "am", "force-stop", "com.theoriacodex.acceptance"], previous_cmd)
            run_tokens = {command[command.index("token") + 1] for _, command in launches}
            self.assertEqual(1, len(run_tokens))
            tokens += run_tokens
        self.assertNotEqual(tokens[0], tokens[1])

    def test_an_install_that_left_the_code_uncompiled_fails_before_any_launch_adr_0357(self) -> None:
        result = self.invoke(device="true", compiled="verify")
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn("did not compile the install profile", result.stderr)
        self.assertNotIn("force-stop", self.adb_log.read_text())

    def test_the_force_stop_broadcast_is_delivered_before_the_checks_job_is_scheduled(self) -> None:
        result = self.invoke(device="true")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        commands = [json.loads(line)[2:] for line in self.adb_log.read_text().splitlines()]
        seed = next(index for index, command in enumerate(commands) if "seed" in command)
        stop = max(index for index in range(seed) if commands[index][:3] == ["shell", "am", "force-stop"])
        self.assertIn(["shell", "am", "wait-for-broadcast-barrier", "--flush-broadcast-loopers", "--flush-application-threads"], commands[stop:seed])

    def test_verifier_can_be_used_as_a_host_only_artifact_check(self) -> None:
        result = subprocess.run(
            ["python3", str(VERIFIER), str(self.apk)], env=self.environment, capture_output=True, text=True,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(self.adb_log.exists())


if __name__ == "__main__":
    unittest.main()

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import threading
import unittest
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/verify_updater_acceptance.py"
CERTIFICATE = b"test-only certificate bytes"
PACKAGES = {
    "debug": ("com.theoriacodex.debug", "true"),
    "debug-test": ("com.theoriacodex.debug.test", "true"),
    "n": ("com.theoriacodex.acceptance", "false"),
    "n2": ("com.theoriacodex.acceptance", "false"),
    "bad-signer": ("com.theoriacodex.acceptance", "false"),
}


class UpdaterAcceptancePreflightTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.directory / "apks").mkdir()
        for name in PACKAGES:
            self.apk(name)
        keystore = self.directory / "debug.keystore"
        keystore.write_bytes(CERTIFICATE)
        self.adb_log = self.directory / "adb.log"
        self.environment = dict(os.environ)
        self.environment.update({"ANDROID_DEBUG_KEYSTORE": str(keystore), "PREFLIGHT_ADB_LOG": str(self.adb_log)})
        program = textwrap.dedent('''\
            #!/usr/bin/env python3
            import json, os, pathlib, sys
            kind = pathlib.Path(sys.argv[0]).name
            if kind == "adb":
                command = " ".join(sys.argv[1:])
                with open(os.environ["PREFLIGHT_ADB_LOG"], "a") as output:
                    output.write(command + "\\n")
                if "PREFLIGHT_EMULATOR" not in os.environ:
                    sys.exit(42)
                if command.endswith("ro.kernel.qemu"):
                    print("1")
                if command.endswith("getprop debug.theoria.providers"):
                    print("blocked")
                if " am instrument " in command:
                    print("OK (4 tests)")
                sys.exit(0)
            if kind == "keytool":
                sys.stdout.buffer.write(b"test-only certificate bytes")
                sys.exit(0)
            apk = json.loads(pathlib.Path(sys.argv[-1]).read_text())
            if kind == "apksigner":
                print("Signer #1 certificate SHA-256 digest: " + apk["signature"])
                sys.exit(0)
            target = ""
            if apk["package"].endswith(".test"):
                target = ('<instrumentation android:name="androidx.test.runner.AndroidJUnitRunner" '
                          'android:targetPackage="com.theoriacodex.debug"/>')
            print('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="' + apk["package"]
                  + '" android:versionName="2.1.0-acceptance"><application android:debuggable="' + apk["debuggable"]
                  + '"/>' + target + '</manifest>')
        ''')
        for name in ["adb", "apkanalyzer", "apksigner", "keytool"]:
            path = self.directory / name
            path.write_text(program)
            path.chmod(0o755)
            self.environment[name.upper()] = str(path)

    def apk(self, name: str, **changes: str) -> None:
        package, debuggable = PACKAGES[name]
        signature = "0" * 64 if name == "bad-signer" else hashlib.sha256(CERTIFICATE).hexdigest()
        values = {"package": package, "debuggable": debuggable, "signature": signature} | changes
        (self.directory / "apks" / f"{name}.apk").write_text(json.dumps(values))

    def invoke(self, *arguments: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["python3", str(SCRIPT), *arguments, "--reports", str(self.directory)],
            env=self.environment, capture_output=True, text=True,
        )

    def test_preflight_accepts_the_set_without_a_device(self) -> None:
        result = self.invoke("preflight")

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("Rejected as expected", result.stdout)
        self.assertFalse(self.adb_log.exists())

    def test_a_failing_apk_stops_every_install_before_adb(self) -> None:
        faults = [
            ("n2", {"package": "com.theoriacodex"}),
            ("debug", {"signature": "1" * 64}),
            ("bad-signer", {"signature": hashlib.sha256(CERTIFICATE).hexdigest()}),
        ]
        for name, change in faults:
            with self.subTest(name):
                self.apk(name, **change)

                result = self.invoke("install", "n", "--serial", "emulator-5554")

                self.assertEqual(1, result.returncode)
                self.assertFalse(self.adb_log.exists(), result.stdout)
                self.apk(name)

    def test_the_wrong_signer_is_never_installed(self) -> None:
        result = self.invoke("install", "bad-signer", "--serial", "emulator-5554")

        self.assertEqual(1, result.returncode)
        self.assertFalse(self.adb_log.exists())

    def test_instrumentation_runs_the_apks_it_checked(self) -> None:
        self.environment["PREFLIGHT_EMULATOR"] = "1"

        result = self.invoke("instrument", "--serial", "emulator-5554")

        self.assertEqual(0, result.returncode, result.stderr)
        commands = self.adb_log.read_text().splitlines()
        started = next(index for index, command in enumerate(commands) if " am instrument " in command)
        installed = [command.rsplit("/", 1)[1] for command in commands[:started] if " install -r -t " in command]
        self.assertEqual(["debug.apk", "debug-test.apk"], installed)

    def test_the_feed_serves_downloads_that_match_their_declared_size(self) -> None:
        server = self.import_script().feed_server(self.directory, port=0)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        origin = f"http://127.0.0.1:{server.server_port}"

        releases = json.load(urlopen(f"{origin}/repos/owner/repo/releases?per_page=50&page=1"))

        self.assertEqual(["v2.1.2", "v2.1.1"], [release["tag_name"] for release in releases])
        self.assertEqual(
            (self.directory / "apks/n2.apk").stat().st_size,
            len(urlopen(f"{origin}/apk/n2").read()),
        )

    def import_script(self):
        import importlib
        import sys

        sys.path.insert(0, str(SCRIPT.parent))
        self.addCleanup(sys.path.remove, str(SCRIPT.parent))
        return importlib.import_module(SCRIPT.stem)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Prove the minified updater on one emulator against a release feed served from this host.

This script builds and checks the APKs, serves the feed, installs, and runs one instrumented class.
It never launches the app or sends input: drive the interface with T3's device tools.

  build               debug, its test APK, and acceptance 2.1.0 and 2.1.2, one Gradle run at a time
  preflight           host only: identity and signing of every APK, and rejection of the wrong signer
  device-check        require an emulator and report its SDK and Theoria packages
  install <name>      preflight, require an emulator, install one APK and forward the feed port
  serve               the loopback feed; its behaviour is read from <reports>/mode on every request
  instrument          install the checked debug APKs, then FileProviderBoundaryDeviceTest; close any
                      device-tool session first
"""

from __future__ import annotations

import argparse
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

from verify_device_apk import sdk_directory, tools, verify

ROOT = Path(__file__).resolve().parents[1]
REPORTS = ROOT / "build/reports/updater-acceptance"
PORT = 8765
ACCEPTANCE = "com.theoriacodex.acceptance"
INSTALLABLE = {
    "debug": "com.theoriacodex.debug",
    "debug-test": "com.theoriacodex.debug.test",
    "n": ACCEPTANCE,
    "n2": ACCEPTANCE,
}
WRONG_SIGNER = "bad-signer"
ASSET = "theoria-codex-main.apk"
VERSIONS = {"n": (1_500_020_100, "2.1.0"), "n2": (1_500_020_102, "2.1.2")}
TEST_CLASS = "com.theoriacodex.app.FileProviderBoundaryDeviceTest"
RUNNER = "com.theoriacodex.debug.test/androidx.test.runner.AndroidJUnitRunner"
STALL_SECONDS = 120
SLOW_SECONDS = 30

# mode -> releases as (id, version, file served for its download); the history-only 2.1.1 is never downloaded.
OFFERED = [(9002, "2.1.2", "n2"), (9001, "2.1.1", "n2")]
FEEDS = {
    "releases": OFFERED,
    "slow": OFFERED,
    "bad-signer": [(9101, "2.1.2", WRONG_SIGNER)],
    "bad-package": [(9102, "2.1.2", "debug")],
    "old-version": [(9103, "2.1.3", "n")],
}
MODES = sorted([*FEEDS, "stall", "throttled"])


def apk(reports: Path, name: str) -> Path:
    return reports / "apks" / f"{name}.apk"


def build(reports: Path) -> None:
    (reports / "apks").mkdir(parents=True, exist_ok=True)
    outputs = ROOT / "app/build/outputs/apk"
    gradle(reports, "build-debug", ":app:assembleDebug", ":app:assembleDebugAndroidTest")
    shutil.copy(built(outputs / "debug"), apk(reports, "debug"))
    shutil.copy(built(outputs / "androidTest/debug"), apk(reports, "debug-test"))
    for name, (code, version) in VERSIONS.items():
        gradle(
            reports, f"build-{name}", ":app:assembleReleaseAcceptance",
            f"-Ptheoria.acceptanceUpdateFeedUrl=http://127.0.0.1:{PORT}",
            f"-Ptheoria.versionCode={code}", f"-Ptheoria.versionName={version}",
        )
        shutil.copy(built(outputs / "releaseAcceptance", code), apk(reports, name))
    resign_with_throwaway_key(reports)


def gradle(reports: Path, log_name: str, *arguments: str) -> None:
    with (reports / f"{log_name}.log").open("w") as log:
        command = [str(ROOT / "gradlew"), *arguments, "--offline", "--console=plain"]
        subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=True)
    print(f"Built {log_name}")


def built(directory: Path, version_code: int | None = None) -> Path:
    element = json.loads((directory / "output-metadata.json").read_text())["elements"][0]
    if version_code is not None and element["versionCode"] != version_code:
        raise ValueError(f"{directory} holds version {element['versionCode']}, not {version_code}")
    return directory / element["outputFile"]


def resign_with_throwaway_key(reports: Path) -> None:
    _, signer, keytool, _ = tools()
    keystore = reports / "throwaway.keystore"
    keystore.unlink(missing_ok=True)
    subprocess.run(
        [keytool, "-genkeypair", "-keystore", str(keystore), "-storepass", "android", "-keypass", "android",
         "-alias", "throwaway", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=Throwaway"],
        check=True, capture_output=True,
    )
    subprocess.run(
        [signer, "sign", "--ks", str(keystore), "--ks-key-alias", "throwaway", "--ks-pass", "pass:android",
         "--out", str(apk(reports, WRONG_SIGNER)), str(apk(reports, "n2"))],
        check=True, capture_output=True,
    )


def preflight(reports: Path) -> None:
    for name, package in INSTALLABLE.items():
        verify(apk(reports, name), package)
        print_certificate(apk(reports, name))
    wrong = apk(reports, WRONG_SIGNER)
    try:
        verify(wrong, ACCEPTANCE)
    except ValueError as error:
        if "debug certificate" not in str(error):
            raise
        print(f"Rejected as expected, served only: {wrong.name}: {error}")
        print_certificate(wrong)
        return
    raise ValueError(f"{wrong.name} must not carry the debug certificate")


def print_certificate(path: Path) -> None:
    _, signer, _, _ = tools()
    output = subprocess.run([signer, "verify", "--print-certs", str(path)], check=True, capture_output=True, text=True)
    for line in output.stdout.splitlines():
        if "certificate SHA-256 digest" in line:
            print(f"{path.name}: {line.strip()}")


def adb(serial: str, *arguments: str) -> str:
    command = [os.environ.get("ADB") or str(sdk_directory() / "platform-tools/adb"), "-s", serial, *arguments]
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout


def require_emulator(serial: str) -> None:
    qemu = adb(serial, "shell", "getprop", "ro.kernel.qemu").strip()
    if qemu != "1":
        raise ValueError(f"{serial} is not an emulator (ro.kernel.qemu={qemu!r})")
    sdk = adb(serial, "shell", "getprop", "ro.build.version.sdk").strip()
    print(f"{serial}: ro.kernel.qemu={qemu} ro.build.version.sdk={sdk}")


def emulator_step(serial: str, commands: str, *arguments: str) -> None:
    subprocess.run(
        ["bash", "-c", f"source scripts/device_validation_common.sh && {commands}", "bash", serial, *arguments],
        cwd=ROOT, check=True,
        env={**os.environ, "ADB": os.environ.get("ADB") or str(sdk_directory() / "platform-tools/adb")},
    )


def device_check(serial: str) -> None:
    require_emulator(serial)
    packages = adb(serial, "shell", "pm", "list", "packages", "com.theoriacodex").split()
    print("Theoria packages:", ", ".join(sorted(packages)) or "none")


def install(reports: Path, serial: str, name: str) -> None:
    if name not in INSTALLABLE:
        raise ValueError(f"{name} is not installable; choose one of {', '.join(INSTALLABLE)}")
    preflight(reports)
    require_emulator(serial)
    emulator_step(serial, 'set_emulator_provider_access "$1"')
    print(adb(serial, "install", "-r", "-t", str(apk(reports, name))).strip())
    adb(serial, "reverse", f"tcp:{PORT}", f"tcp:{PORT}")


def instrument(reports: Path, serial: str) -> None:
    tested = ("debug", "debug-test")
    for name in tested:
        verify(apk(reports, name), INSTALLABLE[name])
    require_emulator(serial)
    emulator_step(serial, 'set_emulator_provider_access "$1"')
    for name in tested:
        adb(serial, "install", "-r", "-t", str(apk(reports, name)))
    emulator_step(serial, 'prepare_emulator_dialogs "$1" "$2"', str(reports / "emulator-dialogs.log"))
    output = adb(serial, "shell", "am", "instrument", "-w", "-e", "class", TEST_CLASS, RUNNER)
    (reports / "file-provider-test.log").write_text(output)
    print(output.strip())
    if "OK (" not in output or "FAILURES" in output:
        raise ValueError("FileProviderBoundaryDeviceTest did not pass")


def release_json(reports: Path, release_id: int, version: str, served: str) -> dict:
    return {
        "id": release_id,
        "tag_name": f"v{version}",
        "name": f"v{version}",
        "target_commitish": "abcdef0",
        "draft": False,
        "prerelease": True,
        "published_at": f"2026-11-{20 + int(version.rsplit('.', 1)[1]):02d}T12:00:00Z",
        "body": f"## Fixed\n- Fixture notes for {version}.\n",
        "assets": [{
            "name": ASSET,
            "browser_download_url": f"http://127.0.0.1:{PORT}/apk/{served}",
            "size": apk(reports, served).stat().st_size,
        }],
    }


def feed_server(reports: Path, port: int = PORT) -> ThreadingHTTPServer:
    def mode() -> str:
        path = reports / "mode"
        return path.read_text().strip() if path.is_file() else "releases"

    def record(line: str) -> None:
        with (reports / "requests.log").open("a") as log:
            log.write(f"{datetime.now().isoformat(timespec='milliseconds')} {line}\n")

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            current = mode()
            record(f"mode={current} GET {self.path}")
            try:
                self.answer(current)
            except (BrokenPipeError, ConnectionResetError):
                record(f"mode={current} client closed {self.path}")

        def answer(self, current: str) -> None:
            if self.path.startswith("/apk/"):
                self.send_apk(self.path.removeprefix("/apk/"), current)
            elif current == "stall":
                deadline = time.monotonic() + STALL_SECONDS
                while mode() == "stall" and time.monotonic() < deadline:
                    time.sleep(0.5)
                self.send_error(503)
            elif current == "throttled":
                self.send_response(429)
                self.send_header("Retry-After", "7200")
                self.send_header("Content-Length", "0")
                self.end_headers()
            elif current in FEEDS and self.path.startswith("/repos/"):
                body = json.dumps([release_json(reports, *release) for release in FEEDS[current]]).encode()
                self.send_body("application/json", body)
            else:
                self.send_error(404)

        def send_apk(self, name: str, current: str) -> None:
            if name not in (*INSTALLABLE, WRONG_SIGNER):
                self.send_error(404)
                return
            data = apk(reports, name).read_bytes()
            pause = SLOW_SECONDS / 100 if current == "slow" else 0
            self.send_body("application/vnd.android.package-archive", data, pause)
            record(f"mode={current} sent {name} ({len(data)} bytes)")

        def send_body(self, content_type: str, data: bytes, pause: float = 0) -> None:
            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            step = max(1, len(data) // 100 + 1)
            for start in range(0, len(data), step):
                self.wfile.write(data[start:start + step])
                time.sleep(pause)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    server.daemon_threads = True
    return server


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["build", "preflight", "device-check", "install", "serve", "instrument"])
    parser.add_argument("name", nargs="?", help="APK to install")
    parser.add_argument("--serial", help="emulator serial for device commands")
    parser.add_argument("--reports", type=Path, default=REPORTS)
    args = parser.parse_args()
    reports = args.reports.resolve()
    if args.command in ("device-check", "install", "instrument") and not args.serial:
        parser.error(f"{args.command} needs --serial")
    try:
        if args.command == "build":
            build(reports)
        elif args.command == "preflight":
            preflight(reports)
        elif args.command == "device-check":
            device_check(args.serial)
        elif args.command == "install":
            install(reports, args.serial, args.name or "")
        elif args.command == "instrument":
            instrument(reports, args.serial)
        else:
            reports.mkdir(parents=True, exist_ok=True)
            print(f"Feed on 127.0.0.1:{PORT}; write one of {', '.join(MODES)} to {reports / 'mode'}", flush=True)
            feed_server(reports).serve_forever()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        detail = getattr(error, "stderr", None) or ""
        print(f"Updater acceptance failed: {error} {detail}".strip(), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

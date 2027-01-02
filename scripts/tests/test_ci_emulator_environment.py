import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest


REPO = Path(__file__).resolve().parents[2]


class CiEmulatorEnvironmentTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="theoria ci emulator ")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        scripts = self.root / "scripts"
        scripts.mkdir()
        for name in ("verify_ci_emulator.sh", "device_validation_common.sh", "prepare_ci_android_sdk.sh"):
            shutil.copyfile(REPO / "scripts" / name, scripts / name)
        # Exercise real process deadlines with shorter budgets; keep the timeout implementation intact.
        wrapper = scripts / "verify_ci_emulator.sh"
        wrapper.write_text(wrapper.read_text().replace("readonly probe_timeout=10", "readonly probe_timeout=1")
                           .replace("readonly readiness_timeout=60", "readonly readiness_timeout=2")
                           .replace("readonly debug_timeout=1800", "readonly debug_timeout=2"))
        (self.root / "gradle").mkdir()
        shutil.copyfile(REPO / "gradle/libs.versions.toml", self.root / "gradle/libs.versions.toml")
        self.executable(scripts / "verify_debug_device.sh", "#!/bin/sh\nprintf '%s' \"$*\" > delegated\nprintf '%s' \"$DEVICE_TEST_APKS_BUILT\" > apks-built\nsleep \"${FAKE_TEST_HANG:-0}\"\nexit \"${FAKE_TEST_EXIT:-0}\"\n")
        self.executable(scripts / "verify_release_acceptance_device.sh", "#!/bin/sh\necho acceptance > delegated\n")
        self.executable(scripts / "repeat_device_test.sh", "#!/bin/sh\nprintf '%s|' probe \"$@\" > delegated\nexit \"${FAKE_TEST_EXIT:-0}\"\n")
        self.avd = self.root / "avd"
        (self.avd / "test.avd").mkdir(parents=True)
        (self.avd / "test.ini").write_text("target=android-37.0\n")
        (self.avd / "test.avd/config.ini").write_text("hw.ramSize=4096M\ndisk.dataPartition.size=6G\n")
        self.executable(self.root / "fake-adb", textwrap.dedent('''\
            #!/usr/bin/env python3
            import os,pathlib,signal,sys,time
            args=sys.argv[1:]
            serial=os.environ.get('FAKE_SERIAL','emulator-5554')
            stall=os.environ.get('FAKE_STALL')
            signal.signal(signal.SIGTERM,signal.SIG_IGN)
            if args==['devices']:
                if stall=='devices':time.sleep(60)
                print('List of devices attached\\n'+serial+'\\tdevice')
                sys.exit(0)
            assert args[:2]==['-s',serial],args
            args=args[2:]
            if stall=='readiness' and args==['shell','am','get-current-user']:time.sleep(60)
            if stall=='cleanup' and pathlib.Path('delegated').exists() and args[1:2] in [['dumpsys'],['df'],['cat']]:
                print('stalled diagnostic',flush=True)
                time.sleep(60)
            if args[:1]==['logcat']:
                print('system log fixture',flush=True)
                time.sleep(60)
            elif args==['shell','getprop','ro.kernel.qemu']:print('1' if serial.startswith('emulator-') else '')
            elif args==['shell','settings','put','global','hide_error_dialogs','1']:pathlib.Path('dialogs-hidden').touch()
            elif args==['shell','getprop','ro.build.version.sdk']:print('37')
            elif args==['shell','getprop']:print('[ro.boot.qemu.hwcodec.avcdec]: [2]')
            elif args==['shell','am','get-current-user']:print('0')
            elif args==['shell','am','get-started-user-state','0']:print('RUNNING_UNLOCKED')
            elif args==['shell','pm','path','android']:print('package:/system/framework/framework-res.apk')
            elif args==['shell','cat','/proc/meminfo']:print('MemTotal: '+os.environ.get('FAKE_MEMORY','4000000')+' kB')
            elif args==['shell','df','-k','/data','/sdcard']:print('Filesystem 1K-blocks Used Available Use% Mounted on\\n/data 6000000 1000000 5000000 17% /data\\n/sdcard 6000000 1000000 5000000 17% /sdcard')
            elif args==['shell','dumpsys','dropbox','--print','system_server_crash']:print('crash fixture')
            elif args==['shell','dumpsys','window','windows']:
                dialog=os.environ.get('FAKE_DIALOG')=='open' and not pathlib.Path('dialogs-closed').exists()
                print('  Window #3 Window{1a2b u0 Application Not Responding: com.android.systemui}:' if dialog else '  Window #0 Window{3c4d u0 StatusBar}:')
            elif args==['shell','am','broadcast','-a','android.intent.action.CLOSE_SYSTEM_DIALOGS']:pathlib.Path('dialogs-closed').touch()
            elif args==['get-state']:
                if os.environ.get('FAKE_LOST')=='after-tests':
                    print('error: device offline',file=sys.stderr);sys.exit(1)
                print('device')
            else:raise AssertionError(args)
        '''))
        self.environment = {**os.environ, "GITHUB_ACTIONS": "true", "ANDROID_AVD_HOME": str(self.avd),
                            "ADB": str(self.root / "fake-adb"), "ANDROID_SERIAL": "emulator-5554"}

    def executable(self, path, contents):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents)
        path.chmod(0o755)

    def run_wrapper(self, owner="debug", **environment):
        return subprocess.run(["bash", "scripts/verify_ci_emulator.sh", owner], cwd=self.root,
                              env={**self.environment, **environment}, text=True, capture_output=True, timeout=10)

    def test_healthy_emulator_delegates_without_hiding_test_failure(self):
        result = self.run_wrapper(FAKE_TEST_EXIT="23")
        self.assertEqual(23, result.returncode, result.stderr)
        self.assertEqual("all", (self.root / "delegated").read_text())
        self.assertEqual("1", (self.root / "apks-built").read_text())
        self.assertTrue((self.root / "dialogs-hidden").exists())
        evidence = self.root / "build/reports/ci-emulator/debug"
        for name in ("avd.ini", "avd-config.ini", "getprop.txt", "logcat.txt", "memory-before.txt", "memory-after.txt",
                     "system-server-crash.txt", "host-after.txt"):
            self.assertTrue((evidence / name).is_file(), name)
        self.assertEqual("23", (evidence / "verdict").read_text().strip())
        self.assertFalse((self.root / "dialogs-closed").exists())

    def test_a_hung_lane_fails_with_a_verdict_so_it_is_not_retried_adr_0286(self):
        result = self.run_wrapper(FAKE_TEST_HANG="60")
        self.assertEqual(124, result.returncode, result.stderr)
        self.assertEqual("124", (self.root / "build/reports/ci-emulator/debug/verdict").read_text().strip())

    def test_probe_runs_the_requested_class_on_a_ready_emulator_and_keeps_its_result(self):
        result = self.run_wrapper("probe", PROBE_OWNER="app", PROBE_CLASS="a.b.SomeTest", PROBE_REPEAT="20", FAKE_TEST_EXIT="1")
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertEqual("probe|app|a.b.SomeTest|20|", (self.root / "delegated").read_text())
        self.assertTrue((self.root / "build/reports/ci-emulator/probe/logcat.txt").is_file())

    def test_emulator_lost_after_tests_leaves_no_verdict_for_the_retry(self):
        result = self.run_wrapper(FAKE_LOST="after-tests", FAKE_TEST_EXIT="1")
        self.assertEqual(1, result.returncode, result.stderr)
        evidence = self.root / "build/reports/ci-emulator/debug"
        self.assertFalse((evidence / "verdict").exists())
        self.assertIn("::warning title=Emulator lost::", result.stdout)
        # The retry on a fresh emulator keeps this attempt's evidence and records its own verdict.
        result = self.run_wrapper()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("0", (evidence / "verdict").read_text().strip())
        self.assertTrue((self.root / "build/reports/ci-emulator/debug-lost-attempt/host-after.txt").is_file())
        self.assertNotIn("Emulator lost", result.stdout)

    def test_error_dialog_open_before_hiding_is_closed_before_tests(self):
        result = self.run_wrapper(FAKE_DIALOG="open")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.root / "dialogs-closed").exists())
        closed = (self.root / "build/reports/ci-emulator/debug/closed-error-dialogs.txt").read_text()
        self.assertIn("Application Not Responding: com.android.systemui", closed)

    def test_misparsed_minor_api_target_is_rejected_before_installation(self):
        (self.avd / "test.ini").write_text("target=android-0\n")
        result = self.run_wrapper()
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("AVD target does not match", result.stderr)
        self.assertFalse((self.root / "delegated").exists())

    def test_stalled_device_inventory_is_bounded_before_any_device_access(self):
        result = self.run_wrapper(FAKE_STALL="devices")
        self.assertEqual(124, result.returncode, result.stderr)
        self.assertIn("timed out", result.stderr)
        self.assertFalse((self.root / "build").exists())

    def test_stalled_readiness_obeys_overall_deadline_without_installing(self):
        result = self.run_wrapper(FAKE_STALL="readiness")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("services are not ready", result.stderr)
        self.assertFalse((self.root / "delegated").exists())
        self.assertTrue((self.root / "build/reports/ci-emulator/debug/logcat.txt").is_file())

    def test_stalled_cleanup_retains_delegate_failure_and_partial_diagnostics(self):
        result = self.run_wrapper(FAKE_STALL="cleanup", FAKE_TEST_EXIT="23")
        self.assertEqual(23, result.returncode, result.stderr)
        evidence = self.root / "build/reports/ci-emulator/debug"
        for name in ("system-server-crash.txt", "storage-after.txt", "memory-after.txt"):
            output = (evidence / name).read_text()
            self.assertIn("stalled diagnostic", output)
            self.assertIn("timed out", output)

    def test_api_37_rejects_underprovisioned_memory_before_installation(self):
        result = self.run_wrapper(FAKE_MEMORY="1495952")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("requires a 4 GiB AVD", result.stderr)
        self.assertFalse((self.root / "delegated").exists())

    def test_physical_device_is_refused_even_in_ci_adr_0286(self):
        result = self.run_wrapper(FAKE_SERIAL="physical-phone", ANDROID_SERIAL="physical-phone")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("physical-phone (not an emulator)", result.stderr)
        self.assertFalse((self.root / "delegated").exists())
        self.assertFalse((self.root / "build").exists())

    def test_pinned_tools_replace_the_action_hardcoded_latest_path(self):
        sdk = self.root / "sdk"
        runner_temp = self.root / "runner-temp"
        runner_temp.mkdir()
        old_manager = sdk / "cmdline-tools/latest/bin/sdkmanager"
        self.executable(old_manager, textwrap.dedent('''\
            #!/usr/bin/env python3
            import os,pathlib,sys
            assert sys.argv[1:]==['--install','cmdline-tools;22.0']
            root=pathlib.Path(os.environ['ANDROID_HOME'])/'cmdline-tools/22.0/bin'
            root.mkdir(parents=True,exist_ok=True)
            for name in ['sdkmanager','avdmanager']:
                path=root/name
                path.write_text('#!/bin/sh\\necho 22.0\\n')
                path.chmod(0o755)
        '''))
        result = subprocess.run(["bash", "scripts/prepare_ci_android_sdk.sh"], cwd=self.root,
                                env={**self.environment, "ANDROID_HOME": str(sdk), "RUNNER_TEMP": str(runner_temp)},
                                text=True, capture_output=True, timeout=10)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("22.0", result.stdout.strip())
        self.assertEqual((sdk / "cmdline-tools/22.0").resolve(), (sdk / "cmdline-tools/latest").resolve())
        self.assertTrue((runner_temp / "android-command-line-tools-preinstalled/bin/sdkmanager").is_file())


if __name__ == "__main__":
    unittest.main()

import json
import pathlib
import re
import subprocess
import tempfile
import textwrap
import unittest


REPOSITORY_ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOW = REPOSITORY_ROOT / ".github" / "workflows" / "device-validation.yml"
RELEASE_WORKFLOW = REPOSITORY_ROOT / ".github" / "workflows" / "release.yml"


class DeviceValidationWorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.workflow = WORKFLOW.read_text(encoding="utf-8")

    def test_connected_lane_executes_and_retains_every_instrumentation_owner_adr_0109(self) -> None:
        self.assertIn("script: bash scripts/verify_ci_emulator.sh debug", self.workflow)
        wrapper = (REPOSITORY_ROOT / "scripts/verify_ci_emulator.sh").read_text(encoding="utf-8")
        self.assertIn("scripts/verify_debug_device.sh all", wrapper)
        shards = json.loads(re.search(r"shard: (\[.*\])", self.workflow).group(1))
        self.assertEqual(list(range(1, len(shards) + 1)), shards)
        self.assertIn(f"DEVICE_TEST_SHARD: ${{{{ matrix.shard }}}}/{len(shards)}\n", self.workflow)
        self.assertIn(f"part ${{{{ matrix.shard }}}}/{len(shards)})\n", self.workflow)
        lane = (REPOSITORY_ROOT / "scripts/verify_debug_device.sh").read_text(encoding="utf-8")
        self.assertIn(":app:connectedDebugAndroidTest", lane)
        for owner, module in (("app", "app"), ("data", "core-data-android"), ("media", "media-kit"), ("viewer", "feature-viewer")):
            self.assertRegex(
                lane,
                rf'if \[\[ "\$owner" == {owner} \|\| "\$owner" == all \]\]; then\n  connected\+=\(":{module}:connectedDebugAndroidTest"\)',
            )
        for module in ("core-data-android", "media-kit", "feature-viewer"):
            self.assertIn(f":{module}:connectedDebugAndroidTest", lane)
            self.assertIn(f":{module}:assembleDebugAndroidTest", self.workflow)
            self.assertIn(f"{module}/build/outputs/androidTest-results/connected/", self.workflow)
            self.assertIn(f"{module}/build/reports/androidTests/connected/", self.workflow)

    def test_only_an_attempt_without_a_verdict_is_retried(self) -> None:
        for owner, step in (("debug", "device-tests"), ("acceptance", "acceptance")):
            self.assertIn(f"id: {step}\n        continue-on-error: true", self.workflow)
            self.assertIn(f"if: steps.{step}.outcome == 'failure' && "
                          f"hashFiles('build/reports/ci-emulator/{owner}/verdict') == ''", self.workflow)

    def test_a_hung_emulator_step_is_bounded_and_its_written_verdict_decides_adr_0286(self) -> None:
        for owner, step in (("debug", "device-tests"), ("acceptance", "acceptance")):
            for attempt in (step, f"{step}-retry"):
                header = self.workflow.split(f"id: {attempt}\n", 1)[1].split("uses:", 1)[0]
                self.assertIn("continue-on-error: true\n", header)
                self.assertRegex(header, r"\n        timeout-minutes: \d+\n")
            condition = f"if: steps.{step}.outcome == 'failure' && steps.{step}-retry.outcome != 'success'\n"
            run = self.workflow.split(condition, 1)[1].split("\n\n", 1)[0]
            script = textwrap.dedent(run.removeprefix("        run: |\n"))
            for verdict, passes in (("0\n", True), ("1\n", False), (None, False)):
                with tempfile.TemporaryDirectory() as directory:
                    evidence = pathlib.Path(directory, "build", "reports", "ci-emulator", owner)
                    evidence.mkdir(parents=True)
                    if verdict is not None:
                        (evidence / "verdict").write_text(verdict, encoding="utf-8")
                    status = subprocess.run(["bash", "-e", "-c", script], cwd=directory, capture_output=True).returncode
                    self.assertEqual(passes, status == 0, f"{owner} verdict {verdict!r}")

    def test_each_lane_times_out_inside_its_emulator_step_adr_0286(self) -> None:
        wrapper = (REPOSITORY_ROOT / "scripts/verify_ci_emulator.sh").read_text(encoding="utf-8")
        for owner, step in (("debug", "device-tests"), ("acceptance", "acceptance")):
            lane = int(re.search(rf"readonly {owner}_timeout=(\d+)", wrapper).group(1))
            header = self.workflow.split(f"id: {step}\n", 1)[1].split("uses:", 1)[0]
            bound = int(re.search(r"timeout-minutes: (\d+)", header).group(1)) * 60
            # Boot and the wrapper's readiness checks come out of the same step.
            self.assertLessEqual(lane + 240, bound)

    def test_skips_are_reported_per_job_and_audited_before_recording_adr_0286(self) -> None:
        connected = self.workflow.split("  connected-tests:", 1)[1].split("  acceptance-apk:", 1)[0]
        audit = self.workflow.split("  skip-audit:", 1)[1].split("  record:", 1)[0]
        record = self.workflow.split("  record:", 1)[1]
        report = ("      - name: Report skipped device tests\n        if: always()\n        run: python3 scripts/device_test_skips.py "
                  "summarize --api ${{ matrix.api-level }} --part ${{ matrix.shard }}")
        self.assertIn(report, connected)
        self.assertLess(connected.index("id: device-tests-retry"), connected.index(report))
        self.assertLess(connected.index(report), connected.index("name: Upload connected-test reports"))
        self.assertIn("build/reports/ci-emulator/\n", connected.split("name: Upload connected-test reports", 1)[1])
        self.assertIn("needs: connected-tests\n", audit)
        self.assertRegex(audit, r"timeout-minutes: \d+")
        self.assertIn("pattern: connected-tests-api-*\n          path: build/skip-reports", audit)
        levels = json.loads(re.search(r"api-level: (\[.*\])", connected).group(1))
        self.assertIn("run: python3 scripts/device_test_skips.py audit build/skip-reports "
                      + " ".join(f"--api {level}" for level in levels), audit)
        self.assertIn("needs: [connected-tests, release-acceptance, skip-audit]", record)

    def test_only_the_android_17_connected_emulator_decodes_video_in_software_adr_0286(self) -> None:
        connected = self.workflow.split("  connected-tests:", 1)[1].split("  acceptance-apk:", 1)[0]
        acceptance = self.workflow.split("  release-acceptance:", 1)[1].split("  skip-audit:", 1)[0]
        emulator = connected.split("with: &connected-emulator", 1)[1].split("script:", 1)[0]
        self.assertIn("\n            ${{ matrix.api-level == '37.0' && '-feature -HardwareDecoder' || '' }}\n", emulator)
        self.assertIn("with: *connected-emulator", connected)
        self.assertEqual(1, self.workflow.count("HardwareDecoder"))
        self.assertNotIn("HardwareDecoder", acceptance)
        wrapper = (REPOSITORY_ROOT / "scripts/verify_ci_emulator.sh").read_text(encoding="utf-8")
        self.assertIn('finite_adb shell getprop > "$evidence/getprop.txt"', wrapper)

    def test_a_probe_repeats_one_class_on_the_connected_emulators_and_replaces_the_full_lane(self) -> None:
        inputs = self.workflow.split("  workflow_dispatch:", 1)[1].split("\npermissions:", 1)[0]
        for name in ("owner", "test_class", "repeat"):
            self.assertIn(f"\n      {name}:\n", inputs)
        connected, rest = self.workflow.split("  connected-tests:", 1)[1].split("  acceptance-apk:", 1)
        acceptance, rest = rest.split("  skip-audit:", 1)
        probe = self.workflow.split("\n  probe:\n", 1)[1]
        # The acceptance emulators need the APK job, so they follow it.
        self.assertIn("    needs: acceptance-apk\n", acceptance)
        build = self.workflow.split("  acceptance-apk:", 1)[1].split("  release-acceptance:", 1)[0]
        for job in (connected, build):
            self.assertIn("    if: inputs.test_class == '' && needs.recorded.outputs.device != 'true'\n", job)
        self.assertIn("    if: inputs.test_class != ''\n", probe)
        self.assertEqual(re.search(r"api-level: (\[.*\])", connected).group(1), re.search(r"api-level: (\[.*\])", probe).group(1))
        self.assertIn("emulator-options: &connected-emulator-options >-", connected)
        self.assertIn("emulator-options: *connected-emulator-options", probe)
        self.assertNotIn("continue-on-error", probe)
        self.assertIn("build/reports/device-probe/\n", probe)
        self.assertIn("script: bash scripts/verify_ci_emulator.sh probe\n", probe)
        # The audit and the record need a job the probe skips, so neither runs.
        self.assertIn("  skip-audit:\n    name: Audit skipped device tests\n    needs: connected-tests\n    runs-on:", self.workflow)
        self.assertIn("github.ref }}${{ inputs.test_class && format('-probe-{0}', github.run_id) || '' }}\n", self.workflow)

    def test_release_acceptance_artifact_matches_emulator_api(self) -> None:
        self.assertIn("name: R8 release acceptance (API ${{ matrix.api-level }})", self.workflow)
        self.assertIn("name: release-acceptance-api-${{ matrix.api-level }}", self.workflow)
        # The connected tests, the probe and release acceptance run on the same emulators.
        self.assertEqual(3, self.workflow.count('api-level: ["36", "37.0"]'))
        self.assertEqual(3, self.workflow.count("api-level: ${{ matrix.api-level }}"))
        self.assertEqual(3, self.workflow.count("disk-size: 6G"))
        self.assertEqual(3, self.workflow.count("ram-size: 4096M"))
        self.assertEqual(2, self.workflow.count("- *update-sdk-tools\n"))

    def test_one_acceptance_apk_and_its_signing_key_reach_both_emulators(self) -> None:
        build = self.workflow.split("  acceptance-apk:", 1)[1].split("  release-acceptance:", 1)[0]
        acceptance = self.workflow.split("  release-acceptance:", 1)[1].split("  skip-audit:", 1)[0]
        self.assertEqual(1, self.workflow.count("./gradlew :app:assembleReleaseAcceptance"))
        self.assertIn('echo "ANDROID_USER_HOME=$android_user_home" >> "$GITHUB_ENV"', build)
        self.assertLess(build.index('mkdir -p "$android_user_home"'),
                        build.index("run: ./gradlew :app:assembleReleaseAcceptance"))
        for path in ("build/acceptance-signing/", "app/build/outputs/apk/releaseAcceptance/"):
            self.assertIn(f"            {path}\n", build)
        self.assertIn("name: release-acceptance-build\n", build)
        self.assertIn("name: release-acceptance-build\n", acceptance)
        key = 'cp build/acceptance-signing/debug.keystore "$ANDROID_USER_HOME/"'
        self.assertLess(acceptance.index("- *acceptance-signing"), acceptance.index(key))
        self.assertLess(acceptance.index(key), acceptance.index("id: acceptance\n"))
        self.assertNotIn("./gradlew", acceptance)

    def test_gradle_daemons_are_stopped_between_apk_build_and_emulator_boot(self) -> None:
        connected = self.workflow.split("  connected-tests:", 1)[1].split("  acceptance-apk:", 1)[0]
        build = connected.index("run: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :core-data-android:assembleDebugAndroidTest "
                                ":media-kit:assembleDebugAndroidTest")
        stop = connected.index("run: ./gradlew --stop")
        self.assertLess(build, stop)
        self.assertLess(stop, connected.index("uses: reactivecircus/android-emulator-runner@"))

    def test_a_whole_requested_run_records_its_pass_and_a_scheduled_one_does_not(self) -> None:
        record = self.workflow.split("  record:", 1)[1].split("\n  probe:", 1)[0]
        self.assertIn("    if: inputs.record || github.event_name == 'workflow_dispatch'\n", record)
        # A probe skips these, and a job whose needs were skipped is skipped too.
        self.assertIn("needs: [connected-tests, release-acceptance, skip-audit]", record)

    def test_release_runs_only_the_results_that_are_missing(self) -> None:
        release = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        verify = release.split("  verify:", 1)[1].split("\n  device-validation:", 1)[0]
        device = release.split("  device-validation:", 1)[1].split("\n  build-release:", 1)[0]
        self.assertIn("uses: ./.github/workflows/verify.yml", verify)
        self.assertIn("check: ${{ needs.gate.outputs.verified != 'true' }}", verify)
        self.assertIn("release: ${{ needs.gate.outputs.release != 'true' }}", verify)
        self.assertIn("uses: ./.github/workflows/device-validation.yml", device)
        self.assertIn("if: ${{ needs.gate.outputs.device != 'true' }}", device)

    def test_only_main_skips_recorded_runs_and_only_for_the_same_inputs(self) -> None:
        github = REPOSITORY_ROOT / ".github" / "workflows"
        main = (github / "main.yml").read_text(encoding="utf-8")
        release = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        verify = (github / "verify.yml").read_text(encoding="utf-8")
        for flag in ("skip-recorded-release: true", "skip-recorded: true"):
            self.assertIn(flag, main)
            self.assertNotIn(flag, release)
        self.assertIn('[[ "$SKIP_RECORDED_RELEASE" == true ]] && python3 scripts/release_gate.py has --same-key release', verify)
        self.assertIn("python3 scripts/release_gate.py has --same-key device", self.workflow)
        for job in ("connected-tests:", "acceptance-apk:"):
            header = self.workflow.split(f"\n  {job}\n", 1)[1].split("runs-on:", 1)[0]
            self.assertIn("needs: recorded\n", header)
            self.assertIn("needs.recorded.outputs.device != 'true'", header)

    def test_device_lane_never_blocks_ordinary_changes(self) -> None:
        trigger = self.workflow.split("on:", 1)[1].split("permissions:", 1)[0]
        self.assertNotIn("pull_request:", trigger)
        self.assertNotIn("push:", trigger)

    def test_unpublished_signed_apk_is_discarded(self) -> None:
        release = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        discard = release.split("  discard-release-apk:", 1)[1]
        self.assertIn("needs: [build-release, publish]", discard)
        self.assertIn("needs.publish.result != 'success'", discard)
        self.assertIn("actions/artifacts/${id}", discard)

    def test_tag_is_created_only_after_every_lane_passes_on_main(self) -> None:
        release = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        publish = release.split("\n  publish:", 1)[1].split("\n  # A signed APK", 1)[0]
        self.assertIn("needs: [gate, verify, device-validation, build-release]", publish)
        self.assertIn("github.ref == 'refs/heads/main'", publish)
        self.assertIn("needs.device-validation.result == 'success'", publish)
        self.assertIn("needs.build-release.result == 'success'", publish)
        self.assertIn("target_commitish: ${{ github.sha }}", publish)
        self.assertEqual(1, release.count("softprops/action-gh-release"))
        self.assertNotIn("push:", release.split("permissions:", 1)[0])


if __name__ == "__main__":
    unittest.main()

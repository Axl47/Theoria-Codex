# 0286. The emulator lane reports what it skipped

Status: Accepted

## Context

A device test that ends itself with a JUnit assumption is reported as skipped, neither passed nor failed, so its Device Validation job stays green. Opt-in benchmarks and live-provider tests skip on every run because the lane never passes their arguments. Nothing counted these skips, so a check that had stopped running everywhere looked the same as one that passed (#695).

On the Android 17 emulator image the emulator's own H.264 decoder, `c2.goldfish.h264.decoder`, fails every decode: SELinux denies its vendor service the app's input buffers (#654). A decoder guard turned each failure into a skip, 19 playback tests in all on that level (9 and 10 in the two parts of run 49087191507), and because the journeys' guard caught whatever they threw once a decoder error had been recorded, it also hid failures that had nothing to do with decoding. Android's own software decoder works on the same image.

Which device a check ran on was prose in `AGENTS.md`, one paragraph per machine, and it went stale twice (#327). The shared selector accepted whatever single device was connected, so a lone phone qualified, while a phone beside the emulator blocked the run even when `ANDROID_SERIAL` named the emulator.

A normal launch of the debug or acceptance app contacts every built-in source, and agent emulators share the owner's public address, so each launch spent the owner's provider rate limits (#526).

A journey that timed out printed its accessibility tree, but one that failed any other way left one line, and a wait for a value said only that it had not arrived (#362). JUnit runs `@After` methods before any rule hears of a failure, so a fixture closed in `@After` has no screen left to capture.

## Decision

- Every connected-tests job runs `scripts/device_test_skips.py summarize` after its tests, whether they passed or not. It reads the job's JUnit results, takes each skip's reason from the assumption the test runner logged in the job's `ci-emulator/debug/logcat.txt` (after a retry, that is the attempt whose results Gradle kept), writes a table of skips to the job summary, and saves `skips-api-<level>-part-<k>.json` beside the job's other emulator evidence, so the report ships in the job's artifact. Any skip that is not intended fails the job with an error annotation and the test's name in the log.
- A skip is intended on every level only when its test class is in `INTENDED_SKIPS` with a reason: opt-in benchmarks, live-provider tests and the two-phase transfer-recovery test, which need arguments or host orchestration the lane does not give them. A known gap on one emulator image goes in `API_SKIPS` under that level, as a class or a single test, and its reason cites the issue that tracks it (`#<number>`).
- The `skip-audit` job reads every job's report and fails when a test outside `INTENDED_SKIPS` was skipped on every API level in the connected-tests matrix, when a level has no report with a test in it, or when an intended skip lacks its reason or a one-level skip its issue. The record job needs it, so a release requires it.
- The Android 17 connected-tests emulator starts with `-feature -HardwareDecoder`, the emulator's switch for offering its host decoders to the image, so Media3 picks Android's software decoders there for players, clip export and scrub preview alike. The option sits in the `&connected-emulator` anchor as a matrix expression, so the retry on a fresh emulator gets it too. No app or test code chooses a decoder, and production decoder selection is unchanged; a test-only selector would have needed a production hook in the players and the exporter. `verify_ci_emulator.sh` saves the emulator's `getprop` beside its other evidence, whose hwcodec properties show whether the host decoders were offered.
- Android 16 keeps its host decoder, so one level still exercises hardware-style decoding, as phones do, with its four-slot limit. Release acceptance keeps the default emulator on both levels.
- Device checks run on one emulator, never on a phone. `emulator_target` picks the only connected device whose `ro.kernel.qemu` is 1, or the one `ANDROID_SERIAL` names, and refuses it unless its API level lies between `androidMinSdk` and `androidCompileSdk` in the version catalog. Other devices are asked for that one property and otherwise left alone, so a phone may stay connected. A refusal exits 2 and lists what was connected. `scripts/device_target.sh` prints the serial for hand-run commands, and with `--prepare` only after the emulator's error dialogs are closed; `verify_debug_device.sh`, `verify_release_acceptance_device.sh`, `repeat_device_test.sh` and the CI wrapper call the same function.
- Each emulator step, first attempt and retry, has its own timeout, shorter than the job's, because `reactivecircus/android-emulator-runner` has hung for 40 minutes after killing its emulator (#924), which cancelled a job whose tests had all passed. The job's result for a failed or timed-out step is the verdict `verify_ci_emulator.sh` wrote: 0 passes with a warning annotation, anything else, or none after the retry, fails. The wrapper bounds its own lane inside that step timeout, so a hung test run is recorded as a failure instead of being retried as a lost emulator.
- Preparing an emulator cuts its app processes off from everything but the device itself, with an `iptables` chain over the app uid range that leaves loopback open. `set_emulator_provider_access` sets it from `device_target.sh --prepare` and the scripts that launch the app, so it covers every build, WebView and extension without code in the app, and Android still reports the network as online, so nothing behaves as offline. A debug property records it, cleared with the rules by a reboot. `THEORIA_LIVE_PROVIDERS=1` lifts it, and CI, whose address is not the owner's, is left alone. A global proxy was rejected because loopback requests went through it too, and Android's per-package firewall because the app then reads itself as offline and metered.
- No device test names a decoder to excuse itself. Each playback test that used the guard asserts, at the same point, that its player has no error, so a decode failure fails with the player's error and the decoder named in logcat.
- A failed journey leaves `journey-diagnostics/<Class>.<method>/` in its job's artifact: `screenshot.png`, `semantics.txt` (every window's unmerged tree), `requests.txt`, `playback-errors.txt`, and one file for each text the journey registered with `evidence(name) { … }`. `JourneyFailureEvidence` is the innermost rule of `AppJourneyFixture`, so the capture finds the app still running. The fixture's teardown sits just inside the Compose rule: when that rule finishes, it runs its leftover frames on the test thread, measuring every Compose window still open while the main thread may be measuring the same one, which threw "performMeasureAndLayout called during measure layout" after a rotation (#1205). Closing the activity first leaves those frames nothing to measure. A capture that fails is logged, or written in place of its text, and never replaces the journey's own failure.
- Only `AppJourneyFixture` applies that rule, because its screens show fixture media only. A test that starts the real `MainActivity` never takes a failure screenshot.
- Device tests name what they wait for, with `waitFor` or `waitForValue` from `DeviceWaits.kt`; a bare `waitUntil` fails `scripts/check_architecture.py`. A timed-out `waitForValue` reports the value it expected and the last one it saw. Every wait logs its name and how long it took under `DeviceWaits`, so a run's logcat shows how close each wait came to its limit.
- A journey that rebuilds its activity in landscape turns the screen with `UiAutomation.setRotation`, and waits for the turn, before the first step that needs landscape. `setRotation` returns before the window manager obeys it, and System UI answers a turn to portrait while the rotation is locked by locking portrait. Locking landscape only as the rebuild starts, when the app drops its own orientation request, let the two cross: the screen stayed in portrait and the reader journey timed out in two of twelve Android 16 runs.
- Each API level's tests run in three parts, because a hosted runner can be about 40% slower than the median one: the lane that ran out of its 30 minutes on 2026-12-24 (run 51669026264) took 1,642 s for tests that usually take 1,175 s, with none of them stuck. With the waits below removed, two parts would still need about 1,770 s of the 1,800 s on such a runner; three need about 1,330 s.
- `scripts/device_test_shards.py` splits the classes between the parts by recorded time. AndroidJUnitRunner's own sharding goes by a hash of each test's name, which left parts of 1,034, 974 and 767 s in one run. Each part gets the other parts' classes as `notClass`, so a class the script does not find runs on every part instead of none, and one without a recorded time counts as `DEFAULT_SECONDS`. `record` rewrites `scripts/device_test_seconds.json` from downloaded reports.
- The CI wrapper sets `DEVICE_TEST_APKS_BUILT`, so `verify_debug_device.sh` skips its task-graph dry run and its build, which the job ran before the emulator booted, and only verifies the APKs. Local runs keep both.
- Release acceptance builds its APK in one job, and both API levels install that file. The debug key that signed it, made for that run, travels in the same artifact, because `verify_device_apk.py` compares the two.
- A requested run of the whole lane on a branch records its pass. The key covers the code, the workflows and the scripts, so it says what the same run on `main` would. A probe and the weekly run record nothing.
- A journey closes without waits the test libraries add for a screen that is gone. After the activity closes, `AppJourneyFixture` settles with `Espresso.onIdle()`, because Compose's `waitForIdle()` first waits two seconds for a Compose screen to appear. A journey that needs the app stopped presses Home, because `ActivityScenario` waits 45 seconds when it closes an activity it has already moved to `CREATED`.

## Consequences

A part's time grows with every journey added. When the slowest part of ordinary runs passes about 20 minutes, look for new fixed waits first, then record the class times again, then add a part.

Each job's summary shows what it did not run, and a skip nobody listed fails its job, so a check cannot silently stop on one level either. Device tests run only after merge, so a new opt-in test class must join `INTENDED_SKIPS` in the same pull request, or the lane on `main` fails on it. The audit's `--api` levels repeat the connected-tests matrix; a host test keeps them equal. If a later Android 17 image decodes on the host again or drops the feature, its playback tests fail rather than skip; the option can go once the image's host decoder works, and listing the failing tests in `API_SKIPS` with their issue is the only way to excuse them meanwhile.

The supported API window moves with the version catalog, so the selector needs no edit when the app drops or adds an Android version. A check that needs a phone, such as a performance measurement, has its own script and its own guard, `require_physical_device`.

A subclass's `@After` methods still run before the capture, so a journey that closes its own server there is captured after the server has gone.

## Applies to

- `scripts/device_test_shards.py`: `split`, `excluded`, `DEFAULT_SECONDS`, `recorded_seconds`
- `scripts/device_test_skips.py`: `INTENDED_SKIPS`, `API_SKIPS`, `is_intended`, `table_problems`, `summarize`, `audit`, `skip_reasons`
- `.github/workflows/device-validation.yml`: `skip-audit`, `device_test_skips`, `HardwareDecoder`, `verdict`, `acceptance-apk`, `record`
- `scripts/verify_ci_emulator.sh`: `getprop`, `emulator_target`
- `scripts/device_validation_common.sh`: `emulator_target`, `require_physical_device`, `set_emulator_provider_access`, `restart_adbd`
- `scripts/device_target.sh`: `emulator_target`, `prepare_emulator_dialogs`
- `scripts/verify_updater_acceptance.py`: `emulator_step`
- `scripts/verify_transfer_recovery_device.py`, `scripts/verify_vision_acceptance_device.sh`: `set_emulator_provider_access`
- `scripts/verify_debug_device.sh`: `emulator_target`, `DEVICE_TEST_APKS_BUILT`
- `scripts/verify_release_acceptance_device.sh`: `emulator_target`
- `scripts/repeat_device_test.sh`: `emulator_target`
- `app/src/androidTest/java/com/theoriacodex/app/DeviceWaits.kt`: `waitFor`, `waitForValue`, `semanticsTree`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/SeriesReaderJourneyTest.kt`: `withTheScreenTurnedToLandscape`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/JourneyFailureEvidence.kt`: `JourneyFailureEvidence`, `journeyDiagnosticsDirectory`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/AppJourneyFixture.kt`: `teardown`, `failureEvidence`
- `scripts/check_architecture.py`: `device_tests_name_their_waits`

## Guarded by

- `scripts/tests/test_device_test_shards.py`: `test_every_class_runs_on_exactly_one_part_adr_0286`
- `scripts/tests/test_device_test_skips.py`: `test_a_test_skipped_on_every_api_level_fails_the_audit_adr_0286`, `test_a_test_that_ran_on_one_api_level_passes_the_audit_adr_0286`, `test_a_missing_api_report_fails_the_audit_adr_0286`, `test_an_intended_skip_needs_a_reason_adr_0286`, `test_a_skip_scoped_to_one_api_level_is_intended_only_there_and_cites_its_issue_adr_0286`, `test_every_intended_skip_names_a_device_test_class_adr_0286`, `test_a_skipped_test_is_listed_with_its_reason_and_api_level_adr_0286`, `test_an_unlisted_skip_fails_its_own_job_adr_0286`
- `scripts/tests/test_device_validation_workflow.py`: `test_skips_are_reported_per_job_and_audited_before_recording_adr_0286`, `test_only_the_android_17_connected_emulator_decodes_video_in_software_adr_0286`, `test_a_hung_emulator_step_is_bounded_and_its_written_verdict_decides_adr_0286`, `test_each_lane_times_out_inside_its_emulator_step_adr_0286`
- `scripts/tests/test_device_target.py`: `test_the_single_emulator_is_printed_even_with_a_phone_connected_adr_0286`, `test_two_emulators_need_android_serial_adr_0286`, `test_a_phone_named_by_android_serial_is_refused_adr_0286`, `test_an_api_level_outside_the_support_window_is_refused_adr_0286`, `test_no_emulator_says_what_was_connected_adr_0286`, `test_prepare_prints_no_serial_while_an_error_dialog_stays_open_adr_0286`, `test_prepare_cuts_apps_off_from_providers_and_leaves_adbd_as_it_found_it_adr_0286`, `test_live_providers_are_an_explicit_choice_adr_0286`, `test_prepare_prints_no_serial_when_adb_cannot_become_root_adr_0286`, `test_an_adbd_restart_that_fails_once_is_tried_again_adr_0286`
- `scripts/tests/test_debug_journey_diagnostics.py`: `test_physical_device_is_refused_before_any_build_or_device_change_adr_0286`
- `scripts/tests/test_repeat_device_test.py`: `test_a_physical_device_is_refused_adr_0286`
- `scripts/tests/test_ci_emulator_environment.py`: `test_physical_device_is_refused_even_in_ci_adr_0286`, `test_a_hung_lane_fails_with_a_verdict_so_it_is_not_retried_adr_0286`
- `scripts/tests/test_release_acceptance_preflight.py`: `test_a_physical_device_is_refused_before_installing_adr_0286`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/JourneyEvidenceDeviceTest.kt`: `aFailedJourneyLeavesItsScreenRequestsAndPlaybackErrorsBehind_adr_0286`, `aValueWaitThatTimesOutReportsTheLastValueItSaw_adr_0286`
- `scripts/tests/test_check_architecture.py`: `test_a_bare_wait_in_a_device_test_is_reported_adr_0286`
- Left to prose: the order of the fixture's rules, which only a journey that really fails exercises.
- Left to prose: that the Android 17 image honours `-feature -HardwareDecoder` and decodes the fixtures in software shows only on that emulator, in the connected-tests jobs' skip reports and logcat.

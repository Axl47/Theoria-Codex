# 0286. The emulator lane reports what it skipped

Status: Accepted

## Context

A device test that ends itself with a JUnit assumption is reported as skipped, neither passed nor failed, so its Device Validation job stays green. Opt-in benchmarks and live-provider tests skip on every run because the lane never passes their arguments. Nothing counted these skips, so a check that had stopped running everywhere looked the same as one that passed (#695).

On the Android 17 emulator image the emulator's own H.264 decoder, `c2.goldfish.h264.decoder`, fails every decode: SELinux denies its vendor service the app's input buffers (#654). A decoder guard turned each failure into a skip, 19 playback tests in all on that level (9 and 10 in the two parts of run 49087191507), and because the journeys' guard caught whatever they threw once a decoder error had been recorded, it also hid failures that had nothing to do with decoding. Android's own software decoder works on the same image.

## Decision

- Every connected-tests job runs `scripts/device_test_skips.py summarize` after its tests, whether they passed or not. It reads the job's JUnit results, takes each skip's reason from the assumption the test runner logged in the job's `ci-emulator/debug/logcat.txt` (after a retry, that is the attempt whose results Gradle kept), writes a table of skips to the job summary, and saves `skips-api-<level>-part-<k>.json` beside the job's other emulator evidence, so the report ships in the job's artifact. Any skip that is not intended fails the job with an error annotation and the test's name in the log.
- A skip is intended on every level only when its test class is in `INTENDED_SKIPS` with a reason: opt-in benchmarks, live-provider tests and the two-phase transfer-recovery test, which need arguments or host orchestration the lane does not give them. A known gap on one emulator image goes in `API_SKIPS` under that level, as a class or a single test, and its reason cites the issue that tracks it (`#<number>`).
- The `skip-audit` job reads every job's report and fails when a test outside `INTENDED_SKIPS` was skipped on every API level in the connected-tests matrix, when a level has no report with a test in it, or when an intended skip lacks its reason or a one-level skip its issue. The record job needs it, so a release requires it.
- The Android 17 connected-tests emulator starts with `-feature -HardwareDecoder`, the emulator's switch for offering its host decoders to the image, so Media3 picks Android's software decoders there for players, clip export and scrub preview alike. The option sits in the `&connected-emulator` anchor as a matrix expression, so the retry on a fresh emulator gets it too. No app or test code chooses a decoder, and production decoder selection is unchanged; a test-only selector would have needed a production hook in the players and the exporter. `verify_ci_emulator.sh` saves the emulator's `getprop` beside its other evidence, whose hwcodec properties show whether the host decoders were offered.
- Android 16 keeps its host decoder, so one level still exercises hardware-style decoding, as phones do, with its four-slot limit. Release acceptance keeps the default emulator on both levels.
- No device test names a decoder to excuse itself. Each playback test that used the guard asserts, at the same point, that its player has no error, so a decode failure fails with the player's error and the decoder named in logcat.

## Consequences

Each job's summary shows what it did not run, and a skip nobody listed fails its job, so a check cannot silently stop on one level either. Device tests run only after merge, so a new opt-in test class must join `INTENDED_SKIPS` in the same pull request, or the lane on `main` fails on it. The audit's `--api` levels repeat the connected-tests matrix; a host test keeps them equal. If a later Android 17 image decodes on the host again or drops the feature, its playback tests fail rather than skip; the option can go once the image's host decoder works, and listing the failing tests in `API_SKIPS` with their issue is the only way to excuse them meanwhile.

## Applies to

- `scripts/device_test_skips.py`: `INTENDED_SKIPS`, `API_SKIPS`, `is_intended`, `table_problems`, `summarize`, `audit`, `skip_reasons`
- `.github/workflows/device-validation.yml`: `skip-audit`, `device_test_skips`, `HardwareDecoder`
- `scripts/verify_ci_emulator.sh`: `getprop`

## Guarded by

- `scripts/tests/test_device_test_skips.py`: `test_a_test_skipped_on_every_api_level_fails_the_audit_adr_0286`, `test_a_test_that_ran_on_one_api_level_passes_the_audit_adr_0286`, `test_a_missing_api_report_fails_the_audit_adr_0286`, `test_an_intended_skip_needs_a_reason_adr_0286`, `test_a_skip_scoped_to_one_api_level_is_intended_only_there_and_cites_its_issue_adr_0286`, `test_every_intended_skip_names_a_device_test_class_adr_0286`, `test_a_skipped_test_is_listed_with_its_reason_and_api_level_adr_0286`, `test_an_unlisted_skip_fails_its_own_job_adr_0286`
- `scripts/tests/test_device_validation_workflow.py`: `test_skips_are_reported_per_job_and_audited_before_recording_adr_0286`, `test_only_the_android_17_connected_emulator_decodes_video_in_software_adr_0286`
- Left to prose: that the Android 17 image honours `-feature -HardwareDecoder` and decodes the fixtures in software shows only on that emulator, in the connected-tests jobs' skip reports and logcat.

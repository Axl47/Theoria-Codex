# 0286. The emulator lane reports what it skipped

Status: Accepted

## Context

A device test that ends itself with a JUnit assumption is reported as skipped, neither passed nor failed, so its Device Validation job stays green. On the Android 17 emulator the decoder guard (ADR 0109) skips every playback test, and opt-in benchmarks and live-provider tests skip on every run because the lane never passes their arguments. Nothing counted these skips, so a check that had stopped running everywhere looked the same as one that passed (#695).

## Decision

- Every connected-tests job runs `scripts/device_test_skips.py summarize` after its tests, whether they passed or not. It reads the job's JUnit results, takes each skip's reason from the assumption the test runner logged in the job's `ci-emulator/debug/logcat.txt` (after a retry, that is the attempt whose results Gradle kept), writes a table of skips to the job summary, and raises one warning when any skip is not intended. It saves `skips-api-<level>-part-<k>.json` beside the job's other emulator evidence, so the report ships in the job's artifact.
- The `skip-audit` job reads every job's report and fails when a test was skipped on every API level in the connected-tests matrix, or when a level has no report with a test in it. The record job needs it, so a release requires it.
- A skip is intended only when its test class is in `INTENDED_SKIPS` with a reason: opt-in benchmarks, live-provider tests and the two-phase transfer-recovery test, which need arguments or host orchestration the lane does not give them. A test skipped on one level and run on another is listed and warned about, but does not fail the run: it is a known gap on one emulator image, not a lost check.

## Consequences

Each job's summary shows what it did not run, and a test that runs nowhere fails the lane. Device tests run only after merge, so a new opt-in test class must join `INTENDED_SKIPS` in the same pull request, or the lane on `main` fails on it. The audit's `--api` levels repeat the connected-tests matrix; a host test keeps them equal.

## Applies to

- `scripts/device_test_skips.py`: `INTENDED_SKIPS`, `summarize`, `audit`, `skip_reasons`
- `.github/workflows/device-validation.yml`: `skip-audit`, `device_test_skips`

## Guarded by

- `scripts/tests/test_device_test_skips.py`: `test_a_test_skipped_on_every_api_level_fails_the_audit_adr_0286`, `test_a_test_that_ran_on_one_api_level_passes_the_audit_adr_0286`, `test_a_missing_api_report_fails_the_audit_adr_0286`, `test_an_intended_skip_needs_a_reason_adr_0286`, `test_every_intended_skip_names_a_device_test_class_adr_0286`, `test_a_skipped_test_is_listed_and_warned_with_its_api_level_adr_0286`
- `scripts/tests/test_device_validation_workflow.py`: `test_skips_are_reported_per_job_and_audited_before_recording_adr_0286`

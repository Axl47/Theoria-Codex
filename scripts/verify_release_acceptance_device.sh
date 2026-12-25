#!/usr/bin/env bash

set -euo pipefail

readonly package_name="com.theoriacodex.acceptance"
readonly activity_name="com.theoriacodex.app.MainActivity"
readonly apk_path="${1:-app/build/outputs/apk/releaseAcceptance/app-releaseAcceptance.apk}"
readonly script_directory="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
readonly data_activity="com.theoriacodex.app.acceptance.ReleaseDataAcceptanceActivity"
readonly checks_activity="com.theoriacodex.app.acceptance.ChecksAcceptanceActivity"
readonly checks_job=3101
readonly acceptance_token="$(python3 -c 'import secrets; print(secrets.token_hex(12))')"

source "$script_directory/device_validation_common.sh"

adb_run() {
  "${ADB:-adb}" -s "$serial" "$@"
}

# A force-stop's PACKAGE_RESTARTED broadcast cancels the package's jobs and notifications whenever it is delivered,
# which on a freshly booted emulator can be seconds later, after the next launch has scheduled them.
wait_for_broadcasts() {
  adb_run shell am wait-for-broadcast-barrier --flush-broadcast-loopers --flush-application-threads > /dev/null
}

wait_for_process() {
  local pid=""
  local attempt
  for attempt in {1..15}; do
    pid="$(adb_run shell pidof "$package_name" 2>/dev/null | tr -d '\r')"
    if [[ -n "$pid" ]]; then
      printf '%s\n' "$pid"
      return 0
    fi
    sleep 1
  done
  return 1
}

assert_clean_launch() {
  local label="$1"
  shift
  local output
  output="$(adb_run shell am start -W "$@")"
  printf '%s\n' "$output"
  if ! grep -q "Status: ok" <<<"$output"; then
    printf 'Release acceptance %s launch did not report Status: ok.\n' "$label" >&2
    return 1
  fi

  local pid
  if ! pid="$(wait_for_process)"; then
    printf 'Release acceptance process exited after the %s launch.\n' "$label" >&2
    return 1
  fi
  printf 'Release acceptance %s process is alive as PID %s.\n' "$label" "$pid"
}

await_phase_result() {
  local phase="$1" pid output attempt
  pid="$(wait_for_process)"
  for attempt in {1..40}; do
    output="$(adb_run logcat -d --pid="$pid" -s 'TheoriaReleaseData:I' '*:S')"
    if grep -Fq "FAIL:$acceptance_token:$phase:" <<<"$output"; then
      printf '%s\n' "$output" >&2
      return 1
    fi
    if grep -E "PASS:$acceptance_token:$phase[[:space:]]*$" <<<"$output"; then
      return 0
    fi
    sleep 1
  done
  printf 'Release acceptance phase %s did not report its matching completion token.\n' "$phase" >&2
  return 1
}

assert_minified_data_phase() {
  local phase="$1"
  adb_run shell am force-stop "$package_name"
  assert_clean_launch "data $phase" -n "$package_name/$data_activity" \
    --es token "$acceptance_token" --es phase "$phase"
  await_phase_result "$phase"
}

# Never force-stops, which would cancel the scheduled job. Without clearing the task, Android would bring the
# previous phase's activity to the front instead of starting this one.
run_checks_phase() {
  local phase="$1"
  assert_clean_launch "checks $phase" --activity-clear-task -n "$package_name/$checks_activity" \
    --es token "$acceptance_token" --es phase "$phase"
  await_phase_result "$phase"
}

wait_for_idle_checks_job() {
  local state="" attempt
  for attempt in {1..60}; do
    state="$(adb_run shell cmd jobscheduler get-job-state "$package_name" "$checks_job" | tr -d '\r')" || true
    case "$state" in
      '' | unknown* | *pending* | *active*) sleep 1 ;;
      *) return 0 ;;
    esac
  done
  printf 'Background check job %s did not become idle: %s\n' "$checks_job" "${state:-no state}" >&2
  return 1
}

# Android may start the job by itself once it is scheduled, and ignores a forced run of a job that is already
# running, so both the earlier run and the forced one are waited out.
assert_checks_phase() {
  local phase="$1" prepare="${2:-}" pid
  if [[ -n "$prepare" ]]; then run_checks_phase "$prepare"; fi
  pid="$(wait_for_process)"
  wait_for_idle_checks_job
  adb_run shell cmd jobscheduler run -f "$package_name" "$checks_job"
  wait_for_idle_checks_job
  if [[ "$(wait_for_process)" != "$pid" ]]; then
    printf 'The release acceptance process restarted during the %s job run.\n' "$phase" >&2
    return 1
  fi
  run_checks_phase "$phase"
}

# Revoking the grant kills the app, so it comes last.
finish_checks() {
  local status=0
  trap - EXIT
  run_checks_phase clean || status=1
  adb_run shell pm revoke "$package_name" android.permission.POST_NOTIFICATIONS || status=1
  return "$status"
}

if [[ ! -f "$apk_path" ]]; then
  printf 'Release acceptance APK does not exist: %s\n' "$apk_path" >&2
  exit 1
fi

python3 "$script_directory/verify_device_apk.py" "$apk_path"

serial="$(emulator_target)"
readonly serial
set_emulator_provider_access "$serial"
adb_run install -r "$apk_path"

package_dump="$(adb_run shell dumpsys package "$package_name")"
if grep -Eq '(flags|pkgFlags)=\[[^]]*DEBUGGABLE' <<<"$package_dump"; then
  printf 'Release acceptance APK is unexpectedly debuggable.\n' >&2
  exit 1
fi
if ! grep -q "versionName=.*-acceptance" <<<"$package_dump"; then
  printf 'Installed package is not the release-acceptance variant.\n' >&2
  exit 1
fi

# Read before the first launch and any idle job: only the install itself can have compiled it (ADR 0357).
dexopt_state="$(adb_run shell dumpsys package dexopt | grep -A3 -F "[$package_name]" || true)"
if ! grep -Eq '\[status=speed-profile\] \[reason=install(-dm)?\]' <<<"$dexopt_state"; then
  printf 'Android did not compile the install profile while installing:\n%s\n' "$dexopt_state" >&2
  exit 1
fi
printf 'Compiled at install:\n%s\n' "$dexopt_state"

adb_run shell am force-stop "$package_name"
assert_clean_launch "cold start" -n "$package_name/$activity_name"

adb_run shell am force-stop "$package_name"
assert_clean_launch \
  "Pixiv callback" \
  -a android.intent.action.VIEW \
  -c android.intent.category.BROWSABLE \
  -d theoriacodex://pixiv-auth/callback \
  -n "$package_name/$activity_name"

readonly launch_pid="$(wait_for_process)"
crash_log="$(adb_run logcat -b crash -d --pid="$launch_pid")"
if grep -Eq "FATAL EXCEPTION|Process: $package_name" <<<"$crash_log"; then
  printf '%s\n' "$crash_log" >&2
  printf 'Release acceptance APK produced a crash-buffer entry.\n' >&2
  exit 1
fi

assert_minified_data_phase write
assert_minified_data_phase read

trap 'finish_checks || true' EXIT
adb_run shell am force-stop "$package_name"
wait_for_broadcasts
adb_run shell pm grant "$package_name" android.permission.POST_NOTIFICATIONS
run_checks_phase seed
assert_checks_phase open
assert_checks_phase locked lock
assert_checks_phase skipped ignore
finish_checks

printf 'Minified release acceptance passed startup, callback, persisted data across process restart, and background check notifications.\n'

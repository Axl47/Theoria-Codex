#!/usr/bin/env bash
# Repeats one device test class on an emulator and counts the passes, to measure a flaky test:
#   scripts/repeat_device_test.sh <app|data|media|viewer> <package.Class[#method]> <count>
# It never stops early. Each iteration's report, and the journey diagnostics after a failure, stay in
# build/reports/device-probe/<run>/<iteration>/. Exits 1 if any iteration did not pass.
set -euo pipefail
readonly repo="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "$repo/scripts/device_validation_common.sh"
cd "$repo"
readonly owner="${1:-}" test_class="${2:-}" count="${3:-}"
if [[ $# -ne 3 || ! "$owner" =~ ^(app|data|media|viewer)$ || ! "$count" =~ ^[1-9][0-9]*$ ||
      ! "$test_class" =~ ^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+(#[A-Za-z0-9_]+)?$ ]]; then
  echo 'Usage: scripts/repeat_device_test.sh <app|data|media|viewer> <package.Class[#method]> <count>' >&2
  exit 2
fi
serial="$(selected_device)"
readonly serial
readonly device=("${ADB:-adb}" -s "$serial")
if [[ "$("${device[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
  echo "$serial is not an emulator; device tests never run on a phone." >&2
  exit 2
fi
readonly evidence="build/reports/device-probe/$(date -u +%Y%m%dT%H%M%S)-$$"
mkdir -p "$evidence"

assemblies=()
while read -r _ task _; do assemblies+=("$task"); done < <(owner_apks "$owner")
./gradlew "${assemblies[@]}" --console=plain > "$evidence/build.log" 2>&1 || { tail -n 40 "$evidence/build.log" >&2; exit 1; }
verify_owner_apks "$owner"
while read -r package _ apk; do
  "${device[@]}" install -r -t "$apk" < /dev/null
  test_package="$package"
done < <(owner_apks "$owner")
if [[ "${EMULATOR_DIALOGS_PREPARED:-}" != 1 ]]; then
  prepare_emulator_dialogs "$serial" "$evidence/closed-error-dialogs.txt"
fi

# `am instrument` exits 0 whatever happened, so its raw report decides: the run finished, at least one test
# passed, and none failed or was skipped, since a skipped test proves nothing.
iteration_passed() {
  grep -q '^INSTRUMENTATION_CODE: -1' "$1" && grep -q '^INSTRUMENTATION_STATUS_CODE: 0' "$1" &&
    ! grep -q '^INSTRUMENTATION_STATUS_CODE: -' "$1"
}

passed=0
for (( iteration = 1; iteration <= count; iteration++ )); do
  result="$evidence/$iteration"
  mkdir "$result"
  "${device[@]}" shell am instrument -w -r -e class "$test_class" \
    "$test_package/androidx.test.runner.AndroidJUnitRunner" > "$result/instrumentation.txt" 2>&1 || true
  if iteration_passed "$result/instrumentation.txt"; then
    passed=$((passed + 1))
    echo "iteration $iteration passed"
    continue
  fi
  echo "iteration $iteration failed; see $result"
  if [[ "$owner" == app ]]; then pull_journey_diagnostics "$serial" "$result"; fi
done
echo "passed $passed of $count"
(( passed == count ))

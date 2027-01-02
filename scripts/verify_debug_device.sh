#!/usr/bin/env bash
# Build and verify the exact APKs before serializing the selected instrumentation owners.
set -euo pipefail
readonly repo="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "$repo/scripts/device_validation_common.sh"
cd "$repo"
readonly owner="${1:-all}"
if [[ $# -gt 1 || ! "$owner" =~ ^(app|data|media|viewer|all)$ ]]; then
  echo 'Usage: scripts/verify_debug_device.sh [app|data|media|viewer|all]' >&2
  exit 2
fi
if [[ "$owner" == all && -n "${DEVICE_TEST_CLASS:-}" ]]; then
  echo 'A class filter requires selecting its app, data, media or viewer owner.' >&2
  exit 2
fi
# DEVICE_TEST_SHARD=k/n runs the k-th of n disjoint slices of every selected owner, so separate
# devices can split one run. scripts/device_test_shards.py balances the slices by how long each class takes.
shard="${DEVICE_TEST_SHARD:-}"
if [[ -n "$shard" ]]; then
  if [[ ! "$shard" =~ ^([1-9][0-9]*)/([1-9][0-9]*)$ ]] || (( BASH_REMATCH[1] > BASH_REMATCH[2] )); then
    echo 'DEVICE_TEST_SHARD must be k/n with 1 <= k <= n.' >&2
    exit 2
  fi
  excluded_classes="$(python3 scripts/device_test_shards.py exclude "$shard")"
  readonly excluded_classes
fi
serial="$(emulator_target)"
readonly serial
export ANDROID_SERIAL="$serial"
readonly evidence="build/reports/device-preflight/$(date -u +%Y%m%dT%H%M%S)-$$"
mkdir -p "$evidence"
connected=()
assemblies=()
test_options=()
if [[ -n "${DEVICE_TEST_CLASS:-}" ]]; then
  test_options+=("-Pandroid.testInstrumentationRunnerArguments.class=$DEVICE_TEST_CLASS")
fi
if [[ -n "${excluded_classes:-}" ]]; then
  test_options+=("-Pandroid.testInstrumentationRunnerArguments.notClass=$excluded_classes")
fi
if [[ "$owner" == app || "$owner" == all ]]; then
  connected+=(":app:connectedDebugAndroidTest")
  assemblies+=(":app:assembleDebug" ":app:assembleDebugAndroidTest")
fi
if [[ "$owner" == data || "$owner" == all ]]; then
  connected+=(":core-data-android:connectedDebugAndroidTest")
  assemblies+=(":core-data-android:assembleDebugAndroidTest")
fi
if [[ "$owner" == media || "$owner" == all ]]; then
  connected+=(":media-kit:connectedDebugAndroidTest")
  assemblies+=(":media-kit:assembleDebugAndroidTest")
fi
if [[ "$owner" == viewer || "$owner" == all ]]; then
  connected+=(":feature-viewer:connectedDebugAndroidTest")
  assemblies+=(":feature-viewer:assembleDebugAndroidTest")
fi
# The CI wrapper sets DEVICE_TEST_APKS_BUILT: its job built these APKs before the emulator booted, so repeating the
# task graph and the build would only keep the emulator waiting. Their identity is verified either way.
if [[ "${DEVICE_TEST_APKS_BUILT:-}" != 1 ]]; then
  ./gradlew "${connected[@]}" "${test_options[@]}" --dry-run --no-parallel --console=plain > "$evidence/task-graph.txt" 2>&1
  ./gradlew "${assemblies[@]}" --console=plain > "$evidence/build.log" 2>&1
fi
for name in app data media viewer; do
  if [[ "$owner" == "$name" || "$owner" == all ]]; then verify_owner_apks "$name"; fi
done
# The build can outlive the emulator; ANDROID_SERIAL now names it, so this only accepts the same one.
emulator_target > /dev/null
# The CI wrapper already did this through bounded adb calls before its readiness verdict.
if [[ "${EMULATOR_DIALOGS_PREPARED:-}" != 1 ]]; then
  prepare_emulator_dialogs "$serial" "$evidence/closed-error-dialogs.txt"
fi
set_emulator_provider_access "$serial"
test_status=0
./gradlew "${connected[@]}" "${test_options[@]}" --continue --no-parallel --console=plain || test_status=$?
if [[ "$owner" == app || "$owner" == all ]]; then
  # Read-only collection also runs after test failures; never hide the instrumentation exit status.
  pull_journey_diagnostics "$serial" "$evidence"
fi
exit "$test_status"

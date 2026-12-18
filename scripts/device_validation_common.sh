#!/usr/bin/env bash
# Device selection and test-APK preflight shared by isolated test and benchmark lanes.

# The emulator device checks run on: the only one connected, or the one ANDROID_SERIAL names, on an Android version
# the app supports. Any other device, such as a phone, may stay connected and is only asked whether it is an
# emulator (ADR 0286).
emulator_target() {
  local adb="${ADB:-adb}" versions inventory candidate state target="" emulators=0 found="" sdk oldest latest
  versions="$(dirname -- "${BASH_SOURCE[0]}")/../gradle/libs.versions.toml"
  inventory="$("$adb" devices)" || return
  while read -r candidate state _; do
    [[ -n "$candidate" ]] || continue
    if [[ "$state" == device ]]; then
      state='not an emulator'
      if [[ "$("$adb" -s "$candidate" shell getprop ro.kernel.qemu < /dev/null | tr -d '\r')" == 1 ]]; then
        state=emulator
        if [[ "${ANDROID_SERIAL:-$candidate}" == "$candidate" ]]; then target="$candidate"; emulators=$((emulators + 1)); fi
      fi
    fi
    found+="${found:+, }$candidate ($state)"
  done < <(tail -n +2 <<< "$inventory")
  if (( emulators != 1 )); then
    echo "Device checks need one connected emulator, or ANDROID_SERIAL${ANDROID_SERIAL:+ ($ANDROID_SERIAL)} naming one; found ${found:-nothing}." >&2
    return 2
  fi
  sdk="$("$adb" -s "$target" shell getprop ro.build.version.sdk < /dev/null | tr -d '\r')"
  oldest="$(sed -n 's/^androidMinSdk = "\([0-9]*\)".*/\1/p' "$versions")"
  latest="$(sed -n 's/^androidCompileSdk = "\([0-9]*\)".*/\1/p' "$versions")"
  if [[ ! "$sdk $oldest $latest" =~ ^[0-9]+\ [0-9]+\ [0-9]+$ ]] || (( sdk < oldest || sdk > latest )); then
    echo "$target runs API '$sdk'; device checks need API $oldest to $latest, the versions the app supports." >&2
    return 2
  fi
  printf '%s\n' "$target"
}

# For lanes that send every adb command with -s: only the named device must be connected and
# authorized, so a shared emulator may stay connected beside a phone.
require_connected_device() {
  if [[ "$("${ADB:-adb}" -s "$1" get-state 2>/dev/null | tr -d '\r')" != device ]]; then
    echo "Device $1 is not connected and authorized." >&2
    return 2
  fi
}

require_physical_device() {
  local qemu
  qemu="$("${ADB:-adb}" -s "$1" shell getprop ro.kernel.qemu | tr -d '\r')"
  if [[ "$qemu" == 1 || "$1" == emulator-* ]]; then
    echo 'Physical performance evidence cannot come from an emulator.' >&2
    return 2
  fi
}

# Closes "Application Not Responding" and "Application Error" dialogs already on screen, appending each to
# $1, and fails if one stays open. Closing one force-stops the frozen process, which Android restarts, but a
# hung System UI keeps its dialog until it recovers or the emulator restarts. The remaining arguments are the adb command to run, such as a bounded wrapper.
error_dialogs_closed() {
  local log="$1" windows
  shift
  windows="$("$@" shell dumpsys window windows)" || return 1
  grep -qE 'Application (Not Responding|Error):' <<< "$windows" || return 0
  printf '%s\n' "$windows" | grep -E 'Application (Not Responding|Error):' >> "$log"
  "$@" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null || return 1
  windows="$("$@" shell dumpsys window windows)" || return 1
  ! grep -qE 'Application (Not Responding|Error):' <<< "$windows"
}

# Emulators only: cold boots can freeze System UI long enough for an "isn't responding" dialog that holds
# input focus and swallows system Back. Hides new error dialogs and closes open ones before device tests.
# App crashes still fail their tests. A physical phone is left untouched.
prepare_emulator_dialogs() {
  local target="$1" log="$2"
  local adb_command=("${ADB:-adb}" -s "$target")
  [[ "$("${adb_command[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || return 0
  "${adb_command[@]}" shell settings put global hide_error_dialogs 1 || return 1
  error_dialogs_closed "$log" "${adb_command[@]}" || {
    echo "An error dialog stayed open on $target after closing it; restart the emulator." >&2
    return 2
  }
}

# Restarts adbd with `adb root` or `adb unroot` until it runs as the wanted uid. Right after a boot the restart can
# fail, and wait-for-device can answer from the adbd that is about to go.
restart_adbd() {
  local adb=("${ADB:-adb}" -s "$1") attempt
  for attempt in 1 2 3 4 5 6 7 8 9 10; do
    "${adb[@]}" "$2" > /dev/null 2>&1 || true
    "${adb[@]}" wait-for-device
    [[ "$("${adb[@]}" shell id -u 2> /dev/null | tr -d '\r')" == "$3" ]] && return 0
    sleep 1
  done
  return 1
}

# Emulators only: app processes reach nothing but the device itself, so no launch sends a live provider request.
# Loopback, which adb reverse uses, stays open, and Android still reports the network as online. iptables needs adbd
# as root, which restarts it and drops adb reverses, so call this before setting any up. A property that a reboot
# clears, along with the rules, records the block. THEORIA_LIVE_PROVIDERS=1 lifts it. CI runners are left alone.
set_emulator_provider_access() {
  local adb=("${ADB:-adb}" -s "$1") wanted=blocked qemu current user rules status=0
  [[ -z "${CI:-}" ]] || return 0
  qemu="$("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" || return 2
  [[ "$qemu" == 1 ]] || return 0
  [[ "${THEORIA_LIVE_PROVIDERS:-}" == 1 ]] && wanted=live
  current="$("${adb[@]}" shell getprop debug.theoria.providers | tr -d '\r')"
  [[ "${current:-live}" == "$wanted" ]] && return 0
  rules='set -e
    setprop debug.theoria.providers changing
    for tables in iptables ip6tables; do
      $tables -w -N theoria_offline 2>/dev/null || $tables -w -F theoria_offline
      if [ '"$wanted"' = blocked ]; then
        app="! -o lo -m owner --uid-owner 10000-99999"
        $tables -w -A theoria_offline $app -p tcp -j REJECT --reject-with tcp-reset
        $tables -w -A theoria_offline $app -j REJECT
        $tables -w -C OUTPUT -j theoria_offline 2>/dev/null || $tables -w -I OUTPUT -j theoria_offline
      fi
    done
    setprop debug.theoria.providers '"$wanted"
  user="$("${adb[@]}" shell id -u | tr -d '\r')"
  restart_adbd "$1" root 0 && "${adb[@]}" shell "$rules" || status=2
  [[ "$user" == 0 ]] || restart_adbd "$1" unroot 2000 || status=2
  if (( status )); then
    echo "Could not set provider access on $1, which needs an emulator image that allows adb root." >&2
  else
    echo "providers=$wanted" >&2
  fi
  return "$status"
}

# The APKs one instrumentation owner installs, as "<application ID> <Gradle task> <path>" lines in install
# order; the last is the test APK. Each owner is a module with its own device tests.
owner_apks() {
  local apks="build/outputs/apk"
  case "$1" in
    app)
      echo "com.theoriacodex.debug :app:assembleDebug app/$apks/debug/app-debug.apk"
      echo "com.theoriacodex.debug.test :app:assembleDebugAndroidTest app/$apks/androidTest/debug/app-debug-androidTest.apk" ;;
    data)
      echo "com.theoriacodex.data.android.test :core-data-android:assembleDebugAndroidTest core-data-android/$apks/androidTest/debug/core-data-android-debug-androidTest.apk" ;;
    media)
      echo "com.theoriacodex.mediakit.test :media-kit:assembleDebugAndroidTest media-kit/$apks/androidTest/debug/media-kit-debug-androidTest.apk" ;;
    viewer)
      echo "com.theoriacodex.feature.viewer.test :feature-viewer:assembleDebugAndroidTest feature-viewer/$apks/androidTest/debug/feature-viewer-debug-androidTest.apk" ;;
  esac
}

# Proves every APK of the owner is an isolated, debug-signed package. Run from the repository root, before installing.
verify_owner_apks() {
  local package apk
  while read -r package _ apk; do
    python3 scripts/verify_device_apk.py "$apk" --package "$package" < /dev/null || return
  done < <(owner_apks "$1")
}

# Copies what failed journeys saved on the device into $2. Never fails, so it cannot hide a test result.
pull_journey_diagnostics() {
  "${ADB:-adb}" -s "$1" pull /sdcard/Android/data/com.theoriacodex.debug/files/journey-diagnostics \
    "$2/" > "$2/journey-diagnostics-pull.log" 2>&1 || true
}

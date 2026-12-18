#!/usr/bin/env bash
# Prints the serial of the one emulator device checks run on, and its API level on stderr, or exits 2 saying what is
# connected. A phone may stay connected; with several emulators, name one in ANDROID_SERIAL. --prepare also hides and
# closes error dialogs, which a hand-run `am instrument` needs, and cuts apps off from live providers until the
# emulator reboots (THEORIA_LIVE_PROVIDERS=1 reconnects them):
#   serial="$(scripts/device_target.sh --prepare)"
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/device_validation_common.sh"
if [[ $# -gt 1 || "${1:---prepare}" != --prepare ]]; then
  echo 'Usage: scripts/device_target.sh [--prepare]' >&2
  exit 2
fi
serial="$(emulator_target)"
if [[ "${1:-}" == --prepare ]]; then
  prepare_emulator_dialogs "$serial" /dev/stderr
  set_emulator_provider_access "$serial"
fi
echo "sdk=$("${ADB:-adb}" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" >&2
printf '%s\n' "$serial"

#!/usr/bin/env bash
set -Eeuo pipefail
source "$(dirname "$0")/_common.sh"
command -v adb >/dev/null 2>&1 || die "adb is required"
target_serial="${ADB_SERIAL:-}"
mapfile -t devices < <(adb devices | awk 'NR>1 && $2 == "device" {print $1}')
if [[ -n "$target_serial" ]]; then
  found=0
  for d in "${devices[@]}"; do
    [[ "$d" == "$target_serial" ]] && found=1
  done
  (( found == 1 )) || die "ADB_SERIAL='$target_serial' is not an authorized connected device"
else
  (( ${#devices[@]} == 1 )) || die "exactly one authorized Android device is required (found ${#devices[@]})"
  target_serial="${devices[0]}"
fi
"$ROOT_DIR/scripts/generate-debug-apk.sh"
apk="$(find "$ANDROID_DIR" -type f -path '*/build/outputs/apk/debug/*.apk' -print -quit)"
[[ -n "$apk" ]] || die "debug APK was not generated"
adb -s "$target_serial" install -r "$apk"

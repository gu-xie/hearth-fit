#!/usr/bin/env bash
# Run after installing the debug APK on the RC gate's single synthetic emulator.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:?Pass a screenshot directory}
mkdir -p "$out"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || {
  echo "Sleep QA requires an emulator" >&2
  exit 1
}
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
log=$(mktemp)
trap 'rm -f "$log"' EXIT
adb shell am instrument -w -e class app.hearthfit.android.SleepReportDeviceTest \
  app.hearthfit.android.test/androidx.test.runner.AndroidJUnitRunner | tee "$log"
grep -Eq '^OK \([1-9][0-9]* tests\)' "$log"
for name in dark light large-text vitals average trends; do
  adb exec-out run-as app.hearthfit.android cat "cache/sleep-$name.png" > "$out/$name.png"
  python3 - "$out/$name.png" <<'PY'
import pathlib, sys
if not pathlib.Path(sys.argv[1]).read_bytes().startswith(b'\x89PNG\r\n\x1a\n'):
    raise SystemExit("Missing Android Sleep screenshot")
PY
done

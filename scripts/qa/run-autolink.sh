#!/usr/bin/env bash
# Run on one already booted, dedicated synthetic device. run-rc owns its lifetime.
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${1:-}" in
  ios)
    simulator="${HEARTH_QA_SIMULATOR:-iPhone 18 Pro}"
    [[ "$simulator" == 'iPhone 18 Pro' || "$simulator" == 'iPhone Duo' ]] || exit 2
    ;;
  android)
    serial="$(adb get-serialno)"
    [[ "$serial" =~ ^emulator-[0-9]+$ ]] || exit 1
    (cd android && ./gradlew --daemon --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process \
      -Phearth.stagingGate=true -Phearth.accountControlPlaneUrl=https://staging-app.hearthfit.app \
      :app:assembleDebug :app:assembleDebugAndroidTest)
    ;;
  *) echo "Usage: $0 ios|android"; exit 2 ;;
esac
cargo build --manifest-path vault/Cargo.toml -j 2 -p pulsebridge-vault --example staging_vault
tmp="$(mktemp -d)"
pkg=app.hearthfit.android.staginggate
remove_test_packages() {
  adb -s "$serial" uninstall "$pkg.test" >/dev/null 2>&1 || true
  adb -s "$serial" uninstall "$pkg" >/dev/null 2>&1 || true
}
cleanup() {
  if [[ -n "${serial:-}" ]]; then
    remove_test_packages
    adb -s "$serial" reverse --remove tcp:8766 || true
  fi
  kill -TERM "$broker" 2>/dev/null || true
  wait "$broker" || { cat "$tmp/fixture"; rm -rf "$tmp"; exit 1; }
  cat "$tmp/fixture"
  rm -rf "$tmp"
}
python3 -u scripts/qa/staging-autolink.py >"$tmp/fixture" 2>&1 &
broker=$!
trap cleanup EXIT
for _ in {1..60}; do
  if grep -q 'Ready for phone' "$tmp/fixture"; then break; fi
  kill -0 "$broker"
  sleep 1
done
grep -q 'Ready for phone' "$tmp/fixture"
if [[ "$1" == ios ]]; then
  suite=HearthFitUITests/AccountSignInUITests
  ios_test() {
    TEST_RUNNER_HEARTH_STAGING_AUTOLINK=1 xcodebuild -project HearthFit.xcodeproj -scheme HearthFit \
      -destination "platform=iOS Simulator,name=$simulator" -parallel-testing-enabled NO \
      -jobs 2 "$@" test | tee "$tmp/result"
    grep -Eq "Executed [1-9][0-9]* tests?, with 0 failures" "$tmp/result"
    ! grep -E 'testStaging.*skipped' "$tmp/result" || exit 1
  }
  ios_test "-only-testing:$suite/testStagingOfflineBeforeVault"
  ios_test "-only-testing:$suite/testStagingAutoLinkAndPreviouslyPairedSync" \
    "-only-testing:$suite/testStagingReturningOfflineAfterVault"
else
  adb -s "$serial" reverse tcp:8766 tcp:8766
  for order in B A C E; do
    echo "Android order $order"
    remove_test_packages
    adb -s "$serial" install android/app/build/outputs/apk/debug/app-debug.apk
    adb -s "$serial" install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s "$serial" shell am instrument -w -e class app.hearthfit.android.account.AccountAutoLinkStagingTest \
      -e hearthStaging true -e hearthCase "$order" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$tmp/result"
    grep -Fq 'OK (1 test)' "$tmp/result"
  done
fi
grep -q 'D: hub after vault' "$tmp/fixture" || { echo 'D requires a staging-allowlisted synthetic identity'; exit 1; }

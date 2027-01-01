#!/bin/bash
# Run both real Duo window sizes even on simulators without XCTest hinge support.
set -euo pipefail
cd "$(dirname "$0")/../.."

driver="${1:?Pass the executable path of the device driver bound to the booted iPhone Duo}"
destination="platform=iOS Simulator,name=iPhone Duo"
build=(xcodebuild -jobs 4 -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug
       -destination "$destination" -parallel-testing-enabled NO)
if [[ -n "${DERIVED_DATA_PATH:-}" ]]; then
    build+=(-derivedDataPath "$DERIVED_DATA_PATH")
fi
tests=(
    -only-testing:HearthFitUITests/SleepReportUITests
    -only-testing:HearthFitUITests/AccountSignInUITests
    -only-testing:HearthFitUITests/TodayDayRailUITests/testLaunchHasNoModalOnFirstRunAndReturningDayRail
    -only-testing:HearthFitUITests/WeekRingsUITests
)

"${build[@]}" build-for-testing
result=0
# CoreDevice may not list the Duo panels. In a fresh driver session, pass
# the resolved device set so agent-device can query the guest directly.
pose() {
    if [[ -n "${HEARTH_DUO_DEVICE_SET:-}" ]]; then
        "$driver" fold "$1" --ios-simulator-device-set "$HEARTH_DUO_DEVICE_SET"
    else
        "$driver" fold "$1"
    fi
}
if [[ -n "${HEARTH_DUO_DEVICE_SET:-}" ]]; then
    "$driver" open com.apple.Preferences --no-snapshot --ios-simulator-device-set "$HEARTH_DUO_DEVICE_SET"
fi
pose closed
TEST_RUNNER_HEARTH_EXPECT_LAYOUT=compact "${build[@]}" "${tests[@]}" test-without-building || result=1
pose open
TEST_RUNNER_HEARTH_EXPECT_LAYOUT=wide "${build[@]}" "${tests[@]}" \
    -only-testing:HearthFitUITests/DuoHealthV5UITests/testDuoTodayDefaultsToDayRailSplitWithoutDebugFlagsAndHidesPostWorkoutCTA \
    test-without-building || result=1
exit "$result"

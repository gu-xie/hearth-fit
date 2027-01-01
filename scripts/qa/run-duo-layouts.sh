#!/bin/bash
# Run both real Duo window sizes even on simulators without XCTest hinge support.
set -euo pipefail
cd "$(dirname "$0")/../.."

driver="${1:?Pass the executable path of the device driver bound to the booted iPhone Duo}"
destination="platform=iOS Simulator,name=iPhone Duo"
build=(xcodebuild -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug
       -destination "$destination" -parallel-testing-enabled NO)
if [[ -n "${DERIVED_DATA_PATH:-}" ]]; then
    build+=(-derivedDataPath "$DERIVED_DATA_PATH")
fi
tests=(
    -only-testing:HearthFitUITests/AccountSignInUITests
    -only-testing:HearthFitUITests/TodayDayRailUITests/testLaunchHasNoModalOnFirstRunAndReturningDayRail
    -only-testing:HearthFitUITests/WeekRingsUITests
)

"${build[@]}" build-for-testing
result=0
"$driver" fold closed
TEST_RUNNER_HEARTH_EXPECT_LAYOUT=compact "${build[@]}" "${tests[@]}" test-without-building || result=1
"$driver" fold open
TEST_RUNNER_HEARTH_EXPECT_LAYOUT=wide "${build[@]}" "${tests[@]}" \
    -only-testing:HearthFitUITests/DuoHealthV5UITests/testDuoTodayDefaultsToDayRailSplitWithoutDebugFlagsAndHidesPostWorkoutCTA \
    test-without-building || result=1
exit "$result"

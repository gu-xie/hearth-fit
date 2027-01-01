#!/bin/bash
# Native portion of the Sleep release gate. The caller owns boot and shutdown.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${HEARTH_SLEEP_EVIDENCE:-"$HOME/knowledge/hearth-fit-qa/130-sleep-ios/$(git rev-parse --short HEAD)"}
case "${1:-}" in
    phone) model="iPhone 18 Pro" ;;
    duo) model="iPhone Duo"
         driver=${2:?Pass the executable bound to the booted Duo}
         [[ -x "$driver" ]] || { echo "Duo driver is not executable" >&2; exit 2; } ;;
    *) echo "Usage: $0 phone | duo /path/to/bound-driver" >&2; exit 2 ;;
esac

# Never let xcodebuild select another runtime, boot another copy or use a physical phone.
udid=$(python3 - "$model" <<'PY'
import json, subprocess, sys
try:
    raw = subprocess.check_output(["xcrun", "simctl", "list", "devices", "booted", "-j"], timeout=10)
except subprocess.TimeoutExpired:
    sys.exit("CoreSimulator did not answer within 10 seconds")
booted = [d for devices in json.loads(raw)["devices"].values() for d in devices if d["state"] == "Booted"]
if len(booted) != 1 or booted[0]["name"] != sys.argv[1]:
    sys.exit("Boot only " + sys.argv[1] + " before running this gate")
print(booted[0]["udid"])
PY
)
build=(xcodebuild -jobs 4 -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug
       -destination "platform=iOS Simulator,id=$udid" -parallel-testing-enabled NO
       COMPILER_INDEX_STORE_ENABLE=NO DEBUG_INFORMATION_FORMAT=dwarf)
if [[ -n "${DERIVED_DATA_PATH:-}" ]]; then build+=(-derivedDataPath "$DERIVED_DATA_PATH"); fi
mkdir -p "$out"
"${build[@]}" build-for-testing

pose() {
    if [[ -n "${HEARTH_DUO_DEVICE_SET:-}" ]]; then
        "$driver" fold "$1" --ios-simulator-device-set "$HEARTH_DUO_DEVICE_SET" </dev/null
    else
        "$driver" fold "$1" </dev/null
    fi
}

# XCTest emits these activities after selecting a past night, a new cursor and the average.
# Ignore duplicate log lines. A missing activity or an unchanged window must fail the run.
follow_hinge() {
    local next=closed line
    while IFS= read -r line; do
        printf '%s\n' "$line"
        if [[ "$line" == *"Sleep hinge ready $next"* && "$next" != complete ]]; then
            pose "$next"
            if [[ "$next" == closed ]]; then next=open; else next=complete; fi
        fi
    done
    [[ "$next" == complete ]] || { echo "Missing live hinge activity" >&2; return 1; }
}

run_suite() {
    local bundle="$out/$1.xcresult"
    NSUnbufferedIO=YES TEST_RUNNER_HEARTH_EXPECT_LAYOUT="$2" TEST_RUNNER_HEARTH_SLEEP_FOLD="$3" \
        "${build[@]}" -only-testing:HearthFitUITests/SleepReportUITests \
        -resultBundlePath "$bundle" test-without-building
}
export_images() {
    xcrun xcresulttool export attachments --path "$out/$1.xcresult" --output-path "$out/$1"
}

if [[ "$1" == phone ]]; then
    run_suite phone compact 0
    export_images phone
else
    pose closed
    run_suite duo-folded compact 0
    export_images duo-folded
    pose open
    run_suite duo-unfolded wide 1 | follow_hinge
    export_images duo-unfolded
fi
echo "Review the active-panel PNGs in $out and complete the VoiceOver pass in scripts/qa/sleep-ios-native.md."

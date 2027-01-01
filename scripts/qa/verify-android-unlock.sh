#!/usr/bin/env bash
# Run on a dedicated, unlocked API 29+ emulator with no PIN, account or real data.
# ANDROID_SERIAL=emulator-5554 scripts/qa/verify-android-unlock.sh
set -euo pipefail
cd "$(dirname "$0")/../../android"
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to a disposable emulator}"
[[ "$ANDROID_SERIAL" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 29 ]]
[[ "$(adb shell dumpsys power)" == *mWakefulness=Awake* ]]
package=app.hearthfit.android
if [[ "${SKIP_BUILD:-0}" != 1 ]]; then
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
fi
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
out=${QA_OUTPUT:-"$PWD/app/build/reports/unlock"}
mkdir -p "$out"
tmp=$(mktemp -d)
stop_monitors() {
    for child in "${monitor:-}" "${logs:-}"; do
        if [[ -n "$child" ]]; then
            kill "$child" 2>/dev/null || true
            wait "$child" 2>/dev/null || true
        fi
    done
    monitor=
    logs=
}
cleanup() {
    stop_monitors
    if [[ -n "${runner:-}" ]] && kill -0 "$runner" 2>/dev/null; then
        adb shell am force-stop "$package" >/dev/null 2>&1 || true
    fi
    rm -rf "$tmp"
}
trap cleanup EXIT
wait_for_marker() {
    for ((attempt=0; attempt<250; attempt++)); do
        if adb logcat -T "$start" -d -v raw -s UnlockGate:I | grep -Fx "$1" >/dev/null; then return; fi
        kill -0 "$runner" 2>/dev/null || break
        sleep 0.1
    done
    echo "Gate stopped waiting for $1. Check the instrumentation and StrictMode failure locally." >&2
    exit 1
}

run_phase() {
    local phase=$1 cycles=$2 soak=$3 start
    start=$(adb shell date '+%s.%3N' | tr -d '\r')
    adb logcat -b main -b events -b system -T "$start" -v tag -s UnlockGate:I am_anr:I \
        am_kill:I lmkd:I lowmemorykiller:I arthfit.android:I app.hearthfit.android:I > "$tmp/events" &
    logs=$!
    adb shell am instrument -w -e unlockGate yes -e soak "$soak" -e class "$package.UnlockBackfillTest" \
        "$package.test/androidx.test.runner.AndroidJUnitRunner" > "$tmp/result" &
    runner=$!
    (
        while kill -0 "$runner" 2>/dev/null; do
            adb shell dumpsys meminfo "$package" | awk -v t="$(date +%s)" '
                /Java Heap:/ {j=$3}
                /Native Heap:/ {n=$3}
                /TOTAL PSS:/ {print t, $3, j, n, $6}'
            sleep 15
        done
    ) > "$out/$phase-memory-kb.txt" &
    monitor=$!
    for ((cycle=0; cycle<cycles; cycle++)); do
        wait_for_marker "lock $cycle"
        sleep 1 # Keep POWER events outside the double-tap camera shortcut.
        adb shell input keyevent 26
        wait_for_marker "wake $cycle"
        sleep 0.5
        adb shell input keyevent 26
        adb shell wm dismiss-keyguard
    done
    wait "$runner"
    runner=
    stop_monitors
    # ART truncates long process names on some system images. Keep only collection diagnostics.
    grep -E ' GC freed .*paused .*total ' "$tmp/events" > "$out/$phase-gc.txt" || true
    # Only ANRs and LMK events qualify. The runner force-stops its target at start/end.
    grep -E '^[A-Z]/(am_anr|am_kill|lmkd|lowmemorykiller) *:' "$tmp/events" |
        grep -E 'app\.hearthfit\.android|system_server|com\.android\.systemui' |
        grep -vE '/am_kill *: .*stop .*due to ((start|finished) inst|installPackageLI)' > "$tmp/failures" || true
    sed -nE 's@^I/UnlockGate *: (sample ms=|cycles=)@\1@p' "$tmp/events" > "$out/$phase-samples.txt"
    wc -l < "$tmp/failures" > "$out/$phase-anr-or-kill-count.txt"
    grep -E "^cycles=$cycles records=1000000 resumeMs=[0-9]+ frameMs=[0-9]+$" "$out/$phase-samples.txt"
    grep -Fq 'OK (1 test)' "$tmp/result"
    if [[ -s "$tmp/failures" ]]; then
        echo "ANR or process kill during gate" >&2
        exit 1
    fi
    awk -v soak="$soak" '
        NR==1 || $2>peak {peak=$2}
        NR==1 || $2<low {low=$2}
        {samples[NR]=$2}
        END {
            print "PSS KiB range", low, peak
            if (NR<2 || peak>204800) exit 1
            if (soak=="yes") {
                if (NR<50) exit 1
                for(i=1;i<=8;i++) growth+=samples[NR+1-i]-samples[i+2]
                print "PSS change KiB", growth/8
                if (growth/8>16384) exit 1
            }
        }' "$out/$phase-memory-kb.txt"
}

case "${1:-both}" in
    lock) run_phase lock 10 no ;;
    soak) run_phase soak 0 yes ;;
    both) run_phase lock 10 no; run_phase soak 0 yes ;;
    *) exit 2 ;;
esac

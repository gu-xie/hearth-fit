#!/usr/bin/env bash
# Hearth Fit Release-Candidate QA Gate (issue-agnostic, repeatable single-command runner).
#
# Safety invariants:
#   1. NEVER opens, reads, or modifies ~/Library/Application Support/PulseBridgeVault.
#   2. ONLY boots approved iOS simulators: "iPhone 18 Pro" and "iPhone Duo" (never iPhone 17).
#   3. Runs at most one Android emulator and the two allowed iOS simulators, sequentially.
#   4. Shuts down all booted simulators, emulators, test Vault, and Gradle daemon on exit,
#      preserving device state (never erases simulator/emulator data) unless --keep-running is set.
#   5. Defaults account sign-in/linking QA to staging (https://staging-app.hearthfit.app) so
#      a linked production Mac vault is never replaced or revoked.
#   6. Saves reports and synthetic-only recordings OUTSIDE the public repository.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

CANDIDATE=""
REPORT_DIR=""
ACCOUNT_URL="${HEARTH_QA_ACCOUNT_URL:-https://staging-app.hearthfit.app}"
VAULT_DATA_DIR="${HEARTH_QA_VAULT_DATA_DIR:-${HOME}/Library/Caches/HearthFitQA/test-vault}"
VAULT_PORT="${HEARTH_QA_VAULT_PORT:-18787}"
ANDROID_AVD="${HEARTH_QA_ANDROID_AVD:-medium_phone}"
ISSUES_CSV="84,85,86,87,90,91,92,93,96,114,115,116,130,131,137"

RUN_GUARD=1
RUN_CLOUD=1
RUN_SITE=1
RUN_VAULT=1
RUN_IOS=1
RUN_IOS_UI=1
RUN_ANDROID=1
RUN_ANDROID_EMU=1
RUN_WEB=1
KEEP_RUNNING=0
RECORD_VIDEO=1

usage() {
  cat <<'EOF'
Usage: ./scripts/qa/run-rc.sh [options]

Options:
  --candidate <id>        Candidate identifier (default: short git HEAD SHA)
  --report-dir <path>     Output directory outside repo (default: ~/knowledge/hearth-fit-qa/<candidate>)
  --account-url <url>     Staging Account Control Plane URL (default: https://staging-app.hearthfit.app)
  --vault-data-dir <dir>  Isolated test Vault data directory (never ~/Library/Application Support/PulseBridgeVault)
  --vault-port <port>     Local port for test Vault daemon (default: 18787)
  --android-avd <name>    Android Pixel Play API 36 AVD name (default: HearthFit_Pixel_API36)
  --issues <csv>          Comma-separated issue numbers to track in report (default: 84,85,86,87,90,91,92,93)
  --skip-guard            Skip public repo guard & gitleaks
  --skip-cloud            Skip Account Control Plane Worker tests & staging probe
  --skip-site             Skip marketing/legal site tests
  --skip-vault            Skip Rust Vault build, tests, DST, protocol E2E, and test daemon smoke
  --skip-ios              Skip all iOS tests, builds, and simulator checks
  --skip-ios-ui           Run iOS unit tests + Simulator build, skip XCUITest simulator launch
  --skip-android          Skip all Android tests, builds, and emulator checks
  --skip-android-emu      Run Android unit/Robolectric tests + debug APK build, skip emulator boot
  --skip-web              Skip live Web endpoint checks
  --no-record             Disable screen recording capture
  --keep-running          Keep booted devices running on exit (only when waiting for interactive sign-in)
  -h, --help              Show this help text
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --candidate) CANDIDATE="$2"; shift 2 ;;
    --report-dir) REPORT_DIR="$2"; shift 2 ;;
    --account-url) ACCOUNT_URL="$2"; shift 2 ;;
    --vault-data-dir) VAULT_DATA_DIR="$2"; shift 2 ;;
    --vault-port) VAULT_PORT="$2"; shift 2 ;;
    --android-avd) ANDROID_AVD="$2"; shift 2 ;;
    --issues) ISSUES_CSV="$2"; shift 2 ;;
    --skip-guard) RUN_GUARD=0; shift ;;
    --skip-cloud) RUN_CLOUD=0; shift ;;
    --skip-site) RUN_SITE=0; shift ;;
    --skip-vault) RUN_VAULT=0; shift ;;
    --skip-ios) RUN_IOS=0; shift ;;
    --skip-ios-ui) RUN_IOS_UI=0; shift ;;
    --skip-android) RUN_ANDROID=0; shift ;;
    --skip-android-emu) RUN_ANDROID_EMU=0; shift ;;
    --skip-web) RUN_WEB=0; shift ;;
    --no-record) RECORD_VIDEO=0; shift ;;
    --keep-running) KEEP_RUNNING=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
  esac
done

COMMIT_SHA="$(git -C "${REPO_ROOT}" rev-parse HEAD)"
SHORT_SHA="$(git -C "${REPO_ROOT}" rev-parse --short HEAD)"
BRANCH_NAME="$(git -C "${REPO_ROOT}" rev-parse --abbrev-ref HEAD)"
CANDIDATE="${CANDIDATE:-${SHORT_SHA}}"
REPORT_DIR="${REPORT_DIR:-${HOME}/knowledge/hearth-fit-qa/${CANDIDATE}}"
STARTED_AT="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
START_EPOCH="$(date +%s)"

# Safety check 1: never touch production PulseBridgeVault data dir.
python3 "${SCRIPT_DIR}/generate-report.py" check-vault-dir "${VAULT_DATA_DIR}"

# Safety check 2: never write QA report artifacts inside the public git repository.
python3 - "${REPORT_DIR}" "${REPO_ROOT}" <<'PY'
import sys
from pathlib import Path
report = Path(sys.argv[1]).expanduser().resolve()
repo = Path(sys.argv[2]).expanduser().resolve()
try:
    report.relative_to(repo)
    raise SystemExit(f"ERROR: --report-dir ({report}) must be OUTSIDE the repository ({repo}).")
except ValueError:
    pass
PY

mkdir -p "${REPORT_DIR}/logs" "${REPORT_DIR}/recordings" "${REPORT_DIR}/screenshots"
RESULTS_NDJSON="${REPORT_DIR}/logs/gates.ndjson"
RECORDINGS_NDJSON="${REPORT_DIR}/logs/recordings.ndjson"
: > "${RESULTS_NDJSON}"
: > "${RECORDINGS_NDJSON}"

VAULT_PID=""
EMU_PID=""
BOOTED_SIM_UDIDS=()
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-${HOME}/Library/Android/sdk}}"
if [[ -d "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" && -z "${JAVA_HOME:-}" ]]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
fi
export ANDROID_HOME="${ANDROID_SDK}"
export ANDROID_SDK_ROOT="${ANDROID_SDK}"
export PATH="${ANDROID_SDK}/platform-tools:${ANDROID_SDK}/emulator:${JAVA_HOME:+${JAVA_HOME}/bin:}${PATH}"

# shellcheck disable=SC2329
cleanup() {
  local exit_code=$?
  if [[ -n "${VAULT_PID}" ]] && kill -0 "${VAULT_PID}" 2>/dev/null; then
    kill "${VAULT_PID}" 2>/dev/null || true
    wait "${VAULT_PID}" 2>/dev/null || true
  fi
  if [[ "${KEEP_RUNNING}" -eq 0 ]]; then
    if command -v adb >/dev/null 2>&1; then
      while IFS= read -r serial; do
        [[ -n "${serial}" ]] && adb -s "${serial}" emu kill >/dev/null 2>&1 || true
      done < <(adb devices 2>/dev/null | awk '/^emulator-/{print $1}')
    fi
    if [[ -n "${EMU_PID}" ]] && kill -0 "${EMU_PID}" 2>/dev/null; then
      kill "${EMU_PID}" 2>/dev/null || true
    fi
    for udid in "${BOOTED_SIM_UDIDS[@]:-}"; do
      [[ -n "${udid}" ]] && xcrun simctl shutdown "${udid}" >/dev/null 2>&1 || true
    done
    if [[ -x "${REPO_ROOT}/android/gradlew" ]] && [[ -n "${JAVA_HOME:-}" || -x "$(command -v java 2>/dev/null || true)" ]]; then
      (cd "${REPO_ROOT}/android" && ./gradlew --stop >/dev/null 2>&1 || true)
    fi
  fi
  exit "${exit_code}"
}
trap cleanup EXIT

record_gate() {
  local name="$1"
  local status="$2"
  local dur="$3"
  local note="$4"
  python3 - "${RESULTS_NDJSON}" "${name}" "${status}" "${dur}" "${note}" <<'PY'
import json, sys
with open(sys.argv[1], "a", encoding="utf-8") as fh:
    fh.write(json.dumps({
        "name": sys.argv[2],
        "status": sys.argv[3],
        "duration_seconds": int(sys.argv[4]),
        "note": sys.argv[5],
    }) + "\n")
PY
}

record_artifact() {
  local flow="$1"
  local platform="$2"
  local rel_path="$3"
  python3 - "${RECORDINGS_NDJSON}" "${flow}" "${platform}" "${rel_path}" <<'PY'
import json, sys
with open(sys.argv[1], "a", encoding="utf-8") as fh:
    fh.write(json.dumps({
        "flow": sys.argv[2],
        "platform": sys.argv[3],
        "path": sys.argv[4],
    }) + "\n")
PY
}

run_step() {
  local name="$1"
  local log_slug="$2"
  shift 2
  local log_file="${REPORT_DIR}/logs/${log_slug}.log"
  local t0
  t0="$(date +%s)"
  echo "==> [${name}]"
  if "$@" >"${log_file}" 2>&1; then
    local dt=$(( $(date +%s) - t0 ))
    echo "    PASS (${dt}s)"
    record_gate "${name}" "PASS" "${dt}" "Passed (log: logs/${log_slug}.log)"
    return 0
  else
    local dt=$(( $(date +%s) - t0 ))
    echo "    FAIL (${dt}s) — see ${log_file}" >&2
    local tail_msg
    tail_msg="$(tail -n 3 "${log_file}" | tr '\n' ' ' | sed 's/|/\//g' | cut -c1-180)"
    record_gate "${name}" "FAIL" "${dt}" "Failed: ${tail_msg}"
    return 1
  fi
}

OVERALL_FAIL=0

# 1. Public repository guard & gitleaks
if [[ "${RUN_GUARD}" -eq 1 ]]; then
  run_step "Public repo guard" "public-repo-guard" \
    bash -c "cd '${REPO_ROOT}' && python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v && python3 .github/scripts/public-repo-guard.py && if command -v gitleaks >/dev/null 2>&1; then gitleaks dir . --config .gitleaks.toml --redact; fi" \
    || OVERALL_FAIL=1
fi

# 1b. Permanent RC check (PR #94): Health permission read set matches vault/contracts/health-read-set.json
run_step "Health read-set contract parity (vault/contracts/health-read-set.json)" "health-read-set-parity" \
  python3 "${SCRIPT_DIR}/verify-health-read-set.py" --repo-root "${REPO_ROOT}" \
  || OVERALL_FAIL=1

# 2. Account Control Plane Worker tests & staging isolation check
if [[ "${RUN_CLOUD}" -eq 1 ]]; then
  run_step "Account Worker typecheck, Vitest/Miniflare, Wrangler dry-run" "cloud-worker" \
    bash -c "cd '${REPO_ROOT}/cloud' && ([ -d node_modules ] || npm ci) && npm run typecheck && npm test && npm run check:wrangler" \
    || OVERALL_FAIL=1
  run_step "Account control plane isolation & staging probe" "account-isolation" \
    bash "${SCRIPT_DIR}/verify-account-isolation.sh" "${ACCOUNT_URL}" \
    || OVERALL_FAIL=1
fi

# 3. Site tests (/privacy, /terms, assets)
if [[ "${RUN_SITE}" -eq 1 ]]; then
  run_step "Site tests (/privacy, /terms)" "site-tests" \
    bash -c "cd '${REPO_ROOT}/site' && ([ -d node_modules ] || npm ci) && npm test" \
    || OVERALL_FAIL=1
fi

# 4. Mac Test Vault (isolated --data-dir, never touching ~/Library/Application Support/PulseBridgeVault)
if [[ "${RUN_VAULT}" -eq 1 ]]; then
  run_step "Sleep v2 data fixtures, migration and read-only projection (#130)" "sleep-v2-vault" \
    bash "${SCRIPT_DIR}/verify-sleep-v2.sh" vault || OVERALL_FAIL=1
  run_step "Vault Rust clippy, workspace tests, DST (2000 seeds), protocol E2E" "vault-rust" \
    bash -c "cd '${REPO_ROOT}' && cargo clippy --manifest-path vault/Cargo.toml --workspace --all-targets -- -D warnings && cargo test --manifest-path vault/Cargo.toml --workspace && cargo test --manifest-path vault/Cargo.toml -p hearth-dedupe --no-default-features && cargo build --release --manifest-path vault/Cargo.toml -p pulsebridge-vault && cargo run --release --manifest-path vault/Cargo.toml -p hearth-dedupe --example dst -- --seeds 2000 && node vault/scripts/e2e-scenarios-protocol.mjs" \
    || OVERALL_FAIL=1

  run_step "Isolated Mac Test Vault smoke (--data-dir + --demo + staging URL)" "vault-daemon-smoke" \
    bash -c "
      set -euo pipefail
      mkdir -p '${VAULT_DATA_DIR}'
      BIN=\"\$(cd '${REPO_ROOT}/vault' && cargo metadata --no-deps --format-version 1 | python3 -c 'import json,sys; print(json.load(sys.stdin)[\"target_directory\"] + \"/release/pulsebridge-vault\")')\"
      OWNER_TOKEN=\"\$(python3 -c 'import secrets; print(secrets.token_hex(16))')\"
      PULSEBRIDGE_NO_KEYCHAIN=1 PULSEBRIDGE_OWNER_TOKEN=\"\${OWNER_TOKEN}\" \
        \"\${BIN}\" run --port '${VAULT_PORT}' --bind 127.0.0.1 --demo \
        --data-dir '${VAULT_DATA_DIR}' --control-plane-url '${ACCOUNT_URL}' &
      VPID=\$!
      trap 'kill \${VPID} 2>/dev/null || true; wait \${VPID} 2>/dev/null || true' EXIT
      for _ in \$(seq 1 40); do
        if curl -fsS 'http://127.0.0.1:${VAULT_PORT}/api/v1/healthz' >/dev/null 2>&1; then break; fi
        sleep 0.25
      done
      curl -fsS 'http://127.0.0.1:${VAULT_PORT}/api/v1/healthz'
      echo
      curl -fsS -H \"Authorization: Bearer \${OWNER_TOKEN}\" 'http://127.0.0.1:${VAULT_PORT}/api/v1/overview?date=2026-12-30' | head -c 400
      echo
    " || OVERALL_FAIL=1

  if git -C "${REPO_ROOT}" rev-parse --verify --quiet "vault-m5-2^{commit}" >/dev/null 2>&1; then
    run_step "Mac Vault in-place upgrade over vault-m5-2 & schema migration idempotence" "vault-upgrade-m5-2" \
      python3 "${SCRIPT_DIR}/verify-mac-vault-upgrade.py" \
        --repo-root "${REPO_ROOT}" \
        --old-ref "vault-m5-2" \
        --data-dir "${VAULT_DATA_DIR}-upgrade-m5-2" \
        --candidate "${CANDIDATE}" \
        --json-out "${REPORT_DIR}/logs/vault-upgrade-m5-2.json" \
        --md-out "${REPORT_DIR}/vault-upgrade.md" \
      || OVERALL_FAIL=1
  else
    record_gate "Mac Vault in-place upgrade over vault-m5-2 & schema migration idempotence" "BLOCKED" "0" "Git tag vault-m5-2 not fetched locally (run git fetch --tags)"
    OVERALL_FAIL=1
  fi

  if git -C "${REPO_ROOT}" rev-parse --verify --quiet "vault-m5-3^{commit}" >/dev/null 2>&1; then
    run_step "Upgraded Mac refuses manual pairing after Google handoff (#137)" "pairing-handoff" \
      bash -c "cd '${REPO_ROOT}/cloud' && ([ -d node_modules ] || npm ci) && python3 '${SCRIPT_DIR}/verify-pairing-handoff.py'" \
      || OVERALL_FAIL=1
  else
    record_gate "Upgraded Mac refuses manual pairing after Google handoff (#137)" "BLOCKED" "0" "Git tag vault-m5-3 not fetched locally (run git fetch --tags)"
    OVERALL_FAIL=1
  fi
fi

# 5. iOS: SwiftPM + PulseBridgeKit + Simulator build + ONLY iPhone 18 Pro & iPhone Duo
resolve_ios_sim_udid() {
  local sim_name="$1"
  python3 "${SCRIPT_DIR}/generate-report.py" check-ios-sim "${sim_name}"
  xcrun simctl list devices available -j | python3 -c '
import json, sys
target = sys.argv[1]
data = json.load(sys.stdin)
for runtime, devs in data.get("devices", {}).items():
    for d in devs:
        if d.get("isAvailable") and d.get("name") == target:
            print(d["udid"])
            sys.exit(0)
sys.exit(1)
' "${sim_name}"
}

if [[ "${RUN_IOS}" -eq 1 ]]; then
  run_step "Workout detail bundle recovery-hours scan (#115)" "workout-detail-bundle-scan" \
    python3 "${SCRIPT_DIR}/verify-workout-detail.py" --platform "CardioReport.bundle" --bundle-snapshots "${REPO_ROOT}/Tests/CardioReport/snapshots.json" --json-out "${REPORT_DIR}/logs/workout-detail-bundle.json" \
    || OVERALL_FAIL=1

  run_step "iOS SwiftPM & PulseBridgeKit tests" "ios-swift-tests" \
    bash -c "cd '${REPO_ROOT}' && swift test && swift test --package-path vault/bridges/ios/PulseBridgeKit" \
    || OVERALL_FAIL=1

  run_step "iOS Simulator Debug build (unsigned)" "ios-sim-build" \
    bash -c "cd '${REPO_ROOT}' && xcodebuild -jobs 2 -parallel-testing-enabled NO -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY='' build" \
    || OVERALL_FAIL=1

  if [[ "${RUN_IOS_UI}" -eq 1 ]]; then
    for SIM_NAME in "iPhone 18 Pro" "iPhone Duo"; do
      SLUG="$(echo "${SIM_NAME}" | tr '[:upper:] ' '[:lower:]-')"
      if SIM_UDID="$(resolve_ios_sim_udid "${SIM_NAME}")"; then
        BOOTED_SIM_UDIDS+=("${SIM_UDID}")
        xcrun simctl boot "${SIM_UDID}" >/dev/null 2>&1 || true
        xcrun simctl bootstatus "${SIM_UDID}" -b >/dev/null 2>&1 || true
        REC_PID=""
        REC_PATH="${REPORT_DIR}/recordings/ios-${SLUG}.mp4"
        if [[ "${RECORD_VIDEO}" -eq 1 ]]; then
          if [[ "${SIM_NAME}" == "iPhone Duo" ]]; then
            xcrun simctl io "${SIM_UDID}" recordVideo --display=internal --codec=h264 --force "${REC_PATH}" >/dev/null 2>&1 &
          else
            xcrun simctl io "${SIM_UDID}" recordVideo --codec=h264 --force "${REC_PATH}" >/dev/null 2>&1 &
          fi
          REC_PID=$!
          sleep 1
        fi
        UI_TESTS="-only-testing:HearthFitUITests/AccountSignInUITests -only-testing:HearthFitUITests/TodayDayRailUITests -only-testing:HearthFitUITests/WeekRingsUITests -only-testing:HearthFitUITests/CardioWorkoutDetailUITests"
        if [[ "${SIM_NAME}" == "iPhone Duo" ]]; then
          UI_TESTS="-only-testing:HearthFitUITests/AccountSignInUITests -only-testing:HearthFitUITests/DuoHealthV5UITests -only-testing:HearthFitUITests/WeekRingsUITests -only-testing:HearthFitUITests/CardioWorkoutDetailUITests"
        fi
        UI_TESTS+=" -only-testing:HearthFitUITests/SleepReportUITests"
        # shellcheck disable=SC2086
        run_step "iOS XCUITest (${SIM_NAME})" "ios-uitest-${SLUG}" \
          bash -c "cd '${REPO_ROOT}' && HEARTH_ACCOUNT_URL='${ACCOUNT_URL}' xcodebuild -jobs 2 -parallel-testing-enabled NO -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug -destination 'platform=iOS Simulator,id=${SIM_UDID}' ${UI_TESTS} test" \
          || OVERALL_FAIL=1
        if [[ -n "${REC_PID}" ]]; then
          kill -INT "${REC_PID}" 2>/dev/null || true
          wait "${REC_PID}" 2>/dev/null || true
          if [[ -s "${REC_PATH}" ]]; then
            record_artifact "iOS Regression (${SIM_NAME})" "iOS" "recordings/ios-${SLUG}.mp4"
          fi
        fi
        if [[ "${HEARTH_QA_AUTOLINK:-0}" == 1 ]]; then
          run_step "${SIM_NAME} staging auto-link A–E and upgrade" "ios-autolink-${SLUG}" \
            env HEARTH_QA_SIMULATOR="${SIM_NAME}" bash "${SCRIPT_DIR}/run-autolink.sh" ios || OVERALL_FAIL=1
        fi
        if [[ "${KEEP_RUNNING}" -eq 0 ]]; then
          xcrun simctl shutdown "${SIM_UDID}" >/dev/null 2>&1 || true
        fi
      else
        record_gate "iOS XCUITest (${SIM_NAME})" "BLOCKED" "0" "Approved simulator '${SIM_NAME}' not found on host"
        OVERALL_FAIL=1
      fi
    done
  fi
fi

# 6. Android: Unit/Robolectric tests, Debug APK with staging URL, Pixel Google Play API 36 emulator
if [[ "${RUN_ANDROID}" -eq 1 ]]; then
  if [[ -d "${ANDROID_SDK}" && -n "${JAVA_HOME:-}" ]]; then
    run_step "Android unit/Robolectric tests & Debug APK (staging URL)" "android-gradle" \
      bash -c "cd '${REPO_ROOT}/android' && ./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest -Phearth.accountControlPlaneUrl='${ACCOUNT_URL}' --daemon --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process --stacktrace" \
      || OVERALL_FAIL=1

    run_step "Android release APK build & release hygiene (no staging URL/override)" "android-release-hygiene" \
      python3 "${SCRIPT_DIR}/verify-android-release-hygiene.py" --repo-root "${REPO_ROOT}" --build --json-out "${REPORT_DIR}/logs/android-release-hygiene.json" \
      || OVERALL_FAIL=1

    if [[ "${RUN_ANDROID_EMU}" -eq 1 ]]; then
      AVDS_LIST=""
      if command -v emulator >/dev/null 2>&1; then
        AVDS_LIST="$(emulator -list-avds 2>/dev/null || true)"
      fi
      if grep -qx "${ANDROID_AVD}" <<<"${AVDS_LIST}"; then
        run_step "Android Pixel API 36 emulator install & synthetic smoke" "android-emu-smoke" \
          bash -c "
            set -euo pipefail
            emulator -avd '${ANDROID_AVD}' -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &
            EPID=\$!
            trap 'adb emu kill >/dev/null 2>&1 || true; kill \${EPID} 2>/dev/null || true' EXIT
            adb wait-for-device
            for _ in \$(seq 1 90); do
              if [[ \"\$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')\" == '1' ]]; then break; fi
              sleep 2
            done
            adb install -r '${REPO_ROOT}/android/app/build/outputs/apk/debug/app-debug.apk'
            bash '${SCRIPT_DIR}/verify-android-sleep.sh' '${REPORT_DIR}/screenshots/android-sleep'
            if [[ '${RECORD_VIDEO}' -eq 1 ]]; then
              adb shell screenrecord --time-limit 20 /sdcard/qa-android-smoke.mp4 &
              RPID=\$!
            fi
            adb shell am start -W -n app.hearthfit.android/.MainActivity \
              --es HEARTH_UI_TEST_STORE \"\$(python3 -c 'import uuid; print(uuid.uuid4())')\" \
              --es HEARTH_TEST_HEALTH fixture \
              --es HEARTH_TEST_APPEARANCE dark
            sleep 4
            adb exec-out screencap -p > '${REPORT_DIR}/screenshots/android-dark.png'
            adb shell am start -W -n app.hearthfit.android/.MainActivity \
              --es HEARTH_TEST_APPEARANCE light
            sleep 3
            adb exec-out screencap -p > '${REPORT_DIR}/screenshots/android-light.png'
            if [[ '${RECORD_VIDEO}' -eq 1 && -n \"\${RPID:-}\" ]]; then
              adb shell pkill -SIGINT screenrecord >/dev/null 2>&1 || true
              wait \"\${RPID}\" 2>/dev/null || true
              sleep 1
              adb pull /sdcard/qa-android-smoke.mp4 '${REPORT_DIR}/recordings/android-pixel-api36.mp4' >/dev/null 2>&1 || true
              adb shell rm -f /sdcard/qa-android-smoke.mp4 >/dev/null 2>&1 || true
            fi
            if [[ '${HEARTH_QA_AUTOLINK:-0}' == 1 ]]; then
              bash '${SCRIPT_DIR}/run-autolink.sh' android
            fi
          " || OVERALL_FAIL=1
        if [[ -s "${REPORT_DIR}/recordings/android-pixel-api36.mp4" ]]; then
          record_artifact "Android Pixel API 36 Smoke (Dark & Light)" "Android" "recordings/android-pixel-api36.mp4"
        fi
      else
        record_gate "Android Pixel API 36 emulator smoke" "BLOCKED" "0" "AVD '${ANDROID_AVD}' not created yet"
        OVERALL_FAIL=1
      fi
    fi
  else
    record_gate "Android tests & emulator" "BLOCKED" "0" "Android SDK (${ANDROID_SDK}) or JAVA_HOME missing"
    OVERALL_FAIL=1
  fi
fi

if [[ "${HEARTH_QA_AUTOLINK:-0}" != 1 || "$RUN_ANDROID_EMU" != 1 || "$RUN_IOS_UI" != 1 || "$RUN_ANDROID" != 1 || "$RUN_IOS" != 1 ]]; then
  record_gate "Phone auto-links to the account vault with no codes (A–E)" BLOCKED 0 "Requires both mobile staging suites with HEARTH_QA_AUTOLINK=1"
fi
if [[ -n "${HEARTH_QA_RELEASE_CAPTURES:-}" ]]; then
  run_step "Android release Account and Today screenshots" android-release-captures \
    python3 "$REPO_ROOT/android/scripts/check-account-screenshots.py" \
      --account "$HEARTH_QA_RELEASE_CAPTURES/account.png" --today "$HEARTH_QA_RELEASE_CAPTURES/today.png" || OVERALL_FAIL=1
else
  record_gate "Android release Account and Today screenshots" BLOCKED 0 "Set HEARTH_QA_RELEASE_CAPTURES to this build's synthetic release captures"
fi

# 7. Web read-only probe (staging + production read-only health/security headers)
if [[ "${RUN_WEB}" -eq 1 ]]; then
  run_step "Sleep v2 read-only browser and relay (#130)" "sleep-v2-web" \
    bash "${SCRIPT_DIR}/verify-sleep-v2.sh" web "${REPORT_DIR}/screenshots/sleep-web" || OVERALL_FAIL=1
  run_step "Web Account Control Plane read-only check (${ACCOUNT_URL} & app.hearthfit.app)" "web-probe" \
    bash -c "
      set -euo pipefail
      for u in '${ACCOUNT_URL%/}' 'https://app.hearthfit.app'; do
        echo \"Checking \${u}...\"
        curl -fsSI --max-time 15 \"\${u}/\" | grep -i -E 'HTTP/|content-security-policy|x-frame-options|strict-transport-security' || true
        curl -fsS --max-time 15 \"\${u}/healthz\"
        echo
      done
    " || OVERALL_FAIL=1
fi

DURATION_SEC=$(( $(date +%s) - START_EPOCH ))

# Build JSON payload and render REPORT.md
PAYLOAD_JSON="${REPORT_DIR}/logs/report-payload.json"
python3 - "${RESULTS_NDJSON}" "${RECORDINGS_NDJSON}" "${PAYLOAD_JSON}" \
  "${CANDIDATE}" "${COMMIT_SHA}" "${BRANCH_NAME}" "${STARTED_AT}" "${DURATION_SEC}" \
  "${ACCOUNT_URL}" "${ANDROID_AVD}" "${ISSUES_CSV}" <<'PY'
import json
import platform
import subprocess
import sys
from pathlib import Path

gates_path, recs_path, out_path = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
candidate, commit_sha, branch, started_at, duration_sec = sys.argv[4], sys.argv[5], sys.argv[6], sys.argv[7], int(sys.argv[8])
account_url, android_avd, issues_csv = sys.argv[9], sys.argv[10], sys.argv[11]

gates = [json.loads(line) for line in gates_path.read_text(encoding="utf-8").splitlines() if line.strip()]
recordings = [json.loads(line) for line in recs_path.read_text(encoding="utf-8").splitlines() if line.strip()]

def sh(cmd: list[str]) -> str:
    try:
        return subprocess.check_output(cmd, stderr=subprocess.DEVNULL, text=True).strip()
    except Exception:
        return "unavailable"

macos_ver = sh(["sw_vers", "-productVersion"])
xcode_ver = sh(["xcodebuild", "-version"]).splitlines()[0] if sh(["xcodebuild", "-version"]) != "unavailable" else "unavailable"

devices = [
    {"platform": "macOS Host", "device": platform.node(), "os_version": f"macOS {macos_ver}", "notes": f"{xcode_ver}; isolated test vault (--data-dir)"},
    {"platform": "iOS Simulator", "device": "iPhone 18 Pro", "os_version": "iOS Simulator (approved)", "notes": "Allowlisted model only"},
    {"platform": "iOS Simulator", "device": "iPhone Duo", "os_version": "iOS Simulator (approved)", "notes": "Folded and unfolded states"},
    {"platform": "Android Emulator", "device": android_avd, "os_version": "Android API 36 (Google Play)", "notes": "Synthetic Health Connect / fixture data only"},
    {"platform": "Web", "device": account_url, "os_version": "Cloudflare Worker + D1", "notes": "Staging control plane isolated from production"},
]

payload = {
    "candidate": candidate,
    "commit_sha": commit_sha,
    "branch": branch,
    "started_at": started_at,
    "duration_seconds": duration_sec,
    "account_url": account_url,
    "staging_decision": (
        "Verified `cloud/migrations/0001_account_control_plane.sql` (`idx_vaults_primary_active`): "
        "one Google account can link strictly one active primary vault. Testing vault link/revoke against "
        "`app.hearthfit.app` would replace or break a linked production vault, so QA targets isolated staging "
        f"`{account_url}` (`hearth-fit-account-staging` + `hearth-fit-account-staging-db`)."
    ),
    "devices": devices,
    "gates": gates,
    "regressions": [],
    "issue_checks": [],
    "recordings": recordings,
    "issues_filed": [],
    "pending_sign_in": [],
    "rerun_command": f"./scripts/qa/run-rc.sh --candidate <sha-or-build> --account-url {account_url} --issues {issues_csv}",
}
out_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")
PY

python3 "${SCRIPT_DIR}/generate-report.py" render --input "${PAYLOAD_JSON}" --output "${REPORT_DIR}/REPORT.md"
echo "Done. Report written to ${REPORT_DIR}/REPORT.md"
exit "${OVERALL_FAIL}"

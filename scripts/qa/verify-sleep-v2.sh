#!/usr/bin/env bash
# Synthetic Sleep v2 checks. No running vault, external service or device needed.
set -euo pipefail
cd "$(dirname "$0")/../.."
lane=${1:-all}
case "$lane" in
  vault|web|ios|android|all) ;;
  *) echo "Usage: $0 [vault|web|ios|android|all]" >&2; exit 2 ;;
esac
python3 scripts/qa/verify-health-read-set.py
python3 - <<'PY'
import json
from pathlib import Path
contract = json.loads(Path("vault/contracts/health-read-set.json").read_text())
if (len(contract["ios_read_types"]), len(contract["android_permissions"]), contract["ios_share_types"]) != (33, 26, []):
    raise SystemExit("Unexpected health read or share set")
PY
if [[ "$lane" == vault || "$lane" == all ]]; then
  cargo test --manifest-path vault/Cargo.toml -p pulsebridge-core --test sleep_v2
  cargo test --manifest-path vault/Cargo.toml -p pulsebridge-core --lib sleep_report::
  cargo test --manifest-path vault/Cargo.toml -p pulsebridge-vault --lib dashboard::
fi
if [[ "$lane" == web || "$lane" == all ]]; then
  (cd cloud && { [[ -d node_modules/playwright-core ]] || npm ci; } && npm test -- sleepReport dashboardRelay health.test)
  node scripts/qa/verify-sleep-web.mjs "${2:-}"
fi
if [[ "$lane" == ios || "$lane" == all ]]; then
  swift test -j 4 --filter 'Sleep(Report|History)Tests|encryptedSleepReportSurvivesOfflineReopen'
fi
if [[ "$lane" == android || "$lane" == all ]]; then
  (cd android && ./gradlew --no-daemon -Pkotlin.compiler.execution.strategy=in-process \
    :app:testDebugUnitTest --tests '*SleepReportTest' --tests '*SleepNightReportTest' --tests '*VaultHealthUploadClientTest' --tests '*HealthConnectReadSet*')
fi

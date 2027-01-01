#!/usr/bin/env bash
# Verify that the account control plane enforces a single active primary vault per account
# and that QA targets an isolated staging Worker/D1 rather than production.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

ACCOUNT_URL="${1:-https://staging-app.hearthfit.app}"
ALLOW_PROD_READONLY="${ALLOW_PROD_READONLY:-0}"

MIGRATION_FILE="${REPO_ROOT}/cloud/migrations/0001_account_control_plane.sql"
if [[ ! -f "${MIGRATION_FILE}" ]]; then
  echo "ERROR: Missing migration file: ${MIGRATION_FILE}" >&2
  exit 1
fi

if grep -q "idx_vaults_primary_active" "${MIGRATION_FILE}"; then
  echo "CONFIRMED: Account D1 schema enforces single active primary vault per account (idx_vaults_primary_active)."
else
  echo "WARNING: idx_vaults_primary_active not found in ${MIGRATION_FILE}; inspect vault schema manually." >&2
fi

NORMALIZED_URL="${ACCOUNT_URL%/}"
if [[ "${NORMALIZED_URL}" == "https://app.hearthfit.app" && "${ALLOW_PROD_READONLY}" != "1" ]]; then
  echo "ERROR: Refusing to run vault link/revoke QA against production (${NORMALIZED_URL})." >&2
  echo "       Use staging (https://staging-app.hearthfit.app) or set ALLOW_PROD_READONLY=1 for read-only web probes." >&2
  exit 2
fi

if [[ "${NORMALIZED_URL}" != https://* ]]; then
  echo "ERROR: Account control plane URL must use https:// (got: ${NORMALIZED_URL})" >&2
  exit 2
fi

echo "Probing ${NORMALIZED_URL}/healthz ..."
HEALTH_JSON="$(curl -fsS --max-time 15 "${NORMALIZED_URL}/healthz")"
echo "${HEALTH_JSON}"

echo "Probing ${NORMALIZED_URL}/api/v1/auth/status ..."
STATUS_JSON="$(curl -fsS --max-time 15 "${NORMALIZED_URL}/api/v1/auth/status")"
echo "${STATUS_JSON}"

echo "Probing ${NORMALIZED_URL}/api/v1/meta ..."
META_JSON="$(curl -fsS --max-time 15 "${NORMALIZED_URL}/api/v1/meta")"
echo "${META_JSON}"

python3 - "${HEALTH_JSON}" "${STATUS_JSON}" "${NORMALIZED_URL}" <<'PY'
import json
import sys

health = json.loads(sys.argv[1])
status = json.loads(sys.argv[2])
expected_url = sys.argv[3]

if health.get("status") != "ok" or health.get("db") != "ok":
    raise SystemExit(f"Account health check failed: {health}")
if health.get("public_url", "").rstrip("/") != expected_url:
    raise SystemExit(
        f"PUBLIC_URL mismatch: expected {expected_url}, got {health.get('public_url')}"
    )
if not status.get("allowlist_configured"):
    raise SystemExit("ALLOWED_ACCOUNT_EMAIL is not configured on target Worker.")
if not status.get("google_configured"):
    print(
        "NOTICE: GOOGLE_OAUTH_CLIENT_ID / GOOGLE_OAUTH_CLIENT_SECRET are not yet configured on "
        f"{expected_url}. Real Google sign-in will stay blocked until OAuth secrets and callback "
        f"({expected_url}/api/v1/auth/google/callback) are configured."
    )
else:
    print(f"OK: {expected_url} has D1 healthy, allowlist configured, and Google OAuth configured.")
PY

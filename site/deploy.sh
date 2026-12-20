#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

MODE="production"
if [[ "${1:-}" == "--preview" ]]; then
  MODE="preview"
elif [[ "${1:-}" == "--dry-run" ]]; then
  MODE="dry-run"
fi

echo "→ Syncing curated Hearth Fit assets into site/public/assets..."
python3 sync-assets.py
node --test media.test.mjs

if [[ "$MODE" == "dry-run" ]]; then
  echo "→ Running Wrangler dry-run validation..."
  npx --no-install wrangler deploy --dry-run
  exit 0
fi

echo "→ Checking Cloudflare authentication..."
if ! npx --no-install wrangler whoami --json >/dev/null; then
  echo "✗ Not authenticated with Cloudflare."
  echo "  Run: npx wrangler login --use-keyring --scopes account:read user:read zone:read workers_scripts:write workers_routes:write"
  exit 1
fi

if [[ "$MODE" == "preview" ]]; then
  echo "→ Uploading preview version (does not modify hearthfit.app production traffic)..."
  npx --no-install wrangler versions upload
else
  echo "→ Deploying site to Cloudflare (hearthfit.app)..."
  npx --no-install wrangler deploy
fi

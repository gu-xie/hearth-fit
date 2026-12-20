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

if [[ "$MODE" == "dry-run" ]]; then
  echo "→ Running Wrangler dry-run validation..."
  npx --yes wrangler deploy --dry-run
  exit 0
fi

echo "→ Checking Cloudflare authentication..."
if ! npx --yes wrangler whoami >/dev/null 2>&1; then
  echo "✗ Not authenticated with Cloudflare."
  echo "  Run: npx wrangler login"
  echo "  Or create a preview without logging in: npx wrangler deploy --temporary"
  exit 1
fi

if [[ "$MODE" == "preview" ]]; then
  echo "→ Uploading preview version (does not modify hearthfit.app production traffic)..."
  npx --yes wrangler versions upload
else
  echo "→ Deploying static site to Cloudflare (hearthfit.app)..."
  npx --yes wrangler deploy
fi

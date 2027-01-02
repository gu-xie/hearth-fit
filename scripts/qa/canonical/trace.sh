#!/usr/bin/env bash
# The calling Rust test pipes in the decrypted synthetic response and browser projection.
set -euo pipefail
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
swiftc HearthFit/Core/SleepReportModels.swift scripts/qa/canonical/main.swift -o "$tmp/phone"
cloud/node_modules/.bin/esbuild scripts/qa/canonical/trace.ts --bundle --platform=node --outfile="$tmp/web.cjs"
node "$tmp/web.cjs" | "$tmp/phone"

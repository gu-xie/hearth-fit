# Hearth Fit Vault — Import Inventory

This directory contains the scrubbed source import of PulseBridge `v0.2.0` (`20e7395`) as fresh files with no imported git history, forming the self-contained Rust vault, web dashboard, relay, and mobile bridge skeleton inside `hearth-fit`.

---

## 1. Imported Layout & Crate Map (`vault/`)

All PulseBridge components live under `vault/` so Rust, web, cloud, and legacy bridge files remain isolated from Hearth Fit's root Swift package (`Package.swift`, `HearthFit/`), existing `docs/` and `design/` folders, and the root `android/` app.

| Path | Description |
|---|---|
| `vault/Cargo.toml`, `vault/Cargo.lock` | 5-crate Rust workspace (`AGPL-3.0-only`, `https://github.com/gu-xie/hearth-fit`). Build/test with `--manifest-path vault/Cargo.toml`. |
| `vault/crates/core` (`pulsebridge-core`) | SQLCipher AES-256 WAL storage, encrypted secret vault, X25519 + XChaCha20-Poly1305 E2EE envelope, and canonical health types. |
| `vault/crates/reconcile` (`pulsebridge-reconcile`) | Boundary-partitioned interval reconciliation, dual-workout pairing/de-dupe engine, outbox sync engine, and Deterministic Simulation Testing (`examples/dst.rs`). |
| `vault/crates/compare` (`pulsebridge-compare`) | Deterministic 1 Hz HR agreement, normalized cross-correlation lag, symmetric GPS divergence, and per-km split comparison engine. |
| `vault/crates/server` (`pulsebridge-server`) | Axum sync, E2EE, and Web Dashboard REST/SSE API server. |
| `vault/crates/vault-agent` (`pulsebridge-vault`) | macOS menu bar vault binary (SQLCipher, optional Keychain/GUI features, in-process Axum server, outbound `VaultRelayDO` tunnel). |
| `vault/web/` | React 19 + TypeScript + Vite unified web dashboard SPA (`pnpm`). |
| `vault/cloud/` | Cloudflare Worker + Hibernatable `VaultRelayDO` (`wrangler.jsonc` preserves `../web/dist` relative asset path). |
| `vault/bridges/ios/` | Imported `PulseBridgeKit` SwiftPM package and SwiftUI prototype views (renamed from `apps/ios/` to stay isolated from root `HearthFit/`). |
| `vault/bridges/android/` | Imported Kotlin/Compose bridge prototype (renamed from `apps/android/` to stay isolated from root `android/`). |
| `vault/docs/` | Imported architecture, data model, API spec, comparison engine, native bridges, and ADR documentation. |
| `vault/scripts/` | Protocol E2E, headless Chrome E2E, macOS packaging, and notarization scripts. |
| `vault/assets/vault-icon.png` | Vault app icon moved from upstream `design/brand/pulsebridge-icon.png` (`package-macos-vault.sh` updated to match). |

### Excluded & Scrubbed on Import
- **Excluded:** `.git/` history, upstream `.github/workflows/` CI definitions, `design/` mockups and tokens (avoiding collision with Hearth Fit's `design/`), and all untracked build artifacts (`target/`, `node_modules/`, `dist/`, `.wrangler/`, `.build/`).
- **Scrubbed:** Removed hardcoded personal relay subdomain in `vault/bridges/ios/PulseBridgeApp/PairVaultView.swift`, generalized default iOS pairing labels, updated `vault/Cargo.toml` license to `AGPL-3.0-only` and repository URL to `https://github.com/gu-xie/hearth-fit`, and stripped internal review-tag comments.

---

## 2. Source Inventory

| Component | Status | Notes |
|---|---|---|
| **Hearth Fit iOS** | Present in repo | `HearthFit/` on `main` (`4ddbab1`, iOS build 21), including `607947a` (TestFlight 20: onboarding/equipment preview and lift reordering without losing pins/weights). |
| **Hearth Fit Android (build 22)** | Present in repo | Merged at root `android/` via PR #6 (`4fb5c8e`). Kept separate from `vault/bridges/android/` until later mobile integration. |
| **iOS parity branch (`t3/hearth-fit-ios-parity-exercise-swaps`)** | Located, pushed, and folded | Recovered from local worktree, committed and pushed to `origin` (`5a2725e`: active/today exercise swaps, pin handling, and 5-step onboarding parity with Android build 22), and cherry-picked into this branch. |
| **PulseBridge Vault (`v0.2.0`)** | Imported here (`vault/`) | Fresh scrubbed import from `20e7395` with zero git history. |

---

## 3. Peloton Data-Path Verification

- **Current Status:** **Unverified** — no prior Peloton end-to-end sync verification record exists in Hearth Fit or PulseBridge. Pending a live physical-device workout check.
- **Pre-Integration Gate (Sanitized Verification Checklist):** Record a sanitized verification entry from one real Peloton workout (containing **zero** personal health metrics, GPS coordinates, timestamps, or device identifiers) answering:
  1. **Target store(s) & metadata:** Whether the workout arrived in Apple Health, Health Connect, or both, and the reported source app / device metadata string.
  2. **Populated fields:** Presence/absence of start/end timestamps, workout subtype, active vs. total calories, distance, HR series vs. summary, and splits/route.
  3. **Arrival latency:** Observed delivery latency per health store.
  4. **Cross-store duplication:** Whether the same Peloton ride appears in both Apple Health and Health Connect (required input for multi-source de-duplication).
  5. **Escalation gate:** If neither health store receives Peloton workouts automatically, escalate before mobile integration.

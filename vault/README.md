# PulseBridge Vault

**User-owned local system of record for combined Hearth Fit training logs and read-only multi-source health history from Apple Health (HealthKit) and Android Health Connect.**

Built for seamlessly switching between **iPhone + Apple Watch** and **Android + Fitbit / Wear OS**—by the day or by the hour—without double-counting workouts, steps, calories, or sleep, while performing **zero writes** back to Apple Health or Health Connect and preserving side-by-side workout comparisons whenever you intentionally wear multiple devices simultaneously.

---

## Architecture Overview

The **Mac mini Vault** is the encrypted, user-owned local system of record, paired with thin read-only native phone agents and an optional unified web dashboard:

```mermaid
flowchart TB
    subgraph Phones["Read-Only Native Phone Agents (Zero Health Writes)"]
        IOS["iOS App (Swift / SwiftUI)\nRead-only HealthKit observers & anchors,\nopt-in sleep/HRV/RHR, durable SQLite queue"]
        AND["Android App (Kotlin / Compose M3)\nRead-only Health Connect getChanges(),\nopt-in sleep/HRV/RHR, durable Room queue"]
    end

    subgraph Web["Unified Web Dashboard (React 19 + TypeScript SPA)"]
        UI["Overview · Dedupe & Triage Inbox\nComparison Studio · Minute-by-Minute Interval Audit"]
    end

    subgraph Edge["Transport (Cloudflare Worker + VaultRelayDO / LAN or Tailscale)"]
        RELAY["Hibernatable WebSocket Relay + Static Assets\nCanonical feed: mandatory v2 E2EE phone sync path only\n(never routed via dashboard path)"]
    end

    subgraph Mac["Mac Mini — User-Owned Vault (Rust Menu Bar .app)"]
        TRAY["Menu Bar App (tao + tray-icon + wry)\nStatus, Primary Watch toggle, Pair QR, Launch at Login"]
        CORE["In-Process Axum API + SSE\ncrates/core · crates/dedupe · crates/reconcile · crates/compare"]
        KC["macOS Keychain (SQLCipher Master Key, Device Keys, Relay Token)"]
        DB[("SQLCipher AES-256 Schema v5 (WAL, Local APFS SSD)")]
        TRAY <--> CORE
        KC --> CORE
        CORE <--> DB
    end

    IOS <-->|"Mandatory v2 E2EE Envelope"| RELAY
    AND <-->|"Mandatory v2 E2EE Envelope"| RELAY
    UI <-->|"Owner Auth HTTPS + SSE"| RELAY
    RELAY <-->|"Outbound Persistent WebSocket"| CORE
```

---

## Core Capabilities

1. **Read-Only Health Architecture:** Both phone agents read health data strictly on an opt-in basis (workouts, passive activity, sleep, HRV, and resting heart rate) and perform **zero writes** to Apple Health or Health Connect. Missing measurements are represented as missing (`null` / `None`), never zero, and HRV baselines stay strictly separated per measurement method (such as RMSSD vs. SDNN) and device.
2. **Multi-Source Deduplication (`hearth-dedupe`):** Integrated directly into the `vault/` Rust workspace, `hearth-dedupe` reconciles any number of distinct sources across ecosystems and apps using a 15-minute overlap window (auto-merging when every pair matches), a fixed richness score with deterministic tie-breakers, watch-first passive interval selection, and sleep overlap reconciliation that preserves daytime naps.
3. **Mandatory v2 E2EE Canonical Phone Feed:** Both phones read the unified deduplicated workout feed, local health summaries (readiness, sleep, strain, daily activity—explicitly marked as estimates), triage items, and open conflicts over `/api/v1/sync/canonical/feed`, `/api/v1/sync/canonical/triage`, `/api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve`, and `/api/v1/sync/canonical/health`. Every canonical request and response uses mandatory v2 sender-authenticated E2EE (`X25519` dual-DH + `XChaCha20-Poly1305`) and is blocked from ever riding the Cloudflare dashboard path (`DASHBOARD_ACCESS_TOKEN` / `x-pulsebridge-owner-token`).
4. **Safe Offline Triage Conflict Resolution:** Triage decisions are non-destructive and revision-checked. If two phones make conflicting triage decisions while offline against the same base revision, **neither decision wins automatically**—the Vault reverts tentative state back to unresolved triage and exposes both conflicting proposals to both phones until explicitly resolved.
5. **Schema v5 with Verified Encrypted Rollback:** Additive migrations upgrade existing SQLCipher vaults from Schema v2 through v3 (Hearth Fit training), v4 (serialized revisions and sync conflicts), and v5 (`dedupe_engine_state`, `raw_sleep_sessions`, `raw_hrv_samples`, `raw_rhr_samples`, `canonical_triage_decisions`, `canonical_triage_conflicts`, `canonical_triage_mutations`, plus `raw_workouts.originating_app` and `raw_workouts.device_kind`) with encrypted pre-migration snapshots and lossless rollback.
6. **Simultaneous Multi-Device Comparison:** Wear multiple devices during walks, daily activity, or interval runs. The Vault preserves all original raw records for **Comparison Studio** (dual-track GPS overlay, 1 Hz heart-rate alignment, per-km splits) and **Interval Audit** (boundary-partitioned multi-lane timeline).

---

## Tech Stack

| Layer | Technology | Role |
|---|---|---|
| **Mac Menu Bar Vault** | Rust (`crates/core`, `crates/dedupe`, `crates/reconcile`, `crates/compare`, `crates/server`, `crates/vault-agent`) | SQLCipher AES-256 Schema v5 WAL storage, macOS Keychain, v2 authenticated E2EE, multi-source deduplication, local health summaries, conflict resolution, menu bar `.app`, LaunchAgent |
| **Unified Web Dashboard** | React 19 + TypeScript + Vite (`web/`) | Optional owner-authenticated local/remote analytics dashboard (separate from the E2EE canonical phone feed) |
| **Relay & Edge** | Cloudflare Workers + Hibernatable `VaultRelayDO` (`cloud/`) | Zero-port-forward persistent WebSocket relay + Static Assets + edge enforcement keeping `/api/v1/sync/canonical/*` strictly on the E2EE phone sync path |
| **iOS Sync Agent** | Native Swift + SwiftUI + `PulseBridgeKit` (`bridges/ios/`) | Read-only HealthKit observers and anchored queries (zero writes), opt-in sleep/HRV/RHR, durable SQLite queue, E2EE canonical feed client |
| **Android Sync Agent** | Native Kotlin + Jetpack Compose M3 + Health Connect (`bridges/android/`) | Read-only Health Connect `getChanges()` (zero writes), opt-in sleep/HRV/RHR, Room durable queue, E2EE canonical feed client |

---

## Documentation & Design Artifacts

| Document | Description |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | System topology, read-only health model, `hearth-dedupe`, offline triage conflicts, E2EE transport boundaries, and schema migration/rollback |
| [Canonical Data Model](docs/DATA_MODEL.md) | SQLCipher Schema v5 tables (`dedupe_engine_state`, `raw_sleep_sessions`, `raw_hrv_samples`, `raw_rhr_samples`, `canonical_triage_*`), v2→v5 migration, and directional activity mappings |
| [API & E2EE Protocol](docs/API_SPEC.md) | Device enrollment, v2 authenticated E2EE framing, canonical phone feed endpoints, offline triage conflict resolution, and Dashboard REST/SSE endpoints |
| [Native Sync Agents](docs/NATIVE_BRIDGES.md) | Swift iOS (read-only HealthKit) and Kotlin Android (read-only Health Connect) native worker contracts |
| [Comparison Engine & Dashboard](docs/COMPARISON_ENGINE.md) | Deterministic 1 Hz HR & GPS analytics math, statistical safeguards, and Web Dashboard views |
| [Architecture Decision Records](docs/DECISIONS.md) | Rationale for architectural choices |
| [Import Inventory](INVENTORY.md) | Imported crate layout, source inventory status, and verification checklist |

---

## Quick Verification Commands

```bash
# Rust workspace tests, no-default-features hearth-dedupe check, strict clippy, and 2,000-seed DST
cargo test --workspace
cargo test -p hearth-dedupe --no-default-features
cargo clippy --workspace --all-targets -- -D warnings
cargo run -p pulsebridge-reconcile --example dst -- --seeds 2000

# Web Dashboard typecheck, tests & production build
pnpm --dir web typecheck && pnpm --dir web test && pnpm --dir web build

# Cloudflare Worker typecheck & relay guard tests
pnpm --dir cloud typecheck && pnpm --dir cloud test

# iOS Swift core tests
swift test --package-path bridges/ios/PulseBridgeKit
```

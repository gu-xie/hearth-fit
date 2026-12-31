# PulseBridge

**Bidirectional personal health & fitness sync bridge and unified analytics vault between Apple Health (HealthKit) and Android Health Connect / Google Health.**

Built for seamlessly switching between **iPhone Duo + Apple Watch Ultra 3** and **Google Pixel + Fitbit Air**—by the day or by the hour—without double-counting steps, calories, or workouts, while preserving side-by-side minute-by-minute and 1 Hz workout comparisons whenever you intentionally wear both watches simultaneously.

---

## Architecture Overview (v2)

PulseBridge v2 uses a **local-first Mac Mini Menu Bar Vault + Unified Web Dashboard + Thin Native Phone Sync Agents** topology:

```mermaid
flowchart TB
    subgraph Phones["Thin Native Phone Sync Agents"]
        IOS["iOS App (Swift / SwiftUI)\nHealthKit observers, anchors,\ndurable SQLite queue, UUID-stable writes"]
        HF["Hearth Fit (Read-Only Consumer)"]
        AND["Android App (Kotlin / Compose M3)\nWorkManager, Health Connect getChanges(),\ndurable Room queue, Stage-2 GPS consent"]
        IOS -.-> HF
    end

    subgraph Web["Unified Web Dashboard (React 19 + TypeScript SPA)"]
        UI["Overview · Dedupe & Triage Inbox\nComparison Studio · Minute-by-Minute Interval Audit"]
    end

    subgraph Edge["Transport (Cloudflare Worker + VaultRelayDO / LAN or Tailscale)"]
        RELAY["Hibernatable WebSocket Relay + Static Assets\nPhone sync: E2EE (X25519 + XChaCha20-Poly1305)"]
    end

    subgraph Mac["Mac Mini — PulseBridge Vault (Rust Menu Bar .app)"]
        TRAY["Menu Bar App (tao + tray-icon + wry)\nStatus, Primary Watch toggle, Pair QR, Launch at Login"]
        CORE["In-Process Axum API + SSE\ncrates/core · crates/reconcile · crates/compare"]
        KC["macOS Keychain (SQLCipher Master Key, Device Keys, Relay Token)"]
        DB[("SQLCipher AES-256 (WAL, Local APFS SSD)")]
        TRAY <--> CORE
        KC --> CORE
        CORE <--> DB
    end

    IOS <-->|"E2EE Device Envelope"| RELAY
    AND <-->|"E2EE Device Envelope"| RELAY
    UI <-->|"HTTPS + SSE"| RELAY
    RELAY <-->|"Outbound Persistent WebSocket"| CORE
```

---

## Core User Scenarios

1. **iOS Primary → Switch to Pixel + Fitbit Air for the Day:** Record daily activity and workouts on Pixel + Fitbit Air; everything syncs cleanly into **Apple Health** (preserving `HKWorkout` UUIDs so **Hearth Fit** links strength sessions seamlessly) with a 1-tap foreground GPS route consent flow on Pixel.
2. **Apple Watch Ultra 3 → Google Pixel / Google Health:** Workouts and uncovered morning activity recorded on Apple Watch sync cleanly into **Health Connect / Google Health** on Pixel, with honest capability reporting where Google Health's read-back differs from Health Connect storage.
3. **Simultaneous Dual-Wear Testing & Minute-by-Minute Comparison:** Wear both watches during walks, daily activity, or a sprint/interval run. The reconciliation engine auto-deduplicates into a clean prioritized native history, while the **Web Dashboard** exposes:
   - **Comparison Studio:** Dual-track GPS overlay, 1 Hz heart-rate alignment (bias, MAE, normalized lag, dropout exclusions), zoomed sprint-ramp inset, and per-km splits.
   - **Interval Audit:** Boundary-partitioned multi-lane reconciliation timeline and **minute-by-minute side-by-side** step/HR/distance/energy comparison.

---

## Tech Stack

| Layer | Technology | Role |
|---|---|---|
| **Mac Menu Bar Vault** | Rust (`crates/core`, `crates/reconcile`, `crates/compare`, `crates/server`, `crates/vault-agent`) | SQLCipher AES-256 WAL storage, macOS Keychain, X25519 + XChaCha20-Poly1305 E2EE, reconciliation & comparison engines, menu bar `.app`, LaunchAgent |
| **Unified Web Dashboard** | React 19 + TypeScript + Vite (`web/`) | Served locally by the Vault and globally via Cloudflare Static Assets |
| **Relay & Edge** | Cloudflare Workers + Hibernatable `VaultRelayDO` (`cloud/`) | Zero-port-forward persistent WebSocket relay + Static Assets + optional Direct LAN/Tailscale |
| **iOS Sync Agent** | Native Swift + SwiftUI + `PulseBridgeKit` (`bridges/ios/`) | HealthKit observers, anchored queries, durable SQLite queue, `HKWorkoutBuilder` + independent `HKWorkoutRouteBuilder`, Hearth Fit compatibility |
| **Android Sync Agent** | Native Kotlin + Jetpack Compose M3 + Health Connect (`bridges/android/`) | `WorkManager`, per-type `getChanges()`, Room durable queue, foreground `ExerciseRouteRequestContract()` consent flow |

---

## Backup, Restore & Full Vault Export

PulseBridge separates encrypted disaster-recovery backups from explicit, user-initiated full plaintext exports (which are themselves distinct from training-only exports):

- **Encrypted local backup:** `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` writes a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` containing SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
- **Verified clean-vault restore:** `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` verifies manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database or stored master key unless `--force` is passed), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export (CLI):** `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` creates the staging file with `0600` permissions before writing plaintext and refuses to overwrite an existing export unless `--force` is passed, exporting all vault data types: canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR, Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, and `training_tombstones`.
- **User-initiated full vault export (HTTP API):** `POST /api/v1/export/full` (owner-authenticated local/admin only) returns the same full JSON export with `Cache-Control: no-store` and records a counts-only audit event with zero health values or GPS coordinates.
- **Credential exclusion:** Plaintext full exports omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

---

## Documentation & Design Artifacts

| Document | Description |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | System topology, E2EE transport, interval reconciliation, unified materialization, dual-workout pairing, deletion provenance, and platform guardrails |
| [Canonical Data Model](docs/DATA_MODEL.md) | SQLCipher schema (`sync_targets`, `sync_outbox`, `mirror_components`, `policy_versions`, `tombstones`), directional activity mappings, and compression |
| [API & E2EE Protocol](docs/API_SPEC.md) | Device enrollment, E2EE envelope framing, crash-safe push/pull/ack protocol, Stage-2 route upload, and Dashboard REST/SSE endpoints |
| [Native Sync Agents](docs/NATIVE_BRIDGES.md) | Swift iOS (HealthKit + Hearth Fit) and Kotlin Android (Health Connect + foreground route consent) native worker contracts |
| [Comparison Engine & Dashboard](docs/COMPARISON_ENGINE.md) | Deterministic 1 Hz HR & GPS analytics math, statistical safeguards, and Web Dashboard views |
| [Architecture Decision Records](docs/DECISIONS.md) | Rationale for every v2 architectural choice |
| [Import Inventory](INVENTORY.md) | Imported crate layout, source inventory status, and verification checklist |

---

## Quick Verification Commands

```bash
# Rust workspace tests, strict clippy, and 2,000-seed Deterministic Simulation Testing (DST)
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
cargo run -p pulsebridge-reconcile --example dst -- --seeds 2000

# Web Dashboard typecheck, tests & production build
pnpm --dir web typecheck && pnpm --dir web test && pnpm --dir web build

# Cloudflare Worker typecheck & tests
pnpm --dir cloud typecheck && pnpm --dir cloud test

# iOS Swift core tests
swift test --package-path bridges/ios/PulseBridgeKit
```

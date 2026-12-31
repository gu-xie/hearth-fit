# PulseBridge

**Read-only personal health & fitness ingest bridge and unified analytics vault across Apple Health (HealthKit) and Android Health Connect / Google Health.**

Built for seamlessly switching between **iPhone Duo + Apple Watch Ultra 3** and **Google Pixel + Fitbit Air**—by the day or by the hour—without double-counting steps, calories, or workouts in your unified Vault history, while preserving side-by-side minute-by-minute and 1 Hz workout comparisons whenever you intentionally wear both watches simultaneously. After the read-only health cutover, the merged apps never write to, update, or delete data in Apple Health or Health Connect.

---

## Architecture Overview (v2)

PulseBridge v2 uses a **local-first Mac Mini Menu Bar Vault + Unified Web Dashboard + Thin Native Phone Sync Agents** topology:

```mermaid
flowchart TB
    subgraph Phones["Thin Native Phone Sync Agents (Read-Only Health Ingest)"]
        IOS["iOS App (Swift / SwiftUI)\nRead-only HealthKit (toShare: []),\nobservers, anchors, durable SQLite queue"]
        HF["Hearth Fit (Read-Only Consumer)"]
        AND["Android App (Kotlin / Compose M3)\nRead-only Health Connect, WorkManager,\ngetChanges(), durable queue, Stage-2 GPS consent"]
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

    IOS <-->|"E2EE Device Envelope (Read-Only Ingest)"| RELAY
    AND <-->|"E2EE Device Envelope (Read-Only Ingest)"| RELAY
    UI <-->|"HTTPS + SSE"| RELAY
    RELAY <-->|"Outbound Persistent WebSocket"| CORE
```

---

## Core User Scenarios

1. **iOS Primary → Switch to Pixel + Fitbit Air for the Day:** Record daily activity and workouts on Pixel + Fitbit Air; everything ingests read-only into your **Mac mini Vault** (with a 1-tap foreground GPS route consent flow on Pixel) with zero writes or deletions to Apple Health, while preserving existing mirror identity mappings and **Hearth Fit** workout review links.
2. **Apple Watch Ultra 3 → Google Pixel / Google Health:** Workouts and passive activity recorded on Apple Watch ingest read-only from Apple Health into the **Mac mini Vault** and reconcile alongside Pixel / Health Connect activity in one unified timeline, with zero writes, updates, or deletions to **Health Connect / Google Health**.
3. **Simultaneous Dual-Wear Testing & Minute-by-Minute Comparison:** Wear both watches during walks, daily activity, or a sprint/interval run. The reconciliation engine auto-deduplicates into a clean prioritized unified Vault history, while the **Web Dashboard** exposes:
   - **Comparison Studio:** Dual-track GPS overlay, 1 Hz heart-rate alignment (bias, MAE, normalized lag, dropout exclusions), zoomed sprint-ramp inset, and per-km splits.
   - **Interval Audit:** Boundary-partitioned multi-lane reconciliation timeline and **minute-by-minute side-by-side** step/HR/distance/energy comparison.

---

## Tech Stack

| Layer | Technology | Role |
|---|---|---|
| **Mac Menu Bar Vault** | Rust (`crates/core`, `crates/reconcile`, `crates/compare`, `crates/server`, `crates/vault-agent`) | SQLCipher AES-256 WAL storage, macOS Keychain, X25519 + XChaCha20-Poly1305 E2EE, reconciliation & comparison engines, menu bar `.app`, LaunchAgent |
| **Unified Web Dashboard** | React 19 + TypeScript + Vite (`web/`) | Served locally by the Vault and globally via Cloudflare Static Assets |
| **Relay & Edge** | Cloudflare Workers + Hibernatable `VaultRelayDO` (`cloud/`) | Zero-port-forward persistent WebSocket relay + Static Assets + optional Direct LAN/Tailscale |
| **iOS Sync Agent** | Native Swift + SwiftUI + `PulseBridgeKit` (`bridges/ios/`) | Read-only HealthKit authorization (`toShare: []`), observers, anchored queries, durable SQLite queue, legacy mirror identity preservation, and Hearth Fit compatibility (zero HealthKit writes or deletions) |
| **Android Sync Agent** | Native Kotlin + Jetpack Compose M3 + Health Connect (`bridges/android/`) | Read-only Health Connect permissions (zero `WRITE_*` permissions), `WorkManager`, per-type `getChanges()`, durable queue, foreground `ExerciseRouteRequestContract()` consent flow |

---

## Backup, Restore & Full Vault Export

PulseBridge separates encrypted disaster-recovery backups from explicit, user-initiated full plaintext exports (which are themselves distinct from training-only exports):

- **Encrypted local backup:** `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` writes a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` containing SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
- **Verified clean-vault restore:** `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` verifies manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database unless `--force` is passed), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export (CLI):** `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--json]` writes atomic `0600` JSON containing all vault data types: canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR, Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, and `training_tombstones`.
- **User-initiated full vault export (HTTP API):** `POST /api/v1/export/full` (owner-authenticated local/admin only) returns the same full JSON export with `Cache-Control: no-store` and records a counts-only audit event with zero health values or GPS coordinates.
- **Credential exclusion:** Plaintext full exports omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

---

## Documentation & Design Artifacts

| Document | Description |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | System topology, E2EE transport, interval reconciliation, unified materialization, dual-workout pairing, deletion provenance, and platform guardrails |
| [Canonical Data Model](docs/DATA_MODEL.md) | SQLCipher schema (`raw_workouts`, `canonical_intervals`, `policy_versions`, `tombstones`, `vault_cutover_state`, preserved legacy `mirror_components`), activity mappings, and compression |
| [API & E2EE Protocol](docs/API_SPEC.md) | Device enrollment, E2EE envelope framing, crash-safe read-only push protocol, Stage-2 route upload, disabled outbox pull/ack cutover, and Dashboard REST/SSE endpoints |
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

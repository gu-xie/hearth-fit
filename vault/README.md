# PulseBridge Vault

**User-owned local system of record for combined Hearth Fit training logs and read-only multi-source health history across Apple Health (HealthKit) and Android Health Connect / Google Health.**

Built for seamlessly switching between **iPhone Duo + Apple Watch Ultra 3** and **Google Pixel + Fitbit Air**—by the day or by the hour—without double-counting workouts, steps, calories, or sleep in your unified Vault history, while preserving side-by-side minute-by-minute and 1 Hz workout comparisons whenever you intentionally wear multiple devices simultaneously. After the read-only health cutover, the merged apps never write to, update, or delete data in Apple Health or Health Connect.

---

## Connect a phone

Choose **Continue with Google** in Hearth Fit Vault and finish signing in through your browser. Sign in on your phone with the same Google account. The phone connects automatically when the Mac is online. To remove a phone, open **Vault & Devices** and choose **Revoke Access**. Existing pairings retain their keys, credentials and data.

## Architecture Overview

The **Mac mini Vault** is the encrypted, user-owned local system of record, paired with thin read-only native phone agents and an optional unified web dashboard:

```mermaid
flowchart TB
    subgraph Phones["Read-Only Native Phone Sync Agents (Zero Health Writes)"]
        IOS["iOS App (Swift / SwiftUI)\nRead-only HealthKit (toShare: []),\nopt-in sleep/HRV/RHR, observers, anchors, durable SQLite queue"]
        HF["Hearth Fit (Read-Only Consumer)"]
        AND["Android App (Kotlin / Compose M3)\nRead-only Health Connect, WorkManager,\ngetChanges(), opt-in sleep/HRV/RHR, durable Room queue, Stage-2 GPS consent"]
        IOS -.-> HF
    end

    subgraph Web["Local owner dashboard (React 19 + TypeScript SPA)"]
        UI["Overview · Dedupe & Triage Inbox\nComparison Studio · Minute-by-Minute Interval Audit"]
    end

    subgraph Edge["Account Worker and phone relay"]
        RELAY["Account-routed phone sync\nCanonical feed: mandatory v2 E2EE phone sync path only\n(never routed via dashboard path)"]
    end

    subgraph Mac["Mac Mini — User-Owned Vault (Rust Menu Bar .app)"]
        TRAY["Menu Bar App (tao + tray-icon + wry)\nGoogle sign-in, Devices, Launch at Login"]
        CORE["In-Process Axum API + SSE\ncrates/core · crates/dedupe · crates/reconcile · crates/compare"]
        KC["macOS Keychain (SQLCipher Master Key, Device Keys, Relay Token)"]
        DB[("SQLCipher AES-256 Schema v6 (WAL, Local APFS SSD)")]
        TRAY <--> CORE
        KC --> CORE
        CORE <--> DB
    end

    IOS <-->|"Mandatory v2 E2EE Envelope (Read-Only Ingest)"| RELAY
    AND <-->|"Mandatory v2 E2EE Envelope (Read-Only Ingest)"| RELAY
    UI <-->|"LAN/Tailscale owner auth + SSE"| CORE
    BROWSER["Read-only Health, Trends and Workouts"] <-->|"HTTPS"| ACCOUNT["app.hearthfit.app"]
    ACCOUNT <-->|"Outbound WSS summaries"| CORE
    RELAY <-->|"Outbound Persistent WebSocket"| CORE
```

---

## Core Capabilities

1. **Read-Only Health Architecture & Cutover Safety:** Both phone agents request opt-in read permissions (workouts, passive activity, sleep, HRV, and resting heart rate, plus a 1-tap foreground GPS route consent flow on Android) and perform **zero writes, updates, or deletions** in Apple Health or Health Connect, while preserving existing legacy mirror identity mappings and **Hearth Fit** workout review links. Missing measurements remain missing (`null` / `None`), never zero, and HRV baselines stay strictly separated per measurement method (such as RMSSD vs. SDNN) and device.
2. **Multi-Source Deduplication (`hearth-dedupe`):** Integrated directly into the `vault/` Rust workspace, `hearth-dedupe` reconciles any number of distinct sources across ecosystems and apps using a 15-minute overlap window (auto-merging when every pair matches), a fixed richness score with deterministic tie-breakers, watch-first passive interval selection, and sleep overlap reconciliation that preserves daytime naps.
3. **Mandatory v2 E2EE Canonical Phone Feed:** Both phones read the unified deduplicated workout feed, local health summaries (readiness, sleep, strain, daily activity—explicitly marked as estimates), triage items, and open conflicts over `/api/v1/sync/canonical/feed`, `/api/v1/sync/canonical/triage`, `/api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve`, and `/api/v1/sync/canonical/health`. Every canonical request and response uses mandatory v2 sender-authenticated E2EE (`X25519` dual-DH + `XChaCha20-Poly1305`) and is blocked from ever riding the Cloudflare dashboard path (`DASHBOARD_ACCESS_TOKEN` / `x-pulsebridge-owner-token`).
4. **Offline edits.** When you edit the same field on two phones, the latest edit wins. Your Mac vault keeps the other value in history. Different fields merge independently. Review asks about ambiguous workout matches.
5. **Schema v6 with Verified Encrypted Rollback:** Additive migrations upgrade existing SQLCipher vaults from Schema v2 through v3 (Hearth Fit training), v4 (serialized revisions and sync conflicts), v5 (`dedupe_engine_state`, `raw_sleep_sessions`, `raw_hrv_samples`, `raw_rhr_samples`, `canonical_triage_decisions`, `canonical_triage_conflicts`, `canonical_triage_mutations`, plus `raw_workouts.originating_app` and `raw_workouts.device_kind`), and v6 (`health_sample_tombstones` and revision guards for sleep/HRV/RHR) with encrypted pre-migration snapshots and lossless rollback.
6. **Simultaneous Multi-Device Comparison:** Wear multiple devices during walks, daily activity, or interval runs. The Vault preserves all original raw records for the **local owner dashboard**:
   - **Comparison Studio:** Dual-track GPS overlay, 1 Hz heart-rate alignment (bias, MAE, normalized lag, dropout exclusions), zoomed sprint-ramp inset, and per-km splits.
   - **Interval Audit:** Boundary-partitioned multi-lane reconciliation timeline and **minute-by-minute side-by-side** step/HR/distance/energy comparison.

---

## Tech Stack

| Layer | Technology | Role |
|---|---|---|
| **Mac Menu Bar Vault** | Rust (`crates/core`, `crates/dedupe`, `crates/reconcile`, `crates/compare`, `crates/server`, `crates/vault-agent`) | SQLCipher AES-256 Schema v6 WAL storage, macOS Keychain, v2 authenticated E2EE, multi-source deduplication, local health summaries, conflict resolution, menu bar `.app`, LaunchAgent |
| **Read-only web dashboard** | Account Worker (`../cloud/`) | Allowlisted Google sign-in. Summaries transit Cloudflare over TLS. The browser keeps one report in IndexedDB for the current session and linked vault. It shows the report’s age during an interruption. It never uploads the saved copy or stores credentials with it. Sign-out clears it, as does detection of session expiry, account change, revocation or unlink. The relay stores no reports. See [the account contract](../docs/ACCOUNT_API.md#56-read-only-dashboard-transport). |
| **Local owner dashboard** | React 19 + TypeScript + Vite (`web/`) | Optional owner-authenticated LAN/Tailscale analytics dashboard (separate from the E2EE canonical phone feed) |
| **Relay & Edge** | Account Worker + phone relay (`../cloud/`) | Outbound WebSocket for v2 E2EE phone sync. The existing relay stays available for older clients |
| **iOS Sync Agent** | Native Swift + SwiftUI + `PulseBridgeKit` (`bridges/ios/`) | Read-only HealthKit authorization (`toShare: []`), observers, anchored queries, opt-in sleep/HRV/RHR, durable SQLite queue, legacy mirror identity preservation, Hearth Fit compatibility, and E2EE canonical feed client (zero HealthKit writes or deletions) |
| **Android Sync Agent** | Native Kotlin + Jetpack Compose M3 + Health Connect (`bridges/android/`) | Read-only Health Connect permissions (zero `WRITE_*` permissions), `WorkManager`, per-type `getChanges()`, opt-in sleep/HRV/RHR, durable Room queue, foreground `ExerciseRouteRequestContract()` consent flow, and E2EE canonical feed client |

---

## Check settings sync locally

Run `pulsebridge-vault settings-diagnostic --json` on the Mac with access to the existing vault key. Use `--data-dir PATH` for a separate vault. The command opens a read-only snapshot and writes JSON to standard output. It needs no network access, phone permissions, or running server. It never creates a key, applies migrations or prints setting values.

Match a phone in `paired_phones` to a field’s `last_writer` using `device_hash`. Compare that field’s `value_hash` with the hashes in `conflict_history` to see which recorded value the vault kept. Treat the report as private because repeated hashes and timestamps reveal changes. The vault cannot confirm what a phone has applied without a report from that phone. See [settings diagnostic evidence and limits](docs/DATA_MODEL.md#settings-diagnostic).

---

## Backup, Restore & Full Vault Export

PulseBridge separates encrypted disaster-recovery backups from explicit, user-initiated full plaintext exports (which are themselves distinct from training-only exports):

- **Encrypted local backup:** `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` writes a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` containing SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
- **Verified clean-vault restore:** `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` verifies manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database or stored master key unless `--force` is passed), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export (CLI):** `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` creates the staging file with `0600` permissions before writing plaintext and refuses to overwrite an existing export unless `--force` is passed, exporting all vault data types: canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR (including Schema v6 `source_revision` fields), Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, `training_tombstones`, and `health_sample_tombstones`.
- **User-initiated full vault export (HTTP API):** `POST /api/v1/export/full` (owner-authenticated local/admin only) returns the same full JSON export with `Cache-Control: no-store` and records a counts-only audit event with zero health values or GPS coordinates.
- **Credential exclusion:** Plaintext full exports omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

---

## Documentation & Design Artifacts

| Document | Description |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | System topology, read-only health cutover, `hearth-dedupe`, legacy mirror collapse, offline triage conflicts, E2EE transport boundaries, and schema migration/rollback |
| [Canonical Data Model](docs/DATA_MODEL.md) | SQLCipher Schema v6 tables (`vault_cutover_state`, preserved legacy `mirror_components`, `dedupe_engine_state`, `raw_sleep_sessions`, `raw_hrv_samples`, `raw_rhr_samples`, `health_sample_tombstones`, `canonical_triage_*`), v2→v6 migration, and directional activity mappings |
| [API & E2EE Protocol](docs/API_SPEC.md) | Device enrollment, v2 authenticated E2EE framing, crash-safe read-only push, disabled outbox pull/ack cutover, canonical phone feed endpoints, offline triage conflict resolution, and Dashboard REST/SSE endpoints |
| [Native Sync Agents](docs/NATIVE_BRIDGES.md) | Swift iOS (read-only HealthKit + Hearth Fit) and Kotlin Android (read-only Health Connect + foreground route consent) native worker contracts |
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

### Upload latency release gate

Run from the repository root on the target Mac. The test creates a temporary
SQLCipher WAL database and uses only synthetic heart-rate samples. It needs
several GB of free space and no account, device, live vault or network relay.

```bash
HEARTHFIT_QA_ROWS=4800000 cargo test --locked --release --manifest-path vault/Cargo.toml -p pulsebridge-server --lib uploads_during_dashboard_refresh_and_phone_unlock -- --nocapture
```

The test sends 2,400 encrypted pages through the in-process phone relay router.
Every five seconds it requests three local dashboard refreshes, an analytics v2
overview and an authenticated phone pull to simulate unlock. Six concurrent
trends requests share a SQLite scan held open across the first two refreshes.
The run fails on a missing receipt, a non-200 response, an upload taking two
seconds or more, or a stored record count mismatch. The printed worst time
includes envelope creation and receipt verification. The separate
`slow_reports_leave_room_for_upload_and_auth_frames` test covers WebSocket
admission. These measurements exclude WAN latency and OS unlock time.

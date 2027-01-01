# PulseBridge Vault — System Architecture

## 1. Design Goals & Surface Responsibilities

The **Mac mini Vault** is the user-owned local system of record for combined **Hearth Fit** training logs and multi-source health history from **Apple Health (HealthKit)** and **Android Health Connect**:

- **The phones are read-only health clients:** Thin native Swift (iOS) and Kotlin (Android) agents request opt-in read permissions (workouts, passive activity, sleep, HRV, and resting heart rate), perform **zero writes, updates, or deletions** in Apple Health or Health Connect, maintain durable local SQLite/Room queues, and communicate with the Vault over mandatory v2 authenticated E2EE.
- **The Mac owns the encrypted Vault:** A single-binary Rust macOS menu bar application (`PulseBridge Vault.app`) owns the local `SQLCipher` Schema v6 database, macOS Keychain secrets, device pairing/revocation, the `hearth-dedupe` deduplication engine, local health summary calculations, offline conflict resolution, and outbound relay connectivity.
- **The Web Dashboard explains the data (separate from the phone feed):** One React 19 + TypeScript SPA served locally (LAN/Tailscale) or via owner-authenticated Cloudflare Static Assets + `VaultRelayDO` provides cross-device Overview, Dedupe & Triage Inbox, Dual-Workout Comparison Studio, and Minute-by-Minute Interval Audit. It is strictly isolated from the E2EE canonical phone feed.

---

## 2. Read-Only Health Cutover, Legacy Ledger & Honest Metrics

PulseBridge enforces a strict **read-only health cutover** across both mobile platforms and the Vault (`vault_cutover_state.outbound_health_writes = 'disabled'`):
- **Zero OS health-store writes:** Neither the iOS app nor the Android app writes, updates, or deletes workouts, routes, passive activity, sleep, HRV, or resting heart rate in Apple HealthKit or Android Health Connect. All unified history lives in the user-owned Mac mini Vault and reaches phones via the encrypted canonical feed.
- **Preserved legacy ledger tables:** `sync_targets` and `mirror_components` remain intact verbatim so previously mirrored destination local IDs stay traceable and collapse into their original `canonical_id` on re-read without deleting or duplicating on-device mirrors. On cutover (`enforce_readonly_cutover`), all pending (`acked_at IS NULL`) rows in `sync_outbox` are marked `acked_at = 'blocked:readonly_cutover'`, `GET /api/v1/sync/pull` always returns an empty operation list (`operations: []`, `has_more: false`), and `POST /api/v1/sync/ack` safely ignores legacy/stale ACKs without mutating state.
- **Opt-in read permissions:** Sleep sessions, HRV samples, and resting heart rate samples are requested strictly as opt-in read permissions alongside workouts and activity.
- **Missing data is never zero:** Unavailable measurements remain `null` / `None` end to end—never substituted with `0`. Local health summaries (readiness, sleep, strain, daily activity) are explicitly labeled as estimates (`is_estimate: true`) with input and source provenance; insufficient baseline history (< 7 valid days in the 28-day window) reports `not_enough_data` rather than fabricating a score.
- **Strict HRV method & device separation:** HRV baselines are grouped strictly by `(method, device_id)` (for example, RMSSD and SDNN readings are never combined into a single baseline).

---

## 3. Multi-Source Deduplication (`hearth-dedupe`)

The `hearth-dedupe` crate is integrated directly into the `vault/` Rust workspace (`crates/dedupe`, supporting `--no-default-features` for pure deterministic testing) and powers canonical deduplication alongside `crates/reconcile`:

### 3.1 Multi-Source Workouts (Any Number of Distinct Sources)
- **15-minute overlap window:** Overlapping workouts from any number of distinct sources (across ecosystems, wearables, phones, and originating apps tracked via `raw_workouts.originating_app` and `device_kind`) auto-merge deterministically when every pair in the component matches.
- **Fixed richness score & deterministic tie-breakers:** Each candidate workout is scored with a fixed, auditable richness function (sensor fidelity, HR/GPS stream completeness, duration/energy fields, device kind) with deterministic tie-breakers so identical inputs always choose the same canonical primary record while keeping every secondary raw source intact for comparison and audit.
- **Containment guard & non-destructive triage:** Ambiguous partial overlaps (such as a short walk nested inside a longer run) are routed to triage rather than auto-merged, and no raw record is ever deleted by deduplication.

### 3.2 Watch-First Passive Intervals & Unified Materialization (Vault-Only)
- **Boundary partitioning:** Preserve original raw intervals and partition overlapping observations at exact sample and policy boundaries (never imposing artificial 5-minute buckets).
- **Watch-first priority & versioned policy (`policy_versions`):** Wearable sensors (`tier = 1`) outrank phone sensors (`tier = 2`). Dual-watch overlap resolves via the immutable primary-watch policy active at that timestamp (`Policy v1`, `Policy v2`, …).
- **Per-ecosystem coverage tracking & deterministic integer remainder allocation:** Native coverage is tracked separately from canonical totals in `canonical_intervals` for audit visibility (with outbound OS exports disabled), and partitioned step counts use largest-remainder integer allocation so daily totals never drift or emit fractional steps.

### 3.3 Sleep Overlap Preserving Daytime Naps
- Multi-source overnight sleep sessions are reconciled deterministically without double-counting overlapping sleep windows, while distinct daytime naps remain preserved in the canonical sleep history and never inflate readiness overnight sleep.

---

## 4. Offline editing and duplicate recordings

When you edit the same field on two phones, the latest edit wins. Your Mac vault keeps the other value in history. Training sync tracks each field separately. The encrypted request includes the original edit time and a live clock sample for correcting device skew. Undoing a duplicate match does not delete either source.

Both phones can triage ambiguous workout clusters while offline. Triage decisions carry a serialized `base_revision` and idempotent `mutation_id`:
1. **Non-conflict path:** A decision submitted against the current revision updates `canonical_triage_decisions`, advances the Vault revision, and propagates via the canonical feed.
2. **Ambiguous matches.** When two proposals disagree about grouping overlapping source recordings and there is no clear winner, the Vault performs these steps in one SQLite transaction.
   - Reverts the tentative first decision back to unresolved triage (never deleting any original raw workout).
   - Persists an open `canonical_triage_conflicts` record containing both competing proposals and device attribution.
   - Exposes the unresolved triage state and open conflict with both proposals to **both phones** over `/api/v1/sync/canonical/feed`.
3. **Explicit resolution:** Either phone resolves the conflict via `POST /api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve`, converging both phones on the explicitly chosen canonical state.

---

## 5. Schema Evolution & Encrypted Rollback

The SQLCipher database uses strictly additive, backward-compatible migrations from **Schema v2 → v3 → v4 → v5 → v6 → v7 → v8**:
- **Schema v3:** Hearth Fit training tables (`training_gyms`, `training_routines`, `training_workouts`, `training_sets`, `training_preferences`, `training_reviews`, `healthkit_workout_links`, `migration_runs`).
- **Schema v4:** Serialized Vault revision counter, per-field revision tracking, deletion tombstones, and training sync conflicts (`vault_revision_state`, `training_entity_revisions`, `training_tombstones`, `sync_conflicts`, `training_sync_batches`, `triage_decision_log`).
- **Schema v5:** Additive deduplication, read-only health, and canonical triage conflict tables (`dedupe_engine_state`, `raw_sleep_sessions`, `raw_hrv_samples`, `raw_rhr_samples`, `canonical_triage_decisions`, `canonical_triage_conflicts`, `canonical_triage_mutations`) plus `raw_workouts.originating_app` and `raw_workouts.device_kind`.
- **Schema v6:** Durable tombstones (`health_sample_tombstones`) and `source_revision` guards for sleep, HRV, and RHR samples so delayed or stale uploads never resurrect deleted health samples.
- **Schema v7:** Hearth Fit per-date non-strength day plan overrides (`training_day_plan_overrides`).
- **Schema v8:** Shared Bevel-parity Health Read Set contract (`vault/contracts/health-read-set.json`), encrypted `raw_vital_samples` and `raw_body_samples` tables, extended provenance/timezone columns on `raw_activity_samples`/`raw_sleep_sessions`/`raw_hr_samples`, expanded multi-family `health_sample_tombstones`, fail-closed Phase A debug inventory (`GET /api/v1/sync/canonical/debug/health-inventory`), and Phase B Sleep/HRV/RHR detail routes (`GET /api/v1/sync/canonical/health/{sleep,hrv,rhr}`).
- **Encrypted rollback:** Pre-migration backups remain SQLCipher-encrypted (zero plaintext health or training data written to disk) and can be verified and restored losslessly if a rollback is ever needed.

---

## 6. Crash-Safe Sync, Legacy Mirror Collapse & Platform Compatibility

- **Durable local phone queues:** Both phone agents persist local SQLite/Room queues and upload with stable `batch_id` / `mutation_id` tokens so retries after dropped connections are idempotent.
- **Origin filtering & preserved legacy mirror collapse:** iOS ignores `bundleIdentifier == com.pulsebridge.ios` and Android ignores `dataOrigin.packageName == com.pulsebridge.android` for legacy pre-cutover mirrors. During read-only ingestion, `lookup_mirrored_canonical_id` resolves any re-read legacy `mirror_components.destination_local_id` back to its original `sync_targets.canonical_id`, collapsing re-reads with zero duplicates (`collapsed_mirrors`).
- **Deletion classification & tombstones:** Deleted-object notifications are classified (`source_deletion`, `expected_mirror_retraction`, `user_deleted_mirror`, `version_replacement`, `unknown_deletion`) and guarded by revisioned tombstones (`tombstones` and `health_sample_tombstones`) so delayed pushes or Stage-2 GPS route uploads cannot resurrect deleted records. Empty HealthKit query results are never treated as deletions because HealthKit intentionally hides read-denial status.
- **Hearth Fit compatibility (read-only Apple Health consumer):** Both PulseBridge and Hearth Fit operate strictly read-only (`toShare: []`). Canonical strength normalization preserves `.traditionalStrengthTraining`, `.functionalStrengthTraining`, and `.coreTraining`, and any pre-existing Apple Health `HKWorkout` UUIDs and `mirror_components` mappings remain untouched so existing Hearth Fit private review links stay valid.
- **Stage-2 Android GPS route enrichment (Vault-only):** Foreground consent uses AndroidX `ExerciseRouteRequestContract()` / `ACTION_REQUEST_EXERCISE_ROUTE`; consented routes upload read-only to the Vault via `POST /api/v1/workouts/{id}/route` without replacing parent workout identities or writing to Apple Health.
- **Platform metric fidelity:** Google Health total calories are never substituted for active calories; Apple Health pause events, active vs. elapsed duration, and active energy are preserved honestly on read-only ingest.

---

## 7. Security, Privacy & Transport Boundaries

- **At rest on Mac mini:** `SQLCipher` AES-256 WAL on local APFS SSD (never network-mounted), single serialized writer, `PRAGMA foreign_keys = ON`. Master key and device keys live in **macOS Keychain** (`keyring`), with `export-recovery-key` and encrypted-only backups excluding plaintext keys.
- **Encrypted local backup & clean-vault restore:**
  - `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` creates a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
  - `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` validates manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database or stored master key unless `--force` is set), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export:** Separate and explicit from training-only exports, available via CLI (`pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]`, creating the staging file with `0600` permissions before writing plaintext and refusing to overwrite an existing export unless `--force` is set) and owner-authenticated local/admin HTTP API (`POST /api/v1/export/full`, requiring owner auth, returning `Cache-Control: no-store`, and logging a counts-only audit event with zero health values or GPS coordinates). Exports include all vault data types (canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR with `source_revision`, Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, `training_tombstones`, and `health_sample_tombstones`) while strictly omitting `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.
- **Device enrollment & mandatory v2 authenticated E2EE:** Pairing scans an ephemeral QR / short verification code from the Mac Menu Bar Vault, exchanging `X25519` public keys and minting a revocable 256-bit device token bound server-side to `(device_id, ecosystem)`. Canonical feed requests and responses use sender-authenticated Noise-IK dual-DH v2 E2EE (`X25519` + `HKDF-SHA256` + `XChaCha20-Poly1305`).
- **Strict transport isolation & disclosure:**
  - **Canonical Phone Feed (`/api/v1/sync/canonical/*`) ↔ Mac Vault:** Always classified under the phone E2EE sync path. Both the Cloudflare Worker relay edge (`vault/cloud/src/index.ts`) and the Vault reject requests without device Bearer auth (`401`), reject plaintext `POST` bodies (`415 e2ee_required`), reject `x-pulsebridge-owner-token` or dashboard tokens (`403 dashboard_path_forbidden`), and hard-block `/api/v1/canonical*` and `/api/v1/dashboard/canonical*` (`403 dashboard_path_forbidden`). Cloudflare `VaultRelayDO` relays opaque ciphertext only and stores zero health records.
  - **Web Dashboard ↔ Mac Vault:** Supports **Direct LAN / Tailscale** (zero third-party transit) and owner-authenticated **Cloudflare `VaultRelayDO`** (`DASHBOARD_ACCESS_TOKEN`, TLS terminates at Cloudflare edge with zero persistence at rest, `Cache-Control: no-store`, zero payload logging)—strictly separate from the canonical phone feed.
  - **Downstream OS health stores:** Under the read-only health cutover, PulseBridge writes, updates, and deletes **zero** records in Apple HealthKit or Android Health Connect. Any pre-existing legacy mirrored records retained on device remain subject to Apple iCloud Health and Google Health account sync policies.

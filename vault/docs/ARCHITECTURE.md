# PulseBridge v2 — System Architecture

## 1. Design Goals & Surface Responsibilities

PulseBridge connects **iPhone Duo + Apple Watch Ultra 3** (Apple HealthKit, plus read-only consumer **Hearth Fit**) and **Google Pixel + Fitbit Air** (Android Health Connect / Google Health) through a local-first **Mac mini Menu Bar Vault**:

- **The phones operate the read-only bridge:** Thin native Swift (iOS) and Kotlin (Android) agents natively own read-only OS health permissions, background scheduling, durable local queues, and E2EE upload transport—with zero writes, updates, or deletions to Apple Health or Health Connect.
- **The Mac controls the Vault:** A single-binary Rust macOS menu bar application (`PulseBridge Vault.app`) owns encrypted `SQLCipher` storage, macOS Keychain secrets, device pairing/revocation, the reconciliation & comparison engines, and outbound relay connectivity.
- **The Web Dashboard explains the data:** One React 19 + TypeScript SPA served locally (LAN/Tailscale) and via Cloudflare Static Assets + `VaultRelayDO` provides cross-device Overview, Dedupe & Triage Inbox, Dual-Workout Comparison Studio, and Minute-by-Minute Interval Audit.

---

## 2. Crash-Safe Read-Only Ingest Protocol & Cutover Model

### 2.1 Read-Only Cutover & Preserved Legacy Ledger Tables
Outbound writes to Apple Health and Health Connect are permanently disabled (`vault_cutover_state.outbound_health_writes = 'disabled'`). The v2 ledger tables remain intact for idempotent upgrade safety and legacy mirror identity preservation:

1. **`sync_targets`:** Preserved verbatim across the read-only cutover so previously mirrored canonical IDs stay traceable; no new outbound targets are dispatched.
2. **`sync_outbox`:** Append-only legacy delivery log. On cutover (`enforce_readonly_cutover`), all pending (`acked_at IS NULL`) rows are marked `acked_at = 'blocked:readonly_cutover'`, and ingestion/reconciliation emits zero new outbox entries.
3. **`mirror_components`:** Preserved verbatim to map any previously mirrored destination local IDs (`workout`, `route`, `active_energy`, `distance`, `heart_rate`) back to their originating canonical records without deleting or duplicating on-device mirrors.

### 2.2 Durable Local Queues & Cutover Enforcement
Both phone agents persist a durable local queue for read-only delta uploads:
- **Origin push:** Atomically store the fetched HealthKit/Health Connect page and next anchor/change token locally; upload with a stable `batch_id` so retries after lost responses are idempotent.
- **Outbound pull & apply disabled:** `GET /api/v1/sync/pull` always returns an empty operation list (`operations: []`, `has_more: false`), `POST /api/v1/sync/ack` safely ignores legacy/stale ACKs without mutating state, and mobile executors block any queued legacy `upsert` or `retract` operations with zero OS health store writes or deletions.

---

## 3. Legacy Mirror Collapse & Deletion Provenance

Duplicate ingestion and deletion resurrection are prevented across four layers:
1. **Origin filtering on read:** iOS ignores `bundleIdentifier == com.pulsebridge.ios`; Android ignores `dataOrigin.packageName == com.pulsebridge.android` for legacy pre-cutover mirrors.
2. **Preserved legacy mirror identity collapse:** During read-only ingestion, `lookup_mirrored_canonical_id` resolves any re-read legacy `mirror_components.destination_local_id` (including `<recordId>:<idx>` multi-sample HR children) back to its original `sync_targets.canonical_id`, collapsing re-reads with zero duplicates (`collapsed_mirrors`).
3. **Origin & mirror identity index:** Each phone and the Vault preserve their durable mapping of native record IDs vs. legacy PulseBridge mirror component IDs without modifying on-device records.
4. **Classified deletion handling:** Deleted-object notifications are classified as `source_deletion`, `expected_mirror_retraction`, `user_deleted_mirror` (honoring user removal of a legacy mirror without deleting the originating workout in the Vault), `version_replacement`, or `unknown_deletion`. Revisioned tombstones prevent delayed stale pushes or route uploads from resurrecting deleted workouts. Empty HealthKit query results are never treated as deletions because HealthKit intentionally hides read-denial status.

---

## 4. Interval Reconciliation & Unified Canonical Materialization

### 4.1 Canonical Totals & Coverage Accounting (Vault-Only)
Reconciliation runs strictly inside the Vault to produce a single unified history without exporting back to OS health stores:
1. **Boundary partitioning:** Preserve original raw intervals and partition overlapping observations at exact sample and policy boundaries (never imposing artificial 5-minute buckets).
2. **Versioned primary-watch policy (`policy_versions`):** Store immutable effective timestamps (`Policy v1`, `Policy v2`, …) so historical decisions remain auditable after switching primary watches. Watch sensors (`tier = 1`) outrank phone sensors (`tier = 2`); dual-watch overlap resolves via the policy active at that timestamp.
3. **Per-ecosystem coverage tracking:** Compute native coverage for Apple Health and Health Connect separately from the canonical unified selection for audit visibility (`canonical_intervals`). Outbound destination exports are permanently disabled under read-only cutover.
4. **Deterministic integer remainder allocation:** When partitioning step intervals across sub-boundaries, use largest-remainder integer allocation so totals never drift or emit fractional steps.

### 4.2 Unified Workout + Passive Materialization
A single Vault-side reconciliation pass per metric prevents double-counting between workout-associated samples and passive activity intervals:
- Workout-associated energy, distance, and HR intervals are accounted for alongside passive intervals in canonical daily totals.
- Canonical views recompute whenever workouts are paired, unpaired, enriched with Stage-2 GPS, or deleted, without emitting outbound health writes.

---

## 5. Dual-Workout Pairing & Containment Guard

Naive overlap (`overlap / min(dur_A, dur_B) >= 0.50`) causes false positives when a short cooldown overlaps a longer workout. v2 requires:
1. **Bidirectional overlap:** Check overlap against **both** intervals (`overlap / dur_A` and `overlap / dur_B`), using elapsed intervals consistently and comparing active duration separately.
2. **Strict directional compatibility:** Only compatible workout subtypes pair automatically (no automatic pairing of fallback `other` workouts or mismatched strength/core vs. walking).
3. **Reciprocal best match + uniqueness:** Both workouts must mutually select each other as best match, enforced by partial unique indexes (at most one active pair per workout) and a separate `manual_unpair_rules` table so user unpair decisions persist.
4. **Ambiguous containment → Triage Inbox:** Partial containment (e.g., 14-minute walk inside a 52-minute run) is held in the **Dedupe & Triage Inbox** for explicit non-destructive user review (`Keep separate` vs. `Pair recordings`).

---

## 6. Platform Guardrails & Hearth Fit Integration

### 6.1 Hearth Fit Compatibility (Read-Only Apple Health Consumer)
**Hearth Fit** (`gu-xie/hearth-fit`) is a local-first iOS strength-logging app that reads Apple Health workouts (`toShare: []`), links strength sessions overlapping ≥ 60% of the longer interval, and keys private workout reviews to the HealthKit workout `UUID`:
- Both PulseBridge and Hearth Fit operate strictly read-only (`toShare: []`) and perform zero writes, updates, or deletions in Apple Health.
- Canonical strength normalization preserves `.traditionalStrengthTraining`, `.functionalStrengthTraining`, and `.coreTraining` subtypes consistently across Vault analytics and Hearth Fit mapping.
- **Preserved legacy `HKWorkout` UUIDs:** Any previously mirrored Apple Health workouts and `mirror_components` mappings are kept intact untouched on device so existing Hearth Fit private review links remain valid.

### 6.2 Independent Stage-2 GPS Route Enrichment (Vault-Only)
- **Android:** Foreground consent uses AndroidX `ExerciseRouteRequestContract()` / `ACTION_REQUEST_EXERCISE_ROUTE`. Before foreground approval, the UI shows a privacy-locked placeholder, and consented routes upload read-only to the Mac mini Vault via `POST /api/v1/workouts/{id}/route`.
- **iOS:** Under read-only cutover, Stage-2 Android routes are stored in the Vault for Dashboard and Comparison Studio analytics only and are never written to Apple Health.

### 6.3 Google Health Capability Asymmetry & Apple Health Read-Only Fidelity
- **Google Health ↔ Health Connect:** Google Health writes total calories (not active calories) and does not guarantee third-party `ExerciseRoute` or `ElevationGained` availability. PulseBridge preserves source-honest fields on read-only ingest and never substitutes total calories for active calories.
- **Apple Health:** Preserve pause events, active vs. elapsed duration, and truthfully reported active energy on read-only ingest without mutating Apple Health or Activity Ring stores.

---

## 7. Security, Privacy & Transport Boundaries

- **At rest on Mac mini:** `SQLCipher` AES-256 WAL on local APFS SSD (never network-mounted), single serialized writer, `PRAGMA foreign_keys = ON`. Master key and device tokens stored in **macOS Keychain** (`keyring`), with `export-recovery-key` and encrypted-only backups excluding plaintext keys.
- **Encrypted local backup & clean-vault restore:**
  - `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` creates a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
  - `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` validates manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database unless `--force` is set), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export:** Separate and explicit from training-only exports, available via CLI (`pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--json]`, writing atomic `0600` JSON) and owner-authenticated local/admin HTTP API (`POST /api/v1/export/full`, requiring owner auth, returning `Cache-Control: no-store`, and logging a counts-only audit event with zero health values or GPS coordinates). Exports include all vault data types (canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR, Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, and `training_tombstones`) while strictly omitting `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.
- **Device enrollment & E2EE:** Pairing scans an ephemeral QR / short verification code from the Mac Menu Bar Vault, exchanging `X25519` public keys and minting a revocable 256-bit device token bound server-side to `(device_id, ecosystem)`. Phone sync payloads are encrypted end-to-end with `XChaCha20-Poly1305` before crossing `VaultRelayDO`.
- **Transparent transport disclosure:**
  - **Phone Sync ↔ Mac Vault:** End-to-end encrypted (`X25519` + `XChaCha20-Poly1305`); Cloudflare `VaultRelayDO` relays opaque ciphertext only and stores zero health records.
  - **Web Dashboard ↔ Mac Vault:** Supports **Direct LAN / Tailscale** (zero third-party transit) and **Cloudflare `VaultRelayDO`** (TLS terminates at Cloudflare edge with zero persistence at rest; `Cache-Control: no-store`, zero payload logging).
  - **Downstream OS health stores:** Under the read-only health cutover, PulseBridge writes, updates, and deletes **zero** records in Apple HealthKit or Android Health Connect. Any pre-existing legacy mirrored records retained on device remain subject to Apple iCloud Health and Google Health account sync policies.

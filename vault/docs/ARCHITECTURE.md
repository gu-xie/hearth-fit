# PulseBridge v2 — System Architecture

## 1. Design Goals & Surface Responsibilities

PulseBridge connects **iPhone Duo + Apple Watch Ultra 3** (Apple HealthKit, plus read-only consumer **Hearth Fit**) and **Google Pixel + Fitbit Air** (Android Health Connect / Google Health) through a local-first **Mac mini Menu Bar Vault**:

- **The phones operate the bridge:** Thin native Swift (iOS) and Kotlin (Android) agents natively own OS health permissions, background scheduling, durable local queues, E2EE transport, and echo-safe writes.
- **The Mac controls the Vault:** A single-binary Rust macOS menu bar application (`PulseBridge Vault.app`) owns encrypted `SQLCipher` storage, macOS Keychain secrets, device pairing/revocation, the reconciliation & comparison engines, and outbound relay connectivity.
- **The Web Dashboard explains the data:** One React 19 + TypeScript SPA served locally (LAN/Tailscale) and via Cloudflare Static Assets + `VaultRelayDO` provides cross-device Overview, Dedupe & Triage Inbox, Dual-Workout Comparison Studio, and Minute-by-Minute Interval Audit.

---

## 2. Crash-Safe Sync Protocol & Delivery Model

### 2.1 Separating Desired State from Delivery Ordering
v1 combined mutable sync state with an `after_seq` cursor, which could hide retractions or updates on previously synced rows. v2 separates three explicit tables:

1. **`sync_targets`:** Current desired state (`upsert` | `retract`), `desired_revision`, `applied_revision`, and canonical content hash per `(entity_type, canonical_id, target_ecosystem)`.
2. **`sync_outbox`:** Append-only, immutable delivery log with strictly monotonic `seq` numbers. Every desired-state transition writes a new outbox entry inside the same SQLite transaction as ingestion and reconciliation.
3. **`mirror_components`:** Tracks every individual destination object (`workout`, `route`, `active_energy`, `distance`, `heart_rate`) with its own deterministic sync identifier, destination local ID, desired/applied revision, and deletion state.

### 2.2 Durable Local Queues & Revision-Checked ACKs
Both phone agents persist a local SQLite/Room inbox and outbox:
- **Origin push:** Atomically store the fetched HealthKit/Health Connect page and next anchor/change token locally; upload with a stable `batch_id` so retries after lost responses are idempotent.
- **Destination pull & apply:** Pull bounded batches (limited by both record count and compressed byte budget), apply component writes via per-component journals, and ACK the exact `(outbox_seq, target_id, applied_revision, component_ids)` — rejecting stale ACKs and stale Stage-2 route uploads against newer revisions or tombstones.

---

## 3. Loop Prevention & Deletion Provenance

Echo loops and deletion resurrection are prevented across four layers:
1. **Origin filtering on read:** iOS ignores `bundleIdentifier == com.pulsebridge.ios`; Android ignores `dataOrigin.packageName == com.pulsebridge.android`.
2. **Deterministic component identifiers on write:** Every written object carries a stable per-component `HKMetadataKeySyncIdentifier` / `clientRecordId` and monotonic version.
3. **Origin & mirror identity index:** Each phone and the Vault maintain a durable mapping of native record IDs vs. PulseBridge-owned mirror component IDs.
4. **Classified deletion handling:** Deleted-object notifications are classified as `source_deletion`, `expected_mirror_retraction`, `user_deleted_mirror` (honored without automatic resurrection unless explicitly reset), `version_replacement`, or `unknown_deletion`. Revisioned tombstones prevent delayed stale pushes or route uploads from resurrecting deleted workouts. Empty HealthKit query results are never treated as deletions because HealthKit intentionally hides read-denial status.

---

## 4. Interval Reconciliation & Unified Materialization

### 4.1 Separating Canonical Totals from Destination Exports
Foreign-won passive windows are **not** automatically safe to export—if both watches recorded the same window, the destination ecosystem already has native coverage:
1. **Boundary partitioning:** Preserve original raw intervals and partition overlapping observations at exact sample and policy boundaries (never imposing artificial 5-minute buckets).
2. **Versioned primary-watch policy (`policy_versions`):** Store immutable effective timestamps (`Policy v1`, `Policy v2`, …) so historical decisions remain auditable after switching primary watches. Watch sensors (`tier = 1`) outrank phone sensors (`tier = 2`); dual-watch overlap resolves via the policy active at that timestamp.
3. **Independent destination coverage check:** Compute native coverage for Apple Health and Health Connect separately from the canonical unified selection. Export **only genuinely uncovered intervals** (`gap_fill`) and suppress exports where destination-native coverage exists.
4. **Deterministic integer remainder allocation:** When partitioning step intervals across sub-boundaries, use largest-remainder integer allocation so totals never drift or emit fractional steps.

### 4.2 Unified Workout + Passive Materialization
A single materialization planner per `(destination, metric)` prevents double-counting between workout-associated samples and independent passive activity exports:
- Workout-associated energy, distance, and HR intervals are subtracted from independent passive export intervals.
- Materialization recomputes whenever workouts are paired, unpaired, enriched with Stage-2 GPS, or deleted.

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
- Preserve exact `.traditionalStrengthTraining`, `.functionalStrengthTraining`, and `.coreTraining` subtypes when mirroring Android strength workouts.
- Attach workout-associated active energy (when truthfully available—never fabricated from total calories) and HR samples so `HKWorkout.statistics(for:)` works cleanly.
- **Keep parent `HKWorkout` UUIDs stable:** Never replace an existing `HKWorkout` merely to attach a Stage-2 GPS route.

### 6.2 Independent Stage-2 GPS Route Enrichment
- **Android:** Foreground consent uses AndroidX `ExerciseRouteRequestContract()` / `ACTION_REQUEST_EXERCISE_ROUTE`. Before foreground approval, the UI shows a privacy-locked placeholder. Unrelated session updates preserve existing routes.
- **iOS:** Stage-2 GPS routes are attached or updated independently via `HKWorkoutRouteBuilder` with a dedicated route sync identifier and version, keeping the parent `HKWorkout` intact.

### 6.3 Google Health Capability Asymmetry & Apple Activity Rings
- **Google Health ↔ Health Connect:** Google Health writes total calories (not active calories) and does not guarantee reading back third-party `ExerciseRoute` or `ElevationGained`. PulseBridge tracks store write, store read-back, and downstream visibility independently and never substitutes total calories for active calories.
- **Apple Activity Rings:** Preserve pause events and active vs. elapsed duration; account for Move, Exercise, and Stand hour contributions; allow workouts to import cleanly without faking active energy when unavailable.

---

## 7. Security, Privacy & Transport Boundaries

- **At rest on Mac mini:** `SQLCipher` AES-256 WAL on local APFS SSD (never network-mounted), single serialized writer, `PRAGMA foreign_keys = ON`. Master key and device tokens stored in **macOS Keychain** (`keyring`), with `export-recovery-key` and encrypted-only backups excluding plaintext keys.
- **Encrypted local backup & clean-vault restore:**
  - `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` creates a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
  - `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` validates manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database or stored master key unless `--force` is set), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export:** Separate and explicit from training-only exports, available via CLI (`pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]`, creating the staging file with `0600` permissions before writing plaintext and refusing to overwrite an existing export unless `--force` is set) and owner-authenticated local/admin HTTP API (`POST /api/v1/export/full`, requiring owner auth, returning `Cache-Control: no-store`, and logging a counts-only audit event with zero health values or GPS coordinates). Exports include all vault data types (canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR, Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, and `training_tombstones`) while strictly omitting `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.
- **Device enrollment & E2EE:** Pairing scans an ephemeral QR / short verification code from the Mac Menu Bar Vault, exchanging `X25519` public keys and minting a revocable 256-bit device token bound server-side to `(device_id, ecosystem)`. Phone sync payloads are encrypted end-to-end with `XChaCha20-Poly1305` before crossing `VaultRelayDO`.
- **Transparent transport disclosure:**
  - **Phone Sync ↔ Mac Vault:** End-to-end encrypted (`X25519` + `XChaCha20-Poly1305`); Cloudflare `VaultRelayDO` relays opaque ciphertext only and stores zero health records.
  - **Web Dashboard ↔ Mac Vault:** Supports **Direct LAN / Tailscale** (zero third-party transit) and **Cloudflare `VaultRelayDO`** (TLS terminates at Cloudflare edge with zero persistence at rest; `Cache-Control: no-store`, zero payload logging).
  - **Downstream ecosystems:** Records written to Apple HealthKit or Android Health Connect are subject to Apple iCloud Health and Google Health account sync policies.

# PulseBridge Vault — Canonical Data Model (Schema v6)

Engine: **SQLCipher AES-256** (`rusqlite` with `bundled-sqlcipher-vendored-openssl`) on local APFS SSD with `PRAGMA journal_mode = WAL`, `PRAGMA foreign_keys = ON`, `PRAGMA busy_timeout = 5000`, and a single serialized writer.

---

## 1. Entity Relationship Diagram

```mermaid
erDiagram
    devices ||--o{ raw_activity_samples : originates
    devices ||--o{ raw_workouts : originates
    devices ||--o{ raw_sleep_sessions : originates
    devices ||--o{ raw_hrv_samples : originates
    devices ||--o{ raw_rhr_samples : originates
    devices ||--o{ sync_batches : submits
    policy_versions ||--o{ canonical_intervals : governs
    raw_workouts ||--o| workout_streams : contains
    raw_workouts ||--o{ workout_pairs : "ios or android"
    workout_pairs ||--o| comparison_reports : produces
    training_workouts ||--o{ training_sets : contains
    training_workouts ||--o{ training_reviews : receives
    canonical_triage_decisions ||--o{ canonical_triage_conflicts : "conflicts on offline race"
    canonical_triage_decisions ||--o{ canonical_triage_mutations : tracks
    sync_targets ||--o{ sync_outbox : emits
    sync_targets ||--o{ mirror_components : tracks
```

---

## 2. Core Tables (`crates/core/migrations/0001_initial.sql`)

### 2.1 `devices` & `pairing_sessions`
| Table | Key Columns | Notes |
|---|---|---|
| `devices` | `id PK`, `ecosystem`, `device_tier` (`watch`\|`phone`\|`unknown`\|`manual`), `display_name`, `hardware_match_hints JSON`, `api_token_hash`, `e2ee_public_key_hex`, `revoked_at`, `last_ack_at` | Per-phone bearer token stored as SHA-256 digest only; `ecosystem` bound server-side |
| `pairing_sessions` | `code_hash PK`, `device_name_hint`, `vault_public_key_hex`, `expires_at`, `consumed_at` | Ephemeral 5-minute pairing codes for QR enrollment |

### 2.2 `policy_versions`
Immutable effective-interval history for primary-watch selection:
- `version INTEGER PK` (`1`, `2`, …)
- `primary_watch_id TEXT NOT NULL`
- `effective_from TEXT NOT NULL` (RFC 3339 UTC)
- `created_at TEXT NOT NULL`
- `note TEXT`

### 2.3 `raw_activity_samples` & `raw_hr_samples`
- `raw_activity_samples`: `id PK`, `ecosystem`, `origin_record_id`, `device_id`, `metric_type` (`steps` \| `active_calories_kcal` \| `total_calories_kcal` \| `distance_walk_run_m` \| `distance_cycling_m` \| `distance_swimming_m`), `start_time`, `end_time`, `start_zone_offset_sec`, `end_zone_offset_sec`, `tz_name`, `int_value` (exact integer steps), `real_value`, `recording_method`, `source_revision`, `is_deleted`, `ingested_at`. `UNIQUE(ecosystem, origin_record_id)`.
- `raw_hr_samples`: Timestamped child heart-rate observations (`sample_time`, `bpm`, `workout_origin_id NULLABLE`, `ecosystem`, `origin_record_id`, `device_id`), faithfully preserving Health Connect multi-sample `HeartRateRecord` series.

### 2.4 `raw_workouts` & `workout_streams`
- `raw_workouts`: `id PK`, `ecosystem`, `origin_record_id`, `device_id`, `originating_app` (added in Schema v5 for multi-source app provenance), `device_kind` (added in Schema v5 to distinguish watches, phones, and external sensors during `hearth-dedupe` scoring), `raw_activity_type`, `canonical_subtype` (preserving `.traditionalStrengthTraining`, `.functionalStrengthTraining`, `.coreTraining`), `is_indoor BOOLEAN`, `title`, `start_time`, `end_time`, `start_zone_offset_sec`, `end_zone_offset_sec`, `elapsed_duration_sec`, `active_duration_sec`, `reported_distance_m`, `gps_distance_m`, `active_calories_kcal` (nullable—never filled from total calories), `total_calories_kcal`, `avg_hr_bpm`, `max_hr_bpm`, `elevation_gain_m`, `route_status` (`complete` \| `pending_foreground_consent` \| `none`), `route_revision INTEGER`, `sync_version INTEGER`, `source_revision`, `is_deleted`, `ingested_at`. `UNIQUE(ecosystem, origin_record_id)`.
- `workout_streams`: `workout_id PK`, `hr_samples_json` (or zstd blob), `gps_points_json` (or zstd blob), `splits_json`, `pause_intervals_json`, `route_revision`, `stream_sha256`, `updated_at`.

### 2.5 `workout_pairs` & `manual_unpair_rules`
- `workout_pairs`: `id PK`, `ios_workout_id`, `android_workout_id`, `match_status` (`auto_matched` \| `manual_paired` \| `needs_review`), `overlap_a_ratio`, `overlap_b_ratio`, `created_at`, `updated_at`.
  - **Partial unique indexes** enforce at most one active pair per `ios_workout_id` and per `android_workout_id` where `match_status IN ('auto_matched', 'manual_paired')`.
- `manual_unpair_rules`: `(ios_workout_id, android_workout_id) PK`, `created_at`, `reason` — prevents auto-re-pairing after explicit user unpair.

### 2.6 `canonical_intervals`
Boundary-partitioned reconciled passive intervals (no forced 5-minute buckets):
- `id PK`, `metric_type`, `start_time`, `end_time`, `policy_version`, `winning_ecosystem`, `winning_device_id`, `int_value`, `real_value`, `is_estimated BOOLEAN`, `coverage_ios BOOLEAN`, `coverage_android BOOLEAN`, `export_ios TEXT` (`none` \| `gap_fill` \| `suppressed_native` \| `suppressed_workout`), `export_android TEXT`, `competing_json`, `updated_at`.
- After the read-only health cutover, `export_ios` and `export_android` remain in the schema for audit/backward compatibility only; outbound exports to Apple Health and Health Connect are disabled.

### 2.7 `vault_cutover_state`, `sync_targets`, `sync_outbox`, `mirror_components`, `tombstones`
- **`vault_cutover_state`:** Singleton row (`id = 1`) enforcing `outbound_health_writes = 'disabled'`, `cutover_version` (`m1-readonly-cutover-v1`), `blocked_outbox_ops`, `preserved_mirror_components`, `preserved_sync_targets`, `first_enforced_at`, and `last_verified_at`.
- **`sync_targets` (preserved read-only):** `id PK`, `entity_type` (`interval` \| `workout` \| `route`), `canonical_id`, `target_ecosystem`, `desired_state` (`upsert` \| `retract`), `desired_revision INTEGER`, `applied_revision INTEGER`, `content_hash TEXT`, `state`, `updated_at`. `UNIQUE(entity_type, canonical_id, target_ecosystem)`. Preserved verbatim across cutover so legacy mirror lookups resolve cleanly; no new outbound targets are dispatched.
- **`sync_outbox` (legacy blocked):** `seq INTEGER PK AUTOINCREMENT`, `target_id FK`, `target_ecosystem`, `op_kind` (`upsert` \| `retract`), `desired_revision`, `payload_json`, `created_at`, `acked_at`. On cutover, all pending (`acked_at IS NULL`) rows are marked `acked_at = 'blocked:readonly_cutover'`, and no new outbox entries are emitted.
- **`mirror_components` (preserved read-only):** `id PK`, `target_id FK`, `component_kind` (`workout` \| `route` \| `active_energy` \| `distance` \| `heart_rate` \| `steps`), `sync_identifier TEXT UNIQUE`, `destination_record_type`, `destination_local_id`, `desired_revision`, `applied_revision`, `content_hash`, `is_deleted BOOLEAN`, `updated_at`. Preserved verbatim so previously mirrored on-device records stay untouched, collapse into their originating `canonical_id` on re-read, and retain deletion classification.
- **`tombstones`:** `(ecosystem, entity_type, origin_record_id) PK`, `classification` (`source_deletion` \| `expected_mirror_retraction` \| `user_deleted_mirror` \| `version_replacement` \| `unknown_deletion`), `revision INTEGER`, `deleted_at`.

### 2.8 `comparison_reports` & `audit_log`
- `comparison_reports`: `pair_id PK`, `algo_version`, `ios_sync_version`, `android_sync_version`, `route_revision`, `summary_json`, `hr_analysis_json`, `gps_analysis_json`, `splits_json`, `computed_at`.
- `audit_log` & `secrets`: `secrets` uses `HKDF-SHA256` + `XChaCha20-Poly1305` (AAD-bound); `audit_log` records sanitized operational events with zero raw secrets or health coordinates.

---

## 3. Hearth Fit training and sync history

Schema v11 adds `training_field_edits` for the latest normalized edit time, device and mutation per field. Concurrent same-field edits keep both values in `sync_conflicts` with the winning value marked resolved.

- **Schema v3 (`0003_hearthfit_training.sql`):** Adds user-owned training tables (`training_gyms`, `training_routines`, `training_workouts`, `training_sets`, `training_preferences`, `training_reviews`), `healthkit_workout_links` (linking imported workouts to canonical IDs and training logs), and `migration_runs` (recording migration fingerprints and version transitions).
- **Schema v4 (`0004_sync_conflicts.sql`):** Adds serialized Vault revision tracking (`vault_revision_state`), per-field revision metadata (`training_entity_revisions`), deletion tombstones (`training_tombstones`), field-level conflict persistence (`sync_conflicts`), idempotent sync batch logs (`training_sync_batches`), and `triage_decision_log`.

### Settings diagnostic

The local CLI reads one committed SQLCipher snapshot on schema v11. It creates no tables, writes no audit or report files, and exposes no HTTP or relay endpoint.

- `paired_phones` lists active phone identifiers as keyed hashes. A UUID-backed identifier also has a six-character suffix. A previous writer may no longer be paired.
- `vault_fields` covers synced preferences and preference deletions. Each field has a keyed identifier, a fixed label where recognized, the last writer, the published revision and the modification time. Deletions omit the old value and have a null hash. An object such as a strength profile also has hashes for its top-level members. Those members share the parent revision. A republished winner may have a newer revision with the same normalized edit time.
- `conflict_history` attributes the accepted and incoming hashes to the observed writers. `resolution_matches_choice` checks whether the stored resolution hash matches the side recorded as the winner. A custom or unresolved choice has no side to check. `latest_edit_verified` is null because the losing edit clock is unavailable. Commit order alone cannot establish edit order. All timestamps are UTC epoch milliseconds, with missing information represented by null.

The vault derives a dedicated key using HKDF-SHA256 with the context `hearth-fit/settings-diagnostic/v1`. HMAC-SHA256 inputs separate field IDs, device IDs, values and object members. Value hashes cover the field identity and typed JSON with sorted object keys. Array order matters. Equal values for the same field can be compared across writers within the same vault. Free-form identifiers, mutation IDs, plaintext preferences and the key stay out of the output.

#### What phones would need to report

`device_snapshots` is unavailable today. A writer identifies the source of a stored edit. Even a successful push does not establish that the phone subsequently applied a pull. To check convergence, each authenticated phone would need to send an encrypted, fresh receipt after applying a sync. Include a snapshot time, the applied vault revision, and each field’s identifier, applied revision, deletion state and a keyed hash of its actual local value. A pending offline edit must be distinguished from an applied revision. Use a separate per-device comparison key shared over the paired encrypted channel, never the vault master key. The vault can recompute the same hash locally for that device.

To independently verify latest-edit-wins, retain both competing normalized edit times, base revisions and the device and mutation tie-break order at resolution. Phones must supply their original edit times and send-time clock samples. A later snapshot alone cannot reconstruct that history.

---

## 4. Schema v5 & v6 Additive Tables (`hearth-dedupe`, Read-Only Health, Revisions & Canonical Triage Conflicts)

Schemas v5 and v6 are strictly additive on top of v2 → v3 → v4 and preserve full backward-compatible migration with encrypted SQLCipher pre-migration backup and verified rollback:

| Table / Columns | Purpose & Guarantees |
|---|---|
| `raw_workouts.originating_app`, `raw_workouts.device_kind` | Additive source provenance columns used by `hearth-dedupe` for multi-source clustering (any number of distinct sources), richness scoring, and deterministic tie-breakers. |
| `dedupe_engine_state` | Persists `hearth-dedupe` engine state, schema/algorithm version, and revisioned canonical deduplication state across restarts. |
| `raw_sleep_sessions` | Read-only opt-in sleep sessions (`asleep_duration_ms`, `in_bed_duration_ms`, sleep stages, timezone offsets, `source_revision`, device/source provenance). Supports multi-source overlap reconciliation while preserving distinct daytime naps; missing fields remain `NULL`, never `0`. |
| `raw_hrv_samples` | Read-only opt-in HRV observations storing explicit measurement method (e.g. `rmssd` vs. `sdnn`), `device_id`, and `source_revision` (Schema v6) so 28-day baselines stay strictly separated per `(method, device_id)`. |
| `raw_rhr_samples` | Read-only opt-in resting heart rate samples with device/source provenance, `source_revision` (Schema v6), and nullable values (missing measurements are never stored as zero). |
| `health_sample_tombstones` | Schema v6 (`0006_health_sample_revisions.sql`) durable tombstones keyed by `(ecosystem, entity_type, origin_record_id)` for `sleep`, `hrv`, and `rhr` samples so delayed uploads can never resurrect a deleted sample. |
| `canonical_triage_decisions` | Revisioned, non-destructive canonical triage decisions for ambiguous multi-source workout overlaps. Original raw workouts are never deleted. |
| `canonical_triage_conflicts` | Stores competing proposals for ambiguous source recordings so both phones can review the match. |
| `canonical_triage_mutations` | Idempotent mutation ledger keyed by `mutation_id` so retried phone triage and conflict-resolution requests over flaky connections never duplicate state transitions. |
| `training_day_plan_overrides` | Schema v7 (`0007_day_plan_override.sql`) per-date (`YYYY-MM-DD`) Hearth Fit non-strength day plan overrides (`cardio` \| `rest`) with monotonic Vault revision tracking, source provenance, and soft-delete / `training_tombstones` clearing for cross-device sync. |
| `raw_vital_samples` | Schema v8 (`0008_health_read_set.sql`) read-only vitals & workout-recovery metrics (respiratory rate, SpO2, skin/wrist temperature with `value_kind` `nightly_value` \| `delta`, body temperature, VO2 max, blood pressure, 1-minute HR recovery, workout effort scores) keyed by `UNIQUE(ecosystem, metric_type, value_kind, origin_record_id)` with optional `secondary_value`, canonical `unit`, timezone metadata, `metadata_json`, and `source_revision`. |
| `raw_body_samples` | Schema v8 (`0008_health_read_set.sql`) read-only body composition & blood pressure samples (body mass, body fat percentage, lean body mass, blood pressure with paired `secondary_value` or split `systolic`/`diastolic` `value_kind`) keyed by `UNIQUE(ecosystem, metric_type, value_kind, origin_record_id)`. |
| `raw_activity_samples`, `raw_sleep_sessions`, `raw_hr_samples` (v8 columns) | Schema v8 adds `originating_app`, `device_kind`, `unit`, `metadata_json`, `updated_at` on `raw_activity_samples`; `start_zone_offset_sec`, `end_zone_offset_sec`, `tz_name` on `raw_sleep_sessions`; `device_kind`, `originating_app`, `zone_offset_sec`, `tz_name`, `metadata_json`, `source_revision`, `updated_at` plus `UNIQUE(ecosystem, origin_record_id, sample_time)` on `raw_hr_samples`; and rebuilds `health_sample_tombstones` expanding `entity_type` to `('sleep', 'hrv', 'rhr', 'heart_rate', 'vital', 'body', 'activity')`. |

### Backward-Compatible v2 → v8 Migration & Encrypted Rollback
- Opening an existing v2–v7 SQLCipher vault applies only additive migrations in sequence up to Schema v8 without losing existing workouts, intervals, training logs, tombstones, or reviews.
- Shared parity contract: `vault/contracts/health-read-set.json` (schema v1, validated by `pulsebridge_core::health_read_set`) defines the exact 26 read-only Android Health Connect permissions, 33 read-only iOS HealthKit types, 29 canonical record types, and deferred/excluded v1.1 metrics.
- Pre-migration snapshots are created as encrypted SQLCipher artifacts (never plaintext SQL dumps), enabling deterministic rollback and read-only verification before re-opening on an earlier schema version.

---

## 5. Directional Activity Mapping

Maintained as explicit normalization and compatibility tables across `crates/dedupe` and `crates/reconcile`:
1. **Canonical normalization** (HealthKit/Health Connect enum + `is_indoor` → canonical subtype, preserving `strength_traditional`, `strength_functional`, and `strength_core` for Vault analytics and Hearth Fit mapping).
2. **Pairing & multi-source clustering compatibility** (explicit subtype compatibility matrix within the 15-minute window; fallback `other` never auto-merges with mismatched activities).
3. **Legacy export mapping** (retained only for historical schema compatibility; outbound OS health writes are disabled after the read-only cutover).

### Schema v10 — sleep reports

Two nullable flags on `raw_sleep_sessions` record whether start and end offsets were supplied independently. Explicit zero means UTC. For v9 rows with null flags, nonzero offsets remain recorded and ambiguous zeros fall back to the request offset. Phones resolve missing offsets using the device zone at each instant. Canonical day selection still uses the summary offset. The migration adds time indexes for the existing sample tables and leaves historical rows intact.

New phone uploads mark unknown intervals with `unknown: true` alongside the legacy `unspecified` wire value. The upgraded vault stores these as `unknown` in `stages_json`. Unmarked unspecified sleep remains asleep. Historical merged values cannot be separated retrospectively. Reports are derived at read time using only the reconciled winner, with no materialized copy that could survive a correction or deletion.

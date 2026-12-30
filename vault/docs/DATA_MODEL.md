# PulseBridge Vault — Canonical Data Model (Schema v5)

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

### 2.7 `sync_targets`, `sync_outbox`, `mirror_components`, `tombstones`
- **`sync_targets`:** `id PK`, `entity_type` (`interval` \| `workout` \| `route`), `canonical_id`, `target_ecosystem`, `desired_state` (`upsert` \| `retract`), `desired_revision INTEGER`, `applied_revision INTEGER`, `content_hash TEXT`, `state` (`queued` \| `synced` \| `retract_pending` \| `retracted` \| `failed`), `updated_at`. `UNIQUE(entity_type, canonical_id, target_ecosystem)`.
- **`sync_outbox`:** `seq INTEGER PK AUTOINCREMENT`, `target_id FK`, `target_ecosystem`, `op_kind` (`upsert` \| `retract`), `desired_revision`, `payload_json`, `created_at`, `acked_at`. Immutable append-only delivery sequence.
- **`mirror_components`:** `id PK`, `target_id FK`, `component_kind` (`workout` \| `route` \| `active_energy` \| `distance` \| `heart_rate` \| `steps`), `sync_identifier TEXT UNIQUE`, `destination_record_type`, `destination_local_id`, `desired_revision`, `applied_revision`, `content_hash`, `is_deleted BOOLEAN`, `updated_at`.
- **`tombstones`:** `(ecosystem, entity_type, origin_record_id) PK`, `classification` (`source_deletion` \| `expected_mirror_retraction` \| `user_deleted_mirror` \| `version_replacement` \| `unknown_deletion`), `revision INTEGER`, `deleted_at`.

### 2.8 `comparison_reports` & `audit_log`
- `comparison_reports`: `pair_id PK`, `algo_version`, `ios_sync_version`, `android_sync_version`, `route_revision`, `summary_json`, `hr_analysis_json`, `gps_analysis_json`, `splits_json`, `computed_at`.
- `audit_log` & `secrets`: `secrets` uses `HKDF-SHA256` + `XChaCha20-Poly1305` (AAD-bound); `audit_log` records sanitized operational events with zero raw secrets or health coordinates.

---

## 3. Hearth Fit Training & Sync Conflict Tables (Schemas v3 & v4)

- **Schema v3 (`0003_hearthfit_training.sql`):** Adds user-owned training tables (`training_gyms`, `training_routines`, `training_workouts`, `training_sets`, `training_preferences`, `training_reviews`), `healthkit_workout_links` (linking imported workouts to canonical IDs and training logs), and `migration_runs` (recording migration fingerprints and version transitions).
- **Schema v4 (`0004_sync_conflicts.sql`):** Adds serialized Vault revision tracking (`vault_revision_state`), per-field revision metadata (`training_entity_revisions`), deletion tombstones (`training_tombstones`), field-level conflict persistence (`sync_conflicts`), idempotent sync batch logs (`training_sync_batches`), and `triage_decision_log`.

---

## 4. Schema v5 Additive Tables (`hearth-dedupe`, Read-Only Health & Canonical Triage Conflicts)

Schema v5 is strictly additive on top of v2 → v3 → v4 and preserves full backward-compatible migration with encrypted SQLCipher pre-migration backup and verified rollback:

| Table / Columns | Purpose & Guarantees |
|---|---|
| `raw_workouts.originating_app`, `raw_workouts.device_kind` | Additive source provenance columns used by `hearth-dedupe` for multi-source clustering (any number of distinct sources), richness scoring, and deterministic tie-breakers. |
| `dedupe_engine_state` | Persists `hearth-dedupe` engine state, schema/algorithm version, and revisioned canonical deduplication state across restarts. |
| `raw_sleep_sessions` | Read-only opt-in sleep sessions (`asleep_duration_ms`, `in_bed_duration_ms`, sleep stages, timezone offsets, device/source provenance). Supports multi-source overlap reconciliation while preserving distinct daytime naps; missing fields remain `NULL`, never `0`. |
| `raw_hrv_samples` | Read-only opt-in HRV observations storing explicit measurement method (e.g. `rmssd` vs. `sdnn`) and `device_id` so 28-day baselines stay strictly separated per `(method, device_id)`. |
| `raw_rhr_samples` | Read-only opt-in resting heart rate samples with device/source provenance and nullable values (missing measurements are never stored as zero). |
| `canonical_triage_decisions` | Revisioned, non-destructive canonical triage decisions for ambiguous multi-source workout overlaps. Original raw workouts are never deleted. |
| `canonical_triage_conflicts` | Records concurrent conflicting offline triage decisions submitted against the same `base_revision`. When a conflict occurs, the Vault reverts tentative state back to unresolved triage so **neither offline decision wins automatically**, exposing both competing proposals to both phones until explicitly resolved. |
| `canonical_triage_mutations` | Idempotent mutation ledger keyed by `mutation_id` so retried phone triage and conflict-resolution requests over flaky connections never duplicate state transitions. |

### Backward-Compatible v2 → v5 Migration & Encrypted Rollback
- Opening an existing v2, v3, or v4 SQLCipher vault applies only additive migrations in sequence up to Schema v5 without losing existing workouts, intervals, training logs, or reviews.
- Pre-migration snapshots are created as encrypted SQLCipher artifacts (never plaintext SQL dumps), enabling deterministic rollback and read-only verification before re-opening on an earlier schema version.

---

## 5. Directional Activity Mapping

Maintained as explicit normalization and compatibility tables across `crates/dedupe` and `crates/reconcile`:
1. **Canonical normalization** (HealthKit/Health Connect enum + `is_indoor` → canonical subtype).
2. **Pairing & multi-source clustering compatibility** (explicit subtype compatibility matrix within the 15-minute window; fallback `other` never auto-merges with mismatched activities).

# PulseBridge v2 — Canonical Data Model

Engine: **SQLCipher AES-256** (`rusqlite` with `bundled-sqlcipher-vendored-openssl`) on local APFS SSD with `PRAGMA journal_mode = WAL`, `PRAGMA foreign_keys = ON`, `PRAGMA busy_timeout = 5000`, and a single serialized writer.

---

## 1. Entity Relationship Diagram

```mermaid
erDiagram
    devices ||--o{ raw_activity_samples : originates
    devices ||--o{ raw_workouts : originates
    devices ||--o{ sync_batches : submits
    policy_versions ||--o{ canonical_intervals : governs
    raw_workouts ||--o| workout_streams : contains
    raw_workouts ||--o{ workout_pairs : "ios or android"
    workout_pairs ||--o| comparison_reports : produces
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
- `raw_workouts`: `id PK`, `ecosystem`, `origin_record_id`, `device_id`, `raw_activity_type`, `canonical_subtype` (preserving `.traditionalStrengthTraining`, `.functionalStrengthTraining`, `.coreTraining`), `is_indoor BOOLEAN`, `title`, `start_time`, `end_time`, `start_zone_offset_sec`, `end_zone_offset_sec`, `elapsed_duration_sec`, `active_duration_sec`, `reported_distance_m`, `gps_distance_m`, `active_calories_kcal` (nullable—never filled from total calories), `total_calories_kcal`, `avg_hr_bpm`, `max_hr_bpm`, `elevation_gain_m`, `route_status` (`complete` \| `pending_foreground_consent` \| `none`), `route_revision INTEGER`, `sync_version INTEGER`, `source_revision`, `is_deleted`, `ingested_at`. `UNIQUE(ecosystem, origin_record_id)`.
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

## 3. Directional Activity Mapping

Maintained in `crates/reconcile`:
1. **Canonical normalization** (HealthKit/Health Connect enum + `is_indoor` → canonical subtype, preserving `strength_traditional`, `strength_functional`, and `strength_core` for Vault analytics and Hearth Fit mapping).
2. **Pairing compatibility** (explicit subtype compatibility matrix; fallback `other` never auto-pairs).
3. **Legacy export mapping** (retained only for historical schema compatibility; outbound OS health writes are disabled after the read-only cutover).

PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS secrets (
    key TEXT PRIMARY KEY,
    nonce BLOB NOT NULL,
    ciphertext BLOB NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    device_tier TEXT NOT NULL CHECK (device_tier IN ('watch', 'phone', 'unknown', 'manual')),
    display_name TEXT NOT NULL,
    watch_name TEXT,
    hardware_match_hints TEXT NOT NULL DEFAULT '{}',
    api_token_hash TEXT,
    e2ee_public_key_hex TEXT,
    revoked_at TEXT,
    last_ack_at TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS pairing_sessions (
    code_hash TEXT PRIMARY KEY,
    device_name_hint TEXT NOT NULL,
    vault_public_key_hex TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    consumed_at TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS policy_versions (
    version INTEGER PRIMARY KEY AUTOINCREMENT,
    primary_watch_id TEXT NOT NULL,
    effective_from TEXT NOT NULL,
    created_at TEXT NOT NULL,
    note TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS sync_batches (
    batch_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    accepted_samples INTEGER NOT NULL DEFAULT 0,
    accepted_workouts INTEGER NOT NULL DEFAULT 0,
    processed_deletions INTEGER NOT NULL DEFAULT 0,
    received_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS raw_activity_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_tier TEXT NOT NULL CHECK (device_tier IN ('watch', 'phone', 'unknown', 'manual')),
    metric_type TEXT NOT NULL,
    start_time TEXT NOT NULL,
    end_time TEXT NOT NULL,
    start_zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    end_zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    tz_name TEXT,
    int_value INTEGER,
    real_value REAL,
    recording_method TEXT NOT NULL DEFAULT 'unknown',
    source_revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    ingested_at TEXT NOT NULL,
    UNIQUE(ecosystem, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_activity_time
    ON raw_activity_samples (metric_type, start_time, end_time)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS raw_hr_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    origin_record_id TEXT NOT NULL,
    workout_origin_id TEXT,
    device_id TEXT NOT NULL,
    sample_time TEXT NOT NULL,
    bpm REAL NOT NULL,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    ingested_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_raw_hr_time
    ON raw_hr_samples (ecosystem, sample_time)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS raw_workouts (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    raw_activity_type TEXT NOT NULL,
    canonical_subtype TEXT NOT NULL,
    is_indoor INTEGER NOT NULL DEFAULT 0,
    title TEXT NOT NULL,
    start_time TEXT NOT NULL,
    end_time TEXT NOT NULL,
    start_zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    end_zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    elapsed_duration_sec INTEGER NOT NULL,
    active_duration_sec INTEGER NOT NULL,
    reported_distance_m REAL,
    gps_distance_m REAL,
    active_calories_kcal REAL,
    total_calories_kcal REAL,
    avg_hr_bpm REAL,
    max_hr_bpm REAL,
    elevation_gain_m REAL,
    route_status TEXT NOT NULL CHECK (route_status IN ('complete', 'pending_foreground_consent', 'none')),
    route_revision INTEGER NOT NULL DEFAULT 0,
    sync_version INTEGER NOT NULL DEFAULT 1,
    source_revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    ingested_at TEXT NOT NULL,
    UNIQUE(ecosystem, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_workouts_time
    ON raw_workouts (ecosystem, start_time, end_time)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS workout_streams (
    workout_id TEXT PRIMARY KEY REFERENCES raw_workouts(id) ON DELETE CASCADE,
    hr_samples_json TEXT NOT NULL DEFAULT '[]',
    gps_points_json TEXT NOT NULL DEFAULT '[]',
    splits_json TEXT NOT NULL DEFAULT '[]',
    pause_intervals_json TEXT NOT NULL DEFAULT '[]',
    route_revision INTEGER NOT NULL DEFAULT 0,
    stream_sha256 TEXT NOT NULL DEFAULT '',
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS workout_pairs (
    id TEXT PRIMARY KEY,
    ios_workout_id TEXT NOT NULL REFERENCES raw_workouts(id) ON DELETE CASCADE,
    android_workout_id TEXT NOT NULL REFERENCES raw_workouts(id) ON DELETE CASCADE,
    match_status TEXT NOT NULL CHECK (match_status IN ('auto_matched', 'manual_paired', 'needs_review')),
    overlap_a_ratio REAL NOT NULL,
    overlap_b_ratio REAL NOT NULL,
    reason TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(ios_workout_id, android_workout_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_active_pair_ios
    ON workout_pairs (ios_workout_id)
    WHERE match_status IN ('auto_matched', 'manual_paired');

CREATE UNIQUE INDEX IF NOT EXISTS idx_active_pair_android
    ON workout_pairs (android_workout_id)
    WHERE match_status IN ('auto_matched', 'manual_paired');

CREATE TABLE IF NOT EXISTS manual_unpair_rules (
    ios_workout_id TEXT NOT NULL REFERENCES raw_workouts(id) ON DELETE CASCADE,
    android_workout_id TEXT NOT NULL REFERENCES raw_workouts(id) ON DELETE CASCADE,
    reason TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    PRIMARY KEY (ios_workout_id, android_workout_id)
);

CREATE TABLE IF NOT EXISTS canonical_intervals (
    id TEXT PRIMARY KEY,
    metric_type TEXT NOT NULL,
    start_time TEXT NOT NULL,
    end_time TEXT NOT NULL,
    policy_version INTEGER NOT NULL,
    winning_ecosystem TEXT NOT NULL,
    winning_device_id TEXT NOT NULL,
    int_value INTEGER,
    real_value REAL,
    is_estimated INTEGER NOT NULL DEFAULT 0,
    coverage_ios INTEGER NOT NULL DEFAULT 0,
    coverage_android INTEGER NOT NULL DEFAULT 0,
    export_ios TEXT NOT NULL,
    export_android TEXT NOT NULL,
    competing_json TEXT NOT NULL DEFAULT '{}',
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sync_targets (
    id TEXT PRIMARY KEY,
    entity_type TEXT NOT NULL CHECK (entity_type IN ('interval', 'workout', 'route')),
    canonical_id TEXT NOT NULL,
    target_ecosystem TEXT NOT NULL CHECK (target_ecosystem IN ('ios', 'android')),
    desired_state TEXT NOT NULL CHECK (desired_state IN ('upsert', 'retract')),
    desired_revision INTEGER NOT NULL DEFAULT 1,
    applied_revision INTEGER NOT NULL DEFAULT 0,
    content_hash TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('queued', 'synced', 'retract_pending', 'retracted', 'failed')),
    updated_at TEXT NOT NULL,
    UNIQUE(entity_type, canonical_id, target_ecosystem)
);

CREATE TABLE IF NOT EXISTS sync_outbox (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    target_id TEXT NOT NULL REFERENCES sync_targets(id) ON DELETE CASCADE,
    target_ecosystem TEXT NOT NULL CHECK (target_ecosystem IN ('ios', 'android')),
    op_kind TEXT NOT NULL CHECK (op_kind IN ('upsert', 'retract')),
    entity_type TEXT NOT NULL CHECK (entity_type IN ('interval', 'workout', 'route')),
    canonical_id TEXT NOT NULL,
    desired_revision INTEGER NOT NULL,
    payload_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    acked_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_sync_outbox_pull
    ON sync_outbox (target_ecosystem, seq);

CREATE TABLE IF NOT EXISTS mirror_components (
    id TEXT PRIMARY KEY,
    target_id TEXT NOT NULL REFERENCES sync_targets(id) ON DELETE CASCADE,
    component_kind TEXT NOT NULL CHECK (component_kind IN ('workout', 'route', 'active_energy', 'distance', 'heart_rate', 'steps')),
    sync_identifier TEXT NOT NULL UNIQUE,
    destination_record_type TEXT NOT NULL,
    destination_local_id TEXT,
    desired_revision INTEGER NOT NULL DEFAULT 1,
    applied_revision INTEGER NOT NULL DEFAULT 0,
    content_hash TEXT NOT NULL DEFAULT '',
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tombstones (
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    entity_type TEXT NOT NULL CHECK (entity_type IN ('activity_sample', 'workout', 'route')),
    origin_record_id TEXT NOT NULL,
    classification TEXT NOT NULL CHECK (classification IN (
        'source_deletion',
        'expected_mirror_retraction',
        'user_deleted_mirror',
        'version_replacement',
        'unknown_deletion'
    )),
    revision INTEGER NOT NULL DEFAULT 1,
    deleted_at TEXT NOT NULL,
    PRIMARY KEY (ecosystem, entity_type, origin_record_id)
);

CREATE TABLE IF NOT EXISTS comparison_reports (
    pair_id TEXT PRIMARY KEY REFERENCES workout_pairs(id) ON DELETE CASCADE,
    algo_version TEXT NOT NULL,
    ios_sync_version INTEGER NOT NULL,
    android_sync_version INTEGER NOT NULL,
    route_revision INTEGER NOT NULL DEFAULT 0,
    summary_json TEXT NOT NULL,
    hr_analysis_json TEXT NOT NULL,
    gps_analysis_json TEXT NOT NULL,
    splits_json TEXT NOT NULL,
    computed_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    level TEXT NOT NULL CHECK (level IN ('info', 'ok', 'warn', 'error')),
    category TEXT NOT NULL,
    message TEXT NOT NULL,
    created_at TEXT NOT NULL
);

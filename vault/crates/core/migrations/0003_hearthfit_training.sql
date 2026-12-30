-- Schema v3: Hearth Fit training tables, workout reviews, HealthKit/Health Connect links, and migration audit log.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS training_gyms (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    unit TEXT NOT NULL CHECK (unit IN ('lb', 'kg')),
    equipment_json TEXT NOT NULL DEFAULT '[]',
    bar_range_json TEXT NOT NULL,
    dumbbell_range_json TEXT NOT NULL,
    single_dumbbell INTEGER,
    bar_plates_json TEXT,
    bar_plate_pairs_json TEXT,
    use_plate_increments INTEGER,
    custom_ranges_json TEXT,
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS training_routines (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    split TEXT NOT NULL,
    minutes INTEGER NOT NULL,
    unit TEXT NOT NULL CHECK (unit IN ('lb', 'kg')),
    source_gym_name TEXT,
    default_mode TEXT NOT NULL DEFAULT 'adapt',
    lifts_json TEXT NOT NULL,
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS training_workouts (
    id TEXT PRIMARY KEY,
    status TEXT NOT NULL CHECK (status IN ('active', 'completed')),
    gym_id TEXT NOT NULL,
    split TEXT NOT NULL,
    minutes INTEGER NOT NULL,
    plan_json TEXT NOT NULL,
    started_at TEXT NOT NULL,
    finished_at TEXT,
    prepared_set_json TEXT,
    rest_started_at TEXT,
    rest_until TEXT,
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_training_workouts_started
    ON training_workouts (started_at)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS training_sets (
    id TEXT PRIMARY KEY,
    workout_id TEXT NOT NULL REFERENCES training_workouts(id) ON DELETE CASCADE,
    completed_index INTEGER NOT NULL,
    exercise TEXT NOT NULL,
    load REAL NOT NULL,
    reps INTEGER NOT NULL,
    is_warmup INTEGER NOT NULL DEFAULT 0,
    reps_in_reserve INTEGER,
    logged_at TEXT NOT NULL,
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_training_sets_workout_order
    ON training_sets (workout_id, completed_index)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS training_preferences (
    scope TEXT NOT NULL,
    pref_key TEXT NOT NULL,
    value_json TEXT NOT NULL,
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (scope, pref_key)
);

CREATE TABLE IF NOT EXISTS training_reviews (
    review_id TEXT PRIMARY KEY,
    target_kind TEXT NOT NULL CHECK (target_kind IN ('training_workout', 'imported_workout')),
    training_workout_id TEXT REFERENCES training_workouts(id) ON DELETE CASCADE,
    ecosystem TEXT CHECK (ecosystem IS NULL OR ecosystem IN ('ios', 'android')),
    external_workout_id TEXT,
    review_namespace TEXT,
    opaque_key_hash TEXT,
    split TEXT,
    custom_muscles_json TEXT NOT NULL DEFAULT '[]',
    effort INTEGER,
    feelings_json TEXT NOT NULL DEFAULT '{}',
    notes TEXT NOT NULL DEFAULT '',
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_training_reviews_workout
    ON training_reviews (training_workout_id)
    WHERE is_deleted = 0;

CREATE INDEX IF NOT EXISTS idx_training_reviews_external
    ON training_reviews (ecosystem, external_workout_id)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS healthkit_workout_links (
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    external_workout_id TEXT NOT NULL,
    canonical_workout_id TEXT NOT NULL,
    raw_workout_id TEXT REFERENCES raw_workouts(id) ON DELETE SET NULL,
    training_workout_id TEXT REFERENCES training_workouts(id) ON DELETE SET NULL,
    link_source TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (ecosystem, external_workout_id)
);

CREATE INDEX IF NOT EXISTS idx_healthkit_links_canonical
    ON healthkit_workout_links (canonical_workout_id);

CREATE INDEX IF NOT EXISTS idx_healthkit_links_training
    ON healthkit_workout_links (training_workout_id);

CREATE TABLE IF NOT EXISTS migration_runs (
    run_id TEXT PRIMARY KEY,
    input_fingerprint_sha256 TEXT NOT NULL,
    from_schema_version INTEGER NOT NULL,
    to_schema_version INTEGER NOT NULL,
    summary_json TEXT NOT NULL,
    executed_at TEXT NOT NULL
);

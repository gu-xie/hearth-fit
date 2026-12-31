-- Schema v8: Bevel-parity Health Read Set storage (vitals, body, extended HR/activity/sleep metadata,
-- and multi-family revisioned tombstones).
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS raw_vital_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_kind TEXT NOT NULL DEFAULT 'unknown',
    originating_app TEXT,
    metric_type TEXT NOT NULL,
    value_kind TEXT NOT NULL DEFAULT 'point',
    value REAL NOT NULL,
    secondary_value REAL,
    unit TEXT NOT NULL,
    recorded_date TEXT NOT NULL,
    recorded_at_ms INTEGER NOT NULL,
    end_at_ms INTEGER,
    zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    tz_name TEXT,
    recording_method TEXT NOT NULL DEFAULT 'unknown',
    metadata_json TEXT NOT NULL DEFAULT '{}',
    source_revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    UNIQUE(ecosystem, metric_type, value_kind, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_vital_samples_metric_date
    ON raw_vital_samples (metric_type, recorded_date, recorded_at_ms)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS raw_body_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_kind TEXT NOT NULL DEFAULT 'unknown',
    originating_app TEXT,
    metric_type TEXT NOT NULL,
    value_kind TEXT NOT NULL DEFAULT 'point',
    value REAL NOT NULL,
    secondary_value REAL,
    unit TEXT NOT NULL,
    recorded_date TEXT NOT NULL,
    recorded_at_ms INTEGER NOT NULL,
    zone_offset_sec INTEGER NOT NULL DEFAULT 0,
    tz_name TEXT,
    recording_method TEXT NOT NULL DEFAULT 'unknown',
    metadata_json TEXT NOT NULL DEFAULT '{}',
    source_revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    UNIQUE(ecosystem, metric_type, value_kind, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_body_samples_metric_date
    ON raw_body_samples (metric_type, recorded_date, recorded_at_ms)
    WHERE is_deleted = 0;

CREATE UNIQUE INDEX IF NOT EXISTS idx_raw_hr_samples_origin
    ON raw_hr_samples (ecosystem, origin_record_id, sample_time);

-- Rebuild health_sample_tombstones to expand entity_type CHECK while preserving all v6/v7 rows.
CREATE TABLE IF NOT EXISTS health_sample_tombstones_v8 (
    ecosystem TEXT NOT NULL,
    entity_type TEXT NOT NULL CHECK (
        entity_type IN ('sleep', 'hrv', 'rhr', 'heart_rate', 'vital', 'body', 'activity')
    ),
    origin_record_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    deleted_at TEXT NOT NULL,
    PRIMARY KEY (ecosystem, entity_type, origin_record_id)
);

INSERT OR IGNORE INTO health_sample_tombstones_v8 (
    ecosystem, entity_type, origin_record_id, revision, deleted_at
)
SELECT ecosystem, entity_type, origin_record_id, revision, deleted_at
FROM health_sample_tombstones;

DROP TABLE health_sample_tombstones;
ALTER TABLE health_sample_tombstones_v8 RENAME TO health_sample_tombstones;

CREATE INDEX IF NOT EXISTS idx_health_sample_tombstones_deleted_at
    ON health_sample_tombstones (deleted_at);

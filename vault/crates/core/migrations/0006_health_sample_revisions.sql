-- Schema v6: Tombstone tracking and revision guards for read-only sleep, HRV, and RHR samples.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS health_sample_tombstones (
    ecosystem TEXT NOT NULL,
    entity_type TEXT NOT NULL CHECK (entity_type IN ('sleep', 'hrv', 'rhr')),
    origin_record_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    deleted_at TEXT NOT NULL,
    PRIMARY KEY (ecosystem, entity_type, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_health_sample_tombstones_deleted_at
    ON health_sample_tombstones (deleted_at);

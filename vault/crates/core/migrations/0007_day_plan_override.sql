-- Schema v7: Per-date Hearth Fit non-strength day plan overrides (cardio / rest)
-- with monotonic vault revision tracking and soft-delete tombstone support.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS training_day_plan_overrides (
    date TEXT PRIMARY KEY CHECK (
        length(date) = 10
        AND substr(date, 5, 1) = '-'
        AND substr(date, 8, 1) = '-'
    ),
    kind TEXT NOT NULL CHECK (kind IN ('cardio', 'rest')),
    source_platform TEXT NOT NULL CHECK (source_platform IN ('ios', 'android', 'vault')),
    source_device_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_training_day_plan_overrides_rev
    ON training_day_plan_overrides (revision)
    WHERE is_deleted = 0;

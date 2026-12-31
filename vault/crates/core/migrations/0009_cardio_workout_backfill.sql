-- Schema v9: Cardio workout backfill metadata & one-time migration state (#87 follow-up).
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS cardio_backfill_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    backfill_version INTEGER NOT NULL DEFAULT 0,
    updated_workouts INTEGER NOT NULL DEFAULT 0,
    completed_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_raw_workouts_cardio_backfill
    ON raw_workouts (cardio_backfill_version)
    WHERE is_deleted = 0;

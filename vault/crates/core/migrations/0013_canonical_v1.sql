-- A revision identifies one committed state across all input families.
CREATE TABLE canonical_v1_meta (
    id INTEGER PRIMARY KEY CHECK(id=1),
    revision INTEGER NOT NULL,
    reporting_time_zone TEXT NOT NULL,
    initial_zone TEXT NOT NULL,
    today TEXT,
    next_wake INTEGER
);
CREATE TABLE canonical_v1_records (
    kind TEXT NOT NULL,
    id TEXT NOT NULL,
    revision INTEGER NOT NULL,
    reporting_date TEXT,
    data_json TEXT,
    replaced_by TEXT,
    valid_to INTEGER CHECK(valid_to > revision),
    PRIMARY KEY(kind,id,revision)
) WITHOUT ROWID;
CREATE UNIQUE INDEX canonical_v1_live ON canonical_v1_records(kind,id) WHERE valid_to IS NULL;
CREATE INDEX canonical_v1_events ON canonical_v1_records(revision,kind,id);
CREATE INDEX canonical_v1_days ON canonical_v1_records(reporting_date,kind,id)
    WHERE valid_to IS NULL AND data_json IS NOT NULL;
CREATE INDEX canonical_v1_rhr ON raw_rhr_samples(recorded_at_ms) WHERE is_deleted=0;
CREATE INDEX canonical_v1_activity ON raw_activity_samples(julianday(start_time),julianday(end_time))
    WHERE is_deleted=0;

-- Triggers retain both sides of moves/deletes until publication in the same transaction.
CREATE TABLE canonical_v1_dirty (
    family TEXT NOT NULL, first_day TEXT NOT NULL, last_day TEXT NOT NULL,
    PRIMARY KEY(family,first_day,last_day)
) WITHOUT ROWID;

-- Seek into short intervals by start and carry longer intervals by end.
-- No duration is discarded, including multi-day imports.
CREATE INDEX canonical_v1_activity_long ON raw_activity_samples(julianday(end_time))
    WHERE is_deleted=0 AND julianday(end_time)-julianday(start_time)>1;
CREATE INDEX canonical_v1_next_wake ON raw_sleep_sessions(end_ms) WHERE is_deleted=0;
CREATE INDEX canonical_v1_workout_time ON canonical_v1_records(json_extract(data_json,'$.end_ms'))
    WHERE kind='workout' AND valid_to IS NULL AND data_json IS NOT NULL;

-- Previous raw versions remain local to SQLCipher. Only superseded rows
-- need a history entry. The live/soft-deleted version stays in its source table.
CREATE TABLE canonical_v1_source_history (
    sequence INTEGER PRIMARY KEY,
    family TEXT NOT NULL,
    source_id TEXT NOT NULL,
    source_revision INTEGER NOT NULL,
    superseded_at INTEGER NOT NULL,
    old_json TEXT NOT NULL
);
CREATE INDEX canonical_v1_provenance ON canonical_v1_source_history(family,source_id,source_revision);

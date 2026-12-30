-- Schema v4: Serialized vault revision counter, per-field revision tracking,
-- deletion tombstones, conflict persistence, batch idempotency, and revisioned triage log.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS vault_revision_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    current_revision INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

INSERT OR IGNORE INTO vault_revision_state (id, current_revision, updated_at)
VALUES (1, 0, '1970-01-01T00:00:00Z');

CREATE TABLE IF NOT EXISTS training_entity_revisions (
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    current_revision INTEGER NOT NULL,
    field_revisions_json TEXT NOT NULL DEFAULT '{}',
    field_devices_json TEXT NOT NULL DEFAULT '{}',
    last_device_id TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (entity_type, entity_id)
);

CREATE TABLE IF NOT EXISTS training_tombstones (
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    deleted_revision INTEGER NOT NULL,
    deleted_by_device_id TEXT NOT NULL,
    pre_delete_snapshot_json TEXT NOT NULL,
    deleted_at TEXT NOT NULL,
    PRIMARY KEY (entity_type, entity_id)
);

CREATE INDEX IF NOT EXISTS idx_training_tombstones_rev
    ON training_tombstones (deleted_revision);

CREATE TABLE IF NOT EXISTS sync_conflicts (
    conflict_id TEXT PRIMARY KEY,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    field_name TEXT NOT NULL,
    conflict_kind TEXT NOT NULL CHECK (
        conflict_kind IN ('concurrent_field_edit', 'stale_update_on_deleted_entity')
    ),
    base_revision INTEGER NOT NULL,
    accepted_revision INTEGER NOT NULL,
    accepted_value_json TEXT NOT NULL,
    accepted_by_device_id TEXT NOT NULL,
    incoming_value_json TEXT NOT NULL,
    incoming_by_device_id TEXT NOT NULL,
    incoming_mutation_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'open' CHECK (
        status IN (
            'open',
            'resolved_keep_accepted',
            'resolved_apply_incoming',
            'resolved_custom'
        )
    ),
    resolved_value_json TEXT,
    resolved_by_device_id TEXT,
    resolved_revision INTEGER,
    created_at TEXT NOT NULL,
    resolved_at TEXT,
    UNIQUE (incoming_mutation_id, entity_type, entity_id, field_name)
);

CREATE INDEX IF NOT EXISTS idx_sync_conflicts_status
    ON sync_conflicts (status, created_at);

CREATE INDEX IF NOT EXISTS idx_sync_conflicts_entity
    ON sync_conflicts (entity_type, entity_id);

CREATE INDEX IF NOT EXISTS idx_sync_conflicts_resolved_rev
    ON sync_conflicts (resolved_revision)
    WHERE resolved_revision IS NOT NULL;

CREATE TABLE IF NOT EXISTS training_sync_batches (
    batch_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    resulting_revision INTEGER NOT NULL,
    response_json TEXT NOT NULL,
    received_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS triage_decision_log (
    pair_key TEXT PRIMARY KEY,
    ios_workout_id TEXT NOT NULL,
    android_workout_id TEXT NOT NULL,
    decision TEXT NOT NULL CHECK (decision IN ('keep_separate', 'pair', 'undo')),
    vault_revision INTEGER NOT NULL,
    decided_by_device_id TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_triage_decision_log_rev
    ON triage_decision_log (vault_revision);

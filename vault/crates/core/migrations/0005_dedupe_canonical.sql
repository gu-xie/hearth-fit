-- Schema v5: hearth-dedupe engine state, sleep/HRV/RHR raw tables,
-- and canonical triage decision/conflict/mutation persistence.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS dedupe_engine_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    state_json TEXT NOT NULL,
    canonical_revision INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS raw_sleep_sessions (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_kind TEXT NOT NULL DEFAULT 'unknown',
    originating_app TEXT,
    start_ms INTEGER NOT NULL,
    end_ms INTEGER NOT NULL,
    asleep_duration_ms INTEGER NOT NULL,
    in_bed_duration_ms INTEGER,
    stages_json TEXT NOT NULL DEFAULT '[]',
    source_revision INTEGER NOT NULL DEFAULT 1,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    UNIQUE(ecosystem, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_sleep_sessions_time
    ON raw_sleep_sessions (start_ms, end_ms)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS raw_hrv_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_kind TEXT NOT NULL DEFAULT 'unknown',
    originating_app TEXT,
    method TEXT NOT NULL,
    recorded_date TEXT NOT NULL,
    recorded_at_ms INTEGER NOT NULL,
    value_ms REAL NOT NULL,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    UNIQUE(ecosystem, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_hrv_samples_date
    ON raw_hrv_samples (recorded_date, recorded_at_ms)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS raw_rhr_samples (
    id TEXT PRIMARY KEY,
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_kind TEXT NOT NULL DEFAULT 'unknown',
    originating_app TEXT,
    recorded_date TEXT NOT NULL,
    recorded_at_ms INTEGER NOT NULL,
    bpm REAL NOT NULL,
    is_deleted INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    UNIQUE(ecosystem, origin_record_id)
);

CREATE INDEX IF NOT EXISTS idx_raw_rhr_samples_date
    ON raw_rhr_samples (recorded_date, recorded_at_ms)
    WHERE is_deleted = 0;

CREATE TABLE IF NOT EXISTS canonical_triage_decisions (
    target_key TEXT PRIMARY KEY,
    decision_id TEXT NOT NULL,
    action_json TEXT NOT NULL,
    decided_by_device_id TEXT NOT NULL,
    base_revision INTEGER NOT NULL,
    applied_revision INTEGER NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('applied', 'reverted_for_conflict', 'superseded')),
    decided_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS canonical_triage_conflicts (
    conflict_id TEXT PRIMARY KEY,
    target_key TEXT NOT NULL,
    base_revision INTEGER NOT NULL,
    proposal_a_device_id TEXT NOT NULL,
    proposal_a_mutation_id TEXT NOT NULL,
    proposal_a_action_json TEXT NOT NULL,
    proposal_a_decided_at TEXT NOT NULL,
    proposal_b_device_id TEXT NOT NULL,
    proposal_b_mutation_id TEXT NOT NULL,
    proposal_b_action_json TEXT NOT NULL,
    proposal_b_decided_at TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'open' CHECK (
        status IN (
            'open',
            'resolved_first',
            'resolved_second',
            'resolved_keep_unresolved',
            'resolved_custom'
        )
    ),
    resolved_action_json TEXT,
    resolved_by_device_id TEXT,
    created_revision INTEGER NOT NULL,
    resolved_revision INTEGER,
    created_at TEXT NOT NULL,
    resolved_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_canonical_triage_conflicts_status
    ON canonical_triage_conflicts (status, created_at);

CREATE INDEX IF NOT EXISTS idx_canonical_triage_conflicts_target
    ON canonical_triage_conflicts (target_key);

CREATE TABLE IF NOT EXISTS canonical_triage_mutations (
    mutation_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    response_json TEXT NOT NULL,
    received_at TEXT NOT NULL
);

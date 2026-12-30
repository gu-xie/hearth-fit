#[cfg(feature = "sqlite")]
use crate::types::{
    CanonicalWorkoutId, ConflictRecord, DecisionId, DecisionLogEntry, DecisionUndoSnapshot,
    DevicePriorityPolicy, Ecosystem, ManualGroupRecord, OrphanedReview, OrphanedReviewStatus,
    PassiveIntervalSample, PassiveTombstone, PolicyVersion, RecordKey, SleepSession,
    SourceWorkoutRecord, Tombstone, TriageAction, WorkoutReview,
};
use crate::types::{DedupeError, DedupeStore, EngineStateSnapshot};
#[cfg(feature = "sqlite")]
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
#[cfg(feature = "sqlite")]
use serde::{Deserialize, Serialize};
#[cfg(feature = "sqlite")]
use std::collections::{BTreeMap, BTreeSet};
#[cfg(feature = "sqlite")]
use std::path::Path;

/// In-memory `DedupeStore` implementation for unit tests and deterministic simulation testing.
#[derive(Debug, Clone, Default)]
pub struct MemoryStore {
    snapshot: EngineStateSnapshot,
}

impl MemoryStore {
    pub fn new() -> Self {
        Self::default()
    }
}

impl DedupeStore for MemoryStore {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError> {
        Ok(self.snapshot.clone())
    }

    fn save_snapshot(&mut self, snapshot: &EngineStateSnapshot) -> Result<(), DedupeError> {
        self.snapshot = snapshot.clone();
        Ok(())
    }
}

#[cfg(feature = "sqlite")]
const SCHEMA_VERSION: u32 = 1;

#[cfg(feature = "sqlite")]
const SCHEMA_SQL: &str = r#"
CREATE TABLE IF NOT EXISTS schema_meta (
    key TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS engine_meta (
    key TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS source_records (
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    revision TEXT NOT NULL,
    subtype TEXT NOT NULL,
    start_ms INTEGER NOT NULL,
    end_ms INTEGER NOT NULL,
    payload_json TEXT NOT NULL,
    PRIMARY KEY (ecosystem, origin_record_id)
);
CREATE INDEX IF NOT EXISTS idx_source_records_time
    ON source_records (start_ms, end_ms);

CREATE TABLE IF NOT EXISTS mirror_map (
    mirror_ecosystem TEXT NOT NULL,
    mirror_origin_record_id TEXT NOT NULL,
    original_ecosystem TEXT NOT NULL,
    original_origin_record_id TEXT NOT NULL,
    PRIMARY KEY (mirror_ecosystem, mirror_origin_record_id)
);

CREATE TABLE IF NOT EXISTS tombstones (
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    deleted_at_ms INTEGER NOT NULL,
    revision TEXT NOT NULL,
    PRIMARY KEY (ecosystem, origin_record_id)
);

CREATE TABLE IF NOT EXISTS manual_groups (
    canonical_id TEXT PRIMARY KEY NOT NULL,
    is_legacy_link INTEGER NOT NULL,
    payload_json TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS keep_separate_pairs (
    ecosystem_a TEXT NOT NULL,
    origin_record_id_a TEXT NOT NULL,
    ecosystem_b TEXT NOT NULL,
    origin_record_id_b TEXT NOT NULL,
    PRIMARY KEY (ecosystem_a, origin_record_id_a, ecosystem_b, origin_record_id_b)
);

CREATE TABLE IF NOT EXISTS auto_manual_primaries (
    canonical_id TEXT PRIMARY KEY NOT NULL,
    primary_ecosystem TEXT NOT NULL,
    primary_origin_record_id TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS canonical_id_hints (
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    canonical_id TEXT NOT NULL,
    PRIMARY KEY (ecosystem, origin_record_id)
);

CREATE TABLE IF NOT EXISTS reviews (
    review_id TEXT PRIMARY KEY NOT NULL,
    linked_canonical_id TEXT,
    linked_healthkit_uuid TEXT,
    payload_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_reviews_canonical
    ON reviews (linked_canonical_id);
CREATE INDEX IF NOT EXISTS idx_reviews_healthkit
    ON reviews (linked_healthkit_uuid);

CREATE TABLE IF NOT EXISTS orphaned_reviews (
    review_id TEXT PRIMARY KEY NOT NULL,
    original_canonical_id TEXT NOT NULL,
    status TEXT NOT NULL,
    payload_json TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS conflicts (
    seq_idx INTEGER PRIMARY KEY NOT NULL,
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    reason TEXT NOT NULL,
    incoming_revision TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS decision_log (
    seq_idx INTEGER PRIMARY KEY NOT NULL,
    decision_id TEXT NOT NULL,
    undone INTEGER NOT NULL,
    action_json TEXT NOT NULL,
    prior_state_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_decision_log_id
    ON decision_log (decision_id);

CREATE TABLE IF NOT EXISTS policy_versions (
    seq_idx INTEGER PRIMARY KEY NOT NULL,
    version TEXT NOT NULL,
    effective_from_ms INTEGER NOT NULL,
    primary_watch_device_id TEXT
);

CREATE TABLE IF NOT EXISTS passive_samples (
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    metric TEXT NOT NULL,
    start_ms INTEGER NOT NULL,
    end_ms INTEGER NOT NULL,
    payload_json TEXT NOT NULL,
    PRIMARY KEY (ecosystem, origin_record_id)
);
CREATE INDEX IF NOT EXISTS idx_passive_samples_metric_time
    ON passive_samples (metric, start_ms, end_ms);

CREATE TABLE IF NOT EXISTS passive_tombstones (
    seq_idx INTEGER PRIMARY KEY NOT NULL,
    ecosystem TEXT NOT NULL,
    origin_prefix TEXT NOT NULL,
    deleted_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sleep_sessions (
    ecosystem TEXT NOT NULL,
    origin_record_id TEXT NOT NULL,
    start_ms INTEGER NOT NULL,
    end_ms INTEGER NOT NULL,
    payload_json TEXT NOT NULL,
    PRIMARY KEY (ecosystem, origin_record_id)
);
CREATE INDEX IF NOT EXISTS idx_sleep_sessions_time
    ON sleep_sessions (start_ms, end_ms);

CREATE TABLE IF NOT EXISTS processed_batches (
    batch_id TEXT PRIMARY KEY NOT NULL
);
"#;

#[cfg(feature = "sqlite")]
const CLEAR_DATA_TABLES_SQL: &str = r#"
DELETE FROM source_records;
DELETE FROM mirror_map;
DELETE FROM tombstones;
DELETE FROM manual_groups;
DELETE FROM keep_separate_pairs;
DELETE FROM auto_manual_primaries;
DELETE FROM canonical_id_hints;
DELETE FROM reviews;
DELETE FROM orphaned_reviews;
DELETE FROM conflicts;
DELETE FROM decision_log;
DELETE FROM policy_versions;
DELETE FROM passive_samples;
DELETE FROM passive_tombstones;
DELETE FROM sleep_sessions;
DELETE FROM processed_batches;
DELETE FROM engine_meta;
"#;

/// JSON-safe representation of `DecisionUndoSnapshot`.
///
/// `DecisionUndoSnapshot.canonical_id_hints` uses `RecordKey` (a struct) as a map key,
/// which `serde_json` cannot encode as a JSON object key directly. Encoding map entries
/// as ordered key-value pairs preserves 100% fidelity across JSON round-trips.
#[cfg(feature = "sqlite")]
#[derive(Debug, Serialize, Deserialize)]
struct StoredDecisionUndoSnapshot {
    manual_groups: Vec<(CanonicalWorkoutId, ManualGroupRecord)>,
    keep_separate_pairs: Vec<(RecordKey, RecordKey)>,
    auto_manual_primaries: Vec<(CanonicalWorkoutId, RecordKey)>,
    canonical_id_hints: Vec<(RecordKey, CanonicalWorkoutId)>,
}

#[cfg(feature = "sqlite")]
impl From<&DecisionUndoSnapshot> for StoredDecisionUndoSnapshot {
    fn from(snapshot: &DecisionUndoSnapshot) -> Self {
        Self {
            manual_groups: snapshot
                .manual_groups
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            keep_separate_pairs: snapshot.keep_separate_pairs.iter().cloned().collect(),
            auto_manual_primaries: snapshot
                .auto_manual_primaries
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            canonical_id_hints: snapshot
                .canonical_id_hints
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
        }
    }
}

#[cfg(feature = "sqlite")]
impl From<StoredDecisionUndoSnapshot> for DecisionUndoSnapshot {
    fn from(stored: StoredDecisionUndoSnapshot) -> Self {
        Self {
            manual_groups: stored.manual_groups.into_iter().collect(),
            keep_separate_pairs: stored.keep_separate_pairs.into_iter().collect(),
            auto_manual_primaries: stored.auto_manual_primaries.into_iter().collect(),
            canonical_id_hints: stored.canonical_id_hints.into_iter().collect(),
        }
    }
}

#[cfg(feature = "sqlite")]
fn storage_err(err: rusqlite::Error) -> DedupeError {
    DedupeError::Storage(err.to_string())
}

#[cfg(feature = "sqlite")]
fn serialization_err(err: serde_json::Error) -> DedupeError {
    DedupeError::Serialization(err.to_string())
}

#[cfg(feature = "sqlite")]
fn to_json<T: Serialize>(value: &T) -> Result<String, DedupeError> {
    serde_json::to_string(value).map_err(serialization_err)
}

#[cfg(feature = "sqlite")]
fn from_json<T: for<'de> Deserialize<'de>>(input: &str) -> Result<T, DedupeError> {
    serde_json::from_str(input).map_err(serialization_err)
}

#[cfg(feature = "sqlite")]
fn enum_label<T: Serialize>(value: &T) -> Result<String, DedupeError> {
    let encoded = to_json(value)?;
    Ok(encoded.trim_matches('"').to_string())
}

#[cfg(feature = "sqlite")]
fn parse_ecosystem(raw: &str) -> Result<Ecosystem, DedupeError> {
    match raw {
        "apple_health" => Ok(Ecosystem::AppleHealth),
        "health_connect" => Ok(Ecosystem::HealthConnect),
        "hearth_fit" => Ok(Ecosystem::HearthFit),
        other => Err(DedupeError::Serialization(format!(
            "unknown ecosystem value: {other}"
        ))),
    }
}

#[cfg(feature = "sqlite")]
fn parse_u64(raw: &str, field: &str) -> Result<u64, DedupeError> {
    raw.parse::<u64>().map_err(|err| {
        DedupeError::Serialization(format!("invalid u64 for {field} ({raw:?}): {err}"))
    })
}

#[cfg(feature = "sqlite")]
fn idx_to_i64(idx: usize) -> Result<i64, DedupeError> {
    i64::try_from(idx)
        .map_err(|err| DedupeError::Serialization(format!("sequence index overflow: {err}")))
}

#[cfg(feature = "sqlite")]
const fn orphaned_status_str(status: OrphanedReviewStatus) -> &'static str {
    match status {
        OrphanedReviewStatus::PromptKeepOrDelete => "prompt_keep_or_delete",
        OrphanedReviewStatus::KeptPrivately => "kept_privately",
    }
}

/// SQLite-backed `DedupeStore` implementation for restart-safe persistence verification.
#[cfg(feature = "sqlite")]
#[derive(Debug)]
pub struct SqliteStore {
    conn: Connection,
}

#[cfg(feature = "sqlite")]
impl SqliteStore {
    pub fn open<P: AsRef<Path>>(path: P) -> Result<Self, DedupeError> {
        let conn = Connection::open(path).map_err(storage_err)?;
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA foreign_keys = ON;
             PRAGMA synchronous = FULL;
             PRAGMA busy_timeout = 5000;",
        )
        .map_err(storage_err)?;
        let mut store = Self { conn };
        store.init_schema()?;
        Ok(store)
    }

    pub fn open_in_memory() -> Result<Self, DedupeError> {
        let conn = Connection::open_in_memory().map_err(storage_err)?;
        conn.execute_batch("PRAGMA foreign_keys = ON;")
            .map_err(storage_err)?;
        let mut store = Self { conn };
        store.init_schema()?;
        Ok(store)
    }

    fn init_schema(&mut self) -> Result<(), DedupeError> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(storage_err)?;
        tx.execute_batch(SCHEMA_SQL).map_err(storage_err)?;

        let existing_version: Option<String> = tx
            .query_row(
                "SELECT value FROM schema_meta WHERE key = 'schema_version'",
                [],
                |row| row.get(0),
            )
            .optional()
            .map_err(storage_err)?;

        match existing_version {
            None => {
                tx.execute(
                    "INSERT INTO schema_meta (key, value) VALUES ('schema_version', ?1)",
                    params![SCHEMA_VERSION.to_string()],
                )
                .map_err(storage_err)?;
            }
            Some(version_str) => {
                let version = version_str.parse::<u32>().map_err(|err| {
                    DedupeError::Storage(format!(
                        "invalid schema_version value {version_str:?}: {err}"
                    ))
                })?;
                if version != SCHEMA_VERSION {
                    return Err(DedupeError::Storage(format!(
                        "unsupported schema_version {version}; expected {SCHEMA_VERSION}"
                    )));
                }
            }
        }

        tx.commit().map_err(storage_err)
    }
}

#[cfg(feature = "sqlite")]
impl DedupeStore for SqliteStore {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError> {
        let tx = self.conn.unchecked_transaction().map_err(storage_err)?;

        let mut source_records = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, payload_json
                     FROM source_records
                     ORDER BY ecosystem ASC, origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, payload_json) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                let record: SourceWorkoutRecord = from_json(&payload_json)?;
                source_records.insert(key, record);
            }
        }

        let mut mirror_map = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT mirror_ecosystem, mirror_origin_record_id,
                            original_ecosystem, original_origin_record_id
                     FROM mirror_map
                     ORDER BY mirror_ecosystem ASC, mirror_origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (m_eco, m_id, o_eco, o_id) = row.map_err(storage_err)?;
                let mirror_key = RecordKey::new(parse_ecosystem(&m_eco)?, m_id);
                let original_key = RecordKey::new(parse_ecosystem(&o_eco)?, o_id);
                mirror_map.insert(mirror_key, original_key);
            }
        }

        let mut tombstones = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, deleted_at_ms, revision
                     FROM tombstones
                     ORDER BY ecosystem ASC, origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, i64>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, deleted_at_ms, rev_str) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                let revision = parse_u64(&rev_str, "tombstones.revision")?;
                tombstones.insert(
                    key.clone(),
                    Tombstone {
                        key,
                        deleted_at_ms,
                        revision,
                    },
                );
            }
        }

        let mut manual_groups = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT canonical_id, payload_json
                     FROM manual_groups
                     ORDER BY canonical_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (canonical_id, payload_json) = row.map_err(storage_err)?;
                let group: ManualGroupRecord = from_json(&payload_json)?;
                manual_groups.insert(CanonicalWorkoutId(canonical_id), group);
            }
        }

        let mut keep_separate_pairs = BTreeSet::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem_a, origin_record_id_a, ecosystem_b, origin_record_id_b
                     FROM keep_separate_pairs",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_a, id_a, eco_b, id_b) = row.map_err(storage_err)?;
                let key_a = RecordKey::new(parse_ecosystem(&eco_a)?, id_a);
                let key_b = RecordKey::new(parse_ecosystem(&eco_b)?, id_b);
                keep_separate_pairs.insert((key_a, key_b));
            }
        }

        let mut auto_manual_primaries = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT canonical_id, primary_ecosystem, primary_origin_record_id
                     FROM auto_manual_primaries
                     ORDER BY canonical_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (canonical_id, eco_str, origin_id) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                auto_manual_primaries.insert(CanonicalWorkoutId(canonical_id), key);
            }
        }

        let mut canonical_id_hints = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, canonical_id
                     FROM canonical_id_hints
                     ORDER BY ecosystem ASC, origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, canonical_id) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                canonical_id_hints.insert(key, CanonicalWorkoutId(canonical_id));
            }
        }

        let mut reviews = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT review_id, payload_json
                     FROM reviews
                     ORDER BY review_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (review_id, payload_json) = row.map_err(storage_err)?;
                let review: WorkoutReview = from_json(&payload_json)?;
                reviews.insert(review_id, review);
            }
        }

        let mut orphaned_reviews = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT review_id, payload_json
                     FROM orphaned_reviews
                     ORDER BY review_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (review_id, payload_json) = row.map_err(storage_err)?;
                let orphaned: OrphanedReview = from_json(&payload_json)?;
                orphaned_reviews.insert(review_id, orphaned);
            }
        }

        let mut conflicts = Vec::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, reason, incoming_revision
                     FROM conflicts
                     ORDER BY seq_idx ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, reason, rev_str) = row.map_err(storage_err)?;
                conflicts.push(ConflictRecord {
                    key: RecordKey::new(parse_ecosystem(&eco_str)?, origin_id),
                    reason,
                    incoming_revision: parse_u64(&rev_str, "conflicts.incoming_revision")?,
                });
            }
        }

        let mut decision_log = Vec::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT decision_id, undone, action_json, prior_state_json
                     FROM decision_log
                     ORDER BY seq_idx ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, String>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (decision_id, undone_int, action_json, prior_state_json) =
                    row.map_err(storage_err)?;
                let action: TriageAction = from_json(&action_json)?;
                let stored_prior: StoredDecisionUndoSnapshot = from_json(&prior_state_json)?;
                decision_log.push(DecisionLogEntry {
                    id: DecisionId(decision_id),
                    action,
                    undone: undone_int != 0,
                    prior_state: stored_prior.into(),
                });
            }
        }

        let next_decision_seq: u64 = tx
            .query_row(
                "SELECT value FROM engine_meta WHERE key = 'next_decision_seq'",
                [],
                |row| row.get::<_, String>(0),
            )
            .optional()
            .map_err(storage_err)?
            .map(|raw| parse_u64(&raw, "engine_meta.next_decision_seq"))
            .transpose()?
            .unwrap_or(0);

        let mut policy_versions = Vec::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT version, effective_from_ms, primary_watch_device_id
                     FROM policy_versions
                     ORDER BY seq_idx ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, Option<String>>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (ver_str, effective_from_ms, primary_watch_device_id) =
                    row.map_err(storage_err)?;
                policy_versions.push(PolicyVersion {
                    version: parse_u64(&ver_str, "policy_versions.version")?,
                    effective_from_ms,
                    primary_watch_device_id,
                });
            }
        }

        let mut passive_samples = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, payload_json
                     FROM passive_samples
                     ORDER BY ecosystem ASC, origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, payload_json) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                let sample: PassiveIntervalSample = from_json(&payload_json)?;
                passive_samples.insert(key, sample);
            }
        }

        let mut passive_tombstones = Vec::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_prefix, deleted_at_ms
                     FROM passive_tombstones
                     ORDER BY seq_idx ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, i64>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_prefix, deleted_at_ms) = row.map_err(storage_err)?;
                passive_tombstones.push(PassiveTombstone {
                    ecosystem: parse_ecosystem(&eco_str)?,
                    origin_prefix,
                    deleted_at_ms,
                });
            }
        }

        let mut sleep_sessions = BTreeMap::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT ecosystem, origin_record_id, payload_json
                     FROM sleep_sessions
                     ORDER BY ecosystem ASC, origin_record_id ASC",
                )
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage_err)?;
            for row in rows {
                let (eco_str, origin_id, payload_json) = row.map_err(storage_err)?;
                let key = RecordKey::new(parse_ecosystem(&eco_str)?, origin_id);
                let session: SleepSession = from_json(&payload_json)?;
                sleep_sessions.insert(key, session);
            }
        }

        let mut processed_batch_ids = BTreeSet::new();
        {
            let mut stmt = tx
                .prepare("SELECT batch_id FROM processed_batches ORDER BY batch_id ASC")
                .map_err(storage_err)?;
            let rows = stmt
                .query_map([], |row| row.get::<_, String>(0))
                .map_err(storage_err)?;
            for row in rows {
                processed_batch_ids.insert(row.map_err(storage_err)?);
            }
        }

        tx.commit().map_err(storage_err)?;

        Ok(EngineStateSnapshot {
            source_records,
            mirror_map,
            tombstones,
            manual_groups,
            keep_separate_pairs,
            auto_manual_primaries,
            canonical_id_hints,
            reviews,
            orphaned_reviews,
            conflicts,
            decision_log,
            next_decision_seq,
            policy: DevicePriorityPolicy {
                versions: policy_versions,
            },
            passive_samples,
            passive_tombstones,
            sleep_sessions,
            processed_batch_ids,
        })
    }

    fn save_snapshot(&mut self, snapshot: &EngineStateSnapshot) -> Result<(), DedupeError> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(storage_err)?;

        tx.execute_batch(CLEAR_DATA_TABLES_SQL)
            .map_err(storage_err)?;

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO source_records
                     (ecosystem, origin_record_id, revision, subtype, start_ms, end_ms, payload_json)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                )
                .map_err(storage_err)?;
            for (key, record) in &snapshot.source_records {
                let subtype_label = enum_label(&record.subtype)?;
                let payload_json = to_json(record)?;
                stmt.execute(params![
                    key.ecosystem.as_str(),
                    key.origin_record_id,
                    record.revision.to_string(),
                    subtype_label,
                    record.start_ms,
                    record.end_ms,
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO mirror_map
                     (mirror_ecosystem, mirror_origin_record_id, original_ecosystem, original_origin_record_id)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (mirror_key, original_key) in &snapshot.mirror_map {
                stmt.execute(params![
                    mirror_key.ecosystem.as_str(),
                    mirror_key.origin_record_id,
                    original_key.ecosystem.as_str(),
                    original_key.origin_record_id,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO tombstones
                     (ecosystem, origin_record_id, deleted_at_ms, revision)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (key, tombstone) in &snapshot.tombstones {
                stmt.execute(params![
                    key.ecosystem.as_str(),
                    key.origin_record_id,
                    tombstone.deleted_at_ms,
                    tombstone.revision.to_string(),
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO manual_groups (canonical_id, is_legacy_link, payload_json)
                     VALUES (?1, ?2, ?3)",
                )
                .map_err(storage_err)?;
            for (canonical_id, group) in &snapshot.manual_groups {
                let payload_json = to_json(group)?;
                stmt.execute(params![
                    canonical_id.0,
                    i64::from(group.is_legacy_link),
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO keep_separate_pairs
                     (ecosystem_a, origin_record_id_a, ecosystem_b, origin_record_id_b)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (key_a, key_b) in &snapshot.keep_separate_pairs {
                stmt.execute(params![
                    key_a.ecosystem.as_str(),
                    key_a.origin_record_id,
                    key_b.ecosystem.as_str(),
                    key_b.origin_record_id,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO auto_manual_primaries
                     (canonical_id, primary_ecosystem, primary_origin_record_id)
                     VALUES (?1, ?2, ?3)",
                )
                .map_err(storage_err)?;
            for (canonical_id, primary_key) in &snapshot.auto_manual_primaries {
                stmt.execute(params![
                    canonical_id.0,
                    primary_key.ecosystem.as_str(),
                    primary_key.origin_record_id,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO canonical_id_hints (ecosystem, origin_record_id, canonical_id)
                     VALUES (?1, ?2, ?3)",
                )
                .map_err(storage_err)?;
            for (key, canonical_id) in &snapshot.canonical_id_hints {
                stmt.execute(params![
                    key.ecosystem.as_str(),
                    key.origin_record_id,
                    canonical_id.0,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO reviews
                     (review_id, linked_canonical_id, linked_healthkit_uuid, payload_json)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (review_id, review) in &snapshot.reviews {
                let payload_json = to_json(review)?;
                let linked_canonical = review.linked_canonical_id.as_ref().map(|c| c.0.as_str());
                stmt.execute(params![
                    review_id,
                    linked_canonical,
                    review.linked_healthkit_uuid.as_deref(),
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO orphaned_reviews
                     (review_id, original_canonical_id, status, payload_json)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (review_id, orphaned) in &snapshot.orphaned_reviews {
                let payload_json = to_json(orphaned)?;
                stmt.execute(params![
                    review_id,
                    orphaned.original_canonical_id.0,
                    orphaned_status_str(orphaned.status),
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO conflicts
                     (seq_idx, ecosystem, origin_record_id, reason, incoming_revision)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                )
                .map_err(storage_err)?;
            for (idx, conflict) in snapshot.conflicts.iter().enumerate() {
                stmt.execute(params![
                    idx_to_i64(idx)?,
                    conflict.key.ecosystem.as_str(),
                    conflict.key.origin_record_id,
                    conflict.reason,
                    conflict.incoming_revision.to_string(),
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO decision_log
                     (seq_idx, decision_id, undone, action_json, prior_state_json)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                )
                .map_err(storage_err)?;
            for (idx, entry) in snapshot.decision_log.iter().enumerate() {
                let action_json = to_json(&entry.action)?;
                let stored_prior = StoredDecisionUndoSnapshot::from(&entry.prior_state);
                let prior_state_json = to_json(&stored_prior)?;
                stmt.execute(params![
                    idx_to_i64(idx)?,
                    entry.id.0,
                    i64::from(entry.undone),
                    action_json,
                    prior_state_json,
                ])
                .map_err(storage_err)?;
            }
        }

        tx.execute(
            "INSERT INTO engine_meta (key, value) VALUES ('next_decision_seq', ?1)",
            params![snapshot.next_decision_seq.to_string()],
        )
        .map_err(storage_err)?;

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO policy_versions
                     (seq_idx, version, effective_from_ms, primary_watch_device_id)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (idx, version) in snapshot.policy.versions.iter().enumerate() {
                stmt.execute(params![
                    idx_to_i64(idx)?,
                    version.version.to_string(),
                    version.effective_from_ms,
                    version.primary_watch_device_id.as_deref(),
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO passive_samples
                     (ecosystem, origin_record_id, metric, start_ms, end_ms, payload_json)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                )
                .map_err(storage_err)?;
            for (key, sample) in &snapshot.passive_samples {
                let metric_label = enum_label(&sample.metric)?;
                let payload_json = to_json(sample)?;
                stmt.execute(params![
                    key.ecosystem.as_str(),
                    key.origin_record_id,
                    metric_label,
                    sample.start_ms,
                    sample.end_ms,
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO passive_tombstones
                     (seq_idx, ecosystem, origin_prefix, deleted_at_ms)
                     VALUES (?1, ?2, ?3, ?4)",
                )
                .map_err(storage_err)?;
            for (idx, tombstone) in snapshot.passive_tombstones.iter().enumerate() {
                stmt.execute(params![
                    idx_to_i64(idx)?,
                    tombstone.ecosystem.as_str(),
                    tombstone.origin_prefix,
                    tombstone.deleted_at_ms,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO sleep_sessions
                     (ecosystem, origin_record_id, start_ms, end_ms, payload_json)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                )
                .map_err(storage_err)?;
            for (key, session) in &snapshot.sleep_sessions {
                let payload_json = to_json(session)?;
                stmt.execute(params![
                    key.ecosystem.as_str(),
                    key.origin_record_id,
                    session.start_ms,
                    session.end_ms,
                    payload_json,
                ])
                .map_err(storage_err)?;
            }
        }

        {
            let mut stmt = tx
                .prepare("INSERT INTO processed_batches (batch_id) VALUES (?1)")
                .map_err(storage_err)?;
            for batch_id in &snapshot.processed_batch_ids {
                stmt.execute(params![batch_id]).map_err(storage_err)?;
            }
        }

        tx.commit().map_err(storage_err)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[cfg(feature = "sqlite")]
    use crate::types::{
        DeviceKind, HearthFitSessionMeta, LoggedSet, PassiveMetricKind, PassiveSampleValue,
        SleepStageKind, SleepStageSegment, SourceAttribution, WorkoutMetrics, WorkoutSubtype,
    };

    #[test]
    fn memory_store_starts_empty_and_round_trips() {
        let mut store = MemoryStore::new();
        assert_eq!(store.load_snapshot(), Ok(EngineStateSnapshot::default()));

        let mut snap = EngineStateSnapshot {
            next_decision_seq: 7,
            ..EngineStateSnapshot::default()
        };
        snap.processed_batch_ids.insert("batch-001".to_string());

        store.save_snapshot(&snap).expect("save to memory store");
        assert_eq!(store.load_snapshot(), Ok(snap));
    }

    #[cfg(feature = "sqlite")]
    fn build_rich_snapshot() -> EngineStateSnapshot {
        let key_ah_watch = RecordKey::new(Ecosystem::AppleHealth, "ah-run-001");
        let key_hc_phone = RecordKey::new(Ecosystem::HealthConnect, "hc-run-001");
        let key_hf_local = RecordKey::new(Ecosystem::HearthFit, "hf-strength-001");
        let key_mirror = RecordKey::new(Ecosystem::HealthConnect, "hc-mirror-001");
        let key_tomb = RecordKey::new(Ecosystem::AppleHealth, "ah-deleted-001");
        let key_conflict = RecordKey::new(Ecosystem::AppleHealth, "ah-deleted-001");
        let key_sep_a = RecordKey::new(Ecosystem::AppleHealth, "ah-sep-a");
        let key_sep_b = RecordKey::new(Ecosystem::HealthConnect, "hc-sep-b");

        let cid_auto = CanonicalWorkoutId("cw-auto-001".to_string());
        let cid_manual = CanonicalWorkoutId("cw-manual-001".to_string());
        let cid_legacy = CanonicalWorkoutId("cw-legacy-001".to_string());
        let cid_orphan = CanonicalWorkoutId("cw-orphan-001".to_string());

        let rec_watch = SourceWorkoutRecord {
            key: key_ah_watch.clone(),
            revision: 3,
            title: Some("Morning Tempo Run".to_string()),
            subtype: WorkoutSubtype::RunningOutdoor,
            start_ms: 1_750_000_000_000,
            end_ms: 1_750_002_400_000,
            tz_offset_minutes: Some(-240),
            attribution: SourceAttribution::new(
                Ecosystem::AppleHealth,
                Some("Watch Workout App".to_string()),
                Some("watch_alpha".to_string()),
                DeviceKind::WatchOrWearable,
            ),
            metrics: WorkoutMetrics {
                hr_series_count: 240,
                avg_hr_bpm: Some(154.375),
                max_hr_bpm: Some(179.5),
                gps_route_completed: true,
                gps_route_consent: true,
                gps_route_points: 512,
                gps_route_revision: 2,
                gps_route_hash: Some("sha256:abcdef0123456789".to_string()),
                distance_meters: Some(8_123.456),
                active_energy_kcal: Some(512.75),
                total_energy_kcal: Some(590.25),
                has_splits: true,
                has_elevation: true,
                elevation_gain_meters: Some(84.2),
                has_pause_intervals: true,
            },
            hearth_fit: None,
            healthkit_uuid: Some("hk-uuid-001".to_string()),
            contains_new_user_edit: false,
        };

        let rec_hf = SourceWorkoutRecord {
            key: key_hf_local.clone(),
            revision: 5,
            title: Some("Upper Body Strength".to_string()),
            subtype: WorkoutSubtype::TraditionalStrength,
            start_ms: 1_750_010_000_000,
            end_ms: 1_750_013_600_000,
            tz_offset_minutes: Some(60),
            attribution: SourceAttribution::new(
                Ecosystem::HearthFit,
                Some("Hearth Fit".to_string()),
                Some("phone_beta".to_string()),
                DeviceKind::Phone,
            ),
            metrics: WorkoutMetrics {
                hr_series_count: 0,
                avg_hr_bpm: None,
                max_hr_bpm: None,
                gps_route_completed: false,
                gps_route_consent: false,
                gps_route_points: 0,
                gps_route_revision: 0,
                gps_route_hash: None,
                distance_meters: None,
                active_energy_kcal: None,
                total_energy_kcal: None,
                has_splits: false,
                has_elevation: false,
                elevation_gain_meters: None,
                has_pause_intervals: false,
            },
            hearth_fit: Some(HearthFitSessionMeta {
                session_id: "session-001".to_string(),
                completed_sets: vec![
                    LoggedSet {
                        set_id: "set-1".to_string(),
                        exercise: "Bench Press".to_string(),
                        reps: 8,
                        weight_kg: Some(62.5),
                    },
                    LoggedSet {
                        set_id: "set-2".to_string(),
                        exercise: "Pull Up".to_string(),
                        reps: 10,
                        weight_kg: None,
                    },
                ],
                is_core_only: false,
            }),
            healthkit_uuid: None,
            contains_new_user_edit: true,
        };

        let mut source_records = BTreeMap::new();
        source_records.insert(key_ah_watch.clone(), rec_watch);
        source_records.insert(key_hf_local.clone(), rec_hf);

        let mut mirror_map = BTreeMap::new();
        mirror_map.insert(key_mirror, key_ah_watch.clone());

        let mut tombstones = BTreeMap::new();
        tombstones.insert(
            key_tomb.clone(),
            Tombstone {
                key: key_tomb,
                deleted_at_ms: 1_750_020_000_000,
                revision: 4,
            },
        );

        let mut manual_groups = BTreeMap::new();
        manual_groups.insert(
            cid_manual.clone(),
            ManualGroupRecord {
                canonical_id: cid_manual.clone(),
                members: [key_ah_watch.clone(), key_hc_phone.clone()]
                    .into_iter()
                    .collect(),
                manual_primary: Some(key_ah_watch.clone()),
                is_legacy_link: false,
            },
        );
        manual_groups.insert(
            cid_legacy.clone(),
            ManualGroupRecord {
                canonical_id: cid_legacy.clone(),
                members: [key_hf_local.clone()].into_iter().collect(),
                manual_primary: None,
                is_legacy_link: true,
            },
        );

        let mut keep_separate_pairs = BTreeSet::new();
        keep_separate_pairs.insert(RecordKey::normalized_pair(
            key_sep_a.clone(),
            key_sep_b.clone(),
        ));

        let mut auto_manual_primaries = BTreeMap::new();
        auto_manual_primaries.insert(cid_auto.clone(), key_ah_watch.clone());

        let mut canonical_id_hints = BTreeMap::new();
        canonical_id_hints.insert(key_ah_watch.clone(), cid_auto.clone());
        canonical_id_hints.insert(key_hf_local.clone(), cid_legacy.clone());

        let mut reviews = BTreeMap::new();
        reviews.insert(
            "review-001".to_string(),
            WorkoutReview {
                review_id: "review-001".to_string(),
                linked_canonical_id: Some(cid_auto.clone()),
                linked_healthkit_uuid: Some("hk-uuid-001".to_string()),
                effort: Some(8),
                focus: Some("Pacing".to_string()),
                notes: Some("Steady negative splits.".to_string()),
            },
        );

        let mut orphaned_reviews = BTreeMap::new();
        orphaned_reviews.insert(
            "review-orphan-1".to_string(),
            OrphanedReview {
                review: WorkoutReview {
                    review_id: "review-orphan-1".to_string(),
                    linked_canonical_id: Some(cid_orphan.clone()),
                    linked_healthkit_uuid: None,
                    effort: Some(6),
                    focus: None,
                    notes: Some("Prompt pending.".to_string()),
                },
                original_canonical_id: cid_orphan.clone(),
                status: OrphanedReviewStatus::PromptKeepOrDelete,
            },
        );
        orphaned_reviews.insert(
            "review-orphan-2".to_string(),
            OrphanedReview {
                review: WorkoutReview {
                    review_id: "review-orphan-2".to_string(),
                    linked_canonical_id: None,
                    linked_healthkit_uuid: Some("hk-uuid-deleted".to_string()),
                    effort: Some(9),
                    focus: Some("Endurance".to_string()),
                    notes: None,
                },
                original_canonical_id: cid_orphan,
                status: OrphanedReviewStatus::KeptPrivately,
            },
        );

        let conflicts = vec![ConflictRecord {
            key: key_conflict,
            reason: "user_edit_on_tombstoned_record".to_string(),
            incoming_revision: 5,
        }];

        let prior_state_with_hints = DecisionUndoSnapshot {
            manual_groups: manual_groups.clone(),
            keep_separate_pairs: keep_separate_pairs.clone(),
            auto_manual_primaries: auto_manual_primaries.clone(),
            canonical_id_hints: canonical_id_hints.clone(),
        };

        let decision_log = vec![
            DecisionLogEntry {
                id: DecisionId("dec-001".to_string()),
                action: TriageAction::Merge {
                    keys: vec![key_ah_watch.clone(), key_hc_phone.clone()],
                    manual_primary: Some(key_ah_watch.clone()),
                },
                undone: false,
                prior_state: DecisionUndoSnapshot::default(),
            },
            DecisionLogEntry {
                id: DecisionId("dec-002".to_string()),
                action: TriageAction::KeepSeparate {
                    keys: vec![key_sep_a, key_sep_b],
                },
                undone: true,
                prior_state: prior_state_with_hints,
            },
            DecisionLogEntry {
                id: DecisionId("dec-003".to_string()),
                action: TriageAction::SetManualPrimary {
                    canonical_id: cid_auto,
                    primary_key: key_ah_watch,
                },
                undone: false,
                prior_state: DecisionUndoSnapshot::default(),
            },
        ];

        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(1_740_000_000_000, None);
        policy.append_version(1_745_000_000_000, Some("watch_alpha".to_string()));
        policy.append_version(1_750_000_000_000, Some("watch_beta".to_string()));

        let mut passive_samples = BTreeMap::new();
        let step_key = RecordKey::new(Ecosystem::AppleHealth, "steps-001");
        passive_samples.insert(
            step_key.clone(),
            PassiveIntervalSample {
                key: step_key,
                metric: PassiveMetricKind::Steps,
                start_ms: 1_750_000_000_000,
                end_ms: 1_750_000_600_000,
                value: PassiveSampleValue::Integer(1_001),
                attribution: SourceAttribution::new(
                    Ecosystem::AppleHealth,
                    Some("Watch OS".to_string()),
                    Some("watch_alpha".to_string()),
                    DeviceKind::WatchOrWearable,
                ),
            },
        );
        let hr_key = RecordKey::new(Ecosystem::HealthConnect, "hr-001:0");
        passive_samples.insert(
            hr_key.clone(),
            PassiveIntervalSample {
                key: hr_key,
                metric: PassiveMetricKind::HeartRateBpm,
                start_ms: 1_750_000_100_000,
                end_ms: 1_750_000_101_000,
                value: PassiveSampleValue::Float(72.625),
                attribution: SourceAttribution::new(
                    Ecosystem::HealthConnect,
                    Some("Wear App".to_string()),
                    Some("watch_beta".to_string()),
                    DeviceKind::WatchOrWearable,
                ),
            },
        );

        let passive_tombstones = vec![
            PassiveTombstone {
                ecosystem: Ecosystem::AppleHealth,
                origin_prefix: "hr-del-1".to_string(),
                deleted_at_ms: 1_750_030_000_000,
            },
            PassiveTombstone {
                ecosystem: Ecosystem::HealthConnect,
                origin_prefix: "steps-del-2".to_string(),
                deleted_at_ms: 1_750_030_500_000,
            },
        ];

        let mut sleep_sessions = BTreeMap::new();
        let sleep_key = RecordKey::new(Ecosystem::AppleHealth, "sleep-001");
        sleep_sessions.insert(
            sleep_key.clone(),
            SleepSession {
                key: sleep_key,
                start_ms: 1_749_960_000_000,
                end_ms: 1_749_988_800_000,
                asleep_duration_ms: 27_000_000,
                in_bed_duration_ms: Some(28_800_000),
                stages: vec![
                    SleepStageSegment {
                        start_ms: 1_749_960_000_000,
                        end_ms: 1_749_963_600_000,
                        stage: SleepStageKind::Core,
                    },
                    SleepStageSegment {
                        start_ms: 1_749_963_600_000,
                        end_ms: 1_749_967_200_000,
                        stage: SleepStageKind::Deep,
                    },
                    SleepStageSegment {
                        start_ms: 1_749_967_200_000,
                        end_ms: 1_749_970_800_000,
                        stage: SleepStageKind::Rem,
                    },
                ],
                attribution: SourceAttribution::new(
                    Ecosystem::AppleHealth,
                    Some("Sleep Tracker".to_string()),
                    Some("watch_alpha".to_string()),
                    DeviceKind::WatchOrWearable,
                ),
            },
        );

        let mut processed_batch_ids = BTreeSet::new();
        processed_batch_ids.insert("batch-alpha".to_string());
        processed_batch_ids.insert("batch-beta".to_string());

        EngineStateSnapshot {
            source_records,
            mirror_map,
            tombstones,
            manual_groups,
            keep_separate_pairs,
            auto_manual_primaries,
            canonical_id_hints,
            reviews,
            orphaned_reviews,
            conflicts,
            decision_log,
            next_decision_seq: 42,
            policy,
            passive_samples,
            passive_tombstones,
            sleep_sessions,
            processed_batch_ids,
        }
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn fresh_databases_load_default_snapshot() {
        let mem_store = SqliteStore::open_in_memory().expect("open in-memory sqlite store");
        assert_eq!(
            mem_store.load_snapshot(),
            Ok(EngineStateSnapshot::default())
        );

        let dir = tempfile::tempdir().expect("create tempdir");
        let db_path = dir.path().join("fresh.sqlite");
        let file_store = SqliteStore::open(&db_path).expect("open file-backed sqlite store");
        assert_eq!(
            file_store.load_snapshot(),
            Ok(EngineStateSnapshot::default())
        );
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn file_backed_sqlite_enables_wal_and_durability_pragmas() {
        let dir = tempfile::tempdir().expect("create tempdir");
        let db_path = dir.path().join("wal_check.sqlite");
        let store = SqliteStore::open(&db_path).expect("open file-backed sqlite store");

        let journal_mode: String = store
            .conn
            .query_row("PRAGMA journal_mode;", [], |row| row.get(0))
            .expect("query journal_mode");
        assert_eq!(journal_mode.to_ascii_lowercase(), "wal");

        let foreign_keys: i64 = store
            .conn
            .query_row("PRAGMA foreign_keys;", [], |row| row.get(0))
            .expect("query foreign_keys");
        assert_eq!(foreign_keys, 1);

        let synchronous: i64 = store
            .conn
            .query_row("PRAGMA synchronous;", [], |row| row.get(0))
            .expect("query synchronous");
        assert_eq!(synchronous, 2);

        let busy_timeout: i64 = store
            .conn
            .query_row("PRAGMA busy_timeout;", [], |row| row.get(0))
            .expect("query busy_timeout");
        assert_eq!(busy_timeout, 5000);

        let schema_version: String = store
            .conn
            .query_row(
                "SELECT value FROM schema_meta WHERE key = 'schema_version'",
                [],
                |row| row.get(0),
            )
            .expect("query schema_version");
        assert_eq!(schema_version, SCHEMA_VERSION.to_string());
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn rich_snapshot_persists_with_exact_fidelity_across_close_and_reopen() {
        let dir = tempfile::tempdir().expect("create tempdir");
        let db_path = dir.path().join("rich_roundtrip.sqlite");
        let saved = build_rich_snapshot();

        {
            let mut store = SqliteStore::open(&db_path).expect("open sqlite store");
            store.save_snapshot(&saved).expect("save rich snapshot");
            let loaded_same_conn = store.load_snapshot().expect("load from open store");
            assert_eq!(loaded_same_conn, saved);
        }

        let reopened = SqliteStore::open(&db_path).expect("reopen sqlite store");
        let loaded_after_reopen = reopened.load_snapshot().expect("load after reopen");
        assert_eq!(loaded_after_reopen, saved);
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn sequential_saves_overwrite_cleanly_without_stale_rows() {
        let dir = tempfile::tempdir().expect("create tempdir");
        let db_path = dir.path().join("overwrite.sqlite");
        let rich = build_rich_snapshot();

        let mut reduced = rich.clone();
        let removed_key = RecordKey::new(Ecosystem::HearthFit, "hf-strength-001");
        reduced.source_records.remove(&removed_key);
        reduced
            .manual_groups
            .remove(&CanonicalWorkoutId("cw-legacy-001".to_string()));
        reduced.canonical_id_hints.remove(&removed_key);
        reduced.orphaned_reviews.remove("review-orphan-1");
        reduced.conflicts.clear();
        reduced.decision_log.truncate(1);
        reduced.processed_batch_ids.remove("batch-alpha");
        reduced.next_decision_seq = 99;

        {
            let mut store = SqliteStore::open(&db_path).expect("open sqlite store");
            store.save_snapshot(&rich).expect("save initial rich state");
            store
                .save_snapshot(&reduced)
                .expect("overwrite with reduced state");
        }

        {
            let mut reopened = SqliteStore::open(&db_path).expect("reopen sqlite store");
            assert_eq!(reopened.load_snapshot(), Ok(reduced));

            let empty = EngineStateSnapshot::default();
            reopened
                .save_snapshot(&empty)
                .expect("overwrite with empty default state");
        }

        let reopened_empty = SqliteStore::open(&db_path).expect("reopen empty sqlite store");
        assert_eq!(
            reopened_empty.load_snapshot(),
            Ok(EngineStateSnapshot::default())
        );
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn in_memory_store_handles_large_u64_values() {
        let mut store = SqliteStore::open_in_memory().expect("open in-memory store");
        let mut snapshot = EngineStateSnapshot {
            next_decision_seq: u64::MAX,
            ..EngineStateSnapshot::default()
        };
        let key = RecordKey::new(Ecosystem::AppleHealth, "max-rev");
        snapshot.tombstones.insert(
            key.clone(),
            Tombstone {
                key,
                deleted_at_ms: 1_750_000_000_000,
                revision: u64::MAX,
            },
        );
        snapshot.policy.versions.push(PolicyVersion {
            version: u64::MAX,
            effective_from_ms: 1_750_000_000_000,
            primary_watch_device_id: Some("watch_max".to_string()),
        });

        store.save_snapshot(&snapshot).expect("save max u64 state");
        assert_eq!(store.load_snapshot(), Ok(snapshot));
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn corrupted_payload_maps_to_serialization_error() {
        let store = SqliteStore::open_in_memory().expect("open in-memory store");
        store
            .conn
            .execute(
                "INSERT INTO reviews (review_id, linked_canonical_id, linked_healthkit_uuid, payload_json)
                 VALUES ('bad-rev', NULL, NULL, '{not valid json')",
                [],
            )
            .expect("insert malformed review row");

        let err = store
            .load_snapshot()
            .expect_err("malformed json must return serialization error");
        assert!(matches!(err, DedupeError::Serialization(_)));
    }

    #[cfg(feature = "sqlite")]
    #[test]
    fn unsupported_schema_version_maps_to_storage_error() {
        let dir = tempfile::tempdir().expect("create tempdir");
        let db_path = dir.path().join("future_schema.sqlite");
        {
            let store = SqliteStore::open(&db_path).expect("open sqlite store");
            store
                .conn
                .execute(
                    "UPDATE schema_meta SET value = '999' WHERE key = 'schema_version'",
                    [],
                )
                .expect("bump schema version");
        }

        let err = SqliteStore::open(&db_path)
            .expect_err("reopening unsupported schema version must fail");
        assert!(matches!(err, DedupeError::Storage(_)));
    }
}

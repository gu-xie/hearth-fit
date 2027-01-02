//! Bridge between the Vault SQLCipher database and `hearth-dedupe`.
//!
//! Persists `hearth_dedupe::EngineStateSnapshot` into `dedupe_engine_state` (JSON-safe encoding
//! for struct-keyed maps), synchronizes Vault tables into `DedupeEngine` without altering any
//! read-only cutover guarantees, and exposes canonical workout/triage/passive/sleep queries.

use crate::db::Database;
use anyhow::{anyhow, Context, Result};
use chrono::{DateTime, Utc};
use hearth_dedupe::{
    normalize_apple_health_subtype, normalize_health_connect_subtype, CanonicalSleepEntry,
    CanonicalWorkout, CanonicalWorkoutId, ConflictRecord, DailyTotalsSummary, DecisionId,
    DecisionLogEntry, DecisionUndoSnapshot, DedupeEngine, DedupeError, DedupeStore, DeviceKind,
    DevicePriorityPolicy, Ecosystem as DedupeEcosystem, EngineStateSnapshot, HearthFitSessionMeta,
    LoggedSet, ManualGroupRecord, MemoryStore, OrphanedReview, PassiveIntervalSample,
    PassiveMetricKind, PassiveSampleValue, PassiveTombstone, PolicyVersion as DedupePolicyVersion,
    ReconciledPassiveInterval, RecordKey, SleepSession, SleepStageSegment, SourceAttribution,
    SourceWorkoutRecord, TimestampMs, Tombstone as DedupeTombstone, TriageAction, TriageItem,
    TriageStatus, WorkoutMetrics, WorkoutReview, WorkoutSubtype,
};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use uuid::Uuid;

const LB_TO_KG: f64 = 0.453_592_37;

/// Summary returned by [`sync_vault_to_dedupe_engine`].
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DedupeSyncSummary {
    pub canonical_revision: i64,
    pub state_changed: bool,
    pub canonical_workout_count: usize,
    pub unresolved_triage_count: usize,
    pub reconciled_sleep_count: usize,
}

/// JSON-safe representation of [`DecisionUndoSnapshot`] (struct map keys encoded as pair lists).
#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedDecisionUndoSnapshot {
    manual_groups: Vec<(CanonicalWorkoutId, ManualGroupRecord)>,
    keep_separate_pairs: Vec<(RecordKey, RecordKey)>,
    auto_manual_primaries: Vec<(CanonicalWorkoutId, RecordKey)>,
    canonical_id_hints: Vec<(RecordKey, CanonicalWorkoutId)>,
}

impl From<&DecisionUndoSnapshot> for PersistedDecisionUndoSnapshot {
    fn from(s: &DecisionUndoSnapshot) -> Self {
        Self {
            manual_groups: s
                .manual_groups
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            keep_separate_pairs: s.keep_separate_pairs.iter().cloned().collect(),
            auto_manual_primaries: s
                .auto_manual_primaries
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            canonical_id_hints: s
                .canonical_id_hints
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
        }
    }
}

impl From<PersistedDecisionUndoSnapshot> for DecisionUndoSnapshot {
    fn from(s: PersistedDecisionUndoSnapshot) -> Self {
        Self {
            manual_groups: s.manual_groups.into_iter().collect(),
            keep_separate_pairs: s.keep_separate_pairs.into_iter().collect(),
            auto_manual_primaries: s.auto_manual_primaries.into_iter().collect(),
            canonical_id_hints: s.canonical_id_hints.into_iter().collect(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedDecisionLogEntry {
    id: DecisionId,
    action: TriageAction,
    undone: bool,
    prior_state: PersistedDecisionUndoSnapshot,
}

impl From<&DecisionLogEntry> for PersistedDecisionLogEntry {
    fn from(e: &DecisionLogEntry) -> Self {
        Self {
            id: e.id.clone(),
            action: e.action.clone(),
            undone: e.undone,
            prior_state: PersistedDecisionUndoSnapshot::from(&e.prior_state),
        }
    }
}

impl From<PersistedDecisionLogEntry> for DecisionLogEntry {
    fn from(e: PersistedDecisionLogEntry) -> Self {
        Self {
            id: e.id,
            action: e.action,
            undone: e.undone,
            prior_state: e.prior_state.into(),
        }
    }
}

/// JSON-safe representation of [`EngineStateSnapshot`] for `dedupe_engine_state.state_json`.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct PersistedEngineState {
    source_records: Vec<(RecordKey, SourceWorkoutRecord)>,
    mirror_map: Vec<(RecordKey, RecordKey)>,
    tombstones: Vec<(RecordKey, DedupeTombstone)>,
    manual_groups: Vec<(CanonicalWorkoutId, ManualGroupRecord)>,
    keep_separate_pairs: Vec<(RecordKey, RecordKey)>,
    auto_manual_primaries: Vec<(CanonicalWorkoutId, RecordKey)>,
    canonical_id_hints: Vec<(RecordKey, CanonicalWorkoutId)>,
    reviews: BTreeMap<String, WorkoutReview>,
    orphaned_reviews: BTreeMap<String, OrphanedReview>,
    conflicts: Vec<ConflictRecord>,
    decision_log: Vec<PersistedDecisionLogEntry>,
    next_decision_seq: u64,
    policy: DevicePriorityPolicy,
    passive_samples: Vec<(RecordKey, PassiveIntervalSample)>,
    passive_tombstones: Vec<PassiveTombstone>,
    sleep_sessions: Vec<(RecordKey, SleepSession)>,
    processed_batch_ids: Vec<String>,
}

// Detail reports need the same committed policy and sleep winners as the
// feed. Read just those fields from the authoritative snapshot, without
// constructing an engine, replaying workouts or loading triage history.
#[derive(Default, Deserialize)]
pub(crate) struct SleepState {
    pub policy: DevicePriorityPolicy,
    pub sleep_sessions: Vec<(RecordKey, SleepSession)>,
}

#[derive(Default, Deserialize)]
pub(crate) struct PolicyState {
    pub policy: DevicePriorityPolicy,
}

pub(crate) fn report_state<T: serde::de::DeserializeOwned + Default>(
    db: &Database,
) -> Result<(T, i64)> {
    let row: Option<(String, i64)> = db
        .conn()
        .query_row(
            "SELECT state_json, canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    match row {
        Some((json, revision)) => Ok((serde_json::from_str(&json)?, revision)),
        None => Ok((T::default(), 0)),
    }
}

impl From<&EngineStateSnapshot> for PersistedEngineState {
    fn from(s: &EngineStateSnapshot) -> Self {
        Self {
            source_records: s
                .source_records
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            mirror_map: s
                .mirror_map
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            tombstones: s
                .tombstones
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            manual_groups: s
                .manual_groups
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            keep_separate_pairs: s.keep_separate_pairs.iter().cloned().collect(),
            auto_manual_primaries: s
                .auto_manual_primaries
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            canonical_id_hints: s
                .canonical_id_hints
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            reviews: s.reviews.clone(),
            orphaned_reviews: s.orphaned_reviews.clone(),
            conflicts: s.conflicts.clone(),
            decision_log: s
                .decision_log
                .iter()
                .map(PersistedDecisionLogEntry::from)
                .collect(),
            next_decision_seq: s.next_decision_seq,
            policy: s.policy.clone(),
            passive_samples: s
                .passive_samples
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            passive_tombstones: s.passive_tombstones.clone(),
            sleep_sessions: s
                .sleep_sessions
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect(),
            processed_batch_ids: s.processed_batch_ids.iter().cloned().collect(),
        }
    }
}

impl From<PersistedEngineState> for EngineStateSnapshot {
    fn from(s: PersistedEngineState) -> Self {
        Self {
            source_records: s.source_records.into_iter().collect(),
            mirror_map: s.mirror_map.into_iter().collect(),
            tombstones: s.tombstones.into_iter().collect(),
            manual_groups: s.manual_groups.into_iter().collect(),
            keep_separate_pairs: s.keep_separate_pairs.into_iter().collect(),
            auto_manual_primaries: s.auto_manual_primaries.into_iter().collect(),
            canonical_id_hints: s.canonical_id_hints.into_iter().collect(),
            reviews: s.reviews,
            orphaned_reviews: s.orphaned_reviews,
            conflicts: s.conflicts,
            decision_log: s.decision_log.into_iter().map(Into::into).collect(),
            next_decision_seq: s.next_decision_seq,
            policy: s.policy,
            passive_samples: s.passive_samples.into_iter().collect(),
            passive_tombstones: s.passive_tombstones,
            sleep_sessions: s.sleep_sessions.into_iter().collect(),
            processed_batch_ids: s.processed_batch_ids.into_iter().collect(),
        }
    }
}

pub fn serialize_engine_snapshot(snapshot: &EngineStateSnapshot) -> Result<String, DedupeError> {
    let persisted = PersistedEngineState::from(snapshot);
    serde_json::to_string(&persisted).map_err(|e| DedupeError::Serialization(e.to_string()))
}

pub fn deserialize_engine_snapshot(raw: &str) -> Result<EngineStateSnapshot, DedupeError> {
    let persisted: PersistedEngineState =
        serde_json::from_str(raw).map_err(|e| DedupeError::Serialization(e.to_string()))?;
    Ok(persisted.into())
}

/// SQLCipher-backed [`DedupeStore`] operating on the Vault's `dedupe_engine_state` table.
pub struct SqlCipherDedupeStore<'a> {
    conn: &'a Connection,
}

impl<'a> SqlCipherDedupeStore<'a> {
    pub fn new(conn: &'a Connection) -> Self {
        Self { conn }
    }
}

impl DedupeStore for SqlCipherDedupeStore<'_> {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError> {
        let raw: Option<String> = self
            .conn
            .query_row(
                "SELECT state_json FROM dedupe_engine_state WHERE id = 1",
                [],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| DedupeError::Storage(e.to_string()))?;
        match raw {
            Some(json) => deserialize_engine_snapshot(&json),
            None => Ok(EngineStateSnapshot::default()),
        }
    }

    fn save_snapshot(&mut self, snapshot: &EngineStateSnapshot) -> Result<(), DedupeError> {
        let _ = save_snapshot_on_conn(self.conn, snapshot)
            .map_err(|e| DedupeError::Storage(e.to_string()))?;
        Ok(())
    }
}

/// Parses a Vault/API `device_kind` or `device_tier` string into `hearth_dedupe::DeviceKind`.
pub fn parse_device_kind(raw: &str) -> DeviceKind {
    match raw.trim().to_ascii_lowercase().as_str() {
        "watch_or_wearable" | "watch" | "wearable" => DeviceKind::WatchOrWearable,
        "phone" => DeviceKind::Phone,
        "connected_equipment" | "equipment" => DeviceKind::ConnectedEquipment,
        _ => DeviceKind::Unknown,
    }
}

pub fn device_kind_as_str(kind: DeviceKind) -> &'static str {
    match kind {
        DeviceKind::WatchOrWearable => "watch_or_wearable",
        DeviceKind::Phone => "phone",
        DeviceKind::ConnectedEquipment => "connected_equipment",
        DeviceKind::Unknown => "unknown",
    }
}

fn parse_vault_ecosystem(raw: &str) -> Option<DedupeEcosystem> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "ios" | "apple_health" => Some(DedupeEcosystem::AppleHealth),
        "android" | "health_connect" => Some(DedupeEcosystem::HealthConnect),
        "hearth_fit" => Some(DedupeEcosystem::HearthFit),
        _ => None,
    }
}

fn parse_rfc3339_ms(s: &str) -> Result<TimestampMs> {
    let dt = DateTime::parse_from_rfc3339(s.trim())
        .with_context(|| format!("parsing RFC3339 timestamp '{s}'"))?;
    Ok(dt.timestamp_millis())
}

fn normalize_uuid_lower_or_raw(raw: &str) -> String {
    let trimmed = raw.trim();
    Uuid::parse_str(trimmed)
        .map(|u| u.hyphenated().to_string())
        .unwrap_or_else(|_| trimmed.to_string())
}

fn normalize_workout_subtype(
    eco: DedupeEcosystem,
    raw_activity_type: &str,
    canonical_subtype: &str,
    is_indoor: bool,
) -> WorkoutSubtype {
    let base = match eco {
        DedupeEcosystem::AppleHealth => {
            let primary = normalize_apple_health_subtype(raw_activity_type);
            if primary == WorkoutSubtype::Other {
                normalize_apple_health_subtype(canonical_subtype)
            } else {
                primary
            }
        }
        DedupeEcosystem::HealthConnect => {
            let primary = normalize_health_connect_subtype(raw_activity_type);
            if primary == WorkoutSubtype::Other {
                normalize_health_connect_subtype(canonical_subtype)
            } else {
                primary
            }
        }
        DedupeEcosystem::HearthFit => {
            let primary = normalize_apple_health_subtype(raw_activity_type);
            if primary == WorkoutSubtype::Other {
                WorkoutSubtype::TraditionalStrength
            } else {
                primary
            }
        }
    };

    if is_indoor {
        match base {
            WorkoutSubtype::RunningOutdoor => WorkoutSubtype::RunningIndoor,
            WorkoutSubtype::CyclingOutdoor => WorkoutSubtype::CyclingIndoor,
            WorkoutSubtype::SwimmingOutdoor => WorkoutSubtype::SwimmingIndoor,
            other => other,
        }
    } else {
        base
    }
}

fn map_passive_metric(metric_type: &str) -> Option<PassiveMetricKind> {
    match metric_type {
        "steps" => Some(PassiveMetricKind::Steps),
        "active_calories_kcal" | "active_energy_burned" => Some(PassiveMetricKind::ActiveEnergyKcal),
        "distance_walk_run_m" | "distance_meters" | "distance" => {
            Some(PassiveMetricKind::DistanceWalkingRunningMeters)
        }
        "distance_cycling_m" => Some(PassiveMetricKind::DistanceCyclingMeters),
        "distance_swimming_m" => Some(PassiveMetricKind::DistanceSwimmingMeters),
        "heart_rate_bpm" | "heart_rate" => Some(PassiveMetricKind::HeartRateBpm),
        _ => None,
    }
}

fn table_exists(conn: &Connection, table: &str) -> Result<bool> {
    let exists: bool = conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1)",
        [table],
        |r| r.get(0),
    )?;
    Ok(exists)
}

fn save_snapshot_on_conn(
    conn: &Connection,
    snapshot: &EngineStateSnapshot,
) -> Result<(i64, bool)> {
    let encoded = serialize_engine_snapshot(snapshot)
        .map_err(|e| anyhow!("serializing dedupe engine snapshot: {e}"))?;
    let existing: Option<(String, i64)> = conn
        .query_row(
            "SELECT state_json, canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;

    let now = Utc::now().to_rfc3339();
    match existing {
        Some((old_json, old_rev)) => {
            if old_json == encoded {
                return Ok((old_rev, false));
            }
            let next_rev = old_rev + 1;
            conn.execute(
                "UPDATE dedupe_engine_state
                 SET state_json = ?1, canonical_revision = ?2, updated_at = ?3
                 WHERE id = 1",
                params![encoded, next_rev, now],
            )?;
            Ok((next_rev, true))
        }
        None => {
            let is_empty = *snapshot == EngineStateSnapshot::default();
            let initial_rev = if is_empty { 0 } else { 1 };
            conn.execute(
                "INSERT INTO dedupe_engine_state (id, state_json, canonical_revision, updated_at)
                 VALUES (1, ?1, ?2, ?3)",
                params![encoded, initial_rev, now],
            )?;
            Ok((initial_rev, !is_empty))
        }
    }
}

/// Loads the persisted [`EngineStateSnapshot`] from `dedupe_engine_state` (or default if absent).
pub fn load_dedupe_snapshot(db: &Database) -> Result<EngineStateSnapshot> {
    load_dedupe_snapshot_on_conn(db.conn())
}

pub(crate) fn load_dedupe_snapshot_on_conn(conn: &Connection) -> Result<EngineStateSnapshot> {
    if !table_exists(conn, "dedupe_engine_state")? {
        return Ok(EngineStateSnapshot::default());
    }
    let store = SqlCipherDedupeStore::new(conn);
    store
        .load_snapshot()
        .map_err(|e| anyhow!("loading dedupe snapshot: {e}"))
}

/// Persists `snapshot` into `dedupe_engine_state`, incrementing `canonical_revision` only if
/// state actually changed. Returns `(canonical_revision, changed)`.
pub fn save_dedupe_snapshot(
    db: &Database,
    snapshot: &EngineStateSnapshot,
) -> Result<(i64, bool)> {
    save_snapshot_on_conn(db.conn(), snapshot)
}

/// Builds an in-memory [`DedupeEngine`] initialized from the persisted `dedupe_engine_state`.
pub fn load_dedupe_engine(db: &Database) -> Result<DedupeEngine<MemoryStore>> {
    let snapshot = load_dedupe_snapshot(db)?;
    let mut mem = MemoryStore::new();
    mem.save_snapshot(&snapshot)
        .map_err(|e| anyhow!("seeding memory dedupe store: {e}"))?;
    DedupeEngine::new(mem).map_err(|e| anyhow!("initializing dedupe engine: {e}"))
}

/// Synchronizes all Vault source tables into `hearth_dedupe::DedupeEngine`, preserving manual
/// groups, `keep_separate_pairs`, `auto_manual_primaries`, `decision_log`, `canonical_id_hints`,
/// and `orphaned_reviews`.
///
/// Updates `dedupe_engine_state` and increments `canonical_revision` only when the resulting
/// snapshot differs from the persisted state. Never emits outbound health writes.
pub fn sync_vault_to_dedupe_engine(db: &mut Database) -> Result<DedupeSyncSummary> {
    let tx = db.conn_mut().transaction()?;
    let result = sync_in_transaction(&tx)?;
    tx.commit()?;
    Ok(result)
}

/// Publish the projection before releasing the source writer.
pub fn sync_in_transaction(tx: &rusqlite::Transaction<'_>) -> Result<DedupeSyncSummary> {
    let result = reconcile_sources(tx)?;
    crate::canonical_v1::publish(tx, Utc::now().timestamp_millis())?;
    Ok(result)
}

pub(crate) fn reconcile_sources(conn: &Connection) -> Result<DedupeSyncSummary> {
    if !table_exists(conn, "dedupe_engine_state")? {
        return Ok(DedupeSyncSummary {
            canonical_revision: 0,
            state_changed: false,
            canonical_workout_count: 0,
            unresolved_triage_count: 0,
            reconciled_sleep_count: 0,
        });
    }

    let initial_snapshot = load_dedupe_snapshot_on_conn(conn)?;
    let mut working_snapshot = initial_snapshot.clone();
    working_snapshot.passive_samples.clear();

    // 1. Sync policy_versions into DevicePriorityPolicy (preserving append-only history).
    {
        let mut stmt = conn.prepare(
            "SELECT version, primary_watch_id, effective_from
             FROM policy_versions
             ORDER BY version ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
            ))
        })?;
        let mut vault_versions = Vec::new();
        for row in rows {
            let (version, watch_id, effective_from) = row?;
            if let Ok(effective_from_ms) = parse_rfc3339_ms(&effective_from) {
                let primary_watch_device_id = {
                    let trimmed = watch_id.trim();
                    if trimmed.is_empty() {
                        None
                    } else {
                        Some(trimmed.to_string())
                    }
                };
                vault_versions.push(DedupePolicyVersion {
                    version: version.max(1) as u64,
                    effective_from_ms,
                    primary_watch_device_id,
                });
            }
        }
        if !vault_versions.is_empty() {
            working_snapshot.policy.versions = vault_versions;
        }
    }

    // Reviews deleted by a training edit must no longer supply effort.
    if table_exists(conn, "training_reviews")? {
        let mut deleted = conn.prepare("SELECT review_id FROM training_reviews WHERE is_deleted=1")?;
        for id in deleted.query_map([], |r| r.get::<_, String>(0))? {
            working_snapshot.reviews.remove(&id?);
        }
    }
    let mut mem = MemoryStore::new();
    mem.save_snapshot(&working_snapshot)
        .map_err(|e| anyhow!("seeding memory dedupe store: {e}"))?;
    let mut engine = DedupeEngine::new(mem).map_err(|e| anyhow!("starting dedupe engine: {e}"))?;

    // Load device metadata map (`device_id -> DeviceKind`) for fallback attribution.
    let mut device_kinds: HashMap<String, DeviceKind> = HashMap::new();
    {
        let mut stmt = conn
            .prepare("SELECT id, device_tier FROM devices")?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        for row in rows {
            let (id, tier) = row?;
            device_kinds.insert(id, parse_device_kind(&tier));
        }
    }

    // Build lookup maps for raw_workouts (`id -> RecordKey`, `(eco, norm_origin) -> RecordKey`).
    let mut raw_id_to_key: HashMap<String, RecordKey> = HashMap::new();
    let mut raw_norm_to_key: HashMap<(DedupeEcosystem, String), RecordKey> = HashMap::new();
    {
        let mut stmt = conn
            .prepare("SELECT id, ecosystem, origin_record_id FROM raw_workouts")?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
            ))
        })?;
        for row in rows {
            let (id, eco_s, origin_id) = row?;
            if let Some(eco) = parse_vault_ecosystem(&eco_s) {
                let key = RecordKey::new(eco, origin_id.clone());
                raw_id_to_key.insert(id, key.clone());
                raw_norm_to_key.insert((eco, normalize_uuid_lower_or_raw(&origin_id)), key);
            }
        }
    }

    // 2. Register mirror_components -> original workout keys so re-reads collapse cleanly.
    {
        let mut stmt = conn.prepare(
            "SELECT t.target_ecosystem, c.destination_local_id, t.canonical_id
             FROM mirror_components c
             JOIN sync_targets t ON t.id = c.target_id
             WHERE c.destination_local_id IS NOT NULL
               AND t.entity_type = 'workout'
               AND c.component_kind = 'workout'
             ORDER BY c.updated_at ASC, c.id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
            ))
        })?;
        for row in rows {
            let (target_eco_s, dest_local_id, canonical_id) = row?;
            let Some(target_eco) = parse_vault_ecosystem(&target_eco_s) else {
                continue;
            };
            if let Some(orig_key) = raw_id_to_key.get(&canonical_id).cloned() {
                let mirror_key = RecordKey::new(target_eco, dest_local_id);
                if engine.state_snapshot().mirror_map.get(&mirror_key) != Some(&orig_key) {
                    engine
                        .register_mirror(mirror_key, orig_key)
                        .map_err(|e| anyhow!("registering mirror in dedupe engine: {e}"))?;
                }
            }
        }
    }

    // 3. Apply tombstones (`source_deletion` / `unknown_deletion`) and soft-deleted records.
    {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, entity_type, origin_record_id, revision, deleted_at
             FROM tombstones
             WHERE classification IN ('source_deletion', 'unknown_deletion')
             ORDER BY deleted_at ASC, ecosystem ASC, origin_record_id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, i64>(3)?,
                r.get::<_, String>(4)?,
            ))
        })?;
        for row in rows {
            let (eco_s, entity_type, origin_id, rev, deleted_at) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            let deleted_at_ms = parse_rfc3339_ms(&deleted_at).unwrap_or(0);
            let rev_u64 = rev.max(1) as u64;
            match entity_type.as_str() {
                "workout" => {
                    let key = RecordKey::new(eco, origin_id);
                    let _ = engine.delete_source_record(&key, deleted_at_ms, rev_u64);
                }
                "activity_sample" => {
                    let _ = engine.delete_passive_by_prefix(eco, origin_id, deleted_at_ms);
                }
                _ => {}
            }
        }
    }

    // Also tombstone any soft-deleted raw_workouts lacking an explicit tombstone row.
    {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, origin_record_id, source_revision, ingested_at
             FROM raw_workouts
             WHERE is_deleted = 1",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)?,
                r.get::<_, String>(3)?,
            ))
        })?;
        for row in rows {
            let (eco_s, origin_id, rev, ingested_at) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            let key = RecordKey::new(eco, origin_id);
            if engine.state_snapshot().source_records.contains_key(&key)
                || !engine.state_snapshot().tombstones.contains_key(&key)
            {
                let ts_ms = parse_rfc3339_ms(&ingested_at).unwrap_or(0);
                let _ = engine.delete_source_record(&key, ts_ms, rev.max(1) as u64);
            }
        }
    }

    let mut batch = hearth_dedupe::SyncBatch::default();
    // 4. Sync live `raw_workouts` + `workout_streams` + `devices`.
    {
        let mut stmt = conn.prepare(
            "SELECT w.ecosystem, w.origin_record_id, w.device_id, w.raw_activity_type,
                    w.canonical_subtype, w.is_indoor, w.title, w.start_time, w.end_time,
                    w.start_zone_offset_sec, w.reported_distance_m, w.gps_distance_m,
                    w.active_calories_kcal, w.total_calories_kcal, w.avg_hr_bpm, w.max_hr_bpm,
                    w.elevation_gain_m, w.route_status, w.route_revision, w.source_revision,
                    w.originating_app, w.device_kind,
                    s.hr_samples_json, s.gps_points_json, s.splits_json,
                    s.pause_intervals_json, s.stream_sha256
             FROM raw_workouts w
             LEFT JOIN workout_streams s ON s.workout_id = w.id
             WHERE w.is_deleted = 0
             ORDER BY w.start_time ASC, w.id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, i64>(5)? != 0,
                r.get::<_, String>(6)?,
                r.get::<_, String>(7)?,
                r.get::<_, String>(8)?,
                r.get::<_, i32>(9)?,
                r.get::<_, Option<f64>>(10)?,
                r.get::<_, Option<f64>>(11)?,
                r.get::<_, Option<f64>>(12)?,
                r.get::<_, Option<f64>>(13)?,
                r.get::<_, Option<f64>>(14)?,
                r.get::<_, Option<f64>>(15)?,
                r.get::<_, Option<f64>>(16)?,
                r.get::<_, String>(17)?,
                r.get::<_, i64>(18)?,
                r.get::<_, i64>(19)?,
                r.get::<_, Option<String>>(20)?,
                r.get::<_, String>(21)?,
                r.get::<_, Option<String>>(22)?,
                r.get::<_, Option<String>>(23)?,
                r.get::<_, Option<String>>(24)?,
                r.get::<_, Option<String>>(25)?,
                r.get::<_, Option<String>>(26)?,
            ))
        })?;

        for row in rows {
            let (
                eco_s,
                origin_record_id,
                device_id,
                raw_activity_type,
                canonical_subtype,
                is_indoor,
                title,
                start_time,
                end_time,
                start_zone_offset_sec,
                reported_distance_m,
                gps_distance_m,
                active_calories_kcal,
                total_calories_kcal,
                avg_hr_bpm,
                max_hr_bpm,
                elevation_gain_m,
                route_status,
                route_revision,
                source_revision,
                originating_app,
                device_kind_raw,
                hr_samples_json,
                gps_points_json,
                splits_json,
                pause_intervals_json,
                stream_sha256,
            ) = row?;

            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            let Ok(start_ms) = parse_rfc3339_ms(&start_time) else {
                continue;
            };
            let Ok(end_ms) = parse_rfc3339_ms(&end_time) else {
                continue;
            };
            if end_ms <= start_ms {
                continue;
            }

            let explicit_kind = parse_device_kind(&device_kind_raw);
            let device_kind = if explicit_kind != DeviceKind::Unknown {
                explicit_kind
            } else {
                device_kinds
                    .get(&device_id)
                    .copied()
                    .unwrap_or(DeviceKind::Unknown)
            };

            let hr_series_count = hr_samples_json
                .as_deref()
                .and_then(|s| serde_json::from_str::<Vec<serde_json::Value>>(s).ok())
                .map(|v| v.len() as u32)
                .unwrap_or(0);
            let gps_route_points = gps_points_json
                .as_deref()
                .and_then(|s| serde_json::from_str::<Vec<serde_json::Value>>(s).ok())
                .map(|v| v.len() as u32)
                .unwrap_or(0);
            let has_splits = splits_json
                .as_deref()
                .and_then(|s| serde_json::from_str::<Vec<serde_json::Value>>(s).ok())
                .is_some_and(|v| !v.is_empty());
            let has_pause_intervals = pause_intervals_json
                .as_deref()
                .and_then(|s| serde_json::from_str::<Vec<serde_json::Value>>(s).ok())
                .is_some_and(|v| !v.is_empty());

            let gps_complete = route_status == "complete";
            let gps_route_hash = stream_sha256
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty());
            let subtype =
                normalize_workout_subtype(eco, &raw_activity_type, &canonical_subtype, is_indoor);
            let healthkit_uuid = (eco == DedupeEcosystem::AppleHealth)
                .then(|| normalize_uuid_lower_or_raw(&origin_record_id));

            let record = SourceWorkoutRecord {
                key: RecordKey::new(eco, origin_record_id),
                revision: source_revision.max(1) as u64,
                title: (!title.trim().is_empty()).then_some(title),
                subtype,
                start_ms,
                end_ms,
                tz_offset_minutes: Some(start_zone_offset_sec / 60),
                attribution: SourceAttribution::new(
                    eco,
                    originating_app.filter(|s| !s.trim().is_empty()),
                    (!device_id.trim().is_empty()).then_some(device_id),
                    device_kind,
                ),
                metrics: WorkoutMetrics {
                    hr_series_count,
                    avg_hr_bpm,
                    max_hr_bpm,
                    gps_route_completed: gps_complete,
                    gps_route_consent: gps_complete,
                    gps_route_points: if gps_complete { gps_route_points } else { 0 },
                    gps_route_revision: route_revision.max(0) as u64,
                    gps_route_hash,
                    distance_meters: reported_distance_m.or(gps_distance_m),
                    active_energy_kcal: active_calories_kcal,
                    total_energy_kcal: total_calories_kcal,
                    has_splits,
                    has_elevation: elevation_gain_m.is_some(),
                    elevation_gain_meters: elevation_gain_m,
                    has_pause_intervals,
                },
                hearth_fit: None,
                healthkit_uuid,
                contains_new_user_edit: false,
            };

            batch.records.push(record);
        }
    }

    // 5. Sync completed `training_workouts` + `training_sets` as `Ecosystem::HearthFit`.
    if table_exists(conn, "training_workouts")? {
        // Tombstone soft-deleted training workouts if present in engine state.
        {
            let mut stmt = conn.prepare(
                "SELECT id, revision, updated_at
                 FROM training_workouts
                 WHERE is_deleted = 1",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, i64>(1)?,
                    r.get::<_, String>(2)?,
                ))
            })?;
            for row in rows {
                let (id, rev, updated_at) = row?;
                let key = RecordKey::new(DedupeEcosystem::HearthFit, id);
                if engine.state_snapshot().source_records.contains_key(&key) {
                    let ts_ms = parse_rfc3339_ms(&updated_at).unwrap_or(0);
                    let _ = engine.delete_source_record(&key, ts_ms, rev.max(1) as u64);
                }
            }
        }

        // Load sets grouped by workout_id.
        let mut sets_by_workout: HashMap<String, Vec<(String, String, f64, i64)>> = HashMap::new();
        if table_exists(conn, "training_sets")? {
            let mut sstmt = conn.prepare(
                "SELECT workout_id, id, exercise, load, reps
                 FROM training_sets
                 WHERE is_deleted = 0
                 ORDER BY workout_id ASC, completed_index ASC, id ASC",
            )?;
            let srows = sstmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, f64>(3)?,
                    r.get::<_, i64>(4)?,
                ))
            })?;
            for srow in srows {
                let (wid, set_id, exercise, load, reps) = srow?;
                sets_by_workout
                    .entry(wid)
                    .or_default()
                    .push((set_id, exercise, load, reps));
            }
        }

        let mut stmt = conn.prepare(
            "SELECT id, split, started_at, finished_at, plan_json, source_device_id, revision
             FROM training_workouts
             WHERE status = 'completed' AND is_deleted = 0 AND finished_at IS NOT NULL
             ORDER BY started_at ASC, id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, i64>(6)?,
            ))
        })?;
        for row in rows {
            let (id, split, started_at, finished_at, plan_json, source_device_id, rev) = row?;
            let Ok(start_ms) = parse_rfc3339_ms(&started_at) else {
                continue;
            };
            let Ok(end_ms) = parse_rfc3339_ms(&finished_at) else {
                continue;
            };
            if end_ms <= start_ms {
                continue;
            }

            let is_lb = serde_json::from_str::<serde_json::Value>(&plan_json)
                .ok()
                .and_then(|v| v["gym"]["unit"].as_str().map(str::to_string))
                .map(|u| u.eq_ignore_ascii_case("lb"))
                .unwrap_or(true);

            let completed_sets: Vec<LoggedSet> = sets_by_workout
                .remove(&id)
                .unwrap_or_default()
                .into_iter()
                .map(|(set_id, exercise, load, reps)| LoggedSet {
                    set_id,
                    exercise,
                    reps: reps.max(0) as u32,
                    weight_kg: if load.is_finite() && load > 0.0 {
                        Some(if is_lb { load * LB_TO_KG } else { load })
                    } else {
                        None
                    },
                })
                .collect();

            let is_core_only = {
                let s = split.trim().to_ascii_lowercase();
                s == "core" || s == "core_training" || s == "core training"
            };
            let subtype = if is_core_only {
                WorkoutSubtype::CoreTraining
            } else {
                WorkoutSubtype::TraditionalStrength
            };

            let record = SourceWorkoutRecord {
                key: RecordKey::new(DedupeEcosystem::HearthFit, id.clone()),
                revision: rev.max(1) as u64,
                title: (!split.trim().is_empty()).then_some(split),
                subtype,
                start_ms,
                end_ms,
                tz_offset_minutes: None,
                attribution: SourceAttribution::new(
                    DedupeEcosystem::HearthFit,
                    Some("Hearth Fit".to_string()),
                    (!source_device_id.trim().is_empty()).then_some(source_device_id),
                    DeviceKind::Phone,
                ),
                metrics: WorkoutMetrics::default(),
                hearth_fit: Some(HearthFitSessionMeta {
                    session_id: id,
                    completed_sets,
                    is_core_only,
                }),
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };

            batch.records.push(record);
        }
    }

    engine.ingest_sync_batch(batch)?;
    // 6. Sync `healthkit_workout_links` (`import_legacy_link`), respecting user keep-separate overrides.
    if table_exists(conn, "healthkit_workout_links")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, external_workout_id, raw_workout_id, training_workout_id
             FROM healthkit_workout_links
             WHERE training_workout_id IS NOT NULL
             ORDER BY ecosystem ASC, external_workout_id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<String>>(2)?,
                r.get::<_, String>(3)?,
            ))
        })?;
        for row in rows {
            let (eco_s, ext_id, raw_id, training_id) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            let local_key = RecordKey::new(DedupeEcosystem::HearthFit, training_id);
            let imported_key = raw_id
                .as_deref()
                .and_then(|rid| raw_id_to_key.get(rid).cloned())
                .or_else(|| {
                    raw_norm_to_key
                        .get(&(eco, normalize_uuid_lower_or_raw(&ext_id)))
                        .cloned()
                });
            let Some(imported_key) = imported_key else {
                continue;
            };

            let snap = engine.state_snapshot();
            if !snap.source_records.contains_key(&local_key)
                || !snap.source_records.contains_key(&imported_key)
            {
                continue;
            }
            let pair = RecordKey::normalized_pair(local_key.clone(), imported_key.clone());
            if snap.keep_separate_pairs.contains(&pair) {
                continue;
            }
            let already_linked = snap
                .manual_groups
                .values()
                .any(|mg| mg.members.contains(&local_key) && mg.members.contains(&imported_key));
            if !already_linked {
                let _ = engine.import_legacy_link(local_key, imported_key);
            }
        }
    }

    // 7. Sync `training_reviews` (`attach_review`), without resurrecting orphaned reviews.
    if table_exists(conn, "training_reviews")? {
        // Build `RecordKey -> CanonicalWorkoutId` lookup from current canonical workouts.
        let mut key_to_canonical: HashMap<RecordKey, CanonicalWorkoutId> = HashMap::new();
        for cw in engine.canonical_workouts() {
            for k in &cw.source_keys {
                key_to_canonical.insert(k.clone(), cw.id.clone());
            }
        }

        let mut stmt = conn.prepare(
            "SELECT review_id, training_workout_id, ecosystem, external_workout_id,
                    split, effort, notes
             FROM training_reviews
             WHERE is_deleted = 0
             ORDER BY review_id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, Option<String>>(1)?,
                r.get::<_, Option<String>>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, Option<String>>(4)?,
                r.get::<_, Option<i64>>(5)?,
                r.get::<_, String>(6)?,
            ))
        })?;
        for row in rows {
            let (review_id, training_workout_id, eco_s, ext_id, split, effort, notes) = row?;
            if engine
                .state_snapshot()
                .orphaned_reviews
                .contains_key(&review_id)
            {
                continue;
            }

            let mut linked_canonical_id = training_workout_id.as_deref().and_then(|tw_id| {
                key_to_canonical
                    .get(&RecordKey::new(DedupeEcosystem::HearthFit, tw_id))
                    .cloned()
            });

            let mut linked_healthkit_uuid = None;
            if let (Some(eco_raw), Some(ext_raw)) = (eco_s.as_deref(), ext_id.as_deref()) {
                if let Some(eco) = parse_vault_ecosystem(eco_raw) {
                    let norm_ext = normalize_uuid_lower_or_raw(ext_raw);
                    if eco == DedupeEcosystem::AppleHealth {
                        linked_healthkit_uuid = Some(norm_ext.clone());
                    }
                    if linked_canonical_id.is_none() {
                        if let Some(raw_key) = raw_norm_to_key.get(&(eco, norm_ext)) {
                            linked_canonical_id = key_to_canonical.get(raw_key).cloned();
                        }
                    }
                }
            }

            if linked_canonical_id.is_none() && linked_healthkit_uuid.is_none() {
                continue;
            }

            let review = WorkoutReview {
                review_id: review_id.clone(),
                linked_canonical_id,
                linked_healthkit_uuid,
                effort: effort.and_then(|e| u8::try_from(e).ok()),
                focus: split.filter(|s| !s.trim().is_empty()),
                notes: (!notes.trim().is_empty()).then_some(notes),
            };

            if engine.state_snapshot().reviews.get(&review_id) != Some(&review) {
                let _ = engine.attach_review(review);
            }
        }
    }

    // Passive records already live in indexed SQLCipher tables. Never copy
    // millions of them into the workout/decision snapshot on each receipt.
    // 9. Sync `raw_sleep_sessions`.
    if table_exists(conn, "raw_sleep_sessions")? {
        {
            let mut dstmt = conn.prepare(
                "SELECT ecosystem, origin_record_id, source_revision, updated_at
                 FROM raw_sleep_sessions
                 WHERE is_deleted = 1",
            )?;
            let drows = dstmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, i64>(2)?,
                    r.get::<_, String>(3)?,
                ))
            })?;
            for drow in drows {
                let (eco_s, origin_id, rev, updated_at) = drow?;
                let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                    continue;
                };
                let key = RecordKey::new(eco, origin_id);
                if engine.state_snapshot().sleep_sessions.contains_key(&key) {
                    let ts_ms = parse_rfc3339_ms(&updated_at).unwrap_or(0);
                    let _ = engine.delete_sleep_session(&key, ts_ms, rev.max(1) as u64);
                }
            }
        }

        let mut stmt = conn.prepare(
            "SELECT ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json
             FROM raw_sleep_sessions
             WHERE is_deleted = 0
             ORDER BY start_ms ASC, ecosystem ASC, origin_record_id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, Option<String>>(4)?,
                r.get::<_, i64>(5)?,
                r.get::<_, i64>(6)?,
                r.get::<_, i64>(7)?,
                r.get::<_, Option<i64>>(8)?,
                r.get::<_, String>(9)?,
            ))
        })?;
        for row in rows {
            let (
                eco_s,
                origin_id,
                device_id,
                device_kind_raw,
                originating_app,
                start_ms,
                end_ms,
                asleep_duration_ms,
                in_bed_duration_ms,
                stages_json,
            ) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            if end_ms <= start_ms {
                continue;
            }
            let explicit_kind = parse_device_kind(&device_kind_raw);
            let device_kind = if explicit_kind != DeviceKind::Unknown {
                explicit_kind
            } else {
                device_kinds
                    .get(&device_id)
                    .copied()
                    .unwrap_or(DeviceKind::Unknown)
            };
            let stages: Vec<SleepStageSegment> =
                serde_json::from_str(&stages_json).unwrap_or_default();
            let session = SleepSession {
                key: RecordKey::new(eco, origin_id),
                start_ms,
                end_ms,
                asleep_duration_ms,
                in_bed_duration_ms,
                stages,
                attribution: SourceAttribution::new(
                    eco,
                    originating_app.filter(|s| !s.trim().is_empty()),
                    (!device_id.trim().is_empty()).then_some(device_id),
                    device_kind,
                ),
            };
            let _ = engine.upsert_sleep_session(session);
        }
    }

    let final_snapshot = engine.state_snapshot();
    let (canonical_revision, state_changed) = if *final_snapshot != initial_snapshot {
        save_snapshot_on_conn(conn, final_snapshot)?
    } else {
        // Ensure row exists even on an empty vault without bumping revision on repeated runs.
        let has_row: bool = conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM dedupe_engine_state WHERE id = 1)",
            [],
            |r| r.get(0),
        )?;
        if !has_row {
            save_snapshot_on_conn(conn, final_snapshot)?
        } else {
            (get_canonical_revision_on_conn(conn)?, false)
        }
    };

    let unresolved_triage_count = engine
        .triage_items()
        .iter()
        .filter(|t| t.status == TriageStatus::Unresolved)
        .count();
    let reconciled_sleep_count = engine.reconcile_sleep().len();

    Ok(DedupeSyncSummary {
        canonical_revision,
        state_changed,
        canonical_workout_count: engine.canonical_workouts().len(),
        unresolved_triage_count,
        reconciled_sleep_count,
    })
}

/// Returns all canonical workouts currently derived by `hearth-dedupe`.
pub fn get_canonical_workouts(db: &Database) -> Result<Vec<CanonicalWorkout>> {
    let engine = load_dedupe_engine(db)?;
    Ok(engine.canonical_workouts().to_vec())
}

/// Returns all `hearth-dedupe` triage items (unresolved and resolved).
pub fn get_canonical_triage_items(db: &Database) -> Result<Vec<TriageItem>> {
    let engine = load_dedupe_engine(db)?;
    Ok(engine.triage_items().to_vec())
}

/// Returns de-duplicated daily totals across canonical workouts in `[start_ms, end_ms)`.
pub fn get_canonical_daily_totals(
    db: &Database,
    start_ms: TimestampMs,
    end_ms: TimestampMs,
) -> Result<DailyTotalsSummary> {
    let engine = load_dedupe_engine(db)?;
    Ok(engine.compute_daily_totals(start_ms, end_ms))
}

/// Widen the text range for both the source RFC3339 offset and the report
/// offset. Day assignment still uses the parsed instant and report offset.
pub(crate) fn activity_bounds(
    (start, end): (chrono::NaiveDate, chrono::NaiveDate),
) -> (String, String) {
    (
        (start - chrono::Duration::days(2)).to_string(),
        (end + chrono::Duration::days(3)).to_string(),
    )
}

/// Build the passive index once, when a report actually needs it. Daily
/// summaries never consume HR points. Pad local dates for RFC3339 offsets.
pub(crate) fn passive_intervals(
    db: &Database,
    snapshot: &EngineStateSnapshot,
    window: Option<(chrono::NaiveDate, chrono::NaiveDate)>,
) -> Result<Vec<ReconciledPassiveInterval>> {
    let (lo, hi) = window
        .map(activity_bounds)
        .unwrap_or_else(|| (String::new(), "Z".to_string()));
    // The activity table already enforces uniqueness on (ecosystem,
    // origin_record_id). The reconciler sorts by time and key itself. Avoid
    // sorting in SQL and copying every key into a second index for reports.
    let mut activity = Vec::new();
    // Full exports visit every HR point. Load deleted keys once there,
    // but only look up ancestors of the requested rows in a window.
    let mut deleted: BTreeSet<_> = snapshot
        .passive_tombstones
        .iter()
        .map(|tomb| (tomb.ecosystem, tomb.origin_prefix.clone()))
        .collect();
    if window.is_none() {
        let mut stmt = db.conn().prepare(
            "SELECT ecosystem,origin_record_id FROM raw_activity_samples WHERE is_deleted=1",
        )?;
        for row in stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))? {
            let (eco, id) = row?;
            if let Some(eco) = parse_vault_ecosystem(&eco) {
                deleted.insert((eco, id));
            }
        }
    }
    let lookup_parents: bool = window.is_some()
        && db.conn().query_row(
            "SELECT EXISTS(SELECT 1 FROM raw_activity_samples WHERE is_deleted=1)",
            [],
            |row| row.get(0),
        )?;
    let mut lookup = db.conn().prepare(
        "SELECT EXISTS(SELECT 1 FROM raw_activity_samples
         WHERE is_deleted=1 AND ecosystem=?1 AND origin_record_id=?2)",
    )?;
    let mut blocked = |key: &RecordKey| -> Result<bool> {
        if !lookup_parents && deleted.is_empty() {
            return Ok(false);
        }
        let ecosystem = match key.ecosystem {
            DedupeEcosystem::AppleHealth => "ios",
            DedupeEcosystem::HealthConnect => "android",
            DedupeEcosystem::HearthFit => return Ok(false),
        };
        let id = key.origin_record_id.as_str();
        // A live activity row cannot itself be deleted (unique origin).
        if !deleted.is_empty() && deleted.contains(&(key.ecosystem, id.to_owned())) {
            return Ok(true);
        }
        for (i, _) in id.match_indices(':') {
            let prefix = &id[..i];
            if (!deleted.is_empty() && deleted.contains(&(key.ecosystem, prefix.to_owned())))
                || (lookup_parents
                    && lookup.query_row([ecosystem, prefix], |row| row.get::<_, bool>(0))?)
            {
                return Ok(true);
            }
        }
        Ok(false)
    };
    let mut device_kinds: HashMap<String, DeviceKind> = HashMap::new();
    {
        let mut stmt = db.conn().prepare("SELECT id, device_tier FROM devices")?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        for row in rows {
            let (id, tier) = row?;
            device_kinds.insert(id, parse_device_kind(&tier));
        }
    }

    {
        let mut stmt = db.conn().prepare(
            "SELECT ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, int_value, real_value
             FROM raw_activity_samples
             WHERE is_deleted = 0 AND metric_type IN
               ('steps','active_calories_kcal','active_energy_burned','distance_walk_run_m',
                'distance_meters','distance','distance_cycling_m','distance_swimming_m','heart_rate_bpm','heart_rate')
               AND start_time >= ?1 AND start_time < ?2 AND end_time >= ?1
             UNION ALL
             SELECT ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, int_value, real_value
             FROM raw_activity_samples
             WHERE is_deleted = 0 AND start_time < ?1 AND end_time >= ?1
               AND substr(start_time,1,10) < substr(end_time,1,10)",
        )?;
        let rows = stmt.query_map(params![lo, hi], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, String>(6)?,
                r.get::<_, Option<i64>>(7)?,
                r.get::<_, Option<f64>>(8)?,
            ))
        })?;
        for row in rows {
            let (
                eco_s,
                origin_id,
                device_id,
                device_tier,
                metric_type,
                start_time,
                end_time,
                int_val,
                real_val,
            ) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            let Some(metric) = map_passive_metric(&metric_type) else {
                continue;
            };
            let Ok(start_ms) = parse_rfc3339_ms(&start_time) else {
                continue;
            };
            let Ok(end_ms) = parse_rfc3339_ms(&end_time) else {
                continue;
            };
            if end_ms < start_ms || (!metric.is_intensive() && end_ms == start_ms) {
                continue;
            }
            let value = if metric.is_integer_metric() {
                match int_val.or_else(|| real_val.map(|v| v.round() as i64)) {
                    Some(v) if v > 0 => PassiveSampleValue::Integer(v),
                    _ => continue,
                }
            } else {
                match real_val.or_else(|| int_val.map(|v| v as f64)) {
                    Some(v) if v.is_finite() && v > 0.0 => PassiveSampleValue::Float(v),
                    _ => continue,
                }
            };

            let tier_kind = parse_device_kind(&device_tier);
            let device_kind = if tier_kind != DeviceKind::Unknown {
                tier_kind
            } else {
                device_kinds
                    .get(&device_id)
                    .copied()
                    .unwrap_or(DeviceKind::Unknown)
            };

            let sample = PassiveIntervalSample {
                key: RecordKey::new(eco, origin_id),
                metric,
                start_ms,
                end_ms,
                value,
                attribution: SourceAttribution::new(
                    eco,
                    None,
                    (!device_id.trim().is_empty()).then_some(device_id),
                    device_kind,
                ),
            };
            if !blocked(&sample.key)? {
                activity.push(sample);
            }
        }
    }

    if window.is_some() {
        return Ok(hearth_dedupe::reconcile_passive_intervals(
            &activity,
            &snapshot.policy,
        ));
    }

    // Unbounded exports also read HR. Keep the original cross-table key
    // precedence and HR ordering when the same origin supplies several points.
    let mut samples: BTreeMap<_, _> = activity
        .into_iter()
        .map(|sample| (sample.key.clone(), sample))
        .collect();
    {
        let mut stmt = db.conn().prepare(
            "SELECT ecosystem, origin_record_id, device_id, sample_time, bpm
             FROM raw_hr_samples
             WHERE is_deleted = 0
             ORDER BY sample_time ASC, ecosystem ASC, origin_record_id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, f64>(4)?,
            ))
        })?;
        for row in rows {
            let (eco_s, origin_id, device_id, sample_time, bpm) = row?;
            let Some(eco) = parse_vault_ecosystem(&eco_s) else {
                continue;
            };
            if !bpm.is_finite() || bpm <= 0.0 {
                continue;
            }
            let Ok(ts_ms) = parse_rfc3339_ms(&sample_time) else {
                continue;
            };
            let device_kind = device_kinds
                .get(&device_id)
                .copied()
                .unwrap_or(DeviceKind::Unknown);
            let sample = PassiveIntervalSample {
                key: RecordKey::new(eco, origin_id),
                metric: PassiveMetricKind::HeartRateBpm,
                start_ms: ts_ms,
                end_ms: ts_ms,
                value: PassiveSampleValue::Float(bpm),
                attribution: SourceAttribution::new(
                    eco,
                    None,
                    (!device_id.trim().is_empty()).then_some(device_id),
                    device_kind,
                ),
            };
            if !blocked(&sample.key)? {
                samples.insert(sample.key.clone(), sample);
            }
        }
    }

    Ok(hearth_dedupe::reconcile_passive_intervals(
        &samples.into_values().collect::<Vec<_>>(),
        &snapshot.policy,
    ))
}

/// Returns watch-first reconciled passive intervals.
pub fn get_reconciled_passive(db: &Database) -> Result<Vec<ReconciledPassiveInterval>> {
    let engine = load_dedupe_engine(db)?;
    passive_intervals(db, engine.state_snapshot(), None)
}

/// Returns reconciled canonical sleep entries.
pub fn get_reconciled_sleep(db: &Database) -> Result<Vec<CanonicalSleepEntry>> {
    let engine = load_dedupe_engine(db)?;
    Ok(engine.reconcile_sleep())
}

/// Returns the current monotonic `canonical_revision` from `dedupe_engine_state` (0 if uninitialized).
pub fn get_canonical_revision(db: &Database) -> Result<i64> {
    get_canonical_revision_on_conn(db.conn())
}

fn get_canonical_revision_on_conn(conn: &Connection) -> Result<i64> {
    if !table_exists(conn, "dedupe_engine_state")? {
        return Ok(0);
    }
    let rev: Option<i64> = conn
        .query_row(
            "SELECT canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |r| r.get(0),
        )
        .optional()?;
    Ok(rev.unwrap_or(0))
}

/// Utility helper returning distinct source record keys involved in canonical workouts.
pub fn canonical_source_key_set(workouts: &[CanonicalWorkout]) -> BTreeSet<RecordKey> {
    workouts
        .iter()
        .flat_map(|cw| cw.source_keys.iter().cloned())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::MasterKey;
    use hearth_dedupe::{SleepStageKind, SleepStageSegment};

    #[test]
    fn dedupe_bridge_syncs_workouts_passive_sleep_and_preserves_triage_state() {
        let key = MasterKey::from_bytes([0x21; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let now = "2026-12-30T20:00:00Z";

        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
                 VALUES ('watch_alpha', 'ios', 'watch', 'Synthetic Watch Alpha', ?1),
                        ('watch_beta', 'android', 'watch', 'Synthetic Watch Beta', ?1)",
                [now],
            )
            .unwrap();
        db.conn()
            .execute(
                "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
                 VALUES ('watch_alpha', '2026-01-01T00:00:00Z', ?1, 'Primary watch')",
                [now],
            )
            .unwrap();

        // Two overlapping runs from distinct ecosystems + originating_app/device_kind.
        db.conn()
            .execute(
                "INSERT INTO raw_workouts (
                    id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                    is_indoor, title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                    reported_distance_m, active_calories_kcal, avg_hr_bpm, route_status, route_revision,
                    source_route_revision, ingested_at, originating_app, device_kind
                 ) VALUES
                    ('w_ios_1', 'ios', 'hk-run-1', 'watch_alpha', 'running', 'running',
                     0, 'Morning Run', '2026-12-30T07:00:00Z', '2026-12-30T07:40:00Z', 2400, 2400,
                     8000.0, 540.0, 150.0, 'complete', 1, 1, ?1, 'Workout App', 'watch_or_wearable'),
                    ('w_and_1', 'android', 'hc-run-1', 'watch_beta', 'EXERCISE_TYPE_RUNNING', 'running',
                     0, 'Morning Run', '2026-12-30T07:01:00Z', '2026-12-30T07:41:00Z', 2400, 2400,
                     8050.0, NULL, 149.0, 'none', 0, 0, ?1, 'Tracker App', 'watch_or_wearable')",
                [now],
            )
            .unwrap();

        // Passive steps from both watches during overlapping window -> watch_alpha wins.
        db.conn()
            .execute(
                "INSERT INTO raw_activity_samples (
                    id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, int_value, ingested_at
                 ) VALUES
                    ('s1', 'ios', 'hk-steps-1', 'watch_alpha', 'watch', 'steps',
                     '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', 600, ?1),
                    ('s2', 'android', 'hc-steps-1', 'watch_beta', 'watch', 'steps',
                     '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', 580, ?1)",
                [now],
            )
            .unwrap();

        // Overlapping sleep sessions -> staged session wins.
        let stages = serde_json::to_string(&vec![SleepStageSegment {
            start_ms: 1_767_052_800_000,
            end_ms: 1_767_078_000_000,
            stage: SleepStageKind::Core,
        }])
        .unwrap();
        db.conn()
            .execute(
                "INSERT INTO raw_sleep_sessions (
                    id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json, updated_at
                 ) VALUES
                    ('sl_1', 'ios', 'hk-sleep-1', 'watch_alpha', 'watch_or_wearable', 'Health',
                     1767052800000, 1767078000000, 24000000, 25200000, ?1, ?2),
                    ('sl_2', 'android', 'hc-sleep-1', 'watch_beta', 'watch_or_wearable', 'Tracker',
                     1767053100000, 1767077700000, 23400000, NULL, '[]', ?2)",
                params![stages, now],
            )
            .unwrap();

        let sum1 = sync_vault_to_dedupe_engine(&mut db).unwrap();
        assert!(sum1.state_changed);
        assert_eq!(sum1.canonical_revision, 1);
        assert_eq!(sum1.canonical_workout_count, 1);
        assert_eq!(sum1.unresolved_triage_count, 0);
        assert_eq!(sum1.reconciled_sleep_count, 1);

        let canonical = get_canonical_workouts(&db).unwrap();
        assert_eq!(canonical.len(), 1);
        assert_eq!(canonical[0].source_keys.len(), 2);
        assert_eq!(
            canonical[0].primary_source_label,
            "Workout App (watch_alpha)"
        );

        let passive = get_reconciled_passive(&db).unwrap();
        let day = chrono::NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();
        let snapshot = load_dedupe_snapshot(&db).unwrap();
        let report = passive_intervals(&db, &snapshot, Some((day, day))).unwrap();
        assert_eq!(report, passive);
        let total_steps: i64 = passive.iter().filter_map(|p| p.int_value).sum();
        assert_eq!(total_steps, 600);

        let sleep = get_reconciled_sleep(&db).unwrap();
        assert_eq!(sleep.len(), 1);
        assert_eq!(
            sleep[0].winner_key,
            RecordKey::new(DedupeEcosystem::AppleHealth, "hk-sleep-1")
        );

        // Apply a manual triage action directly via SqlCipherDedupeStore and confirm
        // subsequent sync_vault_to_dedupe_engine preserves it!
        {
            let store = SqlCipherDedupeStore::new(db.conn());
            let mut engine = DedupeEngine::new(store).unwrap();
            let cid = engine.canonical_workouts()[0].id.clone();
            engine
                .apply_triage_action(TriageAction::Split { canonical_id: cid })
                .unwrap();
        }
        assert_eq!(get_canonical_revision(&db).unwrap(), 2);
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 2);

        // Re-syncing vault tables must NOT wipe keep_separate_pairs or decision_log.
        let sum2 = sync_vault_to_dedupe_engine(&mut db).unwrap();
        assert!(!sum2.state_changed);
        assert_eq!(sum2.canonical_revision, 2);
        assert_eq!(sum2.canonical_workout_count, 2);
        let snap = load_dedupe_snapshot(&db).unwrap();
        assert_eq!(snap.keep_separate_pairs.len(), 1);
        assert_eq!(snap.decision_log.len(), 1);
    }
}

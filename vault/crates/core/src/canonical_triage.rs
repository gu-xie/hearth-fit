//! Serialized canonical triage decision sync, review of ambiguous workout matches,
//! read-only sleep/HRV/RHR health ingest, and
//! canonical feed assembly for the Vault SQLCipher database.

use crate::db::Database;
use crate::dedupe_bridge::{
    deserialize_engine_snapshot, get_canonical_revision, load_dedupe_engine,
    serialize_engine_snapshot,
};
pub use crate::health_read_set_store::{
    CanonicalActivityIngestItem, CanonicalBodyIngestItem, CanonicalHeartRateIngestItem,
    CanonicalVitalIngestItem,
};
use crate::health_read_set_store::{
    apply_extended_health_ingest_in_tx, validate_extended_health_ingest_items,
};
use crate::health_summary::{
    compute_health_summary, compute_median, date_from_timestamp_ms, normalize_hrv_method,
    CanonicalWorkoutSummaryInput, DailyActivityInput, HealthDeviceKind, HealthSummary,
    HealthSummaryConfig, HealthSummaryInput, HrvSampleInput, ReadinessStatus, RestingHrSampleInput,
    SleepEntryInput, SleepStageKind as SummarySleepStageKind, SleepStageSegmentInput,
    WatchPriorityPolicy, WatchPriorityPolicyVersion, BASELINE_MIN_DAYS, BASELINE_WINDOW_DAYS,
};
use anyhow::{anyhow, bail, Context, Result};
use chrono::{Duration, NaiveDate, Utc};
use hearth_dedupe::{
    reconcile_sleep_sessions, CanonicalWorkout, CanonicalWorkoutId, DecisionId, DedupeEngine,
    Ecosystem as DedupeEcosystem, EngineStateSnapshot, MemoryStore, OrphanedReview,
    PassiveMetricKind, RecordKey, SleepSession, SleepStageKind as DedupeSleepStageKind,
    SleepStageSegment, TriageAction, TriageItem, TriageStatus,
};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CanonicalTriageSubmitRequest {
    pub mutation_id: String,
    pub base_revision: i64,
    pub action: TriageAction,
    #[serde(default)]
    pub decided_at: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CanonicalTriageSubmitOutcome {
    Applied,
    Convergent,
    ConflictDetected,
    AlreadyConflicted,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TriageConflictProposal {
    pub device_id: String,
    pub mutation_id: String,
    pub action: TriageAction,
    pub decided_at: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CanonicalTriageConflictStatus {
    Open,
    ResolvedFirst,
    ResolvedSecond,
    ResolvedKeepUnresolved,
    ResolvedCustom,
}

impl CanonicalTriageConflictStatus {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Open => "open",
            Self::ResolvedFirst => "resolved_first",
            Self::ResolvedSecond => "resolved_second",
            Self::ResolvedKeepUnresolved => "resolved_keep_unresolved",
            Self::ResolvedCustom => "resolved_custom",
        }
    }

    pub fn parse(raw: &str) -> Result<Self> {
        match raw {
            "open" => Ok(Self::Open),
            "resolved_first" => Ok(Self::ResolvedFirst),
            "resolved_second" => Ok(Self::ResolvedSecond),
            "resolved_keep_unresolved" => Ok(Self::ResolvedKeepUnresolved),
            "resolved_custom" => Ok(Self::ResolvedCustom),
            other => bail!("unknown canonical triage conflict status: {other}"),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CanonicalTriageConflict {
    pub conflict_id: String,
    pub target_key: String,
    pub base_revision: i64,
    pub proposal_a: TriageConflictProposal,
    pub proposal_b: TriageConflictProposal,
    pub status: CanonicalTriageConflictStatus,
    pub resolved_action: Option<TriageAction>,
    pub resolved_by_device_id: Option<String>,
    pub created_revision: i64,
    pub resolved_revision: Option<i64>,
    pub created_at: String,
    pub resolved_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CanonicalTriageSubmitResponse {
    pub mutation_id: String,
    pub outcome: CanonicalTriageSubmitOutcome,
    pub vault_revision: i64,
    pub decision_id: Option<String>,
    pub conflict: Option<CanonicalTriageConflict>,
    pub idempotent_replay: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "resolution", rename_all = "snake_case")]
pub enum CanonicalTriageResolutionChoice {
    ApplyFirst,
    ApplySecond,
    KeepUnresolved,
    Custom { action: TriageAction },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolveCanonicalTriageConflictRequest {
    #[serde(default)]
    pub mutation_id: Option<String>,
    #[serde(flatten)]
    pub choice: CanonicalTriageResolutionChoice,
    #[serde(default)]
    pub decided_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolveCanonicalTriageConflictResponse {
    pub vault_revision: i64,
    pub conflict: CanonicalTriageConflict,
    pub applied_decision_id: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalSleepIngestItem {
    pub origin_record_id: String,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub start_ms: i64,
    pub end_ms: i64,
    #[serde(default)]
    pub start_zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub end_zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub tz_name: Option<String>,
    pub asleep_duration_ms: i64,
    #[serde(default)]
    pub in_bed_duration_ms: Option<i64>,
    #[serde(default, deserialize_with = "deserialize_sleep_stages")]
    pub stages: Vec<SleepStageSegment>,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

// Older vaults know only the five legacy stage names. Phones retain that
// wire vocabulary and tag unknown intervals separately for upgraded vaults.
fn deserialize_sleep_stages<'de, D: serde::Deserializer<'de>>(
    d: D,
) -> Result<Vec<SleepStageSegment>, D::Error> {
    #[derive(Deserialize)]
    struct Wire {
        #[serde(flatten)]
        segment: SleepStageSegment,
        #[serde(default)]
        unknown: bool,
    }
    Vec::<Wire>::deserialize(d)?
        .into_iter()
        .map(|mut w| {
            if w.unknown {
                if w.segment.stage != DedupeSleepStageKind::Unspecified {
                    return Err(serde::de::Error::custom(
                        "invalid unknown sleep stage marker",
                    ));
                }
                w.segment.stage = DedupeSleepStageKind::Unknown;
            }
            Ok(w.segment)
        })
        .collect()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CanonicalHrvIngestItem {
    pub origin_record_id: String,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub method: String,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    pub value_ms: f64,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CanonicalRhrIngestItem {
    pub origin_record_id: String,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    pub bpm: f64,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalHealthIngestRequest {
    #[serde(default)]
    pub batch_id: Option<String>,
    #[serde(default)]
    pub sleep_sessions: Vec<CanonicalSleepIngestItem>,
    #[serde(default)]
    pub hrv_samples: Vec<CanonicalHrvIngestItem>,
    #[serde(default)]
    pub rhr_samples: Vec<CanonicalRhrIngestItem>,
    #[serde(default)]
    pub heart_rate_samples: Vec<CanonicalHeartRateIngestItem>,
    #[serde(default)]
    pub vital_samples: Vec<CanonicalVitalIngestItem>,
    #[serde(default)]
    pub body_samples: Vec<CanonicalBodyIngestItem>,
    #[serde(default)]
    pub activity_samples: Vec<CanonicalActivityIngestItem>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CanonicalHealthIngestResponse {
    pub vault_revision: i64,
    pub read_only_health: bool,
    pub accepted_sleep: usize,
    pub accepted_hrv: usize,
    pub accepted_rhr: usize,
    #[serde(default)]
    pub accepted_heart_rate: usize,
    #[serde(default)]
    pub accepted_vitals: usize,
    #[serde(default)]
    pub accepted_body: usize,
    #[serde(default)]
    pub accepted_activity: usize,
    #[serde(default)]
    pub ignored_stale: usize,
    #[serde(default)]
    pub blocked_tombstoned: usize,
}

pub const MAX_TRENDS_DAYS: i64 = 90;
pub const DEFAULT_TRENDS_DAYS: i64 = 90;
pub const MIN_TZ_OFFSET_MINUTES: i32 = -840;
pub const MAX_TZ_OFFSET_MINUTES: i32 = 840;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendHrvReading {
    pub device_id: String,
    pub method: String,
    pub value_ms: f64,
    pub source_label: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendDay {
    pub date: NaiveDate,
    pub readiness: Option<i32>,
    pub sleep_minutes: Option<i32>,
    pub strain: Option<f64>,
    pub hrv: Vec<CanonicalTrendHrvReading>,
    pub resting_bpm: Option<f64>,
    pub steps: Option<i64>,
    pub distance_km: Option<f64>,
    pub active_kcal: Option<f64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendMetricBaseline {
    pub median: Option<f64>,
    pub days_count: usize,
    pub min_days: usize,
    pub days_needed: usize,
}

impl CanonicalTrendMetricBaseline {
    pub fn from_raw(median: Option<f64>, days_count: usize) -> Self {
        let min_days = BASELINE_MIN_DAYS;
        let effective_median = if days_count >= min_days {
            median.filter(|v| v.is_finite())
        } else {
            None
        };
        Self {
            median: effective_median,
            days_count,
            min_days,
            days_needed: min_days.saturating_sub(days_count),
        }
    }

    pub fn from_samples(values: &[f64]) -> Self {
        let days_count = values.len();
        let median = if days_count >= BASELINE_MIN_DAYS {
            compute_median(values)
        } else {
            None
        };
        Self::from_raw(median, days_count)
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendHrvBaseline {
    pub device_id: String,
    pub method: String,
    pub source_label: String,
    pub median_ms: Option<f64>,
    pub days_count: usize,
    pub min_days: usize,
    pub days_needed: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendBaselines {
    pub window_days: i64,
    pub min_days: usize,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub readiness: CanonicalTrendMetricBaseline,
    pub sleep_minutes: CanonicalTrendMetricBaseline,
    pub strain: CanonicalTrendMetricBaseline,
    pub resting_bpm: CanonicalTrendMetricBaseline,
    pub hrv: Vec<CanonicalTrendHrvBaseline>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalTrendsResponse {
    pub vault_revision: i64,
    pub read_only_health: bool,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub tz_offset_minutes: i32,
    pub sleep_goal_hours: f64,
    pub is_estimate: bool,
    pub days: Vec<CanonicalTrendDay>,
    pub baselines: CanonicalTrendBaselines,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CanonicalFeedResponse {
    pub vault_revision: i64,
    pub read_only_health: bool,
    /// Inclusive lower bound for history pages in the caller's offset, null for an empty Vault.
    pub earliest_history_date: Option<NaiveDate>,
    pub canonical_workouts: Vec<CanonicalWorkout>,
    pub health_summary: HealthSummary,
    pub triage_items: Vec<TriageItem>,
    pub orphaned_reviews: Vec<OrphanedReview>,
    pub triage_conflicts: Vec<CanonicalTriageConflict>,
}

struct StoredTriageDecision {
    target_key: String,
    decision_id: String,
    action_json: String,
    decided_by_device_id: String,
    base_revision: i64,
    applied_revision: i64,
    decided_at: String,
}

fn normalize_action(action: &TriageAction) -> TriageAction {
    match action {
        TriageAction::Merge {
            keys,
            manual_primary,
        } => {
            let unique: BTreeSet<RecordKey> = keys.iter().cloned().collect();
            TriageAction::Merge {
                keys: unique.into_iter().collect(),
                manual_primary: manual_primary.clone(),
            }
        }
        TriageAction::KeepSeparate { keys } => {
            let unique: BTreeSet<RecordKey> = keys.iter().cloned().collect();
            TriageAction::KeepSeparate {
                keys: unique.into_iter().collect(),
            }
        }
        other => other.clone(),
    }
}

fn parse_record_keys_from_target_key(target_key: &str) -> BTreeSet<RecordKey> {
    let mut keys = BTreeSet::new();
    let Some(rest) = target_key.strip_prefix("records:") else {
        return keys;
    };
    for part in rest.split(',') {
        let Some((eco_s, origin)) = part.split_once(':') else {
            continue;
        };
        let eco = match eco_s {
            "apple_health" => Some(DedupeEcosystem::AppleHealth),
            "health_connect" => Some(DedupeEcosystem::HealthConnect),
            "hearth_fit" => Some(DedupeEcosystem::HearthFit),
            _ => None,
        };
        if let Some(eco) = eco {
            if !origin.is_empty() {
                keys.insert(RecordKey::new(eco, origin));
            }
        }
    }
    keys
}

fn format_record_target_key(keys: &BTreeSet<RecordKey>) -> String {
    let parts: Vec<String> = keys.iter().map(RecordKey::stable_key).collect();
    format!("records:{}", parts.join(","))
}

fn keys_for_canonical_id(
    engine: &DedupeEngine<MemoryStore>,
    canonical_id: &CanonicalWorkoutId,
) -> BTreeSet<RecordKey> {
    if let Some(cw) = engine
        .canonical_workouts()
        .iter()
        .find(|w| &w.id == canonical_id)
    {
        return cw.source_keys.iter().cloned().collect();
    }
    let mut from_hints = BTreeSet::new();
    for (rk, cid) in &engine.state_snapshot().canonical_id_hints {
        if cid == canonical_id {
            from_hints.insert(rk.clone());
        }
    }
    from_hints
}

fn action_target_and_keys(
    engine: &DedupeEngine<MemoryStore>,
    action: &TriageAction,
) -> (String, BTreeSet<RecordKey>, Option<CanonicalWorkoutId>) {
    match action {
        TriageAction::Merge { keys, .. } | TriageAction::KeepSeparate { keys } => {
            let set: BTreeSet<RecordKey> = keys.iter().cloned().collect();
            (format_record_target_key(&set), set, None)
        }
        TriageAction::Split { canonical_id } => {
            let set = keys_for_canonical_id(engine, canonical_id);
            let target = if set.is_empty() {
                format!("canonical:{}", canonical_id.0)
            } else {
                format_record_target_key(&set)
            };
            (target, set, Some(canonical_id.clone()))
        }
        TriageAction::SetManualPrimary {
            canonical_id,
            primary_key,
        } => {
            let mut set = keys_for_canonical_id(engine, canonical_id);
            set.insert(primary_key.clone());
            let target = format_record_target_key(&set);
            (target, set, Some(canonical_id.clone()))
        }
        TriageAction::Undo { decision_id } => {
            (format!("undo:{}", decision_id.0), BTreeSet::new(), None)
        }
    }
}

fn action_canonical_id(action: &TriageAction) -> Option<&CanonicalWorkoutId> {
    match action {
        TriageAction::Split { canonical_id }
        | TriageAction::SetManualPrimary { canonical_id, .. } => Some(canonical_id),
        _ => None,
    }
}

fn keys_overlap_or_match(
    existing_target: &str,
    existing_action: Option<&TriageAction>,
    incoming_target: &str,
    incoming_keys: &BTreeSet<RecordKey>,
    incoming_cid: Option<&CanonicalWorkoutId>,
) -> bool {
    if existing_target == incoming_target {
        return true;
    }
    let existing_keys = parse_record_keys_from_target_key(existing_target);
    if !existing_keys.is_empty()
        && !incoming_keys.is_empty()
        && existing_keys.iter().any(|k| incoming_keys.contains(k))
    {
        return true;
    }
    if let (Some(in_cid), Some(ex_act)) = (incoming_cid, existing_action) {
        if action_canonical_id(ex_act) == Some(in_cid) {
            return true;
        }
    }
    false
}

pub(crate) fn load_engine_on_conn(conn: &Connection) -> Result<(DedupeEngine<MemoryStore>, i64)> {
    let row: Option<(String, i64)> = conn
        .query_row(
            "SELECT state_json, canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    let (snapshot, rev) = match row {
        Some((json, rev)) => (
            deserialize_engine_snapshot(&json)
                .map_err(|e| anyhow!("deserializing dedupe snapshot: {e}"))?,
            rev,
        ),
        None => (EngineStateSnapshot::default(), 0),
    };
    let mut mem = MemoryStore::new();
    hearth_dedupe::DedupeStore::save_snapshot(&mut mem, &snapshot)
        .map_err(|e| anyhow!("seeding memory dedupe store: {e}"))?;
    let engine = DedupeEngine::new(mem).map_err(|e| anyhow!("initializing dedupe engine: {e}"))?;
    Ok((engine, rev))
}

fn persist_engine_and_bump_revision(
    conn: &Connection,
    snapshot: &EngineStateSnapshot,
    min_next_revision: i64,
    now: &str,
) -> Result<i64> {
    let encoded = serialize_engine_snapshot(snapshot)
        .map_err(|e| anyhow!("serializing dedupe snapshot: {e}"))?;
    let existing: Option<i64> = conn
        .query_row(
            "SELECT canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |r| r.get(0),
        )
        .optional()?;
    let next_rev = match existing {
        Some(old_rev) => (old_rev + 1).max(min_next_revision),
        None => min_next_revision.max(1),
    };
    if existing.is_some() {
        conn.execute(
            "UPDATE dedupe_engine_state
             SET state_json = ?1, canonical_revision = ?2, updated_at = ?3
             WHERE id = 1",
            params![encoded, next_rev, now],
        )?;
    } else {
        conn.execute(
            "INSERT INTO dedupe_engine_state (id, state_json, canonical_revision, updated_at)
             VALUES (1, ?1, ?2, ?3)",
            params![encoded, next_rev, now],
        )?;
    }
    Ok(next_rev)
}

pub(crate) fn bump_revision_without_snapshot_change(conn: &Connection, now: &str) -> Result<i64> {
    let existing: Option<i64> = conn
        .query_row(
            "SELECT canonical_revision FROM dedupe_engine_state WHERE id = 1",
            [],
            |r| r.get(0),
        )
        .optional()?;
    match existing {
        Some(old_rev) => {
            let next_rev = old_rev + 1;
            conn.execute(
                "UPDATE dedupe_engine_state SET canonical_revision = ?1, updated_at = ?2 WHERE id = 1",
                params![next_rev, now],
            )?;
            Ok(next_rev)
        }
        None => {
            let encoded = serialize_engine_snapshot(&EngineStateSnapshot::default())
                .map_err(|e| anyhow!("serializing default dedupe snapshot: {e}"))?;
            conn.execute(
                "INSERT INTO dedupe_engine_state (id, state_json, canonical_revision, updated_at)
                 VALUES (1, ?1, 1, ?2)",
                params![encoded, now],
            )?;
            Ok(1)
        }
    }
}

fn row_to_conflict(row: &rusqlite::Row<'_>) -> rusqlite::Result<CanonicalTriageConflict> {
    let conflict_id: String = row.get(0)?;
    let target_key: String = row.get(1)?;
    let base_revision: i64 = row.get(2)?;
    let prop_a_device: String = row.get(3)?;
    let prop_a_mut: String = row.get(4)?;
    let prop_a_action_json: String = row.get(5)?;
    let prop_a_decided_at: String = row.get(6)?;
    let prop_b_device: String = row.get(7)?;
    let prop_b_mut: String = row.get(8)?;
    let prop_b_action_json: String = row.get(9)?;
    let prop_b_decided_at: String = row.get(10)?;
    let status_s: String = row.get(11)?;
    let resolved_action_json: Option<String> = row.get(12)?;
    let resolved_by_device_id: Option<String> = row.get(13)?;
    let created_revision: i64 = row.get(14)?;
    let resolved_revision: Option<i64> = row.get(15)?;
    let created_at: String = row.get(16)?;
    let resolved_at: Option<String> = row.get(17)?;

    let action_a: TriageAction = serde_json::from_str(&prop_a_action_json).map_err(|e| {
        rusqlite::Error::FromSqlConversionFailure(5, rusqlite::types::Type::Text, Box::new(e))
    })?;
    let action_b: TriageAction = serde_json::from_str(&prop_b_action_json).map_err(|e| {
        rusqlite::Error::FromSqlConversionFailure(9, rusqlite::types::Type::Text, Box::new(e))
    })?;
    let status = CanonicalTriageConflictStatus::parse(&status_s).map_err(|e| {
        rusqlite::Error::FromSqlConversionFailure(
            11,
            rusqlite::types::Type::Text,
            e.into_boxed_dyn_error(),
        )
    })?;
    let resolved_action = match resolved_action_json {
        Some(raw) => Some(serde_json::from_str(&raw).map_err(|e| {
            rusqlite::Error::FromSqlConversionFailure(12, rusqlite::types::Type::Text, Box::new(e))
        })?),
        None => None,
    };

    Ok(CanonicalTriageConflict {
        conflict_id,
        target_key,
        base_revision,
        proposal_a: TriageConflictProposal {
            device_id: prop_a_device,
            mutation_id: prop_a_mut,
            action: action_a,
            decided_at: prop_a_decided_at,
        },
        proposal_b: TriageConflictProposal {
            device_id: prop_b_device,
            mutation_id: prop_b_mut,
            action: action_b,
            decided_at: prop_b_decided_at,
        },
        status,
        resolved_action,
        resolved_by_device_id,
        created_revision,
        resolved_revision,
        created_at,
        resolved_at,
    })
}

fn list_conflicts_on_conn(
    conn: &Connection,
    status_filter: Option<CanonicalTriageConflictStatus>,
) -> Result<Vec<CanonicalTriageConflict>> {
    let mut out = Vec::new();
    let base_sql = "SELECT conflict_id, target_key, base_revision,
                           proposal_a_device_id, proposal_a_mutation_id, proposal_a_action_json, proposal_a_decided_at,
                           proposal_b_device_id, proposal_b_mutation_id, proposal_b_action_json, proposal_b_decided_at,
                           status, resolved_action_json, resolved_by_device_id,
                           created_revision, resolved_revision, created_at, resolved_at
                    FROM canonical_triage_conflicts";
    if let Some(status) = status_filter {
        let mut stmt = conn.prepare(&format!(
            "{base_sql} WHERE status = ?1 ORDER BY created_revision ASC, conflict_id ASC"
        ))?;
        let rows = stmt.query_map([status.as_str()], row_to_conflict)?;
        for r in rows {
            out.push(r?);
        }
    } else {
        let mut stmt = conn.prepare(&format!(
            "{base_sql} ORDER BY created_revision ASC, conflict_id ASC"
        ))?;
        let rows = stmt.query_map([], row_to_conflict)?;
        for r in rows {
            out.push(r?);
        }
    }
    Ok(out)
}

/// Lists canonical triage conflicts (optionally filtered by status).
pub fn list_canonical_triage_conflicts(
    db: &Database,
    status_filter: Option<CanonicalTriageConflictStatus>,
) -> Result<Vec<CanonicalTriageConflict>> {
    list_conflicts_on_conn(db.conn(), status_filter)
}

fn find_mutation_id_for_decision(
    conn: &Connection,
    device_id: &str,
    decision_id: &str,
) -> Result<String> {
    let mut stmt = conn.prepare(
        "SELECT mutation_id, response_json
         FROM canonical_triage_mutations
         WHERE device_id = ?1
         ORDER BY received_at DESC",
    )?;
    let rows = stmt.query_map([device_id], |r| {
        Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
    })?;
    for row in rows {
        let (mid, resp_json) = row?;
        if let Ok(parsed) = serde_json::from_str::<CanonicalTriageSubmitResponse>(&resp_json) {
            if parsed.decision_id.as_deref() == Some(decision_id) {
                return Ok(mid);
            }
        }
    }
    Ok(decision_id.to_string())
}

fn record_triage_mutation(
    conn: &Connection,
    mutation_id: &str,
    device_id: &str,
    response: &CanonicalTriageSubmitResponse,
    now: &str,
) -> Result<()> {
    let resp_json = serde_json::to_string(response)?;
    conn.execute(
        "INSERT OR IGNORE INTO canonical_triage_mutations (mutation_id, device_id, response_json, received_at)
         VALUES (?1, ?2, ?3, ?4)",
        params![mutation_id, device_id, resp_json, now],
    )?;
    Ok(())
}

/// Submits a serialized canonical triage decision from an enrolled phone.
///
/// Offline conflict invariant:
/// If another device previously applied a DIFFERENT decision on the same or overlapping
/// records after `req.base_revision`, the match between distinct recordings is ambiguous.
/// - The first device's tentative decision is surgically reverted via `TriageAction::Undo`
///   (preserving all unrelated later decisions).
/// - An `open` `CanonicalTriageConflict` carrying both proposals is persisted and exposed
///   to BOTH phones until explicitly resolved via [`resolve_canonical_triage_conflict`].
/// - Original source records are NEVER deleted.
pub fn submit_canonical_triage_decision(
    db: &mut Database,
    device_id: &str,
    req: &CanonicalTriageSubmitRequest,
) -> Result<CanonicalTriageSubmitResponse> {
    let mutation_id = req.mutation_id.trim();
    if mutation_id.is_empty() {
        bail!("invalid_triage_request: mutation_id must not be empty");
    }
    let now = Utc::now().to_rfc3339();
    let decided_at = req
        .decided_at
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&now)
        .to_string();

    let tx = db.conn_mut().transaction()?;

    // 1. Idempotency check by `mutation_id`.
    if let Some((stored_device, resp_json)) = tx
        .query_row(
            "SELECT device_id, response_json FROM canonical_triage_mutations WHERE mutation_id = ?1",
            [mutation_id],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
        )
        .optional()?
    {
        if stored_device != device_id {
            bail!("mutation_id_conflict: mutation_id already used by another device");
        }
        let mut resp: CanonicalTriageSubmitResponse = serde_json::from_str(&resp_json)
            .context("parsing cached canonical triage mutation response")?;
        resp.idempotent_replay = true;
        return Ok(resp);
    }

    let (mut engine, current_rev) = load_engine_on_conn(&tx)?;
    let normalized = normalize_action(&req.action);
    let (target_key, incoming_keys, incoming_cid) = action_target_and_keys(&engine, &normalized);

    // 2. If there is already an open conflict on the same/overlapping target, surface it without overwriting.
    if !matches!(normalized, TriageAction::Undo { .. }) {
        let open_conflicts =
            list_conflicts_on_conn(&tx, Some(CanonicalTriageConflictStatus::Open))?;
        if let Some(existing_conflict) = open_conflicts.into_iter().find(|c| {
            keys_overlap_or_match(
                &c.target_key,
                Some(&c.proposal_a.action),
                &target_key,
                &incoming_keys,
                incoming_cid.as_ref(),
            ) || keys_overlap_or_match(
                &c.target_key,
                Some(&c.proposal_b.action),
                &target_key,
                &incoming_keys,
                incoming_cid.as_ref(),
            )
        }) {
            let resp = CanonicalTriageSubmitResponse {
                mutation_id: mutation_id.to_string(),
                outcome: CanonicalTriageSubmitOutcome::AlreadyConflicted,
                vault_revision: current_rev,
                decision_id: None,
                conflict: Some(existing_conflict),
                idempotent_replay: false,
            };
            record_triage_mutation(&tx, mutation_id, device_id, &resp, &now)?;
            crate::canonical_v1::publish(&tx, Utc::now().timestamp_millis())?;
            tx.commit()?;
            return Ok(resp);
        }

        // 3. Check active ('applied') decisions for concurrent offline conflict (`base_revision < applied_revision`).
        let mut applied_decisions: Vec<StoredTriageDecision> = Vec::new();
        {
            let mut stmt = tx.prepare(
                "SELECT target_key, decision_id, action_json, decided_by_device_id,
                        base_revision, applied_revision, decided_at
                 FROM canonical_triage_decisions
                 WHERE status = 'applied'
                 ORDER BY applied_revision DESC, target_key ASC",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok(StoredTriageDecision {
                    target_key: r.get(0)?,
                    decision_id: r.get(1)?,
                    action_json: r.get(2)?,
                    decided_by_device_id: r.get(3)?,
                    base_revision: r.get(4)?,
                    applied_revision: r.get(5)?,
                    decided_at: r.get(6)?,
                })
            })?;
            for r in rows {
                applied_decisions.push(r?);
            }
        }

        let overlapping = applied_decisions.into_iter().find(|d| {
            let ex_action = serde_json::from_str::<TriageAction>(&d.action_json).ok();
            keys_overlap_or_match(
                &d.target_key,
                ex_action.as_ref(),
                &target_key,
                &incoming_keys,
                incoming_cid.as_ref(),
            )
        });

        if let Some(existing) = overlapping {
            if req.base_revision < existing.applied_revision {
                let existing_action: TriageAction = serde_json::from_str(&existing.action_json)
                    .context("parsing existing canonical triage action")?;
                let existing_normalized = normalize_action(&existing_action);

                if existing_normalized == normalized {
                    // Convergent offline decision: both phones chose the exact same action.
                    let resp = CanonicalTriageSubmitResponse {
                        mutation_id: mutation_id.to_string(),
                        outcome: CanonicalTriageSubmitOutcome::Convergent,
                        vault_revision: current_rev,
                        decision_id: Some(existing.decision_id),
                        conflict: None,
                        idempotent_replay: false,
                    };
                    record_triage_mutation(&tx, mutation_id, device_id, &resp, &now)?;
                    crate::canonical_v1::publish(&tx, Utc::now().timestamp_millis())?;
                    tx.commit()?;
                    return Ok(resp);
                }

                if existing.decided_by_device_id == device_id {
                    bail!(
                        "stale_revision: base_revision {} is behind applied_revision {} for this device",
                        req.base_revision,
                        existing.applied_revision
                    );
                }

                // Divergent offline decision from a DIFFERENT device!
                // Restore the unresolved match until the user identifies the recordings.
                engine
                    .apply_triage_action(TriageAction::Undo {
                        decision_id: DecisionId(existing.decision_id.clone()),
                    })
                    .map_err(|e| anyhow!("reverting tentative decision for conflict: {e}"))?;

                let new_rev = persist_engine_and_bump_revision(
                    &tx,
                    engine.state_snapshot(),
                    current_rev + 1,
                    &now,
                )?;

                tx.execute(
                    "UPDATE canonical_triage_decisions
                     SET status = 'reverted_for_conflict', updated_at = ?1
                     WHERE target_key = ?2",
                    params![now, existing.target_key],
                )?;

                let prop_a_mutation_id = find_mutation_id_for_decision(
                    &tx,
                    &existing.decided_by_device_id,
                    &existing.decision_id,
                )?;
                let conflict_id = format!("triage_conflict_{}", Uuid::new_v4());
                let conflict_base_rev = existing.base_revision.min(req.base_revision);
                let prop_b_action_json = serde_json::to_string(&normalized)?;

                tx.execute(
                    "INSERT INTO canonical_triage_conflicts (
                        conflict_id, target_key, base_revision,
                        proposal_a_device_id, proposal_a_mutation_id, proposal_a_action_json, proposal_a_decided_at,
                        proposal_b_device_id, proposal_b_mutation_id, proposal_b_action_json, proposal_b_decided_at,
                        status, created_revision, created_at
                     ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 'open', ?12, ?13)",
                    params![
                        conflict_id,
                        existing.target_key,
                        conflict_base_rev,
                        existing.decided_by_device_id,
                        prop_a_mutation_id,
                        existing.action_json,
                        existing.decided_at,
                        device_id,
                        mutation_id,
                        prop_b_action_json,
                        decided_at,
                        new_rev,
                        now,
                    ],
                )?;

                let conflict = CanonicalTriageConflict {
                    conflict_id,
                    target_key: existing.target_key,
                    base_revision: conflict_base_rev,
                    proposal_a: TriageConflictProposal {
                        device_id: existing.decided_by_device_id,
                        mutation_id: prop_a_mutation_id,
                        action: existing_normalized,
                        decided_at: existing.decided_at,
                    },
                    proposal_b: TriageConflictProposal {
                        device_id: device_id.to_string(),
                        mutation_id: mutation_id.to_string(),
                        action: normalized,
                        decided_at,
                    },
                    status: CanonicalTriageConflictStatus::Open,
                    resolved_action: None,
                    resolved_by_device_id: None,
                    created_revision: new_rev,
                    resolved_revision: None,
                    created_at: now.clone(),
                    resolved_at: None,
                };

                let resp = CanonicalTriageSubmitResponse {
                    mutation_id: mutation_id.to_string(),
                    outcome: CanonicalTriageSubmitOutcome::ConflictDetected,
                    vault_revision: new_rev,
                    decision_id: None,
                    conflict: Some(conflict),
                    idempotent_replay: false,
                };
                record_triage_mutation(&tx, mutation_id, device_id, &resp, &now)?;
                crate::canonical_v1::publish(&tx, Utc::now().timestamp_millis())?;
                tx.commit()?;
                return Ok(resp);
            }
        }
    }

    // 4. No conflict — apply triage action cleanly to `DedupeEngine`.
    let applied_id = engine
        .apply_triage_action(normalized.clone())
        .map_err(|e| anyhow!("triage_action_failed: {e}"))?;
    let new_rev =
        persist_engine_and_bump_revision(&tx, engine.state_snapshot(), current_rev + 1, &now)?;

    if let TriageAction::Undo { ref decision_id } = normalized {
        tx.execute(
            "UPDATE canonical_triage_decisions
             SET status = 'superseded', updated_at = ?1
             WHERE decision_id = ?2 AND status = 'applied'",
            params![now, decision_id.0],
        )?;
    } else {
        let action_json = serde_json::to_string(&normalized)?;
        tx.execute(
            "INSERT INTO canonical_triage_decisions (
                target_key, decision_id, action_json, decided_by_device_id,
                base_revision, applied_revision, status, decided_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'applied', ?7, ?8)
             ON CONFLICT(target_key) DO UPDATE SET
                decision_id = excluded.decision_id,
                action_json = excluded.action_json,
                decided_by_device_id = excluded.decided_by_device_id,
                base_revision = excluded.base_revision,
                applied_revision = excluded.applied_revision,
                status = 'applied',
                decided_at = excluded.decided_at,
                updated_at = excluded.updated_at",
            params![
                target_key,
                applied_id.0,
                action_json,
                device_id,
                req.base_revision,
                new_rev,
                decided_at,
                now,
            ],
        )?;
    }

    let resp = CanonicalTriageSubmitResponse {
        mutation_id: mutation_id.to_string(),
        outcome: CanonicalTriageSubmitOutcome::Applied,
        vault_revision: new_rev,
        decision_id: Some(applied_id.0),
        conflict: None,
        idempotent_replay: false,
    };
    record_triage_mutation(&tx, mutation_id, device_id, &resp, &now)?;
    crate::canonical_v1::publish(&tx, Utc::now().timestamp_millis())?;
    tx.commit()?;
    Ok(resp)
}

/// Explicitly resolves an open [`CanonicalTriageConflict`] via `apply_first`, `apply_second`,
/// `keep_unresolved`, or `custom`. Original source records are NEVER deleted.
pub fn resolve_canonical_triage_conflict(
    db: &mut Database,
    conflict_id: &str,
    resolver_device_id: &str,
    req: &ResolveCanonicalTriageConflictRequest,
) -> Result<ResolveCanonicalTriageConflictResponse> {
    let now = Utc::now().to_rfc3339();
    let decided_at = req
        .decided_at
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&now)
        .to_string();

    let tx = db.conn_mut().transaction()?;

    let existing: Option<CanonicalTriageConflict> = tx
        .query_row(
            "SELECT conflict_id, target_key, base_revision,
                    proposal_a_device_id, proposal_a_mutation_id, proposal_a_action_json, proposal_a_decided_at,
                    proposal_b_device_id, proposal_b_mutation_id, proposal_b_action_json, proposal_b_decided_at,
                    status, resolved_action_json, resolved_by_device_id,
                    created_revision, resolved_revision, created_at, resolved_at
             FROM canonical_triage_conflicts
             WHERE conflict_id = ?1",
            [conflict_id],
            row_to_conflict,
        )
        .optional()?;

    let Some(mut conflict) = existing else {
        bail!("conflict_not_found: canonical triage conflict '{conflict_id}' not found");
    };
    if conflict.status != CanonicalTriageConflictStatus::Open {
        bail!(
            "conflict_already_resolved: canonical triage conflict '{conflict_id}' is already {}",
            conflict.status.as_str()
        );
    }

    let (mut engine, current_rev) = load_engine_on_conn(&tx)?;

    let (new_status, action_to_apply) = match &req.choice {
        CanonicalTriageResolutionChoice::ApplyFirst => (
            CanonicalTriageConflictStatus::ResolvedFirst,
            Some(normalize_action(&conflict.proposal_a.action)),
        ),
        CanonicalTriageResolutionChoice::ApplySecond => (
            CanonicalTriageConflictStatus::ResolvedSecond,
            Some(normalize_action(&conflict.proposal_b.action)),
        ),
        CanonicalTriageResolutionChoice::KeepUnresolved => {
            (CanonicalTriageConflictStatus::ResolvedKeepUnresolved, None)
        }
        CanonicalTriageResolutionChoice::Custom { action } => (
            CanonicalTriageConflictStatus::ResolvedCustom,
            Some(normalize_action(action)),
        ),
    };

    let (new_rev, applied_decision_id, resolved_action_json) = if let Some(ref action) =
        action_to_apply
    {
        let applied_id = engine
            .apply_triage_action(action.clone())
            .map_err(|e| anyhow!("triage_resolve_action_failed: {e}"))?;
        let rev =
            persist_engine_and_bump_revision(&tx, engine.state_snapshot(), current_rev + 1, &now)?;
        let action_json = serde_json::to_string(action)?;
        tx.execute(
            "INSERT INTO canonical_triage_decisions (
                    target_key, decision_id, action_json, decided_by_device_id,
                    base_revision, applied_revision, status, decided_at, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'applied', ?7, ?8)
                 ON CONFLICT(target_key) DO UPDATE SET
                    decision_id = excluded.decision_id,
                    action_json = excluded.action_json,
                    decided_by_device_id = excluded.decided_by_device_id,
                    base_revision = excluded.base_revision,
                    applied_revision = excluded.applied_revision,
                    status = 'applied',
                    decided_at = excluded.decided_at,
                    updated_at = excluded.updated_at",
            params![
                conflict.target_key,
                applied_id.0,
                action_json,
                resolver_device_id,
                current_rev,
                rev,
                decided_at,
                now,
            ],
        )?;
        (rev, Some(applied_id.0), Some(action_json))
    } else {
        let rev = bump_revision_without_snapshot_change(&tx, &now)?;
        tx.execute(
            "UPDATE canonical_triage_decisions
                 SET status = 'superseded', updated_at = ?1
                 WHERE target_key = ?2",
            params![now, conflict.target_key],
        )?;
        (rev, None, None)
    };

    tx.execute(
        "UPDATE canonical_triage_conflicts
         SET status = ?1,
             resolved_action_json = ?2,
             resolved_by_device_id = ?3,
             resolved_revision = ?4,
             resolved_at = ?5
         WHERE conflict_id = ?6",
        params![
            new_status.as_str(),
            resolved_action_json,
            resolver_device_id,
            new_rev,
            now,
            conflict_id,
        ],
    )?;

    crate::canonical_v1::publish(&tx, Utc::now().timestamp_millis())?;
    tx.commit()?;

    conflict.status = new_status;
    conflict.resolved_action = action_to_apply;
    conflict.resolved_by_device_id = Some(resolver_device_id.to_string());
    conflict.resolved_revision = Some(new_rev);
    conflict.resolved_at = Some(now);

    Ok(ResolveCanonicalTriageConflictResponse {
        vault_revision: new_rev,
        conflict,
        applied_decision_id,
    })
}

fn parse_dedupe_ecosystem(raw: &str) -> Option<DedupeEcosystem> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "ios" | "apple_health" => Some(DedupeEcosystem::AppleHealth),
        "android" | "health_connect" => Some(DedupeEcosystem::HealthConnect),
        "hearth_fit" => Some(DedupeEcosystem::HearthFit),
        _ => None,
    }
}

pub(crate) fn query_health_sample_tombstone_rev(
    conn: &Connection,
    ecosystem: &str,
    entity_type: &str,
    origin_record_id: &str,
) -> Result<Option<i64>> {
    let rev = conn
        .prepare_cached(
            "SELECT revision FROM health_sample_tombstones
             WHERE ecosystem = ?1 AND entity_type = ?2 AND origin_record_id = ?3",
        )?
        .query_row(params![ecosystem, entity_type, origin_record_id], |r| {
            r.get::<_, i64>(0)
        })
        .optional()?;
    Ok(rev)
}

pub(crate) fn record_health_sample_tombstone(
    conn: &Connection,
    ecosystem: &str,
    entity_type: &str,
    origin_record_id: &str,
    revision: i64,
    deleted_at: &str,
) -> Result<()> {
    conn.execute(
        "INSERT INTO health_sample_tombstones (
            ecosystem, entity_type, origin_record_id, revision, deleted_at
         ) VALUES (?1, ?2, ?3, ?4, ?5)
         ON CONFLICT(ecosystem, entity_type, origin_record_id) DO UPDATE SET
            revision = MAX(health_sample_tombstones.revision, excluded.revision),
            deleted_at = excluded.deleted_at
         WHERE excluded.revision > health_sample_tombstones.revision",
        params![
            ecosystem,
            entity_type,
            origin_record_id,
            revision,
            deleted_at
        ],
    )?;
    Ok(())
}

/// Read-only ingest of sleep sessions, HRV samples (preserving strict `(method, device_id)`
/// separation), and resting heart rate samples into Schema v6 tables, checking revisions and
/// tombstones so stale uploads never overwrite newer data and deleted samples never resurrect,
/// followed by syncing sleep into `hearth-dedupe`. NEVER writes to `sync_outbox`.
pub fn ingest_canonical_health_batch(
    db: &mut Database,
    ecosystem: &str,
    default_device_id: &str,
    req: &CanonicalHealthIngestRequest,
) -> Result<CanonicalHealthIngestResponse> {
    // Pre-validate all extended read-set families BEFORE opening/mutating DB so deferred/excluded
    // or invalid metric types fail atomically with zero rows written.
    validate_extended_health_ingest_items(
        &req.heart_rate_samples,
        &req.vital_samples,
        &req.body_samples,
        &req.activity_samples,
    )?;

    let now_dt = Utc::now();
    let now = now_dt.to_rfc3339();
    let now_ms = now_dt.timestamp_millis();
    let mut accepted_sleep = 0usize;
    let mut accepted_hrv = 0usize;
    let mut accepted_rhr = 0usize;
    let mut ignored_stale = 0usize;
    let mut blocked_tombstoned = 0usize;
    let dedupe_eco = parse_dedupe_ecosystem(ecosystem);
    let ext_counts;
    let vault_revision;

    {
        // Reconstruct the engine before opening the batch transaction. Check
        // the revision inside the transaction before using that snapshot.
        // Commit the source page and both projections together.
        let (mut sleep_engine, current_engine_rev) = if !req.sleep_sessions.is_empty() {
            let (eng, rev) = load_engine_on_conn(db.conn())?;
            (Some(eng), rev)
        } else {
            (None, 0)
        };
        let initial_sleep_snapshot = sleep_engine.as_ref().map(|e| e.state_snapshot().clone());
        let tx = db.conn_mut().transaction()?;
        if sleep_engine.is_some() {
            let revision: i64 = tx.query_row(
                "SELECT COALESCE((SELECT canonical_revision FROM dedupe_engine_state WHERE id = 1), 0)",
                [],
                |row| row.get(0),
            )?;
            if revision != current_engine_rev {
                bail!("vault changed before ingest");
            }
        }
        let before = tx.total_changes();
        let bulk = req
            .batch_id
            .as_deref()
            .is_some_and(|id| id.starts_with("bulk-v1/"));
        let deleting_hr = req.heart_rate_samples.iter().any(|item| item.is_deleted);
        let finishing = req.batch_id.as_deref() == Some("finish-bulk-v1");
        if finishing || deleting_hr || (!bulk && !req.heart_rate_samples.is_empty()) {
            crate::bulk_index::prepare(&tx, bulk, req.heart_rate_samples.len(), deleting_hr)?;
        }

        for item in &req.sleep_sessions {
            let origin = item.origin_record_id.trim();
            if origin.is_empty() {
                bail!("invalid_sleep_session: origin_record_id must not be empty");
            }
            if !item.is_deleted && item.end_ms <= item.start_ms {
                bail!("invalid_sleep_session: end_ms must be greater than start_ms");
            }
            if !item.is_deleted && item.asleep_duration_ms < 0 {
                bail!("invalid_sleep_session: asleep_duration_ms must not be negative");
            }
            let incoming_rev = item.source_revision.unwrap_or(1).max(1);
            let tomb_rev = query_health_sample_tombstone_rev(&tx, ecosystem, "sleep", origin)?;
            let existing: Option<(i64, bool)> = tx
                .query_row(
                    "SELECT source_revision, is_deleted FROM raw_sleep_sessions
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem, origin],
                    |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0)),
                )
                .optional()?;
            let sleep_key = dedupe_eco.map(|eco| RecordKey::new(eco, origin.to_string()));
            let engine_tombstoned = match (&sleep_engine, &sleep_key) {
                (Some(eng), Some(key)) => eng.state_snapshot().tombstones.contains_key(key),
                _ => false,
            };

            if item.is_deleted {
                let effective_rev = incoming_rev
                    .max(tomb_rev.unwrap_or(0))
                    .max(existing.map(|(rev, _)| rev).unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(
                    &tx,
                    ecosystem,
                    "sleep",
                    origin,
                    effective_rev,
                    &now,
                )?;
                if existing.is_some() {
                    tx.execute(
                        "UPDATE raw_sleep_sessions
                         SET is_deleted = 1,
                             source_revision = MAX(source_revision, ?1),
                             updated_at = ?2
                         WHERE ecosystem = ?3 AND origin_record_id = ?4
                       AND (is_deleted = 0 OR source_revision < ?1)",
                        params![effective_rev, now, ecosystem, origin],
                    )?;
                }
                if let (Some(eng), Some(key)) = (sleep_engine.as_mut(), sleep_key.as_ref()) {
                    let _ = eng
                        .delete_sleep_session(key, now_ms, effective_rev as u64)
                        .map_err(|e| anyhow!("tombstoning sleep session in dedupe engine: {e}"))?;
                }
                accepted_sleep += 1;
                continue;
            }

            if tomb_rev.is_some() || existing.is_some_and(|(_, is_del)| is_del) || engine_tombstoned
            {
                blocked_tombstoned += 1;
                continue;
            }
            if let Some((existing_rev, false)) = existing {
                if existing_rev > incoming_rev {
                    ignored_stale += 1;
                    continue;
                }
            }

            let dev_id = item
                .device_id
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(default_device_id);
            let dev_kind = item
                .device_kind
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("unknown");
            let stages_json = serde_json::to_string(&item.stages)?;
            let row_id = format!("sleep:{ecosystem}:{origin}");

            tx.execute(
                "INSERT INTO raw_sleep_sessions (
                    id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    start_ms, end_ms, start_zone_offset_sec, end_zone_offset_sec, tz_name,
                    asleep_duration_ms, in_bed_duration_ms, stages_json,
                    source_revision, is_deleted, updated_at, start_offset_supplied, end_offset_supplied
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, ?16, ?17, ?18)
                 ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                    device_id = excluded.device_id,
                    device_kind = excluded.device_kind,
                    originating_app = excluded.originating_app,
                    start_ms = excluded.start_ms,
                    end_ms = excluded.end_ms,
                    start_zone_offset_sec = excluded.start_zone_offset_sec,
                    end_zone_offset_sec = excluded.end_zone_offset_sec,
                    tz_name = excluded.tz_name,
                    asleep_duration_ms = excluded.asleep_duration_ms,
                    in_bed_duration_ms = excluded.in_bed_duration_ms,
                    stages_json = excluded.stages_json,
                    start_offset_supplied = excluded.start_offset_supplied,
                    end_offset_supplied = excluded.end_offset_supplied,
                    source_revision = excluded.source_revision,
                    is_deleted = 0,
                    updated_at = excluded.updated_at
                 WHERE (device_id, device_kind, originating_app, start_ms, end_ms,
                        start_zone_offset_sec, end_zone_offset_sec, tz_name, asleep_duration_ms,
                        in_bed_duration_ms, stages_json, source_revision, start_offset_supplied, end_offset_supplied)
                       IS NOT (?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?17, ?18)",
                params![
                    row_id,
                    ecosystem,
                    origin,
                    dev_id,
                    dev_kind,
                    item.originating_app,
                    item.start_ms,
                    item.end_ms,
                    item.start_zone_offset_sec.unwrap_or(0),
                    item.end_zone_offset_sec.unwrap_or(0),
                    item.tz_name,
                    item.asleep_duration_ms,
                    item.in_bed_duration_ms,
                    stages_json,
                    incoming_rev,
                    now,
                    item.start_zone_offset_sec.is_some(),
                    item.end_zone_offset_sec.is_some(),
                ],
            )?;
            accepted_sleep += 1;
        }

        if let (Some(eng), Some(initial_snap)) = (sleep_engine.as_ref(), initial_sleep_snapshot) {
            if *eng.state_snapshot() != initial_snap {
                persist_engine_and_bump_revision(
                    &tx,
                    eng.state_snapshot(),
                    current_engine_rev + 1,
                    &now,
                )?;
            }
        }

        for item in &req.hrv_samples {
            let origin = item.origin_record_id.trim();
            if origin.is_empty() {
                bail!("invalid_hrv_sample: origin_record_id must not be empty");
            }
            let incoming_rev = item.source_revision.unwrap_or(1).max(1);
            let tomb_rev = query_health_sample_tombstone_rev(&tx, ecosystem, "hrv", origin)?;
            let existing: Option<(i64, bool)> = tx
                .query_row(
                    "SELECT source_revision, is_deleted FROM raw_hrv_samples
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem, origin],
                    |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0)),
                )
                .optional()?;

            if item.is_deleted {
                if !item.recorded_date.trim().is_empty() {
                    NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d").with_context(
                        || format!("invalid HRV recorded_date '{}'", item.recorded_date),
                    )?;
                }
                let effective_rev = incoming_rev
                    .max(tomb_rev.unwrap_or(0))
                    .max(existing.map(|(rev, _)| rev).unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(&tx, ecosystem, "hrv", origin, effective_rev, &now)?;
                if existing.is_some() {
                    tx.execute(
                        "UPDATE raw_hrv_samples
                         SET is_deleted = 1,
                             source_revision = MAX(source_revision, ?1),
                             updated_at = ?2
                         WHERE ecosystem = ?3 AND origin_record_id = ?4
                       AND (is_deleted = 0 OR source_revision < ?1)",
                        params![effective_rev, now, ecosystem, origin],
                    )?;
                }
                accepted_hrv += 1;
                continue;
            }

            let method = normalize_hrv_method(&item.method);
            if method.is_empty() {
                bail!("invalid_hrv_sample: method must not be empty");
            }
            NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d")
                .with_context(|| format!("invalid HRV recorded_date '{}'", item.recorded_date))?;
            if !item.value_ms.is_finite() || item.value_ms <= 0.0 {
                bail!("invalid_hrv_sample: value_ms must be finite and positive");
            }

            if tomb_rev.is_some() || existing.is_some_and(|(_, is_del)| is_del) {
                blocked_tombstoned += 1;
                continue;
            }
            if let Some((existing_rev, false)) = existing {
                if existing_rev > incoming_rev {
                    ignored_stale += 1;
                    continue;
                }
            }

            let dev_id = item
                .device_id
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(default_device_id);
            let dev_kind = item
                .device_kind
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("unknown");
            let row_id = format!("hrv:{ecosystem}:{origin}");

            tx.execute(
                "INSERT INTO raw_hrv_samples (
                    id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    method, recorded_date, recorded_at_ms, value_ms, source_revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12)
                 ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                    device_id = excluded.device_id,
                    device_kind = excluded.device_kind,
                    originating_app = excluded.originating_app,
                    method = excluded.method,
                    recorded_date = excluded.recorded_date,
                    recorded_at_ms = excluded.recorded_at_ms,
                    value_ms = excluded.value_ms,
                    source_revision = excluded.source_revision,
                    is_deleted = 0,
                    updated_at = excluded.updated_at
             WHERE (device_id, device_kind, originating_app, method, recorded_date, recorded_at_ms,
                    value_ms, source_revision)
                IS NOT (excluded.device_id, excluded.device_kind, excluded.originating_app,
                        excluded.method, excluded.recorded_date, excluded.recorded_at_ms,
                        excluded.value_ms, excluded.source_revision)",
                params![
                    row_id,
                    ecosystem,
                    origin,
                    dev_id,
                    dev_kind,
                    item.originating_app,
                    method,
                    item.recorded_date.trim(),
                    item.recorded_at_ms,
                    item.value_ms,
                    incoming_rev,
                    now,
                ],
            )?;
            accepted_hrv += 1;
        }

        for item in &req.rhr_samples {
            let origin = item.origin_record_id.trim();
            if origin.is_empty() {
                bail!("invalid_rhr_sample: origin_record_id must not be empty");
            }
            let incoming_rev = item.source_revision.unwrap_or(1).max(1);
            let tomb_rev = query_health_sample_tombstone_rev(&tx, ecosystem, "rhr", origin)?;
            let existing: Option<(i64, bool)> = tx
                .query_row(
                    "SELECT source_revision, is_deleted FROM raw_rhr_samples
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem, origin],
                    |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0)),
                )
                .optional()?;

            if item.is_deleted {
                if !item.recorded_date.trim().is_empty() {
                    NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d").with_context(
                        || format!("invalid RHR recorded_date '{}'", item.recorded_date),
                    )?;
                }
                let effective_rev = incoming_rev
                    .max(tomb_rev.unwrap_or(0))
                    .max(existing.map(|(rev, _)| rev).unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(&tx, ecosystem, "rhr", origin, effective_rev, &now)?;
                if existing.is_some() {
                    tx.execute(
                        "UPDATE raw_rhr_samples
                         SET is_deleted = 1,
                             source_revision = MAX(source_revision, ?1),
                             updated_at = ?2
                         WHERE ecosystem = ?3 AND origin_record_id = ?4
                       AND (is_deleted = 0 OR source_revision < ?1)",
                        params![effective_rev, now, ecosystem, origin],
                    )?;
                }
                accepted_rhr += 1;
                continue;
            }

            NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d")
                .with_context(|| format!("invalid RHR recorded_date '{}'", item.recorded_date))?;
            if !item.bpm.is_finite() || item.bpm <= 0.0 {
                bail!("invalid_rhr_sample: bpm must be finite and positive");
            }

            if tomb_rev.is_some() || existing.is_some_and(|(_, is_del)| is_del) {
                blocked_tombstoned += 1;
                continue;
            }
            if let Some((existing_rev, false)) = existing {
                if existing_rev > incoming_rev {
                    ignored_stale += 1;
                    continue;
                }
            }

            let dev_id = item
                .device_id
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(default_device_id);
            let dev_kind = item
                .device_kind
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("unknown");
            let row_id = format!("rhr:{ecosystem}:{origin}");

            tx.execute(
                "INSERT INTO raw_rhr_samples (
                    id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    recorded_date, recorded_at_ms, bpm, source_revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 0, ?11)
                 ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                    device_id = excluded.device_id,
                    device_kind = excluded.device_kind,
                    originating_app = excluded.originating_app,
                    recorded_date = excluded.recorded_date,
                    recorded_at_ms = excluded.recorded_at_ms,
                    bpm = excluded.bpm,
                    source_revision = excluded.source_revision,
                    is_deleted = 0,
                    updated_at = excluded.updated_at
             WHERE (device_id, device_kind, originating_app, recorded_date, recorded_at_ms, bpm,
                    source_revision)
                IS NOT (excluded.device_id, excluded.device_kind, excluded.originating_app,
                        excluded.recorded_date, excluded.recorded_at_ms, excluded.bpm,
                        excluded.source_revision)",
                params![
                    row_id,
                    ecosystem,
                    origin,
                    dev_id,
                    dev_kind,
                    item.originating_app,
                    item.recorded_date.trim(),
                    item.recorded_at_ms,
                    item.bpm,
                    incoming_rev,
                    now,
                ],
            )?;
            accepted_rhr += 1;
        }

        ext_counts = apply_extended_health_ingest_in_tx(
            &tx,
            ecosystem,
            default_device_id,
            &now,
            &req.heart_rate_samples,
            &req.vital_samples,
            &req.body_samples,
            &req.activity_samples,
        )?;
        ignored_stale += ext_counts.ignored_stale;
        blocked_tombstoned += ext_counts.blocked_tombstoned;

        // Accepted counts acknowledge valid inputs, including replays. Only
        // physical mutations on this writer may advance either revision.
        if tx.total_changes() == before {
            vault_revision = tx.query_row(
                "SELECT COALESCE((SELECT canonical_revision FROM dedupe_engine_state WHERE id=1),0)",
                [],
                |row| row.get(0),
            )?;
            // Do not persist a bulk index swap for an unchanged data page.
            if finishing {
                tx.commit()?;
            }
        } else {
            // A replay after finish must not rebuild the bulk index, even
            // transiently. Both index orders support the same UPSERT target.
            if bulk && !deleting_hr && !req.heart_rate_samples.is_empty() {
                crate::bulk_index::prepare(&tx, true, req.heart_rate_samples.len(), false)?;
            }
            let cardio = crate::cardio_backfill::run_cardio_workout_backfill_on_conn(&tx)?;
            let sync = if req.sleep_sessions.is_empty() && cardio.updated_workouts == 0 {
                None
            } else {
                Some(crate::dedupe_bridge::reconcile_sources(&tx)?)
            };
            vault_revision = match sync {
                Some(summary)
                    if summary.state_changed
                        || (sleep_engine.is_some() && summary.canonical_revision > current_engine_rev) =>
                {
                    summary.canonical_revision
                }
                _ => bump_revision_without_snapshot_change(&tx, &now)?,
            };
            crate::canonical_v1::publish(&tx, now_ms)?;
            tx.commit()?;
        }
    }

    Ok(CanonicalHealthIngestResponse {
        vault_revision,
        read_only_health: true,
        accepted_sleep,
        accepted_hrv,
        accepted_rhr,
        accepted_heart_rate: ext_counts.accepted_heart_rate,
        accepted_vitals: ext_counts.accepted_vitals,
        accepted_body: ext_counts.accepted_body,
        accepted_activity: ext_counts.accepted_activity,
        ignored_stale,
        blocked_tombstoned,
    })
}

pub(crate) fn reconciled_nights(
    sessions: &BTreeMap<RecordKey, SleepSession>,
    policy: &hearth_dedupe::DevicePriorityPolicy,
) -> Vec<hearth_dedupe::CanonicalSleepEntry> {
    // Keep complete transitive overlap clusters until the winner is known.
    // In-bed-only sessions must never be promoted to recorded sleep.
    let asleep_sessions: Vec<_> = sessions
        .values()
        .filter(|s| s.asleep_duration_ms > 0)
        .cloned()
        .collect();
    reconcile_sleep_sessions(&asleep_sessions, policy)
}

pub(crate) fn map_sleep_stage_kind(kind: DedupeSleepStageKind) -> SummarySleepStageKind {
    match kind {
        DedupeSleepStageKind::Unknown => SummarySleepStageKind::Unknown,
        DedupeSleepStageKind::Awake => SummarySleepStageKind::Awake,
        DedupeSleepStageKind::Rem => SummarySleepStageKind::Rem,
        DedupeSleepStageKind::Core => SummarySleepStageKind::Core,
        DedupeSleepStageKind::Deep => SummarySleepStageKind::Deep,
        DedupeSleepStageKind::Unspecified => SummarySleepStageKind::Unspecified,
    }
}

pub(crate) fn format_sample_source_label(originating_app: Option<&str>, device_id: &str) -> String {
    match originating_app.map(str::trim).filter(|s| !s.is_empty()) {
        Some(app) => format!("{app} ({device_id})"),
        None => device_id.to_string(),
    }
}

pub(crate) fn summary_policy(policy: &hearth_dedupe::DevicePriorityPolicy) -> WatchPriorityPolicy {
    WatchPriorityPolicy {
        versions: policy
            .versions
            .iter()
            .map(|v| WatchPriorityPolicyVersion {
                version: v.version,
                effective_from_ms: v.effective_from_ms,
                primary_watch_device_id: v.primary_watch_device_id.clone(),
            })
            .collect(),
    }
}

pub(crate) fn sleep_inputs(
    reconciled_sleep: &[hearth_dedupe::CanonicalSleepEntry],
    tz_offset_minutes: i32,
    start: NaiveDate,
    end: NaiveDate,
) -> Vec<SleepEntryInput> {
    reconciled_sleep
        .iter()
        .filter(|entry| {
            (start..=end).contains(&date_from_timestamp_ms(entry.end_ms, tz_offset_minutes))
        })
        .map(|entry| SleepEntryInput {
            sleep_date: date_from_timestamp_ms(entry.end_ms, tz_offset_minutes),
            start_ms: entry.start_ms,
            end_ms: entry.end_ms,
            asleep_duration_ms: entry.asleep_duration_ms,
            in_bed_duration_ms: entry.in_bed_duration_ms,
            stages: entry
                .stages
                .iter()
                .map(|s| SleepStageSegmentInput {
                    start_ms: s.start_ms,
                    end_ms: s.end_ms,
                    stage: map_sleep_stage_kind(s.stage),
                })
                .collect(),
            source_label: entry.winner_source_label.clone(),
        })
        .collect()
}

pub(crate) fn hrv_inputs(
    db: &Database,
    window_start: NaiveDate,
    window_end: NaiveDate,
) -> Result<Vec<HrvSampleInput>> {
    let mut hrv_samples = Vec::new();
    {
        let mut stmt = db.conn().prepare(
            "SELECT device_id, device_kind, originating_app, method, recorded_date, recorded_at_ms, value_ms
             FROM raw_hrv_samples
             WHERE is_deleted = 0 AND recorded_date >= ?1 AND recorded_date <= ?2
             ORDER BY recorded_date ASC, recorded_at_ms ASC, device_id ASC, method ASC",
        )?;
        let rows = stmt.query_map(params![window_start, window_end], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<String>>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, i64>(5)?,
                r.get::<_, f64>(6)?,
            ))
        })?;
        for row in rows {
            let (dev_id, dev_kind, app, method, date_s, ts_ms, val) = row?;
            let Ok(recorded_date) = NaiveDate::parse_from_str(&date_s, "%Y-%m-%d") else {
                continue;
            };
            let source_label = format_sample_source_label(app.as_deref(), &dev_id);
            hrv_samples.push(HrvSampleInput {
                recorded_date,
                recorded_at_ms: ts_ms,
                device_id: dev_id,
                device_kind: HealthDeviceKind::parse_lossy(&dev_kind),
                method,
                value_ms: val,
                source_label: Some(source_label),
            });
        }
    }

    Ok(hrv_samples)
}

pub(crate) fn rhr_inputs(
    db: &Database,
    window_start: NaiveDate,
    window_end: NaiveDate,
) -> Result<Vec<RestingHrSampleInput>> {
    let mut resting_hr_samples = Vec::new();
    {
        let mut stmt = db.conn().prepare(
            "SELECT device_id, device_kind, originating_app, recorded_date, recorded_at_ms, bpm
             FROM raw_rhr_samples
             WHERE is_deleted = 0 AND recorded_date >= ?1 AND recorded_date <= ?2
             ORDER BY recorded_date ASC, recorded_at_ms ASC, device_id ASC",
        )?;
        let rows = stmt.query_map(params![window_start, window_end], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<String>>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, i64>(4)?,
                r.get::<_, f64>(5)?,
            ))
        })?;
        for row in rows {
            let (dev_id, dev_kind, app, date_s, ts_ms, bpm) = row?;
            let Ok(recorded_date) = NaiveDate::parse_from_str(&date_s, "%Y-%m-%d") else {
                continue;
            };
            let source_label = format_sample_source_label(app.as_deref(), &dev_id);
            resting_hr_samples.push(RestingHrSampleInput {
                recorded_date,
                recorded_at_ms: ts_ms,
                device_id: dev_id,
                device_kind: HealthDeviceKind::parse_lossy(&dev_kind),
                bpm,
                source_label: Some(source_label),
            });
        }
    }

    Ok(resting_hr_samples)
}

#[allow(clippy::too_many_arguments)]
pub(crate) fn build_health_summary_input<'a>(
    db: &Database,
    engine: &DedupeEngine<impl hearth_dedupe::DedupeStore>,
    canonical_workouts: impl IntoIterator<Item = &'a CanonicalWorkout>,
    triage_items: &[TriageItem],
    sample_window_start: NaiveDate,
    sample_window_end: NaiveDate,
    tz_offset_minutes: i32,
    sleep_goal_hours: f64,
) -> Result<HealthSummaryInput> {
    let snapshot = engine.state_snapshot();
    let reconciled_sleep = reconciled_nights(&snapshot.sleep_sessions, &snapshot.policy);
    let sleep_entries = sleep_inputs(
        &reconciled_sleep,
        tz_offset_minutes,
        sample_window_start,
        sample_window_end,
    );
    let policy = summary_policy(&snapshot.policy);
    let hrv_samples = hrv_inputs(db, sample_window_start, sample_window_end)?;
    let resting_hr_samples = rhr_inputs(db, sample_window_start, sample_window_end)?;
    let reconciled_passive = crate::dedupe_bridge::passive_intervals(
        db,
        snapshot,
        Some((sample_window_start, sample_window_end)),
    )?;

    let mut active_duration = db.conn().prepare(
        "SELECT active_duration_sec FROM raw_workouts
         WHERE ecosystem = ?1 AND origin_record_id = ?2 AND is_deleted = 0 AND active_duration_sec > 0",
    )?;
    let workout_inputs: Vec<CanonicalWorkoutSummaryInput> = canonical_workouts
        .into_iter()
        .map(|cw| {
            let review_effort = cw
                .attached_reviews
                .iter()
                .find_map(|r| r.effort.filter(|&e| (1..=10).contains(&e)));
            let subtype_str = serde_json::to_value(cw.subtype)
                .ok()
                .and_then(|v| v.as_str().map(str::to_string))
                .unwrap_or_else(|| "other".to_string());
            let primary_eco = match cw.primary_key.ecosystem {
                DedupeEcosystem::AppleHealth => Some("ios"),
                DedupeEcosystem::HealthConnect => Some("android"),
                DedupeEcosystem::HearthFit => None,
            };
            let active_sec = match primary_eco {
                Some(eco) => active_duration
                    .query_row(params![eco, cw.primary_key.origin_record_id], |row| {
                        row.get::<_, i64>(0)
                    })
                    .optional()?,
                None => None,
            };
            let duration_ms = active_sec
                .map(|sec| sec.saturating_mul(1_000))
                .unwrap_or(cw.duration_ms);
            Ok(CanonicalWorkoutSummaryInput {
                canonical_id: cw.id.0.clone(),
                date: date_from_timestamp_ms(cw.start_ms, tz_offset_minutes),
                title: cw.title.clone(),
                subtype: subtype_str,
                duration_ms,
                review_effort,
                source_label: cw.primary_source_label.clone(),
            })
        })
        .collect::<Result<_>>()?;

    let daily_activity = daily_activity_inputs(
        db, &reconciled_passive, sample_window_start, sample_window_end, tz_offset_minutes,
    )?;

    let unresolved_triage_ids: Vec<String> = triage_items
        .iter()
        .filter(|t| t.status == TriageStatus::Unresolved)
        .map(|t| t.id.0.clone())
        .collect();

    Ok(HealthSummaryInput {
        config: HealthSummaryConfig { sleep_goal_hours },
        policy,
        tz_offset_minutes,
        sleep_entries,
        hrv_samples,
        resting_hr_samples,
        canonical_workouts: workout_inputs,
        daily_activity,
        unresolved_triage_ids,
    })
}

/// The local dashboard needs the same winners as Trends, plus a per-platform
/// breakdown. Limit the read to the reporting day instead of loading HR history.
#[derive(Default)]
pub struct OverviewActivity {
    pub steps: Option<i64>,
    pub apple_steps: i64,
    pub android_steps: i64,
    pub distance_meters: Option<f64>,
    pub active_energy_kcal: Option<f64>,
}

pub fn overview_activity(
    db: &Database,
    day: NaiveDate,
    tz_offset_minutes: i32,
) -> Result<OverviewActivity> {
    // passive_intervals includes neighboring dates to cover zone offsets.
    if day.checked_sub_signed(Duration::days(2)).is_none()
        || day.checked_add_signed(Duration::days(3)).is_none()
    {
        bail!("report date outside supported range");
    }
    let snapshot = crate::dedupe_bridge::load_dedupe_snapshot(db)?;
    let intervals = crate::dedupe_bridge::passive_intervals(db, &snapshot, Some((day, day)))?;
    let mut totals = OverviewActivity::default();
    for iv in &intervals {
        if iv.metric != PassiveMetricKind::Steps
            || date_from_timestamp_ms(iv.start_ms, tz_offset_minutes) != day
        {
            continue;
        }
        let count = iv.int_value.unwrap_or_default();
        match iv.source_attribution.ecosystem {
            DedupeEcosystem::AppleHealth => totals.apple_steps = totals.apple_steps.saturating_add(count),
            DedupeEcosystem::HealthConnect => totals.android_steps = totals.android_steps.saturating_add(count),
            DedupeEcosystem::HearthFit => {}
        }
    }
    if let Some(row) = daily_activity_inputs(db, &intervals, day, day, tz_offset_minutes)?
        .into_iter().find(|row| row.date == day)
    {
        totals.steps = row.steps;
        totals.distance_meters = row.distance_meters;
        totals.active_energy_kcal = row.active_energy_kcal;
    }
    Ok(totals)
}

fn daily_activity_inputs(
    db: &Database,
    reconciled_passive: &[hearth_dedupe::ReconciledPassiveInterval],
    sample_window_start: NaiveDate,
    sample_window_end: NaiveDate,
    tz_offset_minutes: i32,
) -> Result<Vec<DailyActivityInput>> {
    // Aggregate watch-first reconciled passive intervals by local calendar date (missing stays None!).
    struct ActivityAccum {
        steps: Option<i64>,
        distance_meters: Option<f64>,
        active_energy_kcal: Option<f64>,
        sources: BTreeSet<String>,
    }
    let mut activity_by_date: BTreeMap<NaiveDate, ActivityAccum> = BTreeMap::new();
    for iv in reconciled_passive {
        let d = date_from_timestamp_ms(iv.start_ms, tz_offset_minutes);
        let entry = activity_by_date.entry(d).or_insert_with(|| ActivityAccum {
            steps: None,
            distance_meters: None,
            active_energy_kcal: None,
            sources: BTreeSet::new(),
        });
        entry.sources.insert(iv.source_attribution.display_label());
        match iv.metric {
            PassiveMetricKind::Steps => {
                if let Some(v) = iv.int_value {
                    entry.steps = Some(entry.steps.unwrap_or(0).saturating_add(v));
                }
            }
            PassiveMetricKind::DistanceWalkingRunningMeters
            | PassiveMetricKind::DistanceCyclingMeters
            | PassiveMetricKind::DistanceSwimmingMeters => {
                if let Some(v) = iv.real_value.filter(|v| v.is_finite() && *v >= 0.0) {
                    entry.distance_meters = Some(entry.distance_meters.unwrap_or(0.0) + v);
                }
            }
            PassiveMetricKind::ActiveEnergyKcal => {
                if let Some(v) = iv.real_value.filter(|v| v.is_finite() && *v >= 0.0) {
                    entry.active_energy_kcal = Some(entry.active_energy_kcal.unwrap_or(0.0) + v);
                }
            }
            PassiveMetricKind::HeartRateBpm => {}
        }
    }

    // Preserve explicit measured zero passive activity readings (`0` steps / `0.0` distance /
    // `0.0` active kcal) when no positive reconciled interval exists for that metric on that date.
    // `hearth-dedupe` drops zero-only segments so an unworn watch cannot override an active phone;
    // filling only still-`None` day slots preserves measured zeros without affecting non-zero days.
    {
        let (lo, hi) =
            crate::dedupe_bridge::activity_bounds((sample_window_start, sample_window_end));
        let mut stmt = db.conn().prepare(
            "SELECT metric_type, start_time, end_time, device_id, int_value, real_value
             FROM raw_activity_samples
             WHERE is_deleted = 0 AND (int_value = 0 OR real_value = 0.0)
               AND start_time >= ?1 AND start_time < ?2
             ORDER BY rowid",
        )?;
        let rows = stmt.query_map([lo, hi], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, Option<i64>>(4)?,
                r.get::<_, Option<f64>>(5)?,
            ))
        })?;
        for row in rows {
            let (metric_type, start_time, end_time, device_id, int_val, real_val) = row?;
            let (Ok(start_dt), Ok(end_dt)) = (
                chrono::DateTime::parse_from_rfc3339(&start_time),
                chrono::DateTime::parse_from_rfc3339(&end_time),
            ) else {
                continue;
            };
            if end_dt.timestamp_millis() <= start_dt.timestamp_millis() {
                continue;
            }
            let d = date_from_timestamp_ms(start_dt.timestamp_millis(), tz_offset_minutes);
            let matched = match metric_type.as_str() {
                "steps" if int_val == Some(0) || real_val == Some(0.0) => {
                    let entry = activity_by_date.entry(d).or_insert_with(|| ActivityAccum {
                        steps: None,
                        distance_meters: None,
                        active_energy_kcal: None,
                        sources: BTreeSet::new(),
                    });
                    if entry.steps.is_none() {
                        entry.steps = Some(0);
                        true
                    } else {
                        false
                    }
                }
                "distance_walk_run_m"
                | "distance_meters"
                | "distance_cycling_m"
                | "distance_swimming_m"
                | "distance"
                    if real_val == Some(0.0) || int_val == Some(0) =>
                {
                    let entry = activity_by_date.entry(d).or_insert_with(|| ActivityAccum {
                        steps: None,
                        distance_meters: None,
                        active_energy_kcal: None,
                        sources: BTreeSet::new(),
                    });
                    if entry.distance_meters.is_none() {
                        entry.distance_meters = Some(0.0);
                        true
                    } else {
                        false
                    }
                }
                "active_calories_kcal" | "active_energy_burned"
                    if real_val == Some(0.0) || int_val == Some(0) => {
                    let entry = activity_by_date.entry(d).or_insert_with(|| ActivityAccum {
                        steps: None,
                        distance_meters: None,
                        active_energy_kcal: None,
                        sources: BTreeSet::new(),
                    });
                    if entry.active_energy_kcal.is_none() {
                        entry.active_energy_kcal = Some(0.0);
                        true
                    } else {
                        false
                    }
                }
                _ => false,
            };
            if matched && !device_id.trim().is_empty() {
                if let Some(entry) = activity_by_date.get_mut(&d) {
                    entry.sources.insert(device_id);
                }
            }
        }
    }

    // Preview values only fill missing metrics. Never sum across phones
    // or add a provisional total to a partially imported raw series.
    for row in crate::daily_preview::read(db, sample_window_start, sample_window_end)? {
        let entry = activity_by_date.entry(row.day).or_insert_with(|| ActivityAccum {
            steps: None, distance_meters: None, active_energy_kcal: None, sources: BTreeSet::new(),
        });
        match row.metric.as_str() {
            "steps" if entry.steps.is_none() => entry.steps = Some(row.value.round() as i64),
            "distance" if entry.distance_meters.is_none() => entry.distance_meters = Some(row.value),
            "active_energy_burned" if entry.active_energy_kcal.is_none() => entry.active_energy_kcal = Some(row.value),
            _ => continue,
        }
        entry.sources.insert("Daily estimate".to_string());
    }

    let daily_activity: Vec<DailyActivityInput> = activity_by_date
        .into_iter()
        .map(|(date, acc)| DailyActivityInput {
            date,
            steps: acc.steps,
            distance_meters: acc.distance_meters,
            active_energy_kcal: acc.active_energy_kcal,
            sources: acc.sources.into_iter().collect(),
        })
        .collect();

    Ok(daily_activity)
}

/// The summary's sample window is only a baseline lookback. Query live source minima
/// independently, including metrics that don't contribute to the daily summary.
/// Sleep belongs to its wake day. Normalize RFC3339 offsets before comparing times.
pub(crate) fn earliest_history_date(
    db: &Database,
    snapshot: &EngineStateSnapshot,
    tz_offset_minutes: i32,
) -> Result<Option<NaiveDate>> {
    let first_sample_ms: Option<i64> = db.conn().query_row(
        "SELECT MIN(ts_ms) FROM (
            SELECT MIN(end_ms) AS ts_ms FROM raw_sleep_sessions WHERE is_deleted = 0
            UNION ALL SELECT MIN(recorded_at_ms) FROM raw_hrv_samples WHERE is_deleted = 0
            UNION ALL SELECT MIN(recorded_at_ms) FROM raw_rhr_samples WHERE is_deleted = 0
            UNION ALL SELECT MIN(recorded_at_ms) FROM raw_vital_samples WHERE is_deleted = 0
            UNION ALL SELECT MIN(recorded_at_ms) FROM raw_body_samples WHERE is_deleted = 0
            UNION ALL SELECT MIN(unixepoch(sample_time)) * 1000 FROM raw_hr_samples WHERE is_deleted = 0
            UNION ALL SELECT MIN(unixepoch(start_time)) * 1000 FROM raw_activity_samples WHERE is_deleted = 0
        )",
        [],
        |row| row.get(0),
    )?;
    // Include completed training sessions and every live workout source, even
    // when the winning record of an overlap starts after local midnight.
    Ok(snapshot
        .source_records
        .values()
        .map(|workout| workout.start_ms)
        .chain(first_sample_ms)
        .min()
        .map(|ms| date_from_timestamp_ms(ms, tz_offset_minutes)))
}

/// Assembles the deterministic canonical feed payload for an enrolled phone.
/// Both phones receive identical canonical workouts, §11 health summaries, triage items,
/// orphaned reviews, and open/resolved triage conflicts.
pub fn build_canonical_feed(
    db: &Database,
    target_date: NaiveDate,
    tz_offset_minutes: i32,
    sleep_goal_hours: f64,
) -> Result<CanonicalFeedResponse> {
    let engine = load_dedupe_engine(db)?;
    let vault_revision = get_canonical_revision(db)?;

    let canonical_workouts = engine.canonical_workouts().to_vec();
    let triage_items = engine.triage_items().to_vec();
    let orphaned_reviews: Vec<OrphanedReview> =
        engine.orphaned_reviews().into_iter().cloned().collect();
    let triage_conflicts = list_canonical_triage_conflicts(db, None)?;

    let summary_input = build_health_summary_input(
        db,
        &engine,
        &canonical_workouts,
        &triage_items,
        target_date - Duration::days(BASELINE_WINDOW_DAYS),
        target_date,
        tz_offset_minutes,
        sleep_goal_hours,
    )?;

    let health_summary = compute_health_summary(target_date, &summary_input);

    Ok(CanonicalFeedResponse {
        vault_revision,
        read_only_health: true,
        earliest_history_date: earliest_history_date(
            db,
            engine.state_snapshot(),
            tz_offset_minutes,
        )?,
        canonical_workouts,
        health_summary,
        triage_items,
        orphaned_reviews,
        triage_conflicts,
    })
}

/// Assembles up to 90 inclusive calendar days (oldest-first) of Vault-stored daily health
/// aggregates using the exact §11 `compute_health_summary` calculations without modifying
/// any formula or fabricating missing readings.
pub fn build_canonical_trends(
    db: &Database,
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
    sleep_goal_hours: f64,
) -> Result<CanonicalTrendsResponse> {
    if from > through {
        bail!("invalid_date_range: 'from' ({from}) must be on or before 'through' ({through})");
    }
    let span = (through - from).num_days() + 1;
    if !(1..=MAX_TRENDS_DAYS).contains(&span) {
        bail!(
            "invalid_date_range: requested span of {span} days must be between 1 and {MAX_TRENDS_DAYS}"
        );
    }
    if !(MIN_TZ_OFFSET_MINUTES..=MAX_TZ_OFFSET_MINUTES).contains(&tz_offset_minutes) {
        bail!(
            "invalid_tz_offset: tz_offset_minutes ({tz_offset_minutes}) must be between {MIN_TZ_OFFSET_MINUTES} and {MAX_TZ_OFFSET_MINUTES}"
        );
    }
    if !sleep_goal_hours.is_finite() || sleep_goal_hours <= 0.0 {
        bail!("invalid_sleep_goal: sleep_goal_hours must be finite and positive");
    }

    // Read the committed snapshot once, without copying it through MemoryStore.
    let engine = DedupeEngine::new(crate::dedupe_bridge::SqlCipherDedupeStore::new(db.conn()))?;
    let vault_revision = get_canonical_revision(db)?;
    let baseline_from = through - Duration::days(BASELINE_WINDOW_DAYS);
    let baseline_through = through - Duration::days(1);
    let compute_start = from.min(baseline_from);

    let workouts = engine.canonical_workouts().iter().filter(|w| {
        (compute_start..=through).contains(&date_from_timestamp_ms(w.start_ms, tz_offset_minutes))
    });

    // Load 28 extra preceding days prior to `compute_start` so every day in both
    // `[from, through]` and `[through - 28, through - 1]` has its full §11 28-day baseline
    // lookback (keeping `baselines` strictly anchored to `through` and invariant to `from`/`days`).
    let summary_input = build_health_summary_input(
        db,
        &engine,
        workouts,
        &[],
        compute_start - Duration::days(BASELINE_WINDOW_DAYS),
        through,
        tz_offset_minutes,
        sleep_goal_hours,
    )?;

    let inputs = crate::health_summary::TrendInputs::new(&summary_input);
    let total_days = (through - compute_start).num_days() + 1;
    let mut days = Vec::with_capacity(span as usize);
    let mut baseline_readiness_vals: Vec<f64> = Vec::new();
    let mut baseline_sleep_minutes_vals: Vec<f64> = Vec::new();
    let mut baseline_strain_vals: Vec<f64> = Vec::new();
    let mut through_rhr_baseline: Option<CanonicalTrendMetricBaseline> = None;
    let mut through_hrv_baselines: Vec<CanonicalTrendHrvBaseline> = Vec::new();

    for offset in 0..total_days {
        let date = compute_start + Duration::days(offset);
        let summary = inputs.reading(date);

        if date >= baseline_from && date <= baseline_through {
            if summary.readiness.status == ReadinessStatus::Ready {
                if let Some(score) = summary.readiness.score.filter(|v| v.is_finite()) {
                    baseline_readiness_vals.push(score.clamp(0.0, 100.0));
                }
            }
            if let Some(night) = summary.last_night.filter(|n| n.asleep_duration_ms > 0) {
                baseline_sleep_minutes_vals.push(night.asleep_duration_ms as f64 / 60_000.0);
            }
            if let Some(load) = summary.daily_load.filter(|v| v.is_finite() && *v >= 0.0) {
                baseline_strain_vals.push(load);
            }
        }

        if date == through {
            debug_assert_eq!(
                baseline_sleep_minutes_vals.len(),
                summary.readiness.inputs.sleep_baseline_days
            );
            through_rhr_baseline = Some(CanonicalTrendMetricBaseline::from_raw(
                summary.resting_hr.baseline_median_bpm,
                summary.resting_hr.baseline_days,
            ));
            through_hrv_baselines = summary
                .hrv
                .baselines
                .iter()
                .map(|series| {
                    let days_count = series.baseline_days;
                    let min_days = BASELINE_MIN_DAYS;
                    let median_ms = if days_count >= min_days {
                        series.baseline_median_ms.filter(|v| v.is_finite())
                    } else {
                        None
                    };
                    CanonicalTrendHrvBaseline {
                        device_id: series.device_id.clone(),
                        method: series.method.clone(),
                        source_label: series.source_label.clone(),
                        median_ms,
                        days_count,
                        min_days,
                        days_needed: min_days.saturating_sub(days_count),
                    }
                })
                .collect();
            through_hrv_baselines.sort_by(|a, b| {
                a.device_id
                    .cmp(&b.device_id)
                    .then_with(|| a.method.cmp(&b.method))
            });
        }

        if date < from {
            continue;
        }

        let readiness = if summary.readiness.status == ReadinessStatus::Ready {
            summary
                .readiness
                .score
                .filter(|v| v.is_finite())
                .map(|v| (v.clamp(0.0, 100.0).round() as i32).clamp(0, 100))
        } else {
            None
        };

        let sleep_minutes = summary
            .last_night
            .filter(|n| n.asleep_duration_ms > 0)
            .map(|n| (n.asleep_duration_ms as f64 / 60_000.0).round() as i32)
            .filter(|&m| m > 0);

        let strain = summary.daily_load.filter(|v| v.is_finite() && *v >= 0.0);

        let mut hrv: Vec<CanonicalTrendHrvReading> = summary
            .hrv
            .baselines
            .into_iter()
            .filter_map(|series| {
                let value_ms = series
                    .latest_value_ms
                    .filter(|v| v.is_finite() && *v > 0.0)?;
                Some(CanonicalTrendHrvReading {
                    device_id: series.device_id,
                    method: series.method,
                    value_ms,
                    source_label: series.source_label,
                })
            })
            .collect();
        hrv.sort_by(|a, b| {
            a.device_id
                .cmp(&b.device_id)
                .then_with(|| a.method.cmp(&b.method))
        });

        let resting_bpm = summary
            .resting_hr
            .latest_bpm
            .filter(|v| v.is_finite() && *v > 0.0);

        let steps = summary.activity.and_then(|a| a.steps).filter(|&s| s >= 0);
        let distance_km = summary
            .activity
            .and_then(|a| a.distance_meters)
            .filter(|v| v.is_finite() && *v >= 0.0)
            .map(|m| m / 1000.0);
        let active_kcal = summary
            .activity
            .and_then(|a| a.active_energy_kcal)
            .filter(|v| v.is_finite() && *v >= 0.0);

        days.push(CanonicalTrendDay {
            date,
            readiness,
            sleep_minutes,
            strain,
            hrv,
            resting_bpm,
            steps,
            distance_km,
            active_kcal,
        });
    }

    let baselines = CanonicalTrendBaselines {
        window_days: BASELINE_WINDOW_DAYS,
        min_days: BASELINE_MIN_DAYS,
        from: baseline_from,
        through: baseline_through,
        readiness: CanonicalTrendMetricBaseline::from_samples(&baseline_readiness_vals),
        sleep_minutes: CanonicalTrendMetricBaseline::from_samples(&baseline_sleep_minutes_vals),
        strain: CanonicalTrendMetricBaseline::from_samples(&baseline_strain_vals),
        resting_bpm: through_rhr_baseline
            .unwrap_or_else(|| CanonicalTrendMetricBaseline::from_raw(None, 0)),
        hrv: through_hrv_baselines,
    };

    Ok(CanonicalTrendsResponse {
        vault_revision,
        read_only_health: true,
        from,
        through,
        tz_offset_minutes,
        sleep_goal_hours,
        is_estimate: true,
        days,
        baselines,
    })
}

#[cfg(test)]
mod tests {
    use crate::dedupe_bridge::sync_vault_to_dedupe_engine;
    use super::*;
    use crate::db::MasterKey;
    use crate::dedupe_bridge::{get_canonical_triage_items, get_canonical_workouts};

    #[test]
    fn history_bound_includes_each_health_family_and_drops_deleted_samples() {
        use serde_json::json;

        let key = MasterKey::from_bytes([0x39; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let date = NaiveDate::from_ymd_opt(2024, 3, 1).unwrap();
        let ms = date
            .and_hms_opt(0, 15, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        let local = "2024-02-29T19:15:00-05:00";
        for (family, mut sample) in [
            (
                "sleep_sessions",
                json!({
                    "start_ms": ms - 3_600_000, "end_ms": ms, "asleep_duration_ms": 3_600_000
                }),
            ),
            ("hrv_samples", json!({"method": "sdnn", "value_ms": 55})),
            ("rhr_samples", json!({"bpm": 58})),
            (
                "vital_samples",
                json!({"metric_type": "oxygen_saturation", "value": 98}),
            ),
            (
                "body_samples",
                json!({"metric_type": "body_mass", "value": 70}),
            ),
            (
                "heart_rate_samples",
                json!({"sample_time": local, "bpm": 72}),
            ),
            (
                "activity_samples",
                json!({
                    "metric_type": "steps", "int_value": 0,
                    "start_time": local, "end_time": "2024-03-01T00:20:00Z"
                }),
            ),
        ] {
            sample["origin_record_id"] = json!(family);
            sample["recorded_date"] = json!(date);
            sample["recorded_at_ms"] = json!(ms);
            for deleted in [false, true] {
                sample["is_deleted"] = json!(deleted);
                let request = serde_json::from_value(json!({(family): [sample]})).unwrap();
                ingest_canonical_health_batch(&mut db, "android", "watch", &request).unwrap();
                for (offset, expected) in [(0, date), (-30, date.pred_opt().unwrap())] {
                    let feed =
                        build_canonical_feed(&db, date + Duration::days(365), offset, 8.0).unwrap();
                    assert_eq!(
                        feed.earliest_history_date,
                        (!deleted).then_some(expected),
                        "{family}"
                    );
                }
            }
        }
    }

    fn seed_two_review_workouts(db: &mut Database) -> (RecordKey, RecordKey) {
        let now = "2026-12-30T20:00:00Z";
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
                 VALUES ('watch_a', 'ios', 'watch', 'Watch A', ?1),
                        ('watch_b', 'android', 'watch', 'Watch B', ?1)",
                [now],
            )
            .unwrap();
        // Start times differ by 20 minutes (> 15m auto window) with >50% overlap -> enters NeedsReview triage!
        db.conn()
            .execute(
                "INSERT INTO raw_workouts (
                    id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                    is_indoor, title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                    reported_distance_m, active_calories_kcal, avg_hr_bpm, route_status, route_revision,
                    source_route_revision, ingested_at, originating_app, device_kind
                 ) VALUES
                    ('w_ios_rev', 'ios', 'hk-rev-1', 'watch_a', 'running', 'running',
                     0, 'Morning Run', '2026-12-30T07:00:00Z', '2026-12-30T08:00:00Z', 3600, 3600,
                     10000.0, 620.0, 152.0, 'none', 0, 0, ?1, 'Health App', 'watch_or_wearable'),
                    ('w_and_rev', 'android', 'hc-rev-1', 'watch_b', 'EXERCISE_TYPE_RUNNING', 'running',
                     0, 'Morning Run', '2026-12-30T07:20:00Z', '2026-12-30T08:20:00Z', 3600, 3600,
                     9800.0, 600.0, 150.0, 'none', 0, 0, ?1, 'Tracker App', 'watch_or_wearable')",
                [now],
            )
            .unwrap();
        sync_vault_to_dedupe_engine(db).unwrap();
        (
            RecordKey::new(DedupeEcosystem::AppleHealth, "hk-rev-1"),
            RecordKey::new(DedupeEcosystem::HealthConnect, "hc-rev-1"),
        )
    }

    #[test]
    fn concurrent_offline_triage_decisions_revert_tentative_decision_and_expose_conflict_to_both_phones(
    ) {
        let key = MasterKey::from_bytes([0x33; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let (k_ios, k_and) = seed_two_review_workouts(&mut db);

        // Also seed a second unrelated pair so we prove surgical Undo preserves unrelated decisions!
        let now = "2026-12-30T20:00:00Z";
        db.conn()
            .execute(
                "INSERT INTO raw_workouts (
                    id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                    is_indoor, title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                    route_status, route_revision, source_route_revision, ingested_at, originating_app, device_kind
                 ) VALUES
                    ('w_ios_2', 'ios', 'hk-rev-2', 'watch_a', 'cycling', 'cycling',
                     0, 'Afternoon Ride', '2026-12-30T14:00:00Z', '2026-12-30T15:00:00Z', 3600, 3600,
                     'none', 0, 0, ?1, 'Health App', 'watch_or_wearable'),
                    ('w_and_2', 'android', 'hc-rev-2', 'watch_b', 'EXERCISE_TYPE_BIKING', 'cycling',
                     0, 'Afternoon Ride', '2026-12-30T14:20:00Z', '2026-12-30T15:20:00Z', 3600, 3600,
                     'none', 0, 0, ?1, 'Tracker App', 'watch_or_wearable')",
                [now],
            )
            .unwrap();
        sync_vault_to_dedupe_engine(&mut db).unwrap();
        let k_ios_2 = RecordKey::new(DedupeEcosystem::AppleHealth, "hk-rev-2");
        let k_and_2 = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-rev-2");

        let base_rev = get_canonical_revision(&db).unwrap();
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 4);
        assert_eq!(
            get_canonical_triage_items(&db)
                .unwrap()
                .iter()
                .filter(|t| t.status == TriageStatus::Unresolved)
                .count(),
            2
        );

        // Phone A submits Merge on pair 1 at base_rev -> applied tentatively!
        let r_a = submit_canonical_triage_decision(
            &mut db,
            "iphone_a",
            &CanonicalTriageSubmitRequest {
                mutation_id: "mut-a-1".to_string(),
                base_revision: base_rev,
                action: TriageAction::Merge {
                    keys: vec![k_ios.clone(), k_and.clone()],
                    manual_primary: None,
                },
                decided_at: Some("2026-12-30T20:05:00Z".to_string()),
            },
        )
        .unwrap();
        assert_eq!(r_a.outcome, CanonicalTriageSubmitOutcome::Applied);
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 3);

        // Phone A ALSO merges unrelated pair 2!
        let r_a2 = submit_canonical_triage_decision(
            &mut db,
            "iphone_a",
            &CanonicalTriageSubmitRequest {
                mutation_id: "mut-a-2".to_string(),
                base_revision: r_a.vault_revision,
                action: TriageAction::Merge {
                    keys: vec![k_ios_2.clone(), k_and_2.clone()],
                    manual_primary: None,
                },
                decided_at: Some("2026-12-30T20:06:00Z".to_string()),
            },
        )
        .unwrap();
        assert_eq!(r_a2.outcome, CanonicalTriageSubmitOutcome::Applied);
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 2);

        // Phone B was offline at `base_rev` and submits KeepSeparate on pair 1!
        let r_b = submit_canonical_triage_decision(
            &mut db,
            "pixel_b",
            &CanonicalTriageSubmitRequest {
                mutation_id: "mut-b-1".to_string(),
                base_revision: base_rev,
                action: TriageAction::KeepSeparate {
                    keys: vec![k_ios.clone(), k_and.clone()],
                },
                decided_at: Some("2026-12-30T20:07:00Z".to_string()),
            },
        )
        .unwrap();
        assert_eq!(r_b.outcome, CanonicalTriageSubmitOutcome::ConflictDetected);
        let conflict = r_b.conflict.expect("conflict must be returned");
        assert_eq!(conflict.status, CanonicalTriageConflictStatus::Open);
        assert_eq!(conflict.proposal_a.device_id, "iphone_a");
        assert_eq!(conflict.proposal_b.device_id, "pixel_b");

        // NEITHER decision won automatically: pair 1 is back to 2 separate workouts in unresolved triage,
        // while unrelated pair 2's merge SURVIVED intact! Total = 3 canonical workouts.
        let workouts_after_conflict = get_canonical_workouts(&db).unwrap();
        assert_eq!(workouts_after_conflict.len(), 3);
        let unresolved: Vec<_> = get_canonical_triage_items(&db)
            .unwrap()
            .into_iter()
            .filter(|t| t.status == TriageStatus::Unresolved)
            .collect();
        assert_eq!(unresolved.len(), 1);
        assert!(unresolved[0].record_keys.contains(&k_ios));
        assert!(unresolved[0].record_keys.contains(&k_and));

        // Idempotent replay of mut-b-1 returns the exact same conflict response without duplicating.
        let replay = submit_canonical_triage_decision(
            &mut db,
            "pixel_b",
            &CanonicalTriageSubmitRequest {
                mutation_id: "mut-b-1".to_string(),
                base_revision: base_rev,
                action: TriageAction::KeepSeparate {
                    keys: vec![k_ios.clone(), k_and.clone()],
                },
                decided_at: None,
            },
        )
        .unwrap();
        assert!(replay.idempotent_replay);
        assert_eq!(
            replay.conflict.as_ref().unwrap().conflict_id,
            conflict.conflict_id
        );

        // Explicit resolution: ApplyFirst (Merge pair 1).
        let resolved = resolve_canonical_triage_conflict(
            &mut db,
            &conflict.conflict_id,
            "iphone_a",
            &ResolveCanonicalTriageConflictRequest {
                mutation_id: Some("res-1".to_string()),
                choice: CanonicalTriageResolutionChoice::ApplyFirst,
                decided_at: Some("2026-12-30T20:10:00Z".to_string()),
            },
        )
        .unwrap();
        assert_eq!(
            resolved.conflict.status,
            CanonicalTriageConflictStatus::ResolvedFirst
        );
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 2);
        assert_eq!(
            get_canonical_triage_items(&db)
                .unwrap()
                .iter()
                .filter(|t| t.status == TriageStatus::Unresolved)
                .count(),
            0
        );
        // Original raw_workouts records are NEVER deleted!
        let raw_count: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM raw_workouts WHERE is_deleted = 0",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(raw_count, 4);
    }

    #[test]
    fn identical_offline_triage_decisions_converge_without_conflict() {
        let key = MasterKey::from_bytes([0x34; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let (k_ios, k_and) = seed_two_review_workouts(&mut db);
        let base_rev = get_canonical_revision(&db).unwrap();

        let r_a = submit_canonical_triage_decision(
            &mut db,
            "iphone_a",
            &CanonicalTriageSubmitRequest {
                mutation_id: "conv-a".to_string(),
                base_revision: base_rev,
                action: TriageAction::Merge {
                    keys: vec![k_ios.clone(), k_and.clone()],
                    manual_primary: None,
                },
                decided_at: None,
            },
        )
        .unwrap();
        assert_eq!(r_a.outcome, CanonicalTriageSubmitOutcome::Applied);

        // Phone B submits the exact same Merge (even with reversed key order!) offline at base_rev.
        let r_b = submit_canonical_triage_decision(
            &mut db,
            "pixel_b",
            &CanonicalTriageSubmitRequest {
                mutation_id: "conv-b".to_string(),
                base_revision: base_rev,
                action: TriageAction::Merge {
                    keys: vec![k_and, k_ios],
                    manual_primary: None,
                },
                decided_at: None,
            },
        )
        .unwrap();
        assert_eq!(r_b.outcome, CanonicalTriageSubmitOutcome::Convergent);
        assert!(r_b.conflict.is_none());
        assert!(list_canonical_triage_conflicts(&db, None)
            .unwrap()
            .is_empty());
        assert_eq!(get_canonical_workouts(&db).unwrap().len(), 1);
    }

    #[test]
    fn strain_uses_active_duration_sec_excluding_pause_time() {
        let key = MasterKey::from_bytes([0x35; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let now = "2026-12-30T20:00:00Z";

        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
                 VALUES ('watch_ios_pause', 'ios', 'watch', 'Watch Pause Test', ?1)",
                [now],
            )
            .unwrap();

        // 60m elapsed (07:00..08:00), 15m paused -> active_duration_sec = 2700 (45m active).
        db.conn()
            .execute(
                "INSERT INTO raw_workouts (
                    id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                    is_indoor, title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                    reported_distance_m, active_calories_kcal, avg_hr_bpm, route_status, route_revision,
                    source_route_revision, ingested_at, originating_app, device_kind
                 ) VALUES (
                    'w_ios_pause', 'ios', 'hk-pause-1', 'watch_ios_pause', 'running', 'running',
                    0, 'Paused Tempo Run', '2026-12-30T07:00:00Z', '2026-12-30T08:00:00Z', 3600, 2700,
                    9000.0, 510.0, 154.0, 'none', 0, 0, ?1, 'Workout App', 'watch_or_wearable'
                 )",
                [now],
            )
            .unwrap();

        // Seed 5,000 steps so total daily_load is computed both with and without strict step gating.
        db.conn()
            .execute(
                "INSERT INTO raw_activity_samples (
                    id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, int_value, ingested_at
                 ) VALUES (
                    'steps_pause_1', 'ios', 'hk-steps-pause-1', 'watch_ios_pause', 'watch', 'steps',
                    '2026-12-30T09:00:00Z', '2026-12-30T10:00:00Z', 5000, ?1
                 )",
                [now],
            )
            .unwrap();

        // Attach an explicit effort = 5 review.
        db.conn()
            .execute(
                "INSERT INTO training_reviews (
                    review_id, target_kind, ecosystem, external_workout_id, effort, notes,
                    source_platform, source_device_id, revision, is_deleted, updated_at
                 ) VALUES (
                    'rev-pause-1', 'imported_workout', 'ios', 'hk-pause-1', 5, '15m stop mid-run',
                    'ios', 'watch_ios_pause', 1, 0, ?1
                 )",
                [now],
            )
            .unwrap();

        sync_vault_to_dedupe_engine(&mut db).unwrap();

        let target = NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();
        let feed = build_canonical_feed(&db, target, 0, 8.0).unwrap();

        let workout_contrib = feed
            .health_summary
            .strain
            .contributors
            .iter()
            .find(|c| c.kind == crate::health_summary::StrainContributorKind::Workout)
            .expect("workout strain contributor must exist");
        assert!(
            (workout_contrib.active_minutes.unwrap() - 45.0).abs() < 1e-6,
            "expected 45.0 active minutes, got {:?}",
            workout_contrib.active_minutes
        );
        assert!(
            (workout_contrib.load - 45.0).abs() < 1e-6,
            "expected workout load 45.0 (not 60.0 elapsed), got {}",
            workout_contrib.load
        );
        assert!(
            (feed
                .health_summary
                .strain
                .inputs
                .total_workout_active_minutes
                .unwrap()
                - 45.0)
                .abs()
                < 1e-6
        );
        // 45.0 workout load + 5.0 steps load = 50.0 (NOT 65.0).
        assert!(
            (feed.health_summary.strain.daily_load.unwrap() - 50.0).abs() < 1e-6,
            "expected daily_load 50.0, got {:?}",
            feed.health_summary.strain.daily_load
        );
    }

    #[test]
    fn health_ingest_rejects_stale_revisions_and_blocks_tombstone_resurrection_for_sleep_hrv_rhr() {
        let key = MasterKey::from_bytes([0x36; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();

        let target = NaiveDate::from_ymd_opt(2026, 6, 29).unwrap();
        let sleep_start = target
            .pred_opt()
            .unwrap()
            .and_hms_opt(22, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        let sleep_end = sleep_start + 8 * 3_600_000;
        let sample_ts = target
            .and_hms_opt(6, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();

        // 1. Ingest rev 2 for sleep, HRV, and RHR.
        let r1 = ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch_ios_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("rev2-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 27_000_000, // 7.5h
                    in_bed_duration_ms: Some(28_800_000),
                    stages: vec![],
                    source_revision: Some(2),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 68.0,
                    source_revision: Some(2),
                    is_deleted: false,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 54.0,
                    source_revision: Some(2),
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r1.accepted_sleep, 1);
        assert_eq!(r1.accepted_hrv, 1);
        assert_eq!(r1.accepted_rhr, 1);
        assert_eq!(r1.ignored_stale, 0);
        assert_eq!(r1.blocked_tombstoned, 0);

        // 2. Delayed rev 1 upload arrives -> MUST be ignored as stale and NOT overwrite rev 2 values!
        let r2 = ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch_ios_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("stale-rev1-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 18_000_000, // stale 5.0h
                    in_bed_duration_ms: Some(28_800_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 42.0, // stale value
                    source_revision: Some(1),
                    is_deleted: false,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 72.0, // stale value
                    source_revision: Some(1),
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r2.accepted_sleep, 0);
        assert_eq!(r2.accepted_hrv, 0);
        assert_eq!(r2.accepted_rhr, 0);
        assert_eq!(r2.ignored_stale, 3);
        assert_eq!(r2.blocked_tombstoned, 0);

        let asleep_after_stale: i64 = db
            .conn()
            .query_row(
                "SELECT asleep_duration_ms FROM raw_sleep_sessions WHERE origin_record_id = 'sleep-rev-test'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        let hrv_after_stale: f64 = db
            .conn()
            .query_row(
                "SELECT value_ms FROM raw_hrv_samples WHERE origin_record_id = 'hrv-rev-test'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        let rhr_after_stale: f64 = db
            .conn()
            .query_row(
                "SELECT bpm FROM raw_rhr_samples WHERE origin_record_id = 'rhr-rev-test'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(asleep_after_stale, 27_000_000);
        assert!((hrv_after_stale - 68.0).abs() < 1e-6);
        assert!((rhr_after_stale - 54.0).abs() < 1e-6);

        // 3. Delete all three (rev 3) -> tombstoned and soft-deleted; removed from dedupe engine.
        let r3 = ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch_ios_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("delete-rev3-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 0,
                    in_bed_duration_ms: None,
                    stages: vec![],
                    source_revision: Some(3),
                    is_deleted: true,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 0.0,
                    source_revision: Some(3),
                    is_deleted: true,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 0.0,
                    source_revision: Some(3),
                    is_deleted: true,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r3.accepted_sleep, 1);
        assert_eq!(r3.accepted_hrv, 1);
        assert_eq!(r3.accepted_rhr, 1);
        assert_eq!(r3.blocked_tombstoned, 0);

        // 4. Delayed non-deleted upload even at rev 99 -> MUST be blocked and NEVER resurrected!
        let r4 = ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch_ios_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("resurrect-rev99-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 28_000_000,
                    in_bed_duration_ms: Some(28_800_000),
                    stages: vec![],
                    source_revision: Some(99),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 80.0,
                    source_revision: Some(99),
                    is_deleted: false,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-rev-test".to_string(),
                    device_id: Some("watch_ios_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Health".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 51.0,
                    source_revision: Some(99),
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r4.accepted_sleep, 0);
        assert_eq!(r4.accepted_hrv, 0);
        assert_eq!(r4.accepted_rhr, 0);
        assert_eq!(r4.ignored_stale, 0);
        assert_eq!(r4.blocked_tombstoned, 3);

        // 5. Delete-before-ingest for all three -> tombstone blocks future non-deleted arrival!
        let r5 = ingest_canonical_health_batch(
            &mut db,
            "android",
            "watch_and_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("delete-before-ingest-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 0,
                    in_bed_duration_ms: None,
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: true,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    method: "rmssd".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 0.0,
                    source_revision: Some(1),
                    is_deleted: true,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 0.0,
                    source_revision: Some(1),
                    is_deleted: true,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r5.accepted_sleep, 1);
        assert_eq!(r5.accepted_hrv, 1);
        assert_eq!(r5.accepted_rhr, 1);

        let r6 = ingest_canonical_health_batch(
            &mut db,
            "android",
            "watch_and_rev",
            &CanonicalHealthIngestRequest {
                batch_id: Some("delayed-after-dbi-batch".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    start_ms: sleep_start,
                    end_ms: sleep_end,
                    asleep_duration_ms: 26_000_000,
                    in_bed_duration_ms: Some(28_800_000),
                    stages: vec![],
                    source_revision: Some(50),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![CanonicalHrvIngestItem {
                    origin_record_id: "hrv-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    method: "rmssd".to_string(),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    value_ms: 91.0,
                    source_revision: Some(50),
                    is_deleted: false,
                }],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "rhr-dbi".to_string(),
                    device_id: Some("watch_and_rev".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Tracker".to_string()),
                    recorded_date: "2026-06-29".to_string(),
                    recorded_at_ms: sample_ts,
                    bpm: 53.0,
                    source_revision: Some(50),
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(r6.accepted_sleep, 0);
        assert_eq!(r6.accepted_hrv, 0);
        assert_eq!(r6.accepted_rhr, 0);
        assert_eq!(r6.blocked_tombstoned, 3);

        // Verify canonical feed sees ZERO active sleep, HRV, or RHR samples!
        let feed = build_canonical_feed(&db, target, 0, 8.0).unwrap();
        assert!(feed.health_summary.sleep.last_night.is_none());
        assert!(feed.health_summary.hrv.baselines.is_empty());
        assert!(feed.health_summary.resting_hr.latest_bpm.is_none());
        let engine = load_dedupe_engine(&db).unwrap();
        assert!(engine.reconcile_sleep().is_empty());
        assert!(engine
            .state_snapshot()
            .tombstones
            .contains_key(&RecordKey::new(
                DedupeEcosystem::AppleHealth,
                "sleep-rev-test"
            )));
        assert!(engine
            .state_snapshot()
            .tombstones
            .contains_key(&RecordKey::new(DedupeEcosystem::HealthConnect, "sleep-dbi")));
    }

    #[test]
    fn in_bed_only_sleep_is_never_substituted_as_asleep_duration() {
        use crate::health_summary::{
            ReadinessStatus, REASON_SLEEP_BASELINE_INSUFFICIENT, REASON_SLEEP_MISSING,
        };

        let key = MasterKey::from_bytes([0x37; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let target = NaiveDate::from_ymd_opt(2026, 12, 18).unwrap();
        let start_ms = (target - Duration::days(1))
            .and_hms_opt(22, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();

        // Seed 7 prior valid sleep nights so sleep baseline is satisfied independently.
        let prior_sleep: Vec<CanonicalSleepIngestItem> = (1..=7)
            .map(|offset| {
                let s = (target - Duration::days(offset + 1))
                    .and_hms_opt(22, 0, 0)
                    .unwrap()
                    .and_utc()
                    .timestamp_millis();
                CanonicalSleepIngestItem {
                    origin_record_id: format!("sleep-prior-{offset}"),
                    device_id: Some("watch-ios-1".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Watch".to_string()),
                    start_ms: s,
                    end_ms: s + 7 * 3_600_000,
                    asleep_duration_ms: 7 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }
            })
            .collect();
        ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch-ios-1",
            &CanonicalHealthIngestRequest {
                batch_id: Some("prior-7d-sleep".to_string()),
                sleep_sessions: prior_sleep,
                hrv_samples: vec![],
                rhr_samples: vec![],
                ..Default::default()
            },
        )
        .unwrap();

        // Negative asleep_duration_ms is rejected on ingest.
        let neg_err = ingest_canonical_health_batch(
            &mut db,
            "ios",
            "phone-ios-1",
            &CanonicalHealthIngestRequest {
                batch_id: Some("neg-sleep".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-neg".to_string(),
                    device_id: Some("phone-ios-1".to_string()),
                    device_kind: Some("phone".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms,
                    end_ms: start_ms + 8 * 3_600_000,
                    asleep_duration_ms: -1,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![],
                rhr_samples: vec![],
                ..Default::default()
            },
        );
        assert!(neg_err.is_err());

        // In-bed-only session (`asleep_duration_ms == 0`, `in_bed_duration_ms == 9h`) is accepted
        // losslessly into `raw_sleep_sessions` but MUST NOT fabricate 9h asleep in `health_summary`.
        ingest_canonical_health_batch(
            &mut db,
            "ios",
            "phone-ios-1",
            &CanonicalHealthIngestRequest {
                batch_id: Some("in-bed-only".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-inbed-only".to_string(),
                    device_id: Some("phone-ios-1".to_string()),
                    device_kind: Some("phone".to_string()),
                    originating_app: Some("Health".to_string()),
                    start_ms,
                    end_ms: start_ms + 9 * 3_600_000,
                    asleep_duration_ms: 0,
                    in_bed_duration_ms: Some(9 * 3_600_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![],
                rhr_samples: vec![],
                ..Default::default()
            },
        )
        .unwrap();

        let feed_in_bed = build_canonical_feed(&db, target, 0, 8.0).unwrap();
        assert_eq!(feed_in_bed.health_summary.sleep.sleep_baseline_days, 7);
        assert!(feed_in_bed.health_summary.sleep.last_night.is_none());
        assert_eq!(
            feed_in_bed.health_summary.readiness.status,
            ReadinessStatus::NotEnoughData
        );
        assert_eq!(
            feed_in_bed.health_summary.readiness.components.sleep_score,
            None
        );
        assert!(feed_in_bed
            .health_summary
            .readiness
            .missing_reasons
            .contains(&REASON_SLEEP_MISSING.to_string()));
        assert!(!feed_in_bed
            .health_summary
            .readiness
            .missing_reasons
            .contains(&REASON_SLEEP_BASELINE_INSUFFICIENT.to_string()));

        // Adding a real overlapping watch session (6h asleep, 7h window) MUST win over the
        // longer 9h in-bed-only session instead of being suppressed by it.
        ingest_canonical_health_batch(
            &mut db,
            "ios",
            "watch-ios-1",
            &CanonicalHealthIngestRequest {
                batch_id: Some("real-watch-sleep".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "sleep-watch-real".to_string(),
                    device_id: Some("watch-ios-1".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Watch".to_string()),
                    start_ms: start_ms + 3_600_000,
                    end_ms: start_ms + 8 * 3_600_000,
                    asleep_duration_ms: 6 * 3_600_000,
                    in_bed_duration_ms: Some(7 * 3_600_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![],
                rhr_samples: vec![],
                ..Default::default()
            },
        )
        .unwrap();

        let feed_real = build_canonical_feed(&db, target, 0, 8.0).unwrap();
        let night = feed_real.health_summary.sleep.last_night.unwrap();
        assert_eq!(night.asleep_duration_ms, 6 * 3_600_000);
        assert_eq!(night.in_bed_duration_ms, Some(7 * 3_600_000));
        assert!(
            (feed_real
                .health_summary
                .readiness
                .components
                .sleep_score
                .unwrap()
                - 75.0)
                .abs()
                < 1e-9
        );
    }

    #[test]
    fn canonical_trends_handles_empty_vault_validation_and_28d_baseline_lookback() {
        let key = MasterKey::from_bytes([0x67; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let through = NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();
        let from_90 = through - Duration::days(89);

        // 1. Empty vault returns 90 oldest-first all-null slots and empty baselines (days_count=0, days_needed=7).
        let empty = build_canonical_trends(&db, from_90, through, 0, 8.0).unwrap();
        assert_eq!(empty.from, from_90);
        assert_eq!(empty.through, through);
        assert!(empty.read_only_health);
        assert!(empty.is_estimate);
        assert_eq!(empty.days.len(), 90);
        assert_eq!(empty.days.first().unwrap().date, from_90);
        assert_eq!(empty.days.last().unwrap().date, through);
        assert_eq!(empty.baselines.window_days, BASELINE_WINDOW_DAYS);
        assert_eq!(empty.baselines.min_days, BASELINE_MIN_DAYS);
        assert_eq!(empty.baselines.from, through - Duration::days(28));
        assert_eq!(empty.baselines.through, through - Duration::days(1));
        for metric in [
            &empty.baselines.readiness,
            &empty.baselines.sleep_minutes,
            &empty.baselines.strain,
            &empty.baselines.resting_bpm,
        ] {
            assert_eq!(metric.median, None);
            assert_eq!(metric.days_count, 0);
            assert_eq!(metric.min_days, 7);
            assert_eq!(metric.days_needed, 7);
        }
        assert!(empty.baselines.hrv.is_empty());
        assert!(empty.days.iter().all(|d| {
            d.readiness.is_none()
                && d.sleep_minutes.is_none()
                && d.strain.is_none()
                && d.hrv.is_empty()
                && d.resting_bpm.is_none()
                && d.steps.is_none()
                && d.distance_km.is_none()
                && d.active_kcal.is_none()
        }));

        // 2. Range, tz offset, and sleep goal validation errors.
        assert!(build_canonical_trends(&db, through, from_90, 0, 8.0).is_err());
        assert!(
            build_canonical_trends(&db, through - Duration::days(90), through, 0, 8.0).is_err()
        );
        assert!(build_canonical_trends(&db, from_90, through, -841, 8.0).is_err());
        assert!(build_canonical_trends(&db, from_90, through, 841, 8.0).is_err());
        assert!(build_canonical_trends(&db, from_90, through, 0, 0.0).is_err());
        assert!(build_canonical_trends(&db, from_90, through, 0, f64::NAN).is_err());

        // 3. Seed 7 baseline days strictly BEFORE `window_from` plus `window_from` itself
        //    to verify the 28-day pre-window lookback produces a real §11 readiness score on day 0.
        let window_from = NaiveDate::from_ymd_opt(2026, 12, 24).unwrap();
        let mut sleeps = Vec::new();
        let mut hrvs = Vec::new();
        let mut rhrs = Vec::new();
        for offset in -7..=0 {
            let day = window_from + Duration::days(offset);
            let wake_ms = day
                .and_hms_opt(7, 0, 0)
                .unwrap()
                .and_utc()
                .timestamp_millis();
            sleeps.push(CanonicalSleepIngestItem {
                origin_record_id: format!("tr-sleep-{day}"),
                device_id: Some("watch_ios_1".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                start_ms: wake_ms - 8 * 3_600_000,
                end_ms: wake_ms,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            });
            hrvs.push(CanonicalHrvIngestItem {
                origin_record_id: format!("tr-hrv-sdnn-{day}"),
                device_id: Some("watch_ios_1".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                method: "sdnn".to_string(),
                recorded_date: day.format("%Y-%m-%d").to_string(),
                recorded_at_ms: wake_ms,
                value_ms: 60.0,
                source_revision: Some(1),
                is_deleted: false,
            });
            hrvs.push(CanonicalHrvIngestItem {
                origin_record_id: format!("tr-hrv-rmssd-{day}"),
                device_id: Some("fitbit_air".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Fitbit".to_string()),
                method: "rmssd".to_string(),
                recorded_date: day.format("%Y-%m-%d").to_string(),
                recorded_at_ms: wake_ms,
                value_ms: 72.0,
                source_revision: Some(1),
                is_deleted: false,
            });
            rhrs.push(CanonicalRhrIngestItem {
                origin_record_id: format!("tr-rhr-{day}"),
                device_id: Some("watch_ios_1".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                recorded_date: day.format("%Y-%m-%d").to_string(),
                recorded_at_ms: wake_ms,
                bpm: 54.0,
                source_revision: Some(1),
                is_deleted: false,
            });
        }
        ingest_canonical_health_batch(
            &mut db,
            "ios",
            "iphone_1",
            &CanonicalHealthIngestRequest {
                batch_id: Some("trends-lookback".to_string()),
                sleep_sessions: sleeps,
                hrv_samples: hrvs,
                rhr_samples: rhrs,
                ..Default::default()
            },
        )
        .unwrap();

        let trends = build_canonical_trends(&db, window_from, through, 0, 8.0).unwrap();
        let feed_day0 = build_canonical_feed(&db, window_from, 0, 8.0).unwrap();
        assert_eq!(trends.days.len(), 7);
        let day0 = &trends.days[0];
        assert_eq!(day0.date, window_from);
        let expected_readiness = feed_day0.health_summary.readiness.score.unwrap().round() as i32;
        assert_eq!(day0.readiness, Some(expected_readiness));
        assert_eq!(day0.sleep_minutes, Some(480));
        assert_eq!(day0.resting_bpm, Some(54.0));
        // HRV strictly separated and sorted by (device_id, method): fitbit_air/rmssd then watch_ios_1/sdnn.
        assert_eq!(day0.hrv.len(), 2);
        assert_eq!(day0.hrv[0].device_id, "fitbit_air");
        assert_eq!(day0.hrv[0].method, "rmssd");
        assert_eq!(day0.hrv[0].value_ms, 72.0);
        assert_eq!(day0.hrv[1].device_id, "watch_ios_1");
        assert_eq!(day0.hrv[1].method, "sdnn");
        assert_eq!(day0.hrv[1].value_ms, 60.0);

        // Subsequent sparse days without readings remain null/empty.
        assert!(trends.days[1..].iter().all(|d| {
            d.readiness.is_none()
                && d.sleep_minutes.is_none()
                && d.hrv.is_empty()
                && d.resting_bpm.is_none()
        }));
    }

    #[test]
    fn canonical_trends_baselines_exclude_through_enforce_min_7_days_and_separate_hrv() {
        let key = MasterKey::from_bytes([0x68; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let through = NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();

        let seed_day = |db: &mut Database,
                        day: NaiveDate,
                        batch_tag: &str,
                        rev: i64,
                        sleep_min: i64,
                        sdnn_a: f64,
                        sdnn_b: Option<f64>,
                        rmssd_c: f64,
                        rhr_bpm: f64,
                        steps: i64| {
            let wake_ms = day
                .and_hms_opt(7, 0, 0)
                .unwrap()
                .and_utc()
                .timestamp_millis();
            let asleep_ms = sleep_min * 60_000;
            let ds = day.format("%Y-%m-%d").to_string();
            let mut hrv_samples = vec![
                CanonicalHrvIngestItem {
                    origin_record_id: format!("bl-hrv-a-{ds}"),
                    device_id: Some("watch_ios_a".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Apple Watch A".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: ds.clone(),
                    recorded_at_ms: wake_ms,
                    value_ms: sdnn_a,
                    source_revision: Some(rev),
                    is_deleted: false,
                },
                CanonicalHrvIngestItem {
                    origin_record_id: format!("bl-hrv-c-{ds}"),
                    device_id: Some("fitbit_c".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Fitbit".to_string()),
                    method: "rmssd".to_string(),
                    recorded_date: ds.clone(),
                    recorded_at_ms: wake_ms,
                    value_ms: rmssd_c,
                    source_revision: Some(rev),
                    is_deleted: false,
                },
            ];
            if let Some(val_b) = sdnn_b {
                hrv_samples.push(CanonicalHrvIngestItem {
                    origin_record_id: format!("bl-hrv-b-{ds}"),
                    device_id: Some("watch_ios_b".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Apple Watch B".to_string()),
                    method: "sdnn".to_string(),
                    recorded_date: ds.clone(),
                    recorded_at_ms: wake_ms,
                    value_ms: val_b,
                    source_revision: Some(rev),
                    is_deleted: false,
                });
            }
            ingest_canonical_health_batch(
                db,
                "ios",
                "iphone_bl",
                &CanonicalHealthIngestRequest {
                    batch_id: Some(format!("bl-health-{batch_tag}-{ds}")),
                    sleep_sessions: vec![CanonicalSleepIngestItem {
                        origin_record_id: format!("bl-sleep-{ds}"),
                        device_id: Some("watch_ios_a".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Apple Watch A".to_string()),
                        start_ms: wake_ms - asleep_ms,
                        end_ms: wake_ms,
                        asleep_duration_ms: asleep_ms,
                        in_bed_duration_ms: Some(asleep_ms + 30 * 60_000),
                        stages: vec![],
                        source_revision: Some(rev),
                        is_deleted: false,
                        ..Default::default()
                    }],
                    hrv_samples,
                    rhr_samples: vec![CanonicalRhrIngestItem {
                        origin_record_id: format!("bl-rhr-{ds}"),
                        device_id: Some("watch_ios_a".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Apple Watch A".to_string()),
                        recorded_date: ds.clone(),
                        recorded_at_ms: wake_ms,
                        bpm: rhr_bpm,
                        source_revision: Some(rev),
                        is_deleted: false,
                    }],
                    ..Default::default()
                },
            )
            .unwrap();

            // Seed daily steps directly into raw_activity_samples and sync dedupe engine.
            let start_iso = format!("{ds}T10:00:00Z");
            let end_iso = format!("{ds}T11:00:00Z");
            db.conn()
                .execute(
                    "INSERT INTO raw_activity_samples (
                        id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                        start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                        int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
                     ) VALUES (?1, 'ios', ?2, 'watch_ios_a', 'watch', 'steps',
                               ?3, ?4, 0, 0, ?5, NULL, 'automatically_recorded', ?6, 0, ?3)
                     ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                        int_value = excluded.int_value,
                        source_revision = excluded.source_revision",
                    params![
                        format!("act-steps-{ds}"),
                        format!("bl-steps-{ds}"),
                        start_iso,
                        end_iso,
                        steps,
                        rev
                    ],
                )
                .unwrap();
            sync_vault_to_dedupe_engine(db).unwrap();
        };

        // Always seed `through` (today) first -> 0 prior days in [through - 28, through - 1].
        seed_day(
            &mut db,
            through,
            "init",
            1,
            480,
            70.0,
            Some(50.0),
            90.0,
            52.0,
            10_000,
        );
        let t0 = build_canonical_trends(&db, through - Duration::days(6), through, 0, 8.0).unwrap();
        assert_eq!(t0.baselines.readiness.median, None);
        assert_eq!(t0.baselines.readiness.days_count, 0);
        assert_eq!(t0.baselines.readiness.days_needed, 7);
        assert_eq!(t0.baselines.sleep_minutes.median, None);
        assert_eq!(t0.baselines.sleep_minutes.days_count, 0);
        assert_eq!(t0.baselines.sleep_minutes.days_needed, 7);
        assert_eq!(t0.baselines.strain.median, None);
        assert_eq!(t0.baselines.strain.days_count, 0);
        assert_eq!(t0.baselines.strain.days_needed, 7);
        assert_eq!(t0.baselines.resting_bpm.median, None);
        assert_eq!(t0.baselines.resting_bpm.days_count, 0);
        assert_eq!(t0.baselines.resting_bpm.days_needed, 7);
        assert_eq!(t0.baselines.hrv.len(), 3);
        for h in &t0.baselines.hrv {
            assert_eq!(h.median_ms, None);
            assert_eq!(h.days_count, 0);
            assert_eq!(h.min_days, 7);
            assert_eq!(h.days_needed, 7);
        }

        // Seed 1, 2, ..., 6 prior days (through - 1 ..= through - 6):
        // Even with 6 prior days + today = 7 total days, baseline MUST remain null with days_needed = 1!
        for prior_offset in 1..=6 {
            let d = through - Duration::days(prior_offset);
            seed_day(
                &mut db,
                d,
                "lt7",
                1,
                420 + prior_offset * 10, // 430..=480
                50.0 + prior_offset as f64 * 2.0,
                if prior_offset <= 2 { Some(40.0) } else { None },
                70.0 + prior_offset as f64 * 3.0,
                50.0 + prior_offset as f64,
                5_000 + prior_offset * 1_000,
            );
            if matches!(prior_offset, 1 | 2 | 6) {
                let count = prior_offset as usize;
                let tr = build_canonical_trends(&db, through - Duration::days(6), through, 0, 8.0)
                    .unwrap();
                assert_eq!(tr.baselines.sleep_minutes.median, None);
                assert_eq!(tr.baselines.sleep_minutes.days_count, count);
                assert_eq!(tr.baselines.sleep_minutes.days_needed, 7 - count);
                assert_eq!(tr.baselines.strain.median, None);
                assert_eq!(tr.baselines.strain.days_count, count);
                assert_eq!(tr.baselines.strain.days_needed, 7 - count);
                assert_eq!(tr.baselines.resting_bpm.median, None);
                assert_eq!(tr.baselines.resting_bpm.days_count, count);
                assert_eq!(tr.baselines.resting_bpm.days_needed, 7 - count);
                assert_eq!(tr.baselines.readiness.median, None);
                assert_eq!(tr.baselines.readiness.days_count, 0);
                assert_eq!(tr.baselines.readiness.days_needed, 7);
                let hrv_a = tr
                    .baselines
                    .hrv
                    .iter()
                    .find(|h| h.device_id == "watch_ios_a" && h.method == "sdnn")
                    .unwrap();
                assert_eq!(hrv_a.median_ms, None);
                assert_eq!(hrv_a.days_count, count);
                assert_eq!(hrv_a.days_needed, 7 - count);
            }
        }

        // Seed prior days 7..=14 so:
        // - Sleep, Strain, RHR, (watch_ios_a, sdnn), (fitbit_c, rmssd) have 14 prior days in [through - 28, through - 1].
        // - (watch_ios_b, sdnn) only has 2 prior days (MUST remain median_ms = None, days_count = 2, days_needed = 5!).
        // - Prior days through - 7 ..= through - 1 each have >= 7 earlier days before THEM, so
        //   Readiness has 7 prior Ready days in [through - 28, through - 1]!
        for prior_offset in 7..=14 {
            let d = through - Duration::days(prior_offset);
            seed_day(&mut db, d, "ge7", 1, 450, 60.0, None, 82.0, 55.0, 8_000);
        }
        // Add a 45-minute afternoon nap on through - 1: MUST NOT inflate sleep baseline!
        let nap_day = through - Duration::days(1);
        let nap_start = nap_day
            .and_hms_opt(14, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        ingest_canonical_health_batch(
            &mut db,
            "ios",
            "iphone_bl",
            &CanonicalHealthIngestRequest {
                batch_id: Some("bl-nap".to_string()),
                sleep_sessions: vec![CanonicalSleepIngestItem {
                    origin_record_id: "bl-nap-1".to_string(),
                    device_id: Some("watch_ios_a".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Apple Watch A".to_string()),
                    start_ms: nap_start,
                    end_ms: nap_start + 45 * 60_000,
                    asleep_duration_ms: 45 * 60_000,
                    in_bed_duration_ms: Some(50 * 60_000),
                    stages: vec![],
                    source_revision: Some(1),
                    is_deleted: false,
                    ..Default::default()
                }],
                hrv_samples: vec![],
                rhr_samples: vec![],
                ..Default::default()
            },
        )
        .unwrap();

        let trends_90 =
            build_canonical_trends(&db, through - Duration::days(89), through, 0, 8.0).unwrap();
        let trends_7 =
            build_canonical_trends(&db, through - Duration::days(6), through, 0, 8.0).unwrap();
        let trends_1 = build_canonical_trends(&db, through, through, 0, 8.0).unwrap();
        // Baselines are strictly anchored to `through` and invariant across `days=1/7/90`!
        assert_eq!(trends_90.baselines, trends_7.baselines);
        assert_eq!(trends_90.baselines, trends_1.baselines);

        let feed_through = build_canonical_feed(&db, through, 0, 8.0).unwrap();

        // Readiness: 7 prior Ready days (through - 7 ..= through - 1) -> non-null median!
        assert_eq!(trends_90.baselines.readiness.days_count, 7);
        assert_eq!(trends_90.baselines.readiness.days_needed, 0);
        assert!(trends_90.baselines.readiness.median.is_some());

        // Sleep: 14 prior nights: [430, 440, 450, 460, 470, 480] + 8x 450 => median = 450.0 (nap excluded!).
        assert_eq!(
            trends_90.baselines.sleep_minutes.days_count,
            feed_through.health_summary.sleep.sleep_baseline_days
        );
        assert_eq!(trends_90.baselines.sleep_minutes.days_count, 14);
        assert_eq!(trends_90.baselines.sleep_minutes.days_needed, 0);
        assert!((trends_90.baselines.sleep_minutes.median.unwrap() - 450.0).abs() < 1e-9);

        // Strain: 14 prior days: [6.0, 7.0, 8.0, 9.0, 10.0, 11.0] + 8x 8.0 => median = 8.0.
        assert_eq!(trends_90.baselines.strain.days_count, 14);
        assert_eq!(trends_90.baselines.strain.days_needed, 0);
        assert!((trends_90.baselines.strain.median.unwrap() - 8.0).abs() < 1e-9);

        // RHR: exact match to compute_health_summary / canonical feed.
        assert_eq!(
            trends_90.baselines.resting_bpm.days_count,
            feed_through.health_summary.resting_hr.baseline_days
        );
        assert_eq!(
            trends_90.baselines.resting_bpm.median,
            feed_through.health_summary.resting_hr.baseline_median_bpm
        );
        assert_eq!(trends_90.baselines.resting_bpm.days_needed, 0);

        // HRV: sorted by (device_id, method), strictly separated by device AND method!
        assert_eq!(trends_90.baselines.hrv.len(), 3);
        assert_eq!(trends_90.baselines.hrv[0].device_id, "fitbit_c");
        assert_eq!(trends_90.baselines.hrv[0].method, "rmssd");
        assert_eq!(trends_90.baselines.hrv[0].days_count, 14);
        assert_eq!(trends_90.baselines.hrv[0].days_needed, 0);
        assert_eq!(trends_90.baselines.hrv[1].device_id, "watch_ios_a");
        assert_eq!(trends_90.baselines.hrv[1].method, "sdnn");
        assert_eq!(trends_90.baselines.hrv[1].days_count, 14);
        assert_eq!(trends_90.baselines.hrv[1].days_needed, 0);
        assert_eq!(trends_90.baselines.hrv[2].device_id, "watch_ios_b");
        assert_eq!(trends_90.baselines.hrv[2].method, "sdnn");
        assert_eq!(trends_90.baselines.hrv[2].days_count, 2);
        assert_eq!(trends_90.baselines.hrv[2].days_needed, 5);
        assert_eq!(trends_90.baselines.hrv[2].median_ms, None);

        // Every HRV baseline matches canonical feed's HrvSummary bit-for-bit!
        for b in &trends_90.baselines.hrv {
            let feed_series = feed_through
                .health_summary
                .hrv
                .baselines
                .iter()
                .find(|s| s.device_id == b.device_id && s.method == b.method)
                .unwrap();
            assert_eq!(b.median_ms, feed_series.baseline_median_ms);
            assert_eq!(b.days_count, feed_series.baseline_days);
        }

        // STRICT EXCLUSION OF `through` (today):
        // Mutate EVERY metric on `through` to extreme values and verify `baselines` is 100% UNCHANGED!
        let before_baselines = trends_90.baselines.clone();
        seed_day(
            &mut db,
            through,
            "mutated-today",
            2,
            195,         // 3h 15m (was 8h)
            199.0,       // extreme SDNN A (was 70.0)
            Some(188.0), // extreme SDNN B (was 50.0)
            15.0,        // extreme RMSSD C (was 90.0)
            95.0,        // extreme RHR (was 52.0)
            65_000,      // extreme steps -> strain 65.0 (was 10.0)
        );
        let after =
            build_canonical_trends(&db, through - Duration::days(89), through, 0, 8.0).unwrap();
        assert_eq!(
            after.baselines, before_baselines,
            "mutating `through` (today) MUST NEVER change any 28-day baseline!"
        );
        // Confirm `through`'s day slot actually updated to the mutated values.
        let mutated_today = after.days.last().unwrap();
        assert_eq!(mutated_today.date, through);
        assert_eq!(mutated_today.sleep_minutes, Some(195));
        assert_eq!(mutated_today.resting_bpm, Some(95.0));
        assert!((mutated_today.strain.unwrap() - 65.0).abs() < 1e-9);
    }
}

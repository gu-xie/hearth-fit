//! Serialized vault revisioning, offline union, concurrent field-level conflict
//! detection, deletion tombstone protection, and conflict resolution for Hearth Fit
//! training data and triage decisions (Schema v4).

use crate::db::Database;
use anyhow::{anyhow, bail, Context, Result};
use chrono::Utc;
use rusqlite::{params, OptionalExtension, Transaction, TransactionBehavior};
use serde::{Deserialize, Deserializer, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

/// Deserializes an `Option<Option<T>>` field where:
/// - JSON key absent (with `#[serde(default)]`) -> `None` (field untouched in patch)
/// - JSON key present with `null` -> `Some(None)` (explicitly set to null)
/// - JSON key present with value `v` -> `Some(Some(v))` (explicitly set to `v`)
fn deserialize_nullable_patch<'de, T, D>(deserializer: D) -> std::result::Result<Option<Option<T>>, D::Error>
where
    T: Deserialize<'de>,
    D: Deserializer<'de>,
{
    Option::<T>::deserialize(deserializer).map(Some)
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrainingEntityType {
    Gym,
    Routine,
    Workout,
    Set,
    Preference,
    Review,
    TriageDecision,
    DayPlanOverride,
}

impl TrainingEntityType {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Gym => "gym",
            Self::Routine => "routine",
            Self::Workout => "workout",
            Self::Set => "set",
            Self::Preference => "preference",
            Self::Review => "review",
            Self::TriageDecision => "triage_decision",
            Self::DayPlanOverride => "day_plan_override",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "gym" => Some(Self::Gym),
            "routine" => Some(Self::Routine),
            "workout" => Some(Self::Workout),
            "set" => Some(Self::Set),
            "preference" => Some(Self::Preference),
            "review" => Some(Self::Review),
            "triage_decision" => Some(Self::TriageDecision),
            "day_plan_override" => Some(Self::DayPlanOverride),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ConflictKind {
    ConcurrentFieldEdit,
    StaleUpdateOnDeletedEntity,
}

impl ConflictKind {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::ConcurrentFieldEdit => "concurrent_field_edit",
            Self::StaleUpdateOnDeletedEntity => "stale_update_on_deleted_entity",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "concurrent_field_edit" => Some(Self::ConcurrentFieldEdit),
            "stale_update_on_deleted_entity" => Some(Self::StaleUpdateOnDeletedEntity),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ConflictStatus {
    Open,
    ResolvedKeepAccepted,
    ResolvedApplyIncoming,
    ResolvedCustom,
}

impl ConflictStatus {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Open => "open",
            Self::ResolvedKeepAccepted => "resolved_keep_accepted",
            Self::ResolvedApplyIncoming => "resolved_apply_incoming",
            Self::ResolvedCustom => "resolved_custom",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "open" => Some(Self::Open),
            "resolved_keep_accepted" => Some(Self::ResolvedKeepAccepted),
            "resolved_apply_incoming" => Some(Self::ResolvedApplyIncoming),
            "resolved_custom" => Some(Self::ResolvedCustom),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ConflictResolutionChoice {
    KeepAccepted,
    ApplyIncoming,
    Custom,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolveConflictRequest {
    pub choice: ConflictResolutionChoice,
    #[serde(default)]
    pub custom_value: Option<Value>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SyncConflict {
    pub conflict_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub field_name: String,
    pub conflict_kind: ConflictKind,
    pub base_revision: i64,
    pub accepted_revision: i64,
    pub accepted_value: Value,
    pub accepted_by_device_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accepted_device_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub incoming_device_name: Option<String>,
    pub incoming_value: Value,
    pub incoming_by_device_id: String,
    pub incoming_mutation_id: String,
    pub status: ConflictStatus,
    pub resolved_value: Option<Value>,
    pub resolved_by_device_id: Option<String>,
    pub resolved_revision: Option<i64>,
    pub created_at: String,
    pub resolved_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ConflictListResponse {
    pub current_revision: i64,
    pub open_count: usize,
    pub conflicts: Vec<SyncConflict>,
}

#[derive(Debug, Clone, Default)]
pub struct ConflictListFilter {
    pub status: Option<String>, // "open" | "resolved" | "all"
    pub entity_type: Option<String>,
    pub entity_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppliedTriageEffect {
    pub pair_key: String,
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub decision: String,
    pub vault_revision: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolveConflictResponse {
    pub ok: bool,
    pub vault_revision: i64,
    pub conflict: SyncConflict,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub applied_triage: Option<AppliedTriageEffect>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrainingSyncPushRequest {
    pub batch_id: String,
    #[serde(default)]
    pub client_sent_at: Option<String>,
    pub mutations: Vec<TrainingSyncMutation>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrainingSyncMutation {
    pub mutation_id: String,
    pub base_revision: i64,
    #[serde(default = "default_true")]
    pub has_user_edit: bool,
    #[serde(default)]
    pub changed_fields: Option<Vec<String>>,
    pub op: TrainingMutationOp,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum TrainingMutationOp {
    UpsertGym(GymUpsertPayload),
    DeleteGym { id: String },
    UpsertRoutine(RoutineUpsertPayload),
    DeleteRoutine { id: String },
    UpsertWorkout(WorkoutUpsertPayload),
    DeleteWorkout { id: String },
    UpsertSet(SetUpsertPayload),
    DeleteSet { id: String },
    UpsertPreference(PreferenceUpsertPayload),
    DeletePreference { scope: String, pref_key: String },
    UpsertReview(ReviewUpsertPayload),
    DeleteReview { review_id: String },
    TriageDecision(TriageDecisionPayload),
    UpsertDayPlanOverride(DayPlanOverrideUpsertPayload),
    DeleteDayPlanOverride { date: String },
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GymUpsertPayload {
    pub id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub unit: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub equipment: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bar_range: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dumbbell_range: Option<Value>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub single_dumbbell: Option<Option<bool>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub bar_plates: Option<Option<Value>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub bar_plate_pairs: Option<Option<Value>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub use_plate_increments: Option<Option<bool>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub custom_ranges: Option<Option<Value>>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct RoutineUpsertPayload {
    pub id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub split: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub minutes: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub unit: Option<String>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub source_gym_name: Option<Option<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub default_mode: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lifts: Option<Value>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct WorkoutUpsertPayload {
    pub id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub status: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub gym_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub split: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub minutes: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub plan: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub started_at: Option<String>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub finished_at: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub prepared_set: Option<Option<Value>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub rest_started_at: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub rest_until: Option<Option<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub origin_record_id: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SetUpsertPayload {
    pub id: String,
    pub workout_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub completed_index: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub exercise: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub load: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reps: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub is_warmup: Option<bool>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub reps_in_reserve: Option<Option<i64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub logged_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PreferenceUpsertPayload {
    pub scope: String,
    pub pref_key: String,
    pub value: Value,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ReviewUpsertPayload {
    pub review_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub target_kind: Option<String>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub training_workout_id: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub ecosystem: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub external_workout_id: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub review_namespace: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub opaque_key_hash: Option<Option<String>>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub split: Option<Option<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub custom_muscles: Option<Value>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_nullable_patch"
    )]
    pub effort: Option<Option<i64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub feelings: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub notes: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TriageDecisionPayload {
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub decision: String, // "keep_separate" | "pair" | "undo"
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DayPlanOverrideUpsertPayload {
    pub date: String,
    pub day_plan_kind: String, // "cardio" | "rest"
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MutationOutcomeStatus {
    Applied,
    NoOp,
    PartialConflict,
    Conflicted,
    Deleted,
    AlreadyDeleted,
    RejectedTombstoneNoOp,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MutationOutcome {
    pub mutation_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub status: MutationOutcomeStatus,
    pub entity_revision: Option<i64>,
    pub applied_fields: Vec<String>,
    pub conflict_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrainingSyncPushResponse {
    pub batch_id: String,
    pub vault_revision: i64,
    pub idempotent_replay: bool,
    pub outcomes: Vec<MutationOutcome>,
    pub conflicts: Vec<SyncConflict>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub applied_triage_decisions: Vec<AppliedTriageEffect>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GymRecord {
    pub id: String,
    pub name: String,
    pub unit: String,
    pub equipment: Value,
    pub bar_range: Value,
    pub dumbbell_range: Value,
    pub single_dumbbell: Option<bool>,
    pub bar_plates: Option<Value>,
    pub bar_plate_pairs: Option<Value>,
    pub use_plate_increments: Option<bool>,
    pub custom_ranges: Option<Value>,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RoutineRecord {
    pub id: String,
    pub name: String,
    pub split: String,
    pub minutes: i64,
    pub unit: String,
    pub source_gym_name: Option<String>,
    pub default_mode: String,
    pub lifts: Value,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkoutRecord {
    pub id: String,
    pub status: String,
    pub gym_id: String,
    pub split: String,
    pub minutes: i64,
    pub plan: Value,
    pub started_at: String,
    pub finished_at: Option<String>,
    pub prepared_set: Option<Value>,
    pub rest_started_at: Option<String>,
    pub rest_until: Option<String>,
    pub source_platform: String,
    pub source_device_id: String,
    pub origin_record_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SetRecord {
    pub id: String,
    pub workout_id: String,
    pub completed_index: i64,
    pub exercise: String,
    pub load: f64,
    pub reps: i64,
    pub is_warmup: bool,
    pub reps_in_reserve: Option<i64>,
    pub logged_at: String,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PreferenceRecord {
    pub scope: String,
    pub pref_key: String,
    pub value: Value,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ReviewRecord {
    pub review_id: String,
    pub target_kind: String,
    pub training_workout_id: Option<String>,
    pub ecosystem: Option<String>,
    pub external_workout_id: Option<String>,
    pub review_namespace: Option<String>,
    pub opaque_key_hash: Option<String>,
    pub split: Option<String>,
    pub custom_muscles: Value,
    pub effort: Option<i64>,
    pub feelings: Value,
    pub notes: String,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TriageDecisionRecord {
    pub pair_key: String,
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub decision: String,
    pub vault_revision: i64,
    pub decided_by_device_id: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DayPlanOverrideRecord {
    pub date: String,
    pub kind: String,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TombstoneRecord {
    pub entity_type: String,
    pub entity_id: String,
    pub deleted_revision: i64,
    pub deleted_by_device_id: String,
    pub pre_delete_snapshot: Value,
    pub deleted_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrainingSyncPullResponse {
    pub current_revision: i64,
    pub since_revision: i64,
    pub workouts: Vec<WorkoutRecord>,
    pub sets: Vec<SetRecord>,
    pub routines: Vec<RoutineRecord>,
    pub gyms: Vec<GymRecord>,
    pub preferences: Vec<PreferenceRecord>,
    pub reviews: Vec<ReviewRecord>,
    pub triage_decisions: Vec<TriageDecisionRecord>,
    #[serde(default)]
    pub day_plan_overrides: Vec<DayPlanOverrideRecord>,
    pub tombstones: Vec<TombstoneRecord>,
    pub open_conflicts: Vec<SyncConflict>,
    pub resolved_conflicts: Vec<SyncConflict>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TriageDecisionApplyResult {
    pub applied: bool,
    pub vault_revision: i64,
    pub accepted_decision: String,
    pub conflict: Option<SyncConflict>,
}

pub fn triage_pair_key(ios_workout_id: &str, android_workout_id: &str) -> String {
    format!("{ios_workout_id}::{android_workout_id}")
}

pub fn preference_entity_id(scope: &str, pref_key: &str) -> String {
    format!("{scope}:{pref_key}")
}

fn split_preference_entity_id(entity_id: &str) -> Result<(&str, &str)> {
    entity_id
        .split_once(':')
        .ok_or_else(|| anyhow!("invalid preference entity_id '{entity_id}'"))
}

fn split_triage_pair_key(pair_key: &str) -> Result<(&str, &str)> {
    pair_key
        .split_once("::")
        .ok_or_else(|| anyhow!("invalid triage pair_key '{pair_key}'"))
}

fn validate_triage_decision(decision: &str) -> Result<()> {
    match decision {
        "keep_separate" | "pair" | "undo" => Ok(()),
        other => bail!("unsupported triage decision: {other}"),
    }
}

fn validate_unit(unit: &str) -> Result<()> {
    match unit {
        "lb" | "kg" => Ok(()),
        other => bail!("unsupported unit: {other}"),
    }
}

fn validate_workout_status(status: &str) -> Result<()> {
    match status {
        "active" | "completed" => Ok(()),
        other => bail!("unsupported workout status: {other}"),
    }
}

fn validate_review_target_kind(kind: &str) -> Result<()> {
    match kind {
        "training_workout" | "imported_workout" => Ok(()),
        other => bail!("unsupported review target_kind: {other}"),
    }
}

fn validate_platform(platform: &str) -> Result<&str> {
    match platform {
        "ios" | "android" | "vault" => Ok(platform),
        other => bail!("unsupported source_platform: {other}"),
    }
}

pub fn validate_day_plan_date(date: &str) -> Result<()> {
    let bytes = date.as_bytes();
    if bytes.len() != 10
        || bytes[4] != b'-'
        || bytes[7] != b'-'
        || !bytes[0..4].iter().all(u8::is_ascii_digit)
        || !bytes[5..7].iter().all(u8::is_ascii_digit)
        || !bytes[8..10].iter().all(u8::is_ascii_digit)
    {
        bail!("invalid day_plan_override date '{date}': expected YYYY-MM-DD");
    }
    let year: i32 = date[0..4].parse()?;
    if !(1970..=9999).contains(&year) {
        bail!("day_plan_override date year out of range: '{date}'");
    }
    chrono::NaiveDate::parse_from_str(date, "%Y-%m-%d")
        .map_err(|_| anyhow!("invalid Gregorian calendar date '{date}'"))?;
    Ok(())
}

pub fn validate_day_plan_kind(kind: &str) -> Result<()> {
    match kind {
        "cardio" | "rest" => Ok(()),
        other => bail!("unsupported day_plan_override kind '{other}': expected 'cardio' or 'rest'"),
    }
}

/// Computes the highest revision recorded across all training tables, tombstones,
/// conflict resolutions, and entity revision metadata. Used as defense-in-depth so
/// pre-fix migrated rows can never exceed `current_revision` or collide with newly
/// allocated revisions.
fn max_training_revision_in_conn(conn: &rusqlite::Connection) -> Result<i64> {
    let mut max_rev: i64 = 0;
    for (table, col) in [
        ("training_workouts", "revision"),
        ("training_sets", "revision"),
        ("training_routines", "revision"),
        ("training_gyms", "revision"),
        ("training_preferences", "revision"),
        ("training_reviews", "revision"),
        ("training_day_plan_overrides", "revision"),
        ("triage_decision_log", "vault_revision"),
        ("training_tombstones", "deleted_revision"),
        ("sync_conflicts", "resolved_revision"),
        ("training_entity_revisions", "current_revision"),
    ] {
        let exists: bool = conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1)",
            [table],
            |r| r.get::<_, i64>(0).map(|n| n != 0),
        )?;
        if exists {
            let table_max: i64 = conn.query_row(
                &format!("SELECT COALESCE(MAX({col}), 0) FROM {table}"),
                [],
                |r| r.get(0),
            )?;
            max_rev = max_rev.max(table_max);
        }
    }
    Ok(max_rev)
}

pub(crate) fn effective_vault_revision_conn(conn: &rusqlite::Connection) -> Result<i64> {
    let state_rev: i64 = conn
        .query_row(
            "SELECT current_revision FROM vault_revision_state WHERE id = 1",
            [],
            |r| r.get(0),
        )
        .optional()?
        .unwrap_or(0);
    let max_table_rev = max_training_revision_in_conn(conn)?;
    Ok(state_rev.max(max_table_rev))
}

/// Reads the current serialized vault revision counter, reconciled against the maximum
/// revision present across training tables and tombstones so legacy pre-fix rows can
/// never exceed `current_revision`.
pub fn current_vault_revision(db: &Database) -> Result<i64> {
    effective_vault_revision_conn(db.conn())
}

pub(crate) struct LazyBatchRevision {
    base_rev: i64,
    allocated: Option<i64>,
    edits: BTreeMap<String, i64>,
    now: String,
}

pub type FieldEdits = BTreeMap<String, BTreeMap<String, String>>;

// Use the live send-time sample, not client_sent_at (frozen across retries).
// Correct large clock errors without letting small network delays reorder ties.
fn normalized_time(edit: &str, sample: Option<&str>, received: i64) -> Option<i64> {
    let parse = |s: &str| {
        chrono::DateTime::parse_from_rfc3339(s)
            .ok()
            .map(|d| d.timestamp_millis())
    };
    let skew = sample
        .and_then(parse)
        .map(|time| received - time)
        .unwrap_or(0);
    let correction = if skew.abs() > 120_000 { skew } else { 0 };
    Some((parse(edit)? + correction).min(received + 120_000))
}

impl LazyBatchRevision {
    fn edit(&self, field: &str) -> Option<i64> {
        self.edits
            .get(field)
            .or_else(|| self.edits.get("*"))
            .copied()
    }

    fn compare_edit(
        &self,
        tx: &Transaction<'_>,
        ty: &str,
        id: &str,
        field: &str,
        device: &str,
        mutation: &str,
    ) -> Result<Option<bool>> {
        let Some(time) = self.edit(field) else {
            return Ok(None);
        };
        let prior = tx
            .query_row(
                "SELECT edited_at,device_id,mutation_id FROM training_field_edits
             WHERE entity_type=?1 AND entity_id=?2 AND field_name=?3",
                params![ty, id, field],
                |r| {
                    Ok((
                        r.get::<_, i64>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                    ))
                },
            )
            .optional()?;
        Ok(prior.map(|(old, source, mid)| {
            (time, device, mutation) > (old, source.as_str(), mid.as_str())
        }))
    }

    fn record_edits(
        &self,
        tx: &Transaction<'_>,
        device: &str,
        result: &MutationOutcome,
    ) -> Result<()> {
        let ty = &result.entity_type;
        let id = &result.entity_id;
        if result.status == MutationOutcomeStatus::Deleted {
            tx.execute(
                "DELETE FROM training_field_edits WHERE entity_type=?1 AND entity_id=?2",
                params![ty, id],
            )?;
        }
        let mut fields = result.applied_fields.clone();
        if ty == "preference" && result.status == MutationOutcomeStatus::Deleted {
            fields.push("value".into());
        }
        for field in fields {
            if let Some(time) = self.edit(&field) {
                tx.execute(
                    "INSERT OR REPLACE INTO training_field_edits
                    (entity_type,entity_id,field_name,edited_at,device_id,mutation_id)
                    VALUES (?1,?2,?3,?4,?5,?6)",
                    params![ty, id, field, time, device, result.mutation_id],
                )?;
            } else {
                tx.execute("DELETE FROM training_field_edits WHERE entity_type=?1 AND entity_id=?2 AND field_name=?3",
                    params![ty,id,field])?;
            }
        }
        Ok(())
    }
}

fn republish_winner(
    tx: &Transaction<'_>,
    ty: TrainingEntityType,
    id: &str,
    rev: i64,
) -> Result<()> {
    let sql = match ty {
        TrainingEntityType::Gym => "UPDATE training_gyms SET revision=?1 WHERE id=?2",
        TrainingEntityType::Routine => "UPDATE training_routines SET revision=?1 WHERE id=?2",
        TrainingEntityType::Workout => "UPDATE training_workouts SET revision=?1 WHERE id=?2",
        TrainingEntityType::Set => "UPDATE training_sets SET revision=?1 WHERE id=?2",
        TrainingEntityType::Review => "UPDATE training_reviews SET revision=?1 WHERE review_id=?2",
        TrainingEntityType::DayPlanOverride => {
            "UPDATE training_day_plan_overrides SET revision=?1 WHERE date=?2"
        }
        TrainingEntityType::TriageDecision => {
            "UPDATE triage_decision_log SET vault_revision=?1 WHERE pair_key=?2"
        }
        TrainingEntityType::Preference => {
            let (scope, key) = split_preference_entity_id(id)?;
            return republish_preference(tx, scope, key, rev);
        }
    };
    tx.execute(sql, params![rev, id])?;
    Ok(())
}

fn close_history(
    tx: &Transaction<'_>,
    id: &str,
    incoming: bool,
    winner: &Value,
    rev: i64,
    now: &str,
) -> Result<()> {
    let status = if incoming {
        "resolved_apply_incoming"
    } else {
        "resolved_keep_accepted"
    };
    tx.execute(
        "UPDATE sync_conflicts SET status=?1, resolved_value_json=?2, resolved_revision=?3,
         resolved_by_device_id='vault', resolved_at=?4 WHERE conflict_id=?5 AND status='open'",
        params![status, json_str(winner)?, rev, now, id],
    )?;
    Ok(())
}

impl LazyBatchRevision {
    pub(crate) fn new(tx: &Transaction<'_>, now: String) -> Result<Self> {
        let base_rev = effective_vault_revision_conn(tx)?;
        Ok(Self {
            base_rev,
            allocated: None,
            edits: BTreeMap::new(),
            now,
        })
    }

    pub(crate) fn allocate(&mut self, tx: &Transaction<'_>) -> Result<i64> {
        if let Some(rev) = self.allocated {
            return Ok(rev);
        }
        let next = self.base_rev + 1;
        tx.execute(
            "INSERT INTO vault_revision_state (id, current_revision, updated_at)
             VALUES (1, ?1, ?2)
             ON CONFLICT(id) DO UPDATE SET
               current_revision = excluded.current_revision,
               updated_at = excluded.updated_at",
            params![next, &self.now],
        )?;
        self.allocated = Some(next);
        Ok(next)
    }

    pub(crate) fn current(&self) -> i64 {
        self.allocated.unwrap_or(self.base_rev)
    }
}

#[derive(Debug, Clone)]
struct EntityRevisionMeta {
    current_revision: i64,
    field_revisions: BTreeMap<String, i64>,
    field_devices: BTreeMap<String, String>,
    last_device_id: String,
}

fn load_entity_revision_meta(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
) -> Result<Option<EntityRevisionMeta>> {
    let row: Option<(i64, String, String, String)> = tx
        .query_row(
            "SELECT current_revision, field_revisions_json, field_devices_json, last_device_id
             FROM training_entity_revisions
             WHERE entity_type = ?1 AND entity_id = ?2",
            params![entity_type.as_str(), entity_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()?;
    let Some((current_revision, field_revs_s, field_devs_s, last_device_id)) = row else {
        return Ok(None);
    };
    let field_revisions: BTreeMap<String, i64> =
        serde_json::from_str(&field_revs_s).unwrap_or_default();
    let field_devices: BTreeMap<String, String> =
        serde_json::from_str(&field_devs_s).unwrap_or_default();
    Ok(Some(EntityRevisionMeta {
        current_revision,
        field_revisions,
        field_devices,
        last_device_id,
    }))
}

fn save_entity_revision_meta(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
    meta: &EntityRevisionMeta,
    now: &str,
) -> Result<()> {
    let revs_json = serde_json::to_string(&meta.field_revisions)?;
    let devs_json = serde_json::to_string(&meta.field_devices)?;
    tx.execute(
        "INSERT INTO training_entity_revisions (
            entity_type, entity_id, current_revision, field_revisions_json,
            field_devices_json, last_device_id, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(entity_type, entity_id) DO UPDATE SET
            current_revision = excluded.current_revision,
            field_revisions_json = excluded.field_revisions_json,
            field_devices_json = excluded.field_devices_json,
            last_device_id = excluded.last_device_id,
            updated_at = excluded.updated_at",
        params![
            entity_type.as_str(),
            entity_id,
            meta.current_revision,
            revs_json,
            devs_json,
            meta.last_device_id,
            now
        ],
    )?;
    Ok(())
}

fn load_tombstone(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
) -> Result<Option<TombstoneRecord>> {
    let row: Option<(i64, String, String, String)> = tx
        .query_row(
            "SELECT deleted_revision, deleted_by_device_id, pre_delete_snapshot_json, deleted_at
             FROM training_tombstones
             WHERE entity_type = ?1 AND entity_id = ?2",
            params![entity_type.as_str(), entity_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()?;
    let Some((deleted_revision, deleted_by_device_id, snapshot_s, deleted_at)) = row else {
        return Ok(None);
    };
    let pre_delete_snapshot: Value = serde_json::from_str(&snapshot_s).unwrap_or(json!({}));
    Ok(Some(TombstoneRecord {
        entity_type: entity_type.as_str().to_string(),
        entity_id: entity_id.to_string(),
        deleted_revision,
        deleted_by_device_id,
        pre_delete_snapshot,
        deleted_at,
    }))
}

fn upsert_tombstone(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
    deleted_revision: i64,
    deleted_by_device_id: &str,
    pre_delete_snapshot: &Value,
    deleted_at: &str,
) -> Result<()> {
    let snap_s = serde_json::to_string(pre_delete_snapshot)?;
    tx.execute(
        "INSERT INTO training_tombstones (
            entity_type, entity_id, deleted_revision, deleted_by_device_id,
            pre_delete_snapshot_json, deleted_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
         ON CONFLICT(entity_type, entity_id) DO NOTHING",
        params![
            entity_type.as_str(),
            entity_id,
            deleted_revision,
            deleted_by_device_id,
            snap_s,
            deleted_at
        ],
    )?;
    Ok(())
}

fn json_values_equal(a: &Value, b: &Value) -> bool {
    match (a, b) {
        (Value::Number(na), Value::Number(nb)) => {
            if let (Some(fa), Some(fb)) = (na.as_f64(), nb.as_f64()) {
                (fa - fb).abs() <= 1e-6
            } else {
                na == nb
            }
        }
        (Value::Array(aa), Value::Array(ab)) => {
            aa.len() == ab.len()
                && aa
                    .iter()
                    .zip(ab.iter())
                    .all(|(x, y)| json_values_equal(x, y))
        }
        (Value::Object(oa), Value::Object(ob)) => {
            oa.len() == ob.len()
                && oa
                    .iter()
                    .all(|(k, va)| ob.get(k).is_some_and(|vb| json_values_equal(va, vb)))
        }
        _ => a == b,
    }
}

fn parse_conflict_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<SyncConflict> {
    let kind_s: String = r.get(4)?;
    let accepted_s: String = r.get(7)?;
    let incoming_s: String = r.get(9)?;
    let status_s: String = r.get(12)?;
    let resolved_s: Option<String> = r.get(13)?;

    Ok(SyncConflict {
        conflict_id: r.get(0)?,
        entity_type: r.get(1)?,
        entity_id: r.get(2)?,
        field_name: r.get(3)?,
        conflict_kind: ConflictKind::parse(&kind_s).unwrap_or(ConflictKind::ConcurrentFieldEdit),
        base_revision: r.get(5)?,
        accepted_revision: r.get(6)?,
        accepted_value: serde_json::from_str(&accepted_s).unwrap_or(Value::String(accepted_s)),
        accepted_by_device_id: r.get(8)?,
        accepted_device_name: r.get(18)?,
        incoming_device_name: r.get(19)?,
        incoming_value: serde_json::from_str(&incoming_s).unwrap_or(Value::String(incoming_s)),
        incoming_by_device_id: r.get(10)?,
        incoming_mutation_id: r.get(11)?,
        status: ConflictStatus::parse(&status_s).unwrap_or(ConflictStatus::Open),
        resolved_value: resolved_s
            .map(|s| serde_json::from_str(&s).unwrap_or(Value::String(s))),
        resolved_by_device_id: r.get(14)?,
        resolved_revision: r.get(15)?,
        created_at: r.get(16)?,
        resolved_at: r.get(17)?,
    })
}

const CONFLICT_SELECT_COLS: &str = "conflict_id, entity_type, entity_id, field_name, conflict_kind,
    base_revision, accepted_revision, accepted_value_json, accepted_by_device_id,
    incoming_value_json, incoming_by_device_id, incoming_mutation_id,
    status, resolved_value_json, resolved_by_device_id, resolved_revision,
    created_at, resolved_at,
    (SELECT display_name FROM devices WHERE id=accepted_by_device_id),
    (SELECT display_name FROM devices WHERE id=incoming_by_device_id)";

#[allow(clippy::too_many_arguments)]
fn record_or_load_conflict(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
    field_name: &str,
    conflict_kind: ConflictKind,
    base_revision: i64,
    accepted_revision: i64,
    accepted_value: &Value,
    accepted_by_device_id: &str,
    incoming_value: &Value,
    incoming_by_device_id: &str,
    incoming_mutation_id: &str,
    now: &str,
) -> Result<(SyncConflict, bool)> {
    let existing: Option<SyncConflict> = tx
        .query_row(
            &format!(
                "SELECT {CONFLICT_SELECT_COLS} FROM sync_conflicts
                 WHERE incoming_mutation_id = ?1 AND entity_type = ?2 AND entity_id = ?3 AND field_name = ?4"
            ),
            params![incoming_mutation_id, entity_type.as_str(), entity_id, field_name],
            parse_conflict_row,
        )
        .optional()?;
    if let Some(c) = existing {
        return Ok((c, false));
    }

    let conflict_id = format!("conf_{}", Uuid::new_v4().simple());
    let accepted_json = serde_json::to_string(accepted_value)?;
    let incoming_json = serde_json::to_string(incoming_value)?;

    tx.execute(
        "INSERT INTO sync_conflicts (
            conflict_id, entity_type, entity_id, field_name, conflict_kind,
            base_revision, accepted_revision, accepted_value_json, accepted_by_device_id,
            incoming_value_json, incoming_by_device_id, incoming_mutation_id,
            status, created_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, 'open', ?13)",
        params![
            &conflict_id,
            entity_type.as_str(),
            entity_id,
            field_name,
            conflict_kind.as_str(),
            base_revision,
            accepted_revision,
            &accepted_json,
            accepted_by_device_id,
            &incoming_json,
            incoming_by_device_id,
            incoming_mutation_id,
            now
        ],
    )?;

    let created = SyncConflict {
        conflict_id,
        entity_type: entity_type.as_str().to_string(),
        entity_id: entity_id.to_string(),
        field_name: field_name.to_string(),
        conflict_kind,
        base_revision,
        accepted_revision,
        accepted_value: accepted_value.clone(),
        accepted_by_device_id: accepted_by_device_id.to_string(),
        accepted_device_name: None,
        incoming_device_name: None,
        incoming_value: incoming_value.clone(),
        incoming_by_device_id: incoming_by_device_id.to_string(),
        incoming_mutation_id: incoming_mutation_id.to_string(),
        status: ConflictStatus::Open,
        resolved_value: None,
        resolved_by_device_id: None,
        resolved_revision: None,
        created_at: now.to_string(),
        resolved_at: None,
    };
    Ok((created, true))
}

fn filter_patch_fields(
    raw_patch: Map<String, Value>,
    changed_fields: Option<&[String]>,
) -> Map<String, Value> {
    let Some(allow) = changed_fields else {
        return raw_patch;
    };
    let allow_set: BTreeSet<&str> = allow.iter().map(|s| s.as_str()).collect();
    raw_patch
        .into_iter()
        .filter(|(k, _)| allow_set.contains(k.as_str()))
        .collect()
}

/// Checks whether a patch carries any field that differs from `pre_delete_snapshot`.
fn patch_differs_from_snapshot(patch: &Map<String, Value>, snapshot: &Value) -> bool {
    let Some(snap_obj) = snapshot.as_object() else {
        return !patch.is_empty();
    };
    if snap_obj.is_empty() {
        return !patch.is_empty();
    }
    for (k, v) in patch {
        match snap_obj.get(k) {
            Some(old_v) if json_values_equal(old_v, v) => continue,
            _ => return true,
        }
    }
    false
}

/// Handles a stale upsert targeting a tombstoned entity. Never resurrects the entity.
#[allow(clippy::too_many_arguments)]
fn handle_tombstoned_upsert(
    tx: &Transaction<'_>,
    batch_rev: &mut LazyBatchRevision,
    entity_type: TrainingEntityType,
    entity_id: &str,
    field_name: &str,
    tombstone: &TombstoneRecord,
    patch_for_diff: &Map<String, Value>,
    full_incoming_payload: Value,
    mutation: &TrainingSyncMutation,
    device_id: &str,
    now: &str,
    created_conflicts: &mut Vec<SyncConflict>,
) -> Result<MutationOutcome> {
    if mutation.base_revision >= tombstone.deleted_revision {
        return Ok(MutationOutcome {
            mutation_id: mutation.mutation_id.clone(),
            entity_type: entity_type.as_str().to_string(),
            entity_id: entity_id.to_string(),
            status: MutationOutcomeStatus::RejectedTombstoneNoOp,
            entity_revision: Some(tombstone.deleted_revision),
            applied_fields: Vec::new(),
            conflict_ids: Vec::new(),
        });
    }

    let carries_new_edit =
        mutation.has_user_edit && patch_differs_from_snapshot(patch_for_diff, &tombstone.pre_delete_snapshot);

    if !carries_new_edit {
        return Ok(MutationOutcome {
            mutation_id: mutation.mutation_id.clone(),
            entity_type: entity_type.as_str().to_string(),
            entity_id: entity_id.to_string(),
            status: MutationOutcomeStatus::RejectedTombstoneNoOp,
            entity_revision: Some(tombstone.deleted_revision),
            applied_fields: Vec::new(),
            conflict_ids: Vec::new(),
        });
    }

    let accepted_tombstone_val = json!({
        "deleted": true,
        "entity_type": tombstone.entity_type,
        "entity_id": tombstone.entity_id,
        "deleted_revision": tombstone.deleted_revision,
        "deleted_by_device_id": tombstone.deleted_by_device_id,
        "deleted_at": tombstone.deleted_at,
        "pre_delete_snapshot": tombstone.pre_delete_snapshot,
    });

    let (conflict, is_new) = record_or_load_conflict(
        tx,
        entity_type,
        entity_id,
        field_name,
        ConflictKind::StaleUpdateOnDeletedEntity,
        mutation.base_revision,
        tombstone.deleted_revision,
        &accepted_tombstone_val,
        &tombstone.deleted_by_device_id,
        &full_incoming_payload,
        device_id,
        &mutation.mutation_id,
        now,
    )?;
    if is_new {
        let _ = batch_rev.allocate(tx)?;
    }
    let cid = conflict.conflict_id.clone();
    created_conflicts.push(conflict);
    Ok(MutationOutcome {
        mutation_id: mutation.mutation_id.clone(),
        entity_type: entity_type.as_str().to_string(),
        entity_id: entity_id.to_string(),
        status: MutationOutcomeStatus::Conflicted,
        entity_revision: Some(tombstone.deleted_revision),
        applied_fields: Vec::new(),
        conflict_ids: vec![cid],
    })
}

type FieldMergeOutput = (Map<String, Value>, Vec<String>, Vec<String>, EntityRevisionMeta);
type EntityFieldRow = (Map<String, Value>, i64, String, bool);
type SetFieldRow = (String, Map<String, Value>, i64, String, bool);
type PrefFieldRow = (Map<String, Value>, i64, String);

/// Returns true if the vault already contains any training data or non-zero revision.
/// Used to guarantee untouched fresh-phone defaults (`has_user_edit == false`) never
/// insert phantom starter gyms or default preferences into an already-populated vault.
fn vault_has_existing_training_state(tx: &Transaction<'_>) -> Result<bool> {
    if effective_vault_revision_conn(tx)? > 0 {
        return Ok(true);
    }
    for sql in [
        "SELECT EXISTS(SELECT 1 FROM training_gyms WHERE is_deleted = 0)",
        "SELECT EXISTS(SELECT 1 FROM training_routines WHERE is_deleted = 0)",
        "SELECT EXISTS(SELECT 1 FROM training_workouts WHERE is_deleted = 0)",
        "SELECT EXISTS(SELECT 1 FROM training_preferences)",
        "SELECT EXISTS(SELECT 1 FROM training_day_plan_overrides WHERE is_deleted = 0)",
    ] {
        let exists: bool = tx.query_row(sql, [], |r| r.get::<_, i64>(0).map(|n| n != 0))?;
        if exists {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Core field-by-field merge engine for an existing live entity.
/// Returns `(updated_fields_map, applied_field_names, conflict_ids, updated_meta)`.
#[allow(clippy::too_many_arguments)]
fn merge_entity_fields(
    tx: &Transaction<'_>,
    batch_rev: &mut LazyBatchRevision,
    entity_type: TrainingEntityType,
    entity_id: &str,
    current_fields: &Map<String, Value>,
    fallback_row_revision: i64,
    fallback_device_id: &str,
    incoming_patch: Map<String, Value>,
    mutation: &TrainingSyncMutation,
    device_id: &str,
    now: &str,
    created_conflicts: &mut Vec<SyncConflict>,
) -> Result<FieldMergeOutput> {
    let cur_vault_rev = batch_rev.base_rev;
    let mut meta = load_entity_revision_meta(tx, entity_type, entity_id)?.unwrap_or_else(|| {
        let seeded_rev = fallback_row_revision.min(cur_vault_rev);
        let mut field_revisions = BTreeMap::new();
        let mut field_devices = BTreeMap::new();
        for k in current_fields.keys() {
            field_revisions.insert(k.clone(), seeded_rev);
            field_devices.insert(k.clone(), fallback_device_id.to_string());
        }
        EntityRevisionMeta {
            current_revision: seeded_rev,
            field_revisions,
            field_devices,
            last_device_id: fallback_device_id.to_string(),
        }
    });

    // Untouched defaults (`has_user_edit == false`) MUST NEVER overwrite existing vault state
    // or create spurious sync conflicts on an existing live entity.
    if !mutation.has_user_edit {
        return Ok((current_fields.clone(), Vec::new(), Vec::new(), meta));
    }

    let mut merged = current_fields.clone();
    let mut applied_fields = Vec::new();
    let mut conflict_ids = Vec::new();

    for (field, incoming_val) in incoming_patch {
        let current_val = current_fields.get(&field).cloned().unwrap_or(Value::Null);
        if json_values_equal(&current_val, &incoming_val) {
            // The same value may have been entered again after another offline
            // edit. Advance its clock without creating a conflict.
            if batch_rev.edit(&field).is_some() && batch_rev.compare_edit(
                tx, entity_type.as_str(), entity_id, &field, device_id, &mutation.mutation_id,
            )?.unwrap_or(true) {
                applied_fields.push(field);
            }
            continue;
        }
        let field_rev = meta.field_revisions.get(&field).copied().unwrap_or(0);
        let field_dev = meta
            .field_devices
            .get(&field)
            .cloned()
            .unwrap_or_else(|| meta.last_device_id.clone());

        if mutation.base_revision < field_rev {
            let (conflict, is_new) = record_or_load_conflict(
                tx,
                entity_type,
                entity_id,
                &field,
                ConflictKind::ConcurrentFieldEdit,
                mutation.base_revision,
                field_rev,
                &current_val,
                &field_dev,
                &incoming_val,
                device_id,
                &mutation.mutation_id,
                now,
            )?;
            if !is_new {
                continue;
            }
            let rev = batch_rev.allocate(tx)?;
            let comparison = batch_rev.compare_edit(
                tx, entity_type.as_str(), entity_id, &field, device_id, &mutation.mutation_id,
            )?;
            // Queued edits from before v11 can arrive after migration. Without
            // both clocks, preserve the accepted field and archive both values.
            // An ambiguous recording match still needs a human decision.
            if let Some(wins) = comparison.or_else(|| {
                (entity_type != TrainingEntityType::TriageDecision).then_some(false)
            }) {
                close_history(tx, &conflict.conflict_id, wins,
                    if wins { &incoming_val } else { &current_val }, rev, now)?;
                if wins {
                    merged.insert(field.clone(), incoming_val);
                    applied_fields.push(field);
                } else {
                    // The losing phone may already have pulled past this row
                    // while an offline edit was pending. Send the winner again
                    // without changing its author or its last edit time.
                    republish_winner(tx, entity_type, entity_id, rev)?;
                    meta.current_revision = rev;
                    conflict_ids.push(conflict.conflict_id);
                }
            } else {
                conflict_ids.push(conflict.conflict_id.clone());
                created_conflicts.push(conflict);
            }
        } else {
            merged.insert(field.clone(), incoming_val);
            applied_fields.push(field);
        }
    }

    if !applied_fields.is_empty() {
        let rev = batch_rev.allocate(tx)?;
        meta.current_revision = rev;
        meta.last_device_id = device_id.to_string();
        for f in &applied_fields {
            meta.field_revisions.insert(f.clone(), rev);
            meta.field_devices.insert(f.clone(), device_id.to_string());
        }
        save_entity_revision_meta(tx, entity_type, entity_id, &meta, now)?;
    }

    Ok((merged, applied_fields, conflict_ids, meta))
}

fn outcome_from_merge(
    mutation_id: &str,
    entity_type: TrainingEntityType,
    entity_id: &str,
    entity_revision: i64,
    applied_fields: Vec<String>,
    conflict_ids: Vec<String>,
) -> MutationOutcome {
    let status = match (applied_fields.is_empty(), conflict_ids.is_empty()) {
        (true, true) => MutationOutcomeStatus::NoOp,
        (false, true) => MutationOutcomeStatus::Applied,
        (false, false) => MutationOutcomeStatus::PartialConflict,
        (true, false) => MutationOutcomeStatus::Conflicted,
    };
    MutationOutcome {
        mutation_id: mutation_id.to_string(),
        entity_type: entity_type.as_str().to_string(),
        entity_id: entity_id.to_string(),
        status,
        entity_revision: Some(entity_revision),
        applied_fields,
        conflict_ids,
    }
}

fn make_initial_meta(fields: &Map<String, Value>, rev: i64, device_id: &str) -> EntityRevisionMeta {
    let mut field_revisions = BTreeMap::new();
    let mut field_devices = BTreeMap::new();
    for k in fields.keys() {
        field_revisions.insert(k.clone(), rev);
        field_devices.insert(k.clone(), device_id.to_string());
    }
    EntityRevisionMeta {
        current_revision: rev,
        field_revisions,
        field_devices,
        last_device_id: device_id.to_string(),
    }
}

// ============================================================================
// Entity Load / Snapshot / Persist helpers
// ============================================================================

fn json_str(v: &Value) -> Result<String> {
    Ok(serde_json::to_string(v)?)
}

fn parse_json_str(s: &str, fallback: Value) -> Value {
    serde_json::from_str(s).unwrap_or(fallback)
}

fn opt_bool_from_int(v: Option<i64>) -> Value {
    match v {
        Some(n) => Value::Bool(n != 0),
        None => Value::Null,
    }
}

fn int_from_opt_bool_val(v: &Value) -> Result<Option<i64>> {
    match v {
        Value::Null => Ok(None),
        Value::Bool(b) => Ok(Some(if *b { 1 } else { 0 })),
        other => bail!("expected boolean or null, got {other}"),
    }
}

fn opt_str_val(v: &Value) -> Result<Option<String>> {
    match v {
        Value::Null => Ok(None),
        Value::String(s) => Ok(Some(s.clone())),
        other => bail!("expected string or null, got {other}"),
    }
}

fn req_str_val(v: &Value, field: &str) -> Result<String> {
    v.as_str()
        .map(ToString::to_string)
        .ok_or_else(|| anyhow!("field '{field}' must be a string"))
}

fn req_i64_val(v: &Value, field: &str) -> Result<i64> {
    v.as_i64()
        .ok_or_else(|| anyhow!("field '{field}' must be an integer"))
}

fn opt_i64_val(v: &Value, field: &str) -> Result<Option<i64>> {
    match v {
        Value::Null => Ok(None),
        Value::Number(n) => n
            .as_i64()
            .map(Some)
            .ok_or_else(|| anyhow!("field '{field}' must be an integer or null")),
        _ => bail!("field '{field}' must be an integer or null"),
    }
}

fn req_f64_val(v: &Value, field: &str) -> Result<f64> {
    v.as_f64()
        .filter(|x| x.is_finite())
        .ok_or_else(|| anyhow!("field '{field}' must be a finite number"))
}

fn req_bool_val(v: &Value, field: &str) -> Result<bool> {
    v.as_bool()
        .ok_or_else(|| anyhow!("field '{field}' must be a boolean"))
}

fn opt_json_str(v: &Value) -> Result<Option<String>> {
    if v.is_null() {
        Ok(None)
    } else {
        Ok(Some(serde_json::to_string(v)?))
    }
}

// --- Gym ---

fn load_gym_fields(tx: &Transaction<'_>, id: &str) -> Result<Option<EntityFieldRow>> {
    let row = tx
        .query_row(
            "SELECT name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                    single_dumbbell, bar_plates_json, bar_plate_pairs_json,
                    use_plate_increments, custom_ranges_json,
                    revision, source_device_id, is_deleted
             FROM training_gyms WHERE id = ?1",
            [id],
            |r| {
                let mut m = Map::new();
                m.insert("name".into(), Value::String(r.get(0)?));
                m.insert("unit".into(), Value::String(r.get(1)?));
                m.insert("equipment".into(), parse_json_str(&r.get::<_, String>(2)?, json!([])));
                m.insert("bar_range".into(), parse_json_str(&r.get::<_, String>(3)?, json!({})));
                m.insert(
                    "dumbbell_range".into(),
                    parse_json_str(&r.get::<_, String>(4)?, json!({})),
                );
                m.insert("single_dumbbell".into(), opt_bool_from_int(r.get(5)?));
                m.insert(
                    "bar_plates".into(),
                    r.get::<_, Option<String>>(6)?
                        .map(|s| parse_json_str(&s, Value::Null))
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "bar_plate_pairs".into(),
                    r.get::<_, Option<String>>(7)?
                        .map(|s| parse_json_str(&s, Value::Null))
                        .unwrap_or(Value::Null),
                );
                m.insert("use_plate_increments".into(), opt_bool_from_int(r.get(8)?));
                m.insert(
                    "custom_ranges".into(),
                    r.get::<_, Option<String>>(9)?
                        .map(|s| parse_json_str(&s, Value::Null))
                        .unwrap_or(Value::Null),
                );
                Ok((m, r.get::<_, i64>(10)?, r.get::<_, String>(11)?, r.get::<_, i64>(12)? != 0))
            },
        )
        .optional()?;
    Ok(row)
}

fn gym_payload_to_patch(p: &GymUpsertPayload) -> Map<String, Value> {
    let mut m = Map::new();
    if let Some(ref v) = p.name {
        m.insert("name".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.unit {
        m.insert("unit".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.equipment {
        m.insert("equipment".into(), v.clone());
    }
    if let Some(ref v) = p.bar_range {
        m.insert("bar_range".into(), v.clone());
    }
    if let Some(ref v) = p.dumbbell_range {
        m.insert("dumbbell_range".into(), v.clone());
    }
    if let Some(v) = p.single_dumbbell {
        m.insert("single_dumbbell".into(), v.map(Value::Bool).unwrap_or(Value::Null));
    }
    if let Some(ref v) = p.bar_plates {
        m.insert("bar_plates".into(), v.clone().unwrap_or(Value::Null));
    }
    if let Some(ref v) = p.bar_plate_pairs {
        m.insert("bar_plate_pairs".into(), v.clone().unwrap_or(Value::Null));
    }
    if let Some(v) = p.use_plate_increments {
        m.insert(
            "use_plate_increments".into(),
            v.map(Value::Bool).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.custom_ranges {
        m.insert("custom_ranges".into(), v.clone().unwrap_or(Value::Null));
    }
    m
}

fn persist_gym_fields(
    tx: &Transaction<'_>,
    id: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let name = req_str_val(fields.get("name").unwrap_or(&Value::Null), "name")?;
    let unit = req_str_val(fields.get("unit").unwrap_or(&Value::Null), "unit")?;
    validate_unit(&unit)?;
    let equipment = json_str(fields.get("equipment").unwrap_or(&json!([])))?;
    let bar_range = json_str(fields.get("bar_range").unwrap_or(&json!({})))?;
    let dumbbell_range = json_str(fields.get("dumbbell_range").unwrap_or(&json!({})))?;
    let single_dumbbell = int_from_opt_bool_val(fields.get("single_dumbbell").unwrap_or(&Value::Null))?;
    let bar_plates = opt_json_str(fields.get("bar_plates").unwrap_or(&Value::Null))?;
    let bar_plate_pairs = opt_json_str(fields.get("bar_plate_pairs").unwrap_or(&Value::Null))?;
    let use_plate_increments =
        int_from_opt_bool_val(fields.get("use_plate_increments").unwrap_or(&Value::Null))?;
    let custom_ranges = opt_json_str(fields.get("custom_ranges").unwrap_or(&Value::Null))?;

    tx.execute(
        "INSERT INTO training_gyms (
            id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
            single_dumbbell, bar_plates_json, bar_plate_pairs_json,
            use_plate_increments, custom_ranges_json,
            source_platform, source_device_id, revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, 0, ?15)
         ON CONFLICT(id) DO UPDATE SET
            name = excluded.name,
            unit = excluded.unit,
            equipment_json = excluded.equipment_json,
            bar_range_json = excluded.bar_range_json,
            dumbbell_range_json = excluded.dumbbell_range_json,
            single_dumbbell = excluded.single_dumbbell,
            bar_plates_json = excluded.bar_plates_json,
            bar_plate_pairs_json = excluded.bar_plate_pairs_json,
            use_plate_increments = excluded.use_plate_increments,
            custom_ranges_json = excluded.custom_ranges_json,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![
            id,
            name,
            unit,
            equipment,
            bar_range,
            dumbbell_range,
            single_dumbbell,
            bar_plates,
            bar_plate_pairs,
            use_plate_increments,
            custom_ranges,
            platform,
            device_id,
            rev,
            now
        ],
    )?;
    Ok(())
}

// --- Routine ---

fn load_routine_fields(tx: &Transaction<'_>, id: &str) -> Result<Option<EntityFieldRow>> {
    let row = tx
        .query_row(
            "SELECT name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
                    revision, source_device_id, is_deleted
             FROM training_routines WHERE id = ?1",
            [id],
            |r| {
                let mut m = Map::new();
                m.insert("name".into(), Value::String(r.get(0)?));
                m.insert("split".into(), Value::String(r.get(1)?));
                m.insert("minutes".into(), json!(r.get::<_, i64>(2)?));
                m.insert("unit".into(), Value::String(r.get(3)?));
                m.insert(
                    "source_gym_name".into(),
                    r.get::<_, Option<String>>(4)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert("default_mode".into(), Value::String(r.get(5)?));
                m.insert("lifts".into(), parse_json_str(&r.get::<_, String>(6)?, json!([])));
                Ok((m, r.get::<_, i64>(7)?, r.get::<_, String>(8)?, r.get::<_, i64>(9)? != 0))
            },
        )
        .optional()?;
    Ok(row)
}

fn routine_payload_to_patch(p: &RoutineUpsertPayload) -> Map<String, Value> {
    let mut m = Map::new();
    if let Some(ref v) = p.name {
        m.insert("name".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.split {
        m.insert("split".into(), Value::String(v.clone()));
    }
    if let Some(v) = p.minutes {
        m.insert("minutes".into(), json!(v));
    }
    if let Some(ref v) = p.unit {
        m.insert("unit".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.source_gym_name {
        m.insert(
            "source_gym_name".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.default_mode {
        m.insert("default_mode".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.lifts {
        m.insert("lifts".into(), v.clone());
    }
    m
}

fn persist_routine_fields(
    tx: &Transaction<'_>,
    id: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let name = req_str_val(fields.get("name").unwrap_or(&Value::Null), "name")?;
    let split = req_str_val(fields.get("split").unwrap_or(&Value::Null), "split")?;
    let minutes = req_i64_val(fields.get("minutes").unwrap_or(&Value::Null), "minutes")?;
    let unit = req_str_val(fields.get("unit").unwrap_or(&Value::Null), "unit")?;
    validate_unit(&unit)?;
    let source_gym_name = opt_str_val(fields.get("source_gym_name").unwrap_or(&Value::Null))?;
    let default_mode = fields
        .get("default_mode")
        .and_then(|v| v.as_str())
        .unwrap_or("adapt")
        .to_string();
    let lifts = json_str(fields.get("lifts").unwrap_or(&json!([])))?;

    tx.execute(
        "INSERT INTO training_routines (
            id, name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
            source_platform, source_device_id, revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12)
         ON CONFLICT(id) DO UPDATE SET
            name = excluded.name,
            split = excluded.split,
            minutes = excluded.minutes,
            unit = excluded.unit,
            source_gym_name = excluded.source_gym_name,
            default_mode = excluded.default_mode,
            lifts_json = excluded.lifts_json,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![
            id,
            name,
            split,
            minutes,
            unit,
            source_gym_name,
            default_mode,
            lifts,
            platform,
            device_id,
            rev,
            now
        ],
    )?;
    Ok(())
}

// --- Workout ---

fn load_workout_fields(tx: &Transaction<'_>, id: &str) -> Result<Option<EntityFieldRow>> {
    let row = tx
        .query_row(
            "SELECT status, gym_id, split, minutes, plan_json, started_at, finished_at,
                    prepared_set_json, rest_started_at, rest_until, origin_record_id,
                    revision, source_device_id, is_deleted
             FROM training_workouts WHERE id = ?1",
            [id],
            |r| {
                let mut m = Map::new();
                m.insert("status".into(), Value::String(r.get(0)?));
                m.insert("gym_id".into(), Value::String(r.get(1)?));
                m.insert("split".into(), Value::String(r.get(2)?));
                m.insert("minutes".into(), json!(r.get::<_, i64>(3)?));
                m.insert("plan".into(), parse_json_str(&r.get::<_, String>(4)?, json!({})));
                m.insert("started_at".into(), Value::String(r.get(5)?));
                m.insert(
                    "finished_at".into(),
                    r.get::<_, Option<String>>(6)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "prepared_set".into(),
                    r.get::<_, Option<String>>(7)?
                        .map(|s| parse_json_str(&s, Value::Null))
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "rest_started_at".into(),
                    r.get::<_, Option<String>>(8)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "rest_until".into(),
                    r.get::<_, Option<String>>(9)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert("origin_record_id".into(), Value::String(r.get(10)?));
                Ok((
                    m,
                    r.get::<_, i64>(11)?,
                    r.get::<_, String>(12)?,
                    r.get::<_, i64>(13)? != 0,
                ))
            },
        )
        .optional()?;
    Ok(row)
}

fn workout_payload_to_patch(p: &WorkoutUpsertPayload) -> Map<String, Value> {
    let mut m = Map::new();
    if let Some(ref v) = p.status {
        m.insert("status".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.gym_id {
        m.insert("gym_id".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.split {
        m.insert("split".into(), Value::String(v.clone()));
    }
    if let Some(v) = p.minutes {
        m.insert("minutes".into(), json!(v));
    }
    if let Some(ref v) = p.plan {
        m.insert("plan".into(), v.clone());
    }
    if let Some(ref v) = p.started_at {
        m.insert("started_at".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.finished_at {
        m.insert(
            "finished_at".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.prepared_set {
        m.insert("prepared_set".into(), v.clone().unwrap_or(Value::Null));
    }
    if let Some(ref v) = p.rest_started_at {
        m.insert(
            "rest_started_at".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.rest_until {
        m.insert(
            "rest_until".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.origin_record_id {
        m.insert("origin_record_id".into(), Value::String(v.clone()));
    }
    m
}

fn persist_workout_fields(
    tx: &Transaction<'_>,
    id: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let status = req_str_val(fields.get("status").unwrap_or(&Value::Null), "status")?;
    validate_workout_status(&status)?;
    let gym_id = req_str_val(fields.get("gym_id").unwrap_or(&Value::Null), "gym_id")?;
    let split = req_str_val(fields.get("split").unwrap_or(&Value::Null), "split")?;
    let minutes = req_i64_val(fields.get("minutes").unwrap_or(&Value::Null), "minutes")?;
    let plan = json_str(fields.get("plan").unwrap_or(&json!({})))?;
    let started_at = req_str_val(fields.get("started_at").unwrap_or(&Value::Null), "started_at")?;
    let finished_at = opt_str_val(fields.get("finished_at").unwrap_or(&Value::Null))?;
    let prepared_set = opt_json_str(fields.get("prepared_set").unwrap_or(&Value::Null))?;
    let rest_started_at = opt_str_val(fields.get("rest_started_at").unwrap_or(&Value::Null))?;
    let rest_until = opt_str_val(fields.get("rest_until").unwrap_or(&Value::Null))?;
    let origin_record_id = fields
        .get("origin_record_id")
        .and_then(|v| v.as_str())
        .unwrap_or(id)
        .to_string();

    tx.execute(
        "INSERT INTO training_workouts (
            id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
            prepared_set_json, rest_started_at, rest_until,
            source_platform, source_device_id, origin_record_id,
            revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, ?16)
         ON CONFLICT(id) DO UPDATE SET
            status = excluded.status,
            gym_id = excluded.gym_id,
            split = excluded.split,
            minutes = excluded.minutes,
            plan_json = excluded.plan_json,
            started_at = excluded.started_at,
            finished_at = excluded.finished_at,
            prepared_set_json = excluded.prepared_set_json,
            rest_started_at = excluded.rest_started_at,
            rest_until = excluded.rest_until,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            origin_record_id = excluded.origin_record_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![
            id,
            status,
            gym_id,
            split,
            minutes,
            plan,
            started_at,
            finished_at,
            prepared_set,
            rest_started_at,
            rest_until,
            platform,
            device_id,
            origin_record_id,
            rev,
            now
        ],
    )?;
    Ok(())
}

// --- Set ---

fn load_set_fields(tx: &Transaction<'_>, id: &str) -> Result<Option<SetFieldRow>> {
    let row = tx
        .query_row(
            "SELECT workout_id, completed_index, exercise, load, reps, is_warmup,
                    reps_in_reserve, logged_at, revision, source_device_id, is_deleted
             FROM training_sets WHERE id = ?1",
            [id],
            |r| {
                let workout_id: String = r.get(0)?;
                let mut m = Map::new();
                m.insert("completed_index".into(), json!(r.get::<_, i64>(1)?));
                m.insert("exercise".into(), Value::String(r.get(2)?));
                m.insert("load".into(), json!(r.get::<_, f64>(3)?));
                m.insert("reps".into(), json!(r.get::<_, i64>(4)?));
                m.insert("is_warmup".into(), Value::Bool(r.get::<_, i64>(5)? != 0));
                m.insert(
                    "reps_in_reserve".into(),
                    r.get::<_, Option<i64>>(6)?
                        .map(|n| json!(n))
                        .unwrap_or(Value::Null),
                );
                m.insert("logged_at".into(), Value::String(r.get(7)?));
                Ok((
                    workout_id,
                    m,
                    r.get::<_, i64>(8)?,
                    r.get::<_, String>(9)?,
                    r.get::<_, i64>(10)? != 0,
                ))
            },
        )
        .optional()?;
    Ok(row)
}

fn set_payload_to_patch(p: &SetUpsertPayload) -> Map<String, Value> {
    let mut m = Map::new();
    if let Some(v) = p.completed_index {
        m.insert("completed_index".into(), json!(v));
    }
    if let Some(ref v) = p.exercise {
        m.insert("exercise".into(), Value::String(v.clone()));
    }
    if let Some(v) = p.load {
        m.insert("load".into(), json!(v));
    }
    if let Some(v) = p.reps {
        m.insert("reps".into(), json!(v));
    }
    if let Some(v) = p.is_warmup {
        m.insert("is_warmup".into(), Value::Bool(v));
    }
    if let Some(v) = p.reps_in_reserve {
        m.insert(
            "reps_in_reserve".into(),
            v.map(|n| json!(n)).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.logged_at {
        m.insert("logged_at".into(), Value::String(v.clone()));
    }
    m
}

#[allow(clippy::too_many_arguments)]
fn persist_set_fields(
    tx: &Transaction<'_>,
    id: &str,
    workout_id: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let completed_index = req_i64_val(
        fields.get("completed_index").unwrap_or(&Value::Null),
        "completed_index",
    )?;
    let exercise = req_str_val(fields.get("exercise").unwrap_or(&Value::Null), "exercise")?;
    let load = req_f64_val(fields.get("load").unwrap_or(&Value::Null), "load")?;
    let reps = req_i64_val(fields.get("reps").unwrap_or(&Value::Null), "reps")?;
    let is_warmup = fields
        .get("is_warmup")
        .map(|v| req_bool_val(v, "is_warmup"))
        .transpose()?
        .unwrap_or(false);
    let reps_in_reserve = opt_i64_val(
        fields.get("reps_in_reserve").unwrap_or(&Value::Null),
        "reps_in_reserve",
    )?;
    let logged_at = req_str_val(fields.get("logged_at").unwrap_or(&Value::Null), "logged_at")?;

    tx.execute(
        "INSERT INTO training_sets (
            id, workout_id, completed_index, exercise, load, reps, is_warmup,
            reps_in_reserve, logged_at, source_platform, source_device_id,
            revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, 0, ?13)
         ON CONFLICT(id) DO UPDATE SET
            workout_id = excluded.workout_id,
            completed_index = excluded.completed_index,
            exercise = excluded.exercise,
            load = excluded.load,
            reps = excluded.reps,
            is_warmup = excluded.is_warmup,
            reps_in_reserve = excluded.reps_in_reserve,
            logged_at = excluded.logged_at,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![
            id,
            workout_id,
            completed_index,
            exercise,
            load,
            reps,
            if is_warmup { 1i64 } else { 0i64 },
            reps_in_reserve,
            logged_at,
            platform,
            device_id,
            rev,
            now
        ],
    )?;
    Ok(())
}

// --- Preference ---

fn load_preference_fields(
    tx: &Transaction<'_>,
    scope: &str,
    pref_key: &str,
) -> Result<Option<PrefFieldRow>> {
    let row = tx
        .query_row(
            "SELECT value_json, revision, source_device_id
             FROM training_preferences WHERE scope = ?1 AND pref_key = ?2",
            params![scope, pref_key],
            |r| {
                let mut m = Map::new();
                m.insert("value".into(), parse_json_str(&r.get::<_, String>(0)?, Value::Null));
                Ok((m, r.get::<_, i64>(1)?, r.get::<_, String>(2)?))
            },
        )
        .optional()?;
    Ok(row)
}

#[allow(clippy::too_many_arguments)]
fn persist_preference_fields(
    tx: &Transaction<'_>,
    scope: &str,
    pref_key: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let value_json = json_str(fields.get("value").unwrap_or(&Value::Null))?;
    tx.execute(
        "INSERT INTO training_preferences (
            scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(scope, pref_key) DO UPDATE SET
            value_json = excluded.value_json,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            updated_at = excluded.updated_at",
        params![scope, pref_key, value_json, platform, device_id, rev, now],
    )?;
    Ok(())
}

// Preference edit times belong to the queued mutation, never to the replaying batch.
// Older phones and pre-upgrade conflicts have no clock. Preserve the current winner
// for concurrent edits in that case. Only an observed edit can replace it.
#[allow(clippy::too_many_arguments)]
fn apply_preference(
    tx: &Transaction<'_>,
    batch: &mut LazyBatchRevision,
    device: &str,
    platform: &str,
    mutation: &TrainingSyncMutation,
    scope: &str,
    key: &str,
    value: Option<&Value>,
) -> Result<MutationOutcome> {
    let ty = TrainingEntityType::Preference;
    let id = preference_entity_id(scope, key);
    let now = batch.now.clone();
    let live = load_preference_fields(tx, scope, key)?;
    let tomb = load_tombstone(tx, ty, &id)?;
    let (current, rev, owner) = if let Some(ref deleted) = tomb {
        (
            Value::Null,
            deleted.deleted_revision,
            deleted.deleted_by_device_id.as_str(),
        )
    } else if let Some((fields, revision, source)) = &live {
        (fields["value"].clone(), *revision, source.as_str())
    } else {
        (Value::Null, 0, "")
    };
    let mut result = MutationOutcome {
        mutation_id: mutation.mutation_id.clone(),
        entity_type: ty.as_str().into(),
        entity_id: id.clone(),
        status: MutationOutcomeStatus::NoOp,
        entity_revision: Some(rev),
        applied_fields: vec![],
        conflict_ids: vec![],
    };
    if tomb.is_some() && value.is_some() {
        result.status = MutationOutcomeStatus::RejectedTombstoneNoOp;
    }
    if !mutation.has_user_edit
        && (rev > 0 || vault_has_existing_training_state(tx)? || value.is_none())
    {
        return Ok(result);
    }
    if value.is_some()
        && mutation
            .changed_fields
            .as_ref()
            .is_some_and(|f| !f.iter().any(|s| s == "value"))
    {
        return Ok(result);
    }
    if id == "setting:selectedGymID" && value.is_some() {
        let gym = value.and_then(Value::as_str).unwrap_or_default();
        let valid: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM training_gyms WHERE id=?1 COLLATE NOCASE AND is_deleted=0)",
            [gym], |r| r.get(0),
        )?;
        if !valid {
            // Never replace a live selection with a dangling reference.
            return Ok(result);
        }
    }
    let incoming = value.unwrap_or(&Value::Null);
    let concurrent = mutation.base_revision < rev;
    if concurrent
        && value.is_some()
        && batch.edit("value").is_none()
        && tomb
            .as_ref()
            .is_some_and(|t| t.pre_delete_snapshot.get("value") == Some(incoming))
    {
        return Ok(result);
    }
    let same = value.is_some() == live.is_some() && json_values_equal(&current, incoming);
    let clock = batch.edit("value");
    let wins = !concurrent
        || batch
            .compare_edit(
                tx,
                "preference",
                &id,
                "value",
                device,
                &mutation.mutation_id,
            )?
            .unwrap_or(false);
    if same && (clock.is_none() || !wins) && rev > 0 {
        if tomb.is_some() && value.is_none() {
            result.status = MutationOutcomeStatus::AlreadyDeleted;
        }
        return Ok(result);
    }
    let next = batch.allocate(tx)?;
    if concurrent && !same {
        let kind = if tomb.is_some() {
            ConflictKind::StaleUpdateOnDeletedEntity
        } else {
            ConflictKind::ConcurrentFieldEdit
        };
        let (history, fresh) = record_or_load_conflict(
            tx,
            ty,
            &id,
            "value",
            kind,
            mutation.base_revision,
            rev,
            &current,
            owner,
            incoming,
            device,
            &mutation.mutation_id,
            &now,
        )?;
        if !fresh {
            return Ok(result);
        }
        close_history(
            tx,
            &history.conflict_id,
            wins,
            if wins { incoming } else { &current },
            next,
            &now,
        )?;
        if !wins {
            // Do not rebase a second queued edit on a winner the phone hasn't seen.
            result.status = MutationOutcomeStatus::Conflicted;
            result.conflict_ids.push(history.conflict_id);
        }
    }
    if !wins {
        // The losing phone may already have advanced past the winner's revision.
        republish_preference(tx, scope, key, next)?;
        result.entity_revision = Some(next);
        return Ok(result);
    }

    let mut fields = Map::new();
    if let Some(v) = value {
        fields.insert("value".into(), v.clone());
        tx.execute(
            "DELETE FROM training_tombstones WHERE entity_type='preference' AND entity_id=?1",
            [&id],
        )?;
        persist_preference_fields(tx, scope, key, &fields, platform, device, next, &now)?;
        result.status = MutationOutcomeStatus::Applied;
        result.applied_fields.push("value".to_string());
    } else {
        tx.execute(
            "DELETE FROM training_preferences WHERE scope=?1 AND pref_key=?2",
            params![scope, key],
        )?;
        let snapshot = live
            .map(|(fields, _, _)| Value::Object(fields))
            .unwrap_or_else(|| json!({}));
        upsert_tombstone(tx, ty, &id, next, device, &snapshot, &now)?;
        result.status = MutationOutcomeStatus::Deleted;
    }
    save_entity_revision_meta(tx, ty, &id, &make_initial_meta(&fields, next, device), &now)?;
    result.entity_revision = Some(next);
    Ok(result)
}

fn republish_preference(tx: &Transaction<'_>, scope: &str, key: &str, rev: i64) -> Result<()> {
    tx.execute(
        "UPDATE training_preferences SET revision=?1 WHERE scope=?2 AND pref_key=?3",
        params![rev, scope, key],
    )?;
    tx.execute("UPDATE training_tombstones SET deleted_revision=?1 WHERE entity_type='preference' AND entity_id=?2",
        params![rev, preference_entity_id(scope, key)])?;
    Ok(())
}

// Schema v10 stored the conflict creation time, not either edit time. Never
// infer edit order from arrival order. Republish the live row (or tombstone)
// for phones whose cursor already passed it, retaining both original proposals.
pub(crate) fn migrate_legacy_fields(tx: &Transaction<'_>, now: String) -> Result<()> {
    let mut batch = LazyBatchRevision::new(tx, now)?;
    let mut stmt = tx.prepare(
        "SELECT DISTINCT entity_type, entity_id FROM sync_conflicts
         WHERE status='open' AND entity_type NOT IN ('triage_decision','preference')",
    )?;
    let rows = stmt
        .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    for (kind, id) in rows {
        let Some(ty) = TrainingEntityType::parse(&kind) else { continue };
        let rev = batch.allocate(tx)?;
        republish_winner(tx, ty, &id, rev)?;
        tx.execute(
            "UPDATE training_tombstones SET deleted_revision=?1 WHERE entity_type=?2 AND entity_id=?3",
            params![rev, kind, id],
        )?;
        tx.execute(
            "UPDATE sync_conflicts SET status='resolved_keep_accepted',
             resolved_value_json=accepted_value_json, resolved_revision=?1,
             resolved_by_device_id='vault', resolved_at=?2
             WHERE entity_type=?3 AND entity_id=?4 AND status='open'",
            params![rev, batch.now, kind, id],
        )?;
    }
    cleanup_preferences(tx, &mut batch)
}

// Run inside the push transaction and before incremental pulls (including pull-only
// launches). The open status is the migration marker, so this is safe to repeat.
fn cleanup_preferences(tx: &Transaction<'_>, batch: &mut LazyBatchRevision) -> Result<()> {
    let mut stmt = tx.prepare(
        "SELECT DISTINCT entity_id FROM sync_conflicts
        WHERE status='open' AND entity_type='preference'",
    )?;
    let keys = stmt
        .query_map([], |r| r.get::<_, String>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    for id in keys {
        let (scope, key) = split_preference_entity_id(&id)?;
        let rev = batch.allocate(tx)?;
        tx.execute(
            "UPDATE sync_conflicts SET status='resolved_keep_accepted',
            resolved_value_json=accepted_value_json, resolved_revision=?1,
            resolved_by_device_id='vault', resolved_at=?2
            WHERE entity_type='preference' AND entity_id=?3 AND status='open'",
            params![rev, batch.now, id],
        )?;
        republish_preference(tx, scope, key, rev)?;
    }
    if let Some((fields, _, _)) = load_preference_fields(tx, "setting", "selectedGymID")? {
        let selected = fields["value"].as_str().unwrap_or_default();
        let valid: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM training_gyms WHERE id=?1 COLLATE NOCASE AND is_deleted=0)",
            [selected], |r| r.get(0),
        )?;
        if !valid {
            let rev = batch.allocate(tx)?;
            tx.execute("DELETE FROM training_preferences WHERE scope='setting' AND pref_key='selectedGymID'", [])?;
            upsert_tombstone(
                tx,
                TrainingEntityType::Preference,
                "setting:selectedGymID",
                rev,
                "vault",
                &Value::Object(fields),
                &batch.now,
            )?;
        }
    }
    Ok(())
}

// --- Review ---

fn load_review_fields(tx: &Transaction<'_>, review_id: &str) -> Result<Option<EntityFieldRow>> {
    let row = tx
        .query_row(
            "SELECT target_kind, training_workout_id, ecosystem, external_workout_id,
                    review_namespace, opaque_key_hash, split, custom_muscles_json,
                    effort, feelings_json, notes, revision, source_device_id, is_deleted
             FROM training_reviews WHERE review_id = ?1",
            [review_id],
            |r| {
                let mut m = Map::new();
                m.insert("target_kind".into(), Value::String(r.get(0)?));
                m.insert(
                    "training_workout_id".into(),
                    r.get::<_, Option<String>>(1)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "ecosystem".into(),
                    r.get::<_, Option<String>>(2)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "external_workout_id".into(),
                    r.get::<_, Option<String>>(3)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "review_namespace".into(),
                    r.get::<_, Option<String>>(4)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "opaque_key_hash".into(),
                    r.get::<_, Option<String>>(5)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "split".into(),
                    r.get::<_, Option<String>>(6)?
                        .map(Value::String)
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "custom_muscles".into(),
                    parse_json_str(&r.get::<_, String>(7)?, json!([])),
                );
                m.insert(
                    "effort".into(),
                    r.get::<_, Option<i64>>(8)?
                        .map(|n| json!(n))
                        .unwrap_or(Value::Null),
                );
                m.insert(
                    "feelings".into(),
                    parse_json_str(&r.get::<_, String>(9)?, json!({})),
                );
                m.insert("notes".into(), Value::String(r.get(10)?));
                Ok((
                    m,
                    r.get::<_, i64>(11)?,
                    r.get::<_, String>(12)?,
                    r.get::<_, i64>(13)? != 0,
                ))
            },
        )
        .optional()?;
    Ok(row)
}

fn review_payload_to_patch(p: &ReviewUpsertPayload) -> Map<String, Value> {
    let mut m = Map::new();
    if let Some(ref v) = p.target_kind {
        m.insert("target_kind".into(), Value::String(v.clone()));
    }
    if let Some(ref v) = p.training_workout_id {
        m.insert(
            "training_workout_id".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.ecosystem {
        m.insert(
            "ecosystem".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.external_workout_id {
        m.insert(
            "external_workout_id".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.review_namespace {
        m.insert(
            "review_namespace".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.opaque_key_hash {
        m.insert(
            "opaque_key_hash".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.split {
        m.insert(
            "split".into(),
            v.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.custom_muscles {
        m.insert("custom_muscles".into(), v.clone());
    }
    if let Some(v) = p.effort {
        m.insert(
            "effort".into(),
            v.map(|n| json!(n)).unwrap_or(Value::Null),
        );
    }
    if let Some(ref v) = p.feelings {
        m.insert("feelings".into(), v.clone());
    }
    if let Some(ref v) = p.notes {
        m.insert("notes".into(), Value::String(v.clone()));
    }
    m
}

fn persist_review_fields(
    tx: &Transaction<'_>,
    review_id: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    let target_kind = fields
        .get("target_kind")
        .and_then(|v| v.as_str())
        .unwrap_or("training_workout")
        .to_string();
    validate_review_target_kind(&target_kind)?;
    let training_workout_id =
        opt_str_val(fields.get("training_workout_id").unwrap_or(&Value::Null))?;
    let ecosystem = opt_str_val(fields.get("ecosystem").unwrap_or(&Value::Null))?;
    if let Some(ref eco) = ecosystem {
        if eco != "ios" && eco != "android" {
            bail!("unsupported review ecosystem: {eco}");
        }
    }
    let external_workout_id =
        opt_str_val(fields.get("external_workout_id").unwrap_or(&Value::Null))?;
    let review_namespace = opt_str_val(fields.get("review_namespace").unwrap_or(&Value::Null))?;
    let opaque_key_hash = opt_str_val(fields.get("opaque_key_hash").unwrap_or(&Value::Null))?;
    let split = opt_str_val(fields.get("split").unwrap_or(&Value::Null))?;
    let custom_muscles = json_str(fields.get("custom_muscles").unwrap_or(&json!([])))?;
    let effort = opt_i64_val(fields.get("effort").unwrap_or(&Value::Null), "effort")?;
    let feelings = json_str(fields.get("feelings").unwrap_or(&json!({})))?;
    let notes = fields
        .get("notes")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    tx.execute(
        "INSERT INTO training_reviews (
            review_id, target_kind, training_workout_id, ecosystem, external_workout_id,
            review_namespace, opaque_key_hash, split, custom_muscles_json,
            effort, feelings_json, notes, source_platform, source_device_id,
            revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, ?16)
         ON CONFLICT(review_id) DO UPDATE SET
            target_kind = excluded.target_kind,
            training_workout_id = excluded.training_workout_id,
            ecosystem = excluded.ecosystem,
            external_workout_id = excluded.external_workout_id,
            review_namespace = excluded.review_namespace,
            opaque_key_hash = excluded.opaque_key_hash,
            split = excluded.split,
            custom_muscles_json = excluded.custom_muscles_json,
            effort = excluded.effort,
            feelings_json = excluded.feelings_json,
            notes = excluded.notes,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![
            review_id,
            target_kind,
            training_workout_id,
            ecosystem,
            external_workout_id,
            review_namespace,
            opaque_key_hash,
            split,
            custom_muscles,
            effort,
            feelings,
            notes,
            platform,
            device_id,
            rev,
            now
        ],
    )?;
    Ok(())
}

// --- Day Plan Override ---

fn load_day_plan_override_fields(tx: &Transaction<'_>, date: &str) -> Result<Option<EntityFieldRow>> {
    let row = tx
        .query_row(
            "SELECT kind, revision, source_device_id, is_deleted
             FROM training_day_plan_overrides WHERE date = ?1",
            [date],
            |r| {
                let mut m = Map::new();
                m.insert("kind".into(), Value::String(r.get(0)?));
                Ok((
                    m,
                    r.get::<_, i64>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, i64>(3)? != 0,
                ))
            },
        )
        .optional()?;
    Ok(row)
}

fn persist_day_plan_override_fields(
    tx: &Transaction<'_>,
    date: &str,
    fields: &Map<String, Value>,
    platform: &str,
    device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    validate_day_plan_date(date)?;
    let kind = req_str_val(fields.get("kind").unwrap_or(&Value::Null), "kind")?;
    validate_day_plan_kind(&kind)?;

    tx.execute(
        "INSERT INTO training_day_plan_overrides (
            date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, 0, ?6)
         ON CONFLICT(date) DO UPDATE SET
            kind = excluded.kind,
            source_platform = excluded.source_platform,
            source_device_id = excluded.source_device_id,
            revision = excluded.revision,
            is_deleted = 0,
            updated_at = excluded.updated_at",
        params![date, kind, platform, device_id, rev, now],
    )?;
    Ok(())
}

// --- Triage Decision ---

fn load_triage_decision(
    tx: &Transaction<'_>,
    pair_key: &str,
) -> Result<Option<(String, i64, String)>> {
    let row = tx
        .query_row(
            "SELECT decision, vault_revision, decided_by_device_id
             FROM triage_decision_log WHERE pair_key = ?1",
            [pair_key],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()?;
    Ok(row)
}

#[allow(clippy::too_many_arguments)]
fn persist_triage_decision(
    tx: &Transaction<'_>,
    pair_key: &str,
    ios_workout_id: &str,
    android_workout_id: &str,
    decision: &str,
    rev: i64,
    device_id: &str,
    now: &str,
) -> Result<()> {
    validate_triage_decision(decision)?;
    tx.execute(
        "INSERT INTO triage_decision_log (
            pair_key, ios_workout_id, android_workout_id, decision,
            vault_revision, decided_by_device_id, updated_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(pair_key) DO UPDATE SET
            decision = excluded.decision,
            vault_revision = excluded.vault_revision,
            decided_by_device_id = excluded.decided_by_device_id,
            updated_at = excluded.updated_at",
        params![
            pair_key,
            ios_workout_id,
            android_workout_id,
            decision,
            rev,
            device_id,
            now
        ],
    )?;
    Ok(())
}

// ============================================================================
// Public Engine Entry Points
// ============================================================================

/// Atomically applies a batch of training and triage mutations inside
/// `TransactionBehavior::Immediate`, enforcing:
/// - Batch idempotency via `training_sync_batches`
/// - Monotonic vault revisioning via `vault_revision_state`
/// - Distinct offline set union by stable `set.id`
/// - Per-field concurrent edit detection retaining BOTH accepted & incoming values
/// - Deletion tombstone protection (rejecting stale no-ops; surfacing stale user edits)
pub fn push_training_batch(
    db: &mut Database,
    device_id: &str,
    platform: &str,
    req: &TrainingSyncPushRequest,
) -> Result<TrainingSyncPushResponse> {
    push_training_batch_with_edits(db, device_id, platform, req, &BTreeMap::new(), None)
}

pub fn push_training_batch_with_edits(
    db: &mut Database,
    device_id: &str,
    platform: &str,
    req: &TrainingSyncPushRequest,
    field_edits: &FieldEdits,
    client_clock: Option<&str>,
) -> Result<TrainingSyncPushResponse> {
    if req.batch_id.trim().is_empty() {
        bail!("batch_id must be non-empty");
    }
    let platform = validate_platform(platform)?;
    let now = Utc::now().to_rfc3339();

    let tx = db
        .conn_mut()
        .transaction_with_behavior(TransactionBehavior::Immediate)?;

    // 1. Batch idempotency check.
    let existing_batch: Option<(String, String)> = tx
        .query_row(
            "SELECT device_id, response_json FROM training_sync_batches WHERE batch_id = ?1",
            [&req.batch_id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    if let Some((orig_device, resp_json)) = existing_batch {
        if orig_device != device_id {
            bail!(
                "batch_id '{}' already submitted by a different device",
                req.batch_id
            );
        }
        let mut replay: TrainingSyncPushResponse = serde_json::from_str(&resp_json)
            .context("deserializing cached training_sync_batches response")?;
        replay.idempotent_replay = true;
        // Do not re-apply side effects on replay.
        replay.applied_triage_decisions.clear();
        tx.commit()?;
        return Ok(replay);
    }

    let mut batch_rev = LazyBatchRevision::new(&tx, now.clone())?;
    let mut outcomes = Vec::with_capacity(req.mutations.len());
    let mut conflicts = Vec::new();
    let mut applied_triage_decisions = Vec::new();

    for mutation in &req.mutations {
        if mutation.mutation_id.trim().is_empty() {
            bail!("mutation_id must be non-empty");
        }
        batch_rev.edits.clear();
        if let Some(edits) = field_edits.get(&mutation.mutation_id) {
            let received = chrono::DateTime::parse_from_rfc3339(&now)?.timestamp_millis();
            for (field, stamp) in edits {
                if let Some(time) = normalized_time(stamp, client_clock, received) {
                    batch_rev.edits.insert(field.clone(), time);
                }
            }
        }
        let outcome = apply_single_mutation(
            &tx,
            &mut batch_rev,
            device_id,
            platform,
            mutation,
            &now,
            &mut conflicts,
            &mut applied_triage_decisions,
        )?;
        batch_rev.record_edits(&tx, device_id, &outcome)?;
        outcomes.push(outcome);
    }

    cleanup_preferences(&tx, &mut batch_rev)?;
    let resulting_revision = batch_rev.current();
    let response = TrainingSyncPushResponse {
        batch_id: req.batch_id.clone(),
        vault_revision: resulting_revision,
        idempotent_replay: false,
        outcomes,
        conflicts,
        applied_triage_decisions,
    };

    let response_json = serde_json::to_string(&response)?;
    tx.execute(
        "INSERT INTO training_sync_batches (batch_id, device_id, resulting_revision, response_json, received_at)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![&req.batch_id, device_id, resulting_revision, &response_json, &now],
    )?;

    crate::dedupe_bridge::sync_in_transaction(&tx)?;
    tx.commit()?;
    Ok(response)
}

#[allow(clippy::too_many_arguments)]
fn apply_single_mutation(
    tx: &Transaction<'_>,
    batch_rev: &mut LazyBatchRevision,
    device_id: &str,
    platform: &str,
    mutation: &TrainingSyncMutation,
    now: &str,
    conflicts: &mut Vec<SyncConflict>,
    applied_triage: &mut Vec<AppliedTriageEffect>,
) -> Result<MutationOutcome> {
    let changed_fields = mutation.changed_fields.as_deref();

    match &mutation.op {
        TrainingMutationOp::UpsertGym(p) => {
            let entity_type = TrainingEntityType::Gym;
            let raw_patch = gym_payload_to_patch(p);
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            if let Some(tomb) = load_tombstone(tx, entity_type, &p.id)? {
                return handle_tombstoned_upsert(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    "__entity__",
                    &tomb,
                    &patch,
                    serde_json::to_value(p)?,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                );
            }

            if let Some((current, row_rev, row_dev, is_deleted)) = load_gym_fields(tx, &p.id)? {
                if is_deleted {
                    let fallback_tomb = TombstoneRecord {
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        deleted_revision: row_rev,
                        deleted_by_device_id: row_dev,
                        pre_delete_snapshot: Value::Object(current),
                        deleted_at: now.to_string(),
                    };
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.id,
                        "__entity__",
                        &fallback_tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_gym_fields(tx, &p.id, &merged, platform, device_id, meta.current_revision, now)?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.id,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                // Never insert an untouched starter/default gym from a fresh phone into a vault
                // that already has training state.
                if !mutation.has_user_edit && vault_has_existing_training_state(tx)? {
                    return Ok(MutationOutcome {
                        mutation_id: mutation.mutation_id.clone(),
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        status: MutationOutcomeStatus::NoOp,
                        entity_revision: Some(batch_rev.current()),
                        applied_fields: Vec::new(),
                        conflict_ids: Vec::new(),
                    });
                }
                let mut full = raw_patch;
                full.entry("single_dumbbell".to_string()).or_insert(Value::Null);
                full.entry("bar_plates".to_string()).or_insert(Value::Null);
                full.entry("bar_plate_pairs".to_string()).or_insert(Value::Null);
                full.entry("use_plate_increments".to_string()).or_insert(Value::Null);
                full.entry("custom_ranges".to_string()).or_insert(Value::Null);
                let rev = batch_rev.allocate(tx)?;
                persist_gym_fields(tx, &p.id, &full, platform, device_id, rev, now)?;
                let meta = make_initial_meta(&full, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.id, &meta, now)?;
                let applied: Vec<String> = full.keys().cloned().collect();
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.id.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: applied,
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteGym { id } => {
            let entity_type = TrainingEntityType::Gym;
            if let Some(tomb) = load_tombstone(tx, entity_type, id)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: id.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((fields, _, _, _)) = load_gym_fields(tx, id)? {
                tx.execute(
                    "UPDATE training_gyms SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE id = ?3",
                    params![rev, now, id],
                )?;
                Value::Object(fields)
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, id, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                id,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;
            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: id.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }

        TrainingMutationOp::UpsertRoutine(p) => {
            let entity_type = TrainingEntityType::Routine;
            let raw_patch = routine_payload_to_patch(p);
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            if let Some(tomb) = load_tombstone(tx, entity_type, &p.id)? {
                return handle_tombstoned_upsert(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    "__entity__",
                    &tomb,
                    &patch,
                    serde_json::to_value(p)?,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                );
            }

            if let Some((current, row_rev, row_dev, is_deleted)) = load_routine_fields(tx, &p.id)? {
                if is_deleted {
                    let fallback_tomb = TombstoneRecord {
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        deleted_revision: row_rev,
                        deleted_by_device_id: row_dev,
                        pre_delete_snapshot: Value::Object(current),
                        deleted_at: now.to_string(),
                    };
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.id,
                        "__entity__",
                        &fallback_tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_routine_fields(tx, &p.id, &merged, platform, device_id, meta.current_revision, now)?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.id,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                let mut full = raw_patch;
                full.entry("source_gym_name".to_string()).or_insert(Value::Null);
                full.entry("default_mode".to_string())
                    .or_insert_with(|| Value::String("adapt".to_string()));
                full.entry("lifts".to_string()).or_insert_with(|| json!([]));
                let rev = batch_rev.allocate(tx)?;
                persist_routine_fields(tx, &p.id, &full, platform, device_id, rev, now)?;
                let meta = make_initial_meta(&full, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.id, &meta, now)?;
                let applied: Vec<String> = full.keys().cloned().collect();
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.id.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: applied,
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteRoutine { id } => {
            let entity_type = TrainingEntityType::Routine;
            if let Some(tomb) = load_tombstone(tx, entity_type, id)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: id.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((fields, _, _, _)) = load_routine_fields(tx, id)? {
                tx.execute(
                    "UPDATE training_routines SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE id = ?3",
                    params![rev, now, id],
                )?;
                Value::Object(fields)
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, id, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                id,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;
            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: id.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }

        TrainingMutationOp::UpsertWorkout(p) => {
            let entity_type = TrainingEntityType::Workout;
            let raw_patch = workout_payload_to_patch(p);
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            if let Some(tomb) = load_tombstone(tx, entity_type, &p.id)? {
                return handle_tombstoned_upsert(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    "__entity__",
                    &tomb,
                    &patch,
                    serde_json::to_value(p)?,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                );
            }

            if let Some((current, row_rev, row_dev, is_deleted)) = load_workout_fields(tx, &p.id)? {
                if is_deleted {
                    let fallback_tomb = TombstoneRecord {
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        deleted_revision: row_rev,
                        deleted_by_device_id: row_dev,
                        pre_delete_snapshot: Value::Object(current),
                        deleted_at: now.to_string(),
                    };
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.id,
                        "__entity__",
                        &fallback_tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_workout_fields(
                        tx,
                        &p.id,
                        &merged,
                        platform,
                        device_id,
                        meta.current_revision,
                        now,
                    )?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.id,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                let mut full = raw_patch;
                full.entry("finished_at".to_string()).or_insert(Value::Null);
                full.entry("prepared_set".to_string()).or_insert(Value::Null);
                full.entry("rest_started_at".to_string()).or_insert(Value::Null);
                full.entry("rest_until".to_string()).or_insert(Value::Null);
                full.entry("origin_record_id".to_string())
                    .or_insert_with(|| Value::String(p.id.clone()));
                let rev = batch_rev.allocate(tx)?;
                persist_workout_fields(tx, &p.id, &full, platform, device_id, rev, now)?;
                let meta = make_initial_meta(&full, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.id, &meta, now)?;
                let applied: Vec<String> = full.keys().cloned().collect();
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.id.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: applied,
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteWorkout { id } => {
            let entity_type = TrainingEntityType::Workout;
            if let Some(tomb) = load_tombstone(tx, entity_type, id)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: id.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((fields, _, _, _)) = load_workout_fields(tx, id)? {
                tx.execute(
                    "UPDATE training_workouts SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE id = ?3",
                    params![rev, now, id],
                )?;
                Value::Object(fields)
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, id, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                id,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;

            // Cascade tombstone to child sets belonging to this workout so stale edits to them are also protected.
            let child_set_ids: Vec<String> = {
                let mut stmt = tx.prepare(
                    "SELECT id FROM training_sets WHERE workout_id = ?1 AND is_deleted = 0",
                )?;
                let rows = stmt.query_map([id], |r| r.get::<_, String>(0))?;
                rows.collect::<std::result::Result<Vec<_>, _>>()?
            };
            for set_id in child_set_ids {
                if let Some((w_id, mut sfields, _, _, _)) = load_set_fields(tx, &set_id)? {
                    sfields.insert("workout_id".into(), Value::String(w_id));
                    tx.execute(
                        "UPDATE training_sets SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE id = ?3",
                        params![rev, now, &set_id],
                    )?;
                    upsert_tombstone(
                        tx,
                        TrainingEntityType::Set,
                        &set_id,
                        rev,
                        device_id,
                        &Value::Object(sfields),
                        now,
                    )?;
                }
            }

            // Cascade tombstone to child workout reviews attached to this workout.
            let child_review_ids: Vec<String> = {
                let mut stmt = tx.prepare(
                    "SELECT review_id FROM training_reviews WHERE training_workout_id = ?1 AND is_deleted = 0",
                )?;
                let rows = stmt.query_map([id], |r| r.get::<_, String>(0))?;
                rows.collect::<std::result::Result<Vec<_>, _>>()?
            };
            for rev_id in child_review_ids {
                if let Some((rfields, _, _, _)) = load_review_fields(tx, &rev_id)? {
                    tx.execute(
                        "UPDATE training_reviews SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE review_id = ?3",
                        params![rev, now, &rev_id],
                    )?;
                    upsert_tombstone(
                        tx,
                        TrainingEntityType::Review,
                        &rev_id,
                        rev,
                        device_id,
                        &Value::Object(rfields),
                        now,
                    )?;
                }
            }

            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: id.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }

        TrainingMutationOp::UpsertSet(p) => {
            let entity_type = TrainingEntityType::Set;
            let raw_patch = set_payload_to_patch(p);
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            // 1. Check if this set itself is tombstoned.
            if let Some(tomb) = load_tombstone(tx, entity_type, &p.id)? {
                return handle_tombstoned_upsert(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    "__entity__",
                    &tomb,
                    &patch,
                    serde_json::to_value(p)?,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                );
            }

            // 2. Check if parent workout is tombstoned (e.g., offline set added to a deleted workout).
            if let Some(parent_tomb) = load_tombstone(tx, TrainingEntityType::Workout, &p.workout_id)? {
                if mutation.base_revision < parent_tomb.deleted_revision {
                    if !mutation.has_user_edit {
                        return Ok(MutationOutcome {
                            mutation_id: mutation.mutation_id.clone(),
                            entity_type: entity_type.as_str().to_string(),
                            entity_id: p.id.clone(),
                            status: MutationOutcomeStatus::RejectedTombstoneNoOp,
                            entity_revision: Some(parent_tomb.deleted_revision),
                            applied_fields: Vec::new(),
                            conflict_ids: Vec::new(),
                        });
                    }
                    let accepted_parent_tomb = json!({
                        "deleted": true,
                        "parent_entity_type": "workout",
                        "parent_entity_id": parent_tomb.entity_id,
                        "deleted_revision": parent_tomb.deleted_revision,
                        "deleted_by_device_id": parent_tomb.deleted_by_device_id,
                        "deleted_at": parent_tomb.deleted_at,
                        "pre_delete_snapshot": parent_tomb.pre_delete_snapshot,
                    });
                    let (conflict, is_new) = record_or_load_conflict(
                        tx,
                        entity_type,
                        &p.id,
                        "workout_id",
                        ConflictKind::StaleUpdateOnDeletedEntity,
                        mutation.base_revision,
                        parent_tomb.deleted_revision,
                        &accepted_parent_tomb,
                        &parent_tomb.deleted_by_device_id,
                        &serde_json::to_value(p)?,
                        device_id,
                        &mutation.mutation_id,
                        now,
                    )?;
                    if is_new {
                        let _ = batch_rev.allocate(tx)?;
                    }
                    let cid = conflict.conflict_id.clone();
                    conflicts.push(conflict);
                    return Ok(MutationOutcome {
                        mutation_id: mutation.mutation_id.clone(),
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        status: MutationOutcomeStatus::Conflicted,
                        entity_revision: Some(parent_tomb.deleted_revision),
                        applied_fields: Vec::new(),
                        conflict_ids: vec![cid],
                    });
                } else {
                    return Ok(MutationOutcome {
                        mutation_id: mutation.mutation_id.clone(),
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        status: MutationOutcomeStatus::RejectedTombstoneNoOp,
                        entity_revision: Some(parent_tomb.deleted_revision),
                        applied_fields: Vec::new(),
                        conflict_ids: Vec::new(),
                    });
                }
            }

            if let Some((existing_workout_id, current, row_rev, row_dev, is_deleted)) =
                load_set_fields(tx, &p.id)?
            {
                if is_deleted {
                    let fallback_tomb = TombstoneRecord {
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.id.clone(),
                        deleted_revision: row_rev,
                        deleted_by_device_id: row_dev,
                        pre_delete_snapshot: Value::Object(current),
                        deleted_at: now.to_string(),
                    };
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.id,
                        "__entity__",
                        &fallback_tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.id,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_set_fields(
                        tx,
                        &p.id,
                        &existing_workout_id,
                        &merged,
                        platform,
                        device_id,
                        meta.current_revision,
                        now,
                    )?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.id,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                // Distinct offline set union: unseen set.id on a live workout -> insert cleanly!
                let parent_exists: Option<i64> = tx
                    .query_row(
                        "SELECT is_deleted FROM training_workouts WHERE id = ?1",
                        [&p.workout_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                match parent_exists {
                    None => bail!(
                        "parent training_workout '{}' does not exist for set '{}'",
                        p.workout_id,
                        p.id
                    ),
                    Some(1) => bail!(
                        "parent training_workout '{}' is deleted for set '{}'",
                        p.workout_id,
                        p.id
                    ),
                    Some(_) => {}
                }

                let mut full = raw_patch;
                full.entry("is_warmup".to_string()).or_insert(Value::Bool(false));
                full.entry("reps_in_reserve".to_string()).or_insert(Value::Null);
                let rev = batch_rev.allocate(tx)?;
                persist_set_fields(tx, &p.id, &p.workout_id, &full, platform, device_id, rev, now)?;
                let meta = make_initial_meta(&full, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.id, &meta, now)?;
                let applied: Vec<String> = full.keys().cloned().collect();
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.id.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: applied,
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteSet { id } => {
            let entity_type = TrainingEntityType::Set;
            if let Some(tomb) = load_tombstone(tx, entity_type, id)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: id.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((w_id, mut fields, _, _, _)) = load_set_fields(tx, id)? {
                fields.insert("workout_id".into(), Value::String(w_id));
                tx.execute(
                    "UPDATE training_sets SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE id = ?3",
                    params![rev, now, id],
                )?;
                Value::Object(fields)
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, id, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                id,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;
            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: id.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }

        TrainingMutationOp::UpsertPreference(p) => apply_preference(
            tx, batch_rev, device_id, platform, mutation, &p.scope, &p.pref_key, Some(&p.value),
        ),
        TrainingMutationOp::DeletePreference { scope, pref_key } => apply_preference(
            tx, batch_rev, device_id, platform, mutation, scope, pref_key, None,
        ),

        TrainingMutationOp::UpsertReview(p) => {
            let entity_type = TrainingEntityType::Review;
            let raw_patch = review_payload_to_patch(p);
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            if let Some(tomb) = load_tombstone(tx, entity_type, &p.review_id)? {
                return handle_tombstoned_upsert(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.review_id,
                    "__entity__",
                    &tomb,
                    &patch,
                    serde_json::to_value(p)?,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                );
            }

            // Check parent training_workout tombstone if attached to a training workout.
            if let Some(Some(ref workout_id)) = p.training_workout_id {
                if let Some(parent_tomb) =
                    load_tombstone(tx, TrainingEntityType::Workout, workout_id)?
                {
                    if mutation.base_revision < parent_tomb.deleted_revision {
                        if !mutation.has_user_edit {
                            return Ok(MutationOutcome {
                                mutation_id: mutation.mutation_id.clone(),
                                entity_type: entity_type.as_str().to_string(),
                                entity_id: p.review_id.clone(),
                                status: MutationOutcomeStatus::RejectedTombstoneNoOp,
                                entity_revision: Some(parent_tomb.deleted_revision),
                                applied_fields: Vec::new(),
                                conflict_ids: Vec::new(),
                            });
                        }
                        let accepted_parent_tomb = json!({
                            "deleted": true,
                            "parent_entity_type": "workout",
                            "parent_entity_id": parent_tomb.entity_id,
                            "deleted_revision": parent_tomb.deleted_revision,
                            "deleted_by_device_id": parent_tomb.deleted_by_device_id,
                            "deleted_at": parent_tomb.deleted_at,
                            "pre_delete_snapshot": parent_tomb.pre_delete_snapshot,
                        });
                        let (conflict, is_new) = record_or_load_conflict(
                            tx,
                            entity_type,
                            &p.review_id,
                            "training_workout_id",
                            ConflictKind::StaleUpdateOnDeletedEntity,
                            mutation.base_revision,
                            parent_tomb.deleted_revision,
                            &accepted_parent_tomb,
                            &parent_tomb.deleted_by_device_id,
                            &serde_json::to_value(p)?,
                            device_id,
                            &mutation.mutation_id,
                            now,
                        )?;
                        if is_new {
                            let _ = batch_rev.allocate(tx)?;
                        }
                        let cid = conflict.conflict_id.clone();
                        conflicts.push(conflict);
                        return Ok(MutationOutcome {
                            mutation_id: mutation.mutation_id.clone(),
                            entity_type: entity_type.as_str().to_string(),
                            entity_id: p.review_id.clone(),
                            status: MutationOutcomeStatus::Conflicted,
                            entity_revision: Some(parent_tomb.deleted_revision),
                            applied_fields: Vec::new(),
                            conflict_ids: vec![cid],
                        });
                    } else {
                        return Ok(MutationOutcome {
                            mutation_id: mutation.mutation_id.clone(),
                            entity_type: entity_type.as_str().to_string(),
                            entity_id: p.review_id.clone(),
                            status: MutationOutcomeStatus::RejectedTombstoneNoOp,
                            entity_revision: Some(parent_tomb.deleted_revision),
                            applied_fields: Vec::new(),
                            conflict_ids: Vec::new(),
                        });
                    }
                }
            }

            if let Some((current, row_rev, row_dev, is_deleted)) =
                load_review_fields(tx, &p.review_id)?
            {
                if is_deleted {
                    let fallback_tomb = TombstoneRecord {
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.review_id.clone(),
                        deleted_revision: row_rev,
                        deleted_by_device_id: row_dev,
                        pre_delete_snapshot: Value::Object(current),
                        deleted_at: now.to_string(),
                    };
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.review_id,
                        "__entity__",
                        &fallback_tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.review_id,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_review_fields(
                        tx,
                        &p.review_id,
                        &merged,
                        platform,
                        device_id,
                        meta.current_revision,
                        now,
                    )?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.review_id,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                let mut full = raw_patch;
                full.entry("target_kind".to_string())
                    .or_insert_with(|| Value::String("training_workout".to_string()));
                full.entry("training_workout_id".to_string()).or_insert(Value::Null);
                full.entry("ecosystem".to_string()).or_insert(Value::Null);
                full.entry("external_workout_id".to_string()).or_insert(Value::Null);
                full.entry("review_namespace".to_string()).or_insert(Value::Null);
                full.entry("opaque_key_hash".to_string()).or_insert(Value::Null);
                full.entry("split".to_string()).or_insert(Value::Null);
                full.entry("custom_muscles".to_string()).or_insert_with(|| json!([]));
                full.entry("effort".to_string()).or_insert(Value::Null);
                full.entry("feelings".to_string()).or_insert_with(|| json!({}));
                full.entry("notes".to_string())
                    .or_insert_with(|| Value::String(String::new()));
                let rev = batch_rev.allocate(tx)?;
                persist_review_fields(tx, &p.review_id, &full, platform, device_id, rev, now)?;
                let meta = make_initial_meta(&full, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.review_id, &meta, now)?;
                let applied: Vec<String> = full.keys().cloned().collect();
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.review_id.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: applied,
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteReview { review_id } => {
            let entity_type = TrainingEntityType::Review;
            if let Some(tomb) = load_tombstone(tx, entity_type, review_id)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: review_id.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((fields, _, _, _)) = load_review_fields(tx, review_id)? {
                tx.execute(
                    "UPDATE training_reviews SET is_deleted = 1, revision = ?1, updated_at = ?2 WHERE review_id = ?3",
                    params![rev, now, review_id],
                )?;
                Value::Object(fields)
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, review_id, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                review_id,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;
            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: review_id.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }

        TrainingMutationOp::TriageDecision(p) => {
            validate_triage_decision(&p.decision)?;
            let entity_type = TrainingEntityType::TriageDecision;
            let pair_key = triage_pair_key(&p.ios_workout_id, &p.android_workout_id);

            let mut patch = Map::new();
            patch.insert("decision".into(), Value::String(p.decision.clone()));

            if let Some((cur_decision, cur_rev, cur_dev)) = load_triage_decision(tx, &pair_key)? {
                let mut current = Map::new();
                current.insert("decision".into(), Value::String(cur_decision));

                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &pair_key,
                    &current,
                    cur_rev,
                    &cur_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    let final_dec = req_str_val(
                        merged.get("decision").unwrap_or(&Value::Null),
                        "decision",
                    )?;
                    persist_triage_decision(
                        tx,
                        &pair_key,
                        &p.ios_workout_id,
                        &p.android_workout_id,
                        &final_dec,
                        meta.current_revision,
                        device_id,
                        now,
                    )?;
                    applied_triage.push(AppliedTriageEffect {
                        pair_key: pair_key.clone(),
                        ios_workout_id: p.ios_workout_id.clone(),
                        android_workout_id: p.android_workout_id.clone(),
                        decision: final_dec,
                        vault_revision: meta.current_revision,
                    });
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &pair_key,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                let rev = batch_rev.allocate(tx)?;
                persist_triage_decision(
                    tx,
                    &pair_key,
                    &p.ios_workout_id,
                    &p.android_workout_id,
                    &p.decision,
                    rev,
                    device_id,
                    now,
                )?;
                let meta = make_initial_meta(&patch, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &pair_key, &meta, now)?;
                applied_triage.push(AppliedTriageEffect {
                    pair_key: pair_key.clone(),
                    ios_workout_id: p.ios_workout_id.clone(),
                    android_workout_id: p.android_workout_id.clone(),
                    decision: p.decision.clone(),
                    vault_revision: rev,
                });
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: pair_key,
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: vec!["decision".to_string()],
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::UpsertDayPlanOverride(p) => {
            validate_day_plan_date(&p.date)?;
            validate_day_plan_kind(&p.day_plan_kind)?;
            let entity_type = TrainingEntityType::DayPlanOverride;
            let mut raw_patch = Map::new();
            raw_patch.insert("kind".into(), Value::String(p.day_plan_kind.clone()));
            let patch = filter_patch_fields(raw_patch.clone(), changed_fields);

            if let Some(tomb) = load_tombstone(tx, entity_type, &p.date)? {
                if mutation.base_revision < tomb.deleted_revision {
                    return handle_tombstoned_upsert(
                        tx,
                        batch_rev,
                        entity_type,
                        &p.date,
                        "kind",
                        &tomb,
                        &patch,
                        serde_json::to_value(p)?,
                        mutation,
                        device_id,
                        now,
                        conflicts,
                    );
                }
                if patch.is_empty() {
                    return Ok(MutationOutcome {
                        mutation_id: mutation.mutation_id.clone(),
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.date.clone(),
                        status: MutationOutcomeStatus::NoOp,
                        entity_revision: Some(tomb.deleted_revision),
                        applied_fields: Vec::new(),
                        conflict_ids: Vec::new(),
                    });
                }
                // Client observed the clear/tombstone (base_revision >= deleted_revision): allow re-setting override.
                tx.execute(
                    "DELETE FROM training_tombstones WHERE entity_type = ?1 AND entity_id = ?2",
                    params![entity_type.as_str(), &p.date],
                )?;
            }

            if let Some((current, row_rev, row_dev, is_deleted)) =
                load_day_plan_override_fields(tx, &p.date)?
            {
                if is_deleted {
                    if mutation.base_revision < row_rev {
                        let mut snap = current;
                        snap.insert("date".into(), Value::String(p.date.clone()));
                        let fallback_tomb = TombstoneRecord {
                            entity_type: entity_type.as_str().to_string(),
                            entity_id: p.date.clone(),
                            deleted_revision: row_rev,
                            deleted_by_device_id: row_dev,
                            pre_delete_snapshot: Value::Object(snap),
                            deleted_at: now.to_string(),
                        };
                        return handle_tombstoned_upsert(
                            tx,
                            batch_rev,
                            entity_type,
                            &p.date,
                            "kind",
                            &fallback_tomb,
                            &patch,
                            serde_json::to_value(p)?,
                            mutation,
                            device_id,
                            now,
                            conflicts,
                        );
                    }
                    if patch.is_empty() {
                        return Ok(MutationOutcome {
                            mutation_id: mutation.mutation_id.clone(),
                            entity_type: entity_type.as_str().to_string(),
                            entity_id: p.date.clone(),
                            status: MutationOutcomeStatus::NoOp,
                            entity_revision: Some(row_rev),
                            applied_fields: Vec::new(),
                            conflict_ids: Vec::new(),
                        });
                    }
                    let rev = batch_rev.allocate(tx)?;
                    persist_day_plan_override_fields(
                        tx,
                        &p.date,
                        &raw_patch,
                        platform,
                        device_id,
                        rev,
                        now,
                    )?;
                    let meta = make_initial_meta(&raw_patch, rev, device_id);
                    save_entity_revision_meta(tx, entity_type, &p.date, &meta, now)?;
                    return Ok(MutationOutcome {
                        mutation_id: mutation.mutation_id.clone(),
                        entity_type: entity_type.as_str().to_string(),
                        entity_id: p.date.clone(),
                        status: MutationOutcomeStatus::Applied,
                        entity_revision: Some(rev),
                        applied_fields: vec!["kind".to_string()],
                        conflict_ids: Vec::new(),
                    });
                }

                let (merged, applied, cids, meta) = merge_entity_fields(
                    tx,
                    batch_rev,
                    entity_type,
                    &p.date,
                    &current,
                    row_rev,
                    &row_dev,
                    patch,
                    mutation,
                    device_id,
                    now,
                    conflicts,
                )?;
                if !applied.is_empty() {
                    persist_day_plan_override_fields(
                        tx,
                        &p.date,
                        &merged,
                        platform,
                        device_id,
                        meta.current_revision,
                        now,
                    )?;
                }
                Ok(outcome_from_merge(
                    &mutation.mutation_id,
                    entity_type,
                    &p.date,
                    meta.current_revision,
                    applied,
                    cids,
                ))
            } else {
                let rev = batch_rev.allocate(tx)?;
                persist_day_plan_override_fields(
                    tx,
                    &p.date,
                    &raw_patch,
                    platform,
                    device_id,
                    rev,
                    now,
                )?;
                let meta = make_initial_meta(&raw_patch, rev, device_id);
                save_entity_revision_meta(tx, entity_type, &p.date, &meta, now)?;
                Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: p.date.clone(),
                    status: MutationOutcomeStatus::Applied,
                    entity_revision: Some(rev),
                    applied_fields: vec!["kind".to_string()],
                    conflict_ids: Vec::new(),
                })
            }
        }

        TrainingMutationOp::DeleteDayPlanOverride { date } => {
            validate_day_plan_date(date)?;
            let entity_type = TrainingEntityType::DayPlanOverride;
            if let Some(tomb) = load_tombstone(tx, entity_type, date)? {
                return Ok(MutationOutcome {
                    mutation_id: mutation.mutation_id.clone(),
                    entity_type: entity_type.as_str().to_string(),
                    entity_id: date.clone(),
                    status: MutationOutcomeStatus::AlreadyDeleted,
                    entity_revision: Some(tomb.deleted_revision),
                    applied_fields: Vec::new(),
                    conflict_ids: Vec::new(),
                });
            }
            let rev = batch_rev.allocate(tx)?;
            let snapshot = if let Some((mut fields, _, _, is_deleted)) =
                load_day_plan_override_fields(tx, date)?
            {
                tx.execute(
                    "UPDATE training_day_plan_overrides
                     SET is_deleted = 1, revision = ?1, source_platform = ?2,
                         source_device_id = ?3, updated_at = ?4
                     WHERE date = ?5",
                    params![rev, platform, device_id, now, date],
                )?;
                if is_deleted {
                    json!({})
                } else {
                    fields.insert("date".into(), Value::String(date.clone()));
                    Value::Object(fields)
                }
            } else {
                json!({})
            };
            upsert_tombstone(tx, entity_type, date, rev, device_id, &snapshot, now)?;
            save_entity_revision_meta(
                tx,
                entity_type,
                date,
                &EntityRevisionMeta {
                    current_revision: rev,
                    field_revisions: BTreeMap::new(),
                    field_devices: BTreeMap::new(),
                    last_device_id: device_id.to_string(),
                },
                now,
            )?;
            Ok(MutationOutcome {
                mutation_id: mutation.mutation_id.clone(),
                entity_type: entity_type.as_str().to_string(),
                entity_id: date.clone(),
                status: MutationOutcomeStatus::Deleted,
                entity_revision: Some(rev),
                applied_fields: Vec::new(),
                conflict_ids: Vec::new(),
            })
        }
    }
}

/// Applies a single triage decision through serialized vault revisioning & concurrent
/// conflict detection (used by `POST /api/v1/triage/decision`).
/// When `base_revision` is `None`, the current vault revision is used for backward compatibility
/// with single-client dashboard callers while still advancing `vault_revision`.
pub fn apply_triage_decision_with_revision(
    db: &mut Database,
    ios_workout_id: &str,
    android_workout_id: &str,
    decision: &str,
    base_revision: Option<i64>,
    mutation_id: Option<&str>,
    actor_device_id: &str,
) -> Result<TriageDecisionApplyResult> {
    validate_triage_decision(decision)?;
    let now = Utc::now().to_rfc3339();
    let pair_key = triage_pair_key(ios_workout_id, android_workout_id);

    let tx = db
        .conn_mut()
        .transaction_with_behavior(TransactionBehavior::Immediate)?;
    let mut batch_rev = LazyBatchRevision::new(&tx, now.clone())?;
    let effective_base = base_revision.unwrap_or(batch_rev.base_rev);
    let mut_id = mutation_id
        .map(ToString::to_string)
        .unwrap_or_else(|| format!("triage_{}", Uuid::new_v4().simple()));

    let mutation = TrainingSyncMutation {
        mutation_id: mut_id,
        base_revision: effective_base,
        has_user_edit: true,
        changed_fields: None,
        op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
            ios_workout_id: ios_workout_id.to_string(),
            android_workout_id: android_workout_id.to_string(),
            decision: decision.to_string(),
        }),
    };

    let mut conflicts = Vec::new();
    let mut applied_triage = Vec::new();
    let outcome = apply_single_mutation(
        &tx,
        &mut batch_rev,
        actor_device_id,
        "vault",
        &mutation,
        &now,
        &mut conflicts,
        &mut applied_triage,
    )?;

    let accepted_decision = load_triage_decision(&tx, &pair_key)?
        .map(|(d, _, _)| d)
        .unwrap_or_else(|| decision.to_string());
    let vault_revision = batch_rev.current();

    crate::dedupe_bridge::sync_in_transaction(&tx)?;
    tx.commit()?;

    let applied = matches!(
        outcome.status,
        MutationOutcomeStatus::Applied | MutationOutcomeStatus::NoOp
    );
    Ok(TriageDecisionApplyResult {
        applied,
        vault_revision,
        accepted_decision,
        conflict: conflicts.into_iter().next(),
    })
}

/// Lists conflicts filtered by status (`open`, `resolved`, or `all`), optional `entity_type`,
/// and optional `entity_id`.
pub fn list_conflicts(db: &Database, filter: &ConflictListFilter) -> Result<ConflictListResponse> {
    let current_revision = current_vault_revision(db)?;
    let open_count: i64 = db.conn().query_row(
        "SELECT count(*) FROM sync_conflicts WHERE status = 'open'",
        [],
        |r| r.get(0),
    )?;

    let mut sql = format!("SELECT {CONFLICT_SELECT_COLS} FROM sync_conflicts WHERE 1=1");
    let mut bind_vals: Vec<String> = Vec::new();

    if let Some(ref status) = filter.status {
        match status.as_str() {
            "open" => sql.push_str(" AND status = 'open'"),
            "resolved" => sql.push_str(" AND status != 'open'"),
            "all" | "" => {}
            other => bail!("unsupported conflict status filter: {other}"),
        }
    }
    if let Some(ref et) = filter.entity_type {
        bind_vals.push(et.clone());
        sql.push_str(&format!(" AND entity_type = ?{}", bind_vals.len()));
    }
    if let Some(ref eid) = filter.entity_id {
        bind_vals.push(eid.clone());
        sql.push_str(&format!(" AND entity_id = ?{}", bind_vals.len()));
    }
    sql.push_str(" ORDER BY created_at ASC, conflict_id ASC");

    let mut stmt = db.conn().prepare(&sql)?;
    let rows = stmt.query_map(rusqlite::params_from_iter(bind_vals.iter()), parse_conflict_row)?;
    let conflicts = rows.collect::<std::result::Result<Vec<_>, _>>()?;

    Ok(ConflictListResponse {
        current_revision,
        open_count: open_count.max(0) as usize,
        conflicts,
    })
}

/// Resolves an open conflict (`keep_accepted`, `apply_incoming`, or `custom`), advancing
/// `vault_revision` atomically so both phones pull the exact resolved state.
pub fn resolve_conflict(
    db: &mut Database,
    conflict_id: &str,
    actor_device_id: &str,
    actor_platform: &str,
    req: &ResolveConflictRequest,
) -> Result<ResolveConflictResponse> {
    let actor_platform = validate_platform(actor_platform)?;
    let now = Utc::now().to_rfc3339();

    let tx = db
        .conn_mut()
        .transaction_with_behavior(TransactionBehavior::Immediate)?;

    let existing: Option<SyncConflict> = tx
        .query_row(
            &format!("SELECT {CONFLICT_SELECT_COLS} FROM sync_conflicts WHERE conflict_id = ?1"),
            [conflict_id],
            parse_conflict_row,
        )
        .optional()?;
    let Some(mut conflict) = existing else {
        bail!("conflict_not_found: {conflict_id}");
    };
    if conflict.status != ConflictStatus::Open {
        bail!("conflict_already_resolved: {conflict_id}");
    }

    let entity_type = TrainingEntityType::parse(&conflict.entity_type)
        .ok_or_else(|| anyhow!("unknown conflict entity_type '{}'", conflict.entity_type))?;

    let mut batch_rev = LazyBatchRevision::new(&tx, now.clone())?;
    let rev = batch_rev.allocate(&tx)?;
    let mut applied_triage: Option<AppliedTriageEffect> = None;

    let (new_status, resolved_val) = match req.choice {
        ConflictResolutionChoice::KeepAccepted => {
            (ConflictStatus::ResolvedKeepAccepted, conflict.accepted_value.clone())
        }
        ConflictResolutionChoice::ApplyIncoming => {
            let val = conflict.incoming_value.clone();
            apply_resolution_value(
                &tx,
                entity_type,
                &conflict,
                &val,
                actor_platform,
                actor_device_id,
                rev,
                &now,
                &mut applied_triage,
            )?;
            (ConflictStatus::ResolvedApplyIncoming, val)
        }
        ConflictResolutionChoice::Custom => {
            let val = req
                .custom_value
                .clone()
                .ok_or_else(|| anyhow!("custom_value is required when choice is 'custom'"))?;
            apply_resolution_value(
                &tx,
                entity_type,
                &conflict,
                &val,
                actor_platform,
                actor_device_id,
                rev,
                &now,
                &mut applied_triage,
            )?;
            (ConflictStatus::ResolvedCustom, val)
        }
    };

    let resolved_json = serde_json::to_string(&resolved_val)?;
    tx.execute(
        "UPDATE sync_conflicts
         SET status = ?1,
             resolved_value_json = ?2,
             resolved_by_device_id = ?3,
             resolved_revision = ?4,
             resolved_at = ?5
         WHERE conflict_id = ?6",
        params![
            new_status.as_str(),
            &resolved_json,
            actor_device_id,
            rev,
            &now,
            conflict_id
        ],
    )?;

    crate::dedupe_bridge::sync_in_transaction(&tx)?;
    tx.commit()?;

    conflict.status = new_status;
    conflict.resolved_value = Some(resolved_val);
    conflict.resolved_by_device_id = Some(actor_device_id.to_string());
    conflict.resolved_revision = Some(rev);
    conflict.resolved_at = Some(now);

    Ok(ResolveConflictResponse {
        ok: true,
        vault_revision: rev,
        conflict,
        applied_triage,
    })
}

#[allow(clippy::too_many_arguments)]
fn apply_resolution_value(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    conflict: &SyncConflict,
    val: &Value,
    actor_platform: &str,
    actor_device_id: &str,
    rev: i64,
    now: &str,
    applied_triage: &mut Option<AppliedTriageEffect>,
) -> Result<()> {
    match conflict.conflict_kind {
        ConflictKind::ConcurrentFieldEdit => apply_field_resolution(
            tx,
            entity_type,
            &conflict.entity_id,
            &conflict.field_name,
            val,
            actor_platform,
            actor_device_id,
            rev,
            now,
            applied_triage,
        ),
        ConflictKind::StaleUpdateOnDeletedEntity => apply_tombstone_resurrection(
            tx,
            entity_type,
            conflict,
            val,
            actor_platform,
            actor_device_id,
            rev,
            now,
        ),
    }
}

#[allow(clippy::too_many_arguments)]
fn apply_field_resolution(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    entity_id: &str,
    field_name: &str,
    val: &Value,
    actor_platform: &str,
    actor_device_id: &str,
    rev: i64,
    now: &str,
    applied_triage: &mut Option<AppliedTriageEffect>,
) -> Result<()> {
    match entity_type {
        TrainingEntityType::Gym => {
            let (mut fields, _, _, _) = load_gym_fields(tx, entity_id)?
                .ok_or_else(|| anyhow!("gym '{entity_id}' not found"))?;
            fields.insert(field_name.to_string(), val.clone());
            persist_gym_fields(tx, entity_id, &fields, actor_platform, actor_device_id, rev, now)?;
        }
        TrainingEntityType::Routine => {
            let (mut fields, _, _, _) = load_routine_fields(tx, entity_id)?
                .ok_or_else(|| anyhow!("routine '{entity_id}' not found"))?;
            fields.insert(field_name.to_string(), val.clone());
            persist_routine_fields(tx, entity_id, &fields, actor_platform, actor_device_id, rev, now)?;
        }
        TrainingEntityType::Workout => {
            let (mut fields, _, _, _) = load_workout_fields(tx, entity_id)?
                .ok_or_else(|| anyhow!("workout '{entity_id}' not found"))?;
            fields.insert(field_name.to_string(), val.clone());
            persist_workout_fields(tx, entity_id, &fields, actor_platform, actor_device_id, rev, now)?;
        }
        TrainingEntityType::Set => {
            let (workout_id, mut fields, _, _, _) = load_set_fields(tx, entity_id)?
                .ok_or_else(|| anyhow!("set '{entity_id}' not found"))?;
            fields.insert(field_name.to_string(), val.clone());
            persist_set_fields(
                tx,
                entity_id,
                &workout_id,
                &fields,
                actor_platform,
                actor_device_id,
                rev,
                now,
            )?;
        }
        TrainingEntityType::Preference => {
            let (scope, pref_key) = split_preference_entity_id(entity_id)?;
            let mut fields = Map::new();
            fields.insert("value".into(), val.clone());
            persist_preference_fields(
                tx,
                scope,
                pref_key,
                &fields,
                actor_platform,
                actor_device_id,
                rev,
                now,
            )?;
        }
        TrainingEntityType::Review => {
            let (mut fields, _, _, _) = load_review_fields(tx, entity_id)?
                .ok_or_else(|| anyhow!("review '{entity_id}' not found"))?;
            fields.insert(field_name.to_string(), val.clone());
            persist_review_fields(tx, entity_id, &fields, actor_platform, actor_device_id, rev, now)?;
        }
        TrainingEntityType::TriageDecision => {
            let (ios_id, and_id) = split_triage_pair_key(entity_id)?;
            let decision = req_str_val(val, "decision")?;
            persist_triage_decision(
                tx,
                entity_id,
                ios_id,
                and_id,
                &decision,
                rev,
                actor_device_id,
                now,
            )?;
            *applied_triage = Some(AppliedTriageEffect {
                pair_key: entity_id.to_string(),
                ios_workout_id: ios_id.to_string(),
                android_workout_id: and_id.to_string(),
                decision,
                vault_revision: rev,
            });
        }
        TrainingEntityType::DayPlanOverride => {
            validate_day_plan_date(entity_id)?;
            let mut fields = load_day_plan_override_fields(tx, entity_id)?
                .map(|(f, _, _, _)| f)
                .unwrap_or_default();
            fields.insert(field_name.to_string(), val.clone());
            persist_day_plan_override_fields(
                tx,
                entity_id,
                &fields,
                actor_platform,
                actor_device_id,
                rev,
                now,
            )?;
        }
    }

    let mut meta = load_entity_revision_meta(tx, entity_type, entity_id)?.unwrap_or(
        EntityRevisionMeta {
            current_revision: rev,
            field_revisions: BTreeMap::new(),
            field_devices: BTreeMap::new(),
            last_device_id: actor_device_id.to_string(),
        },
    );
    meta.current_revision = rev;
    meta.last_device_id = actor_device_id.to_string();
    meta.field_revisions.insert(field_name.to_string(), rev);
    meta.field_devices
        .insert(field_name.to_string(), actor_device_id.to_string());
    save_entity_revision_meta(tx, entity_type, entity_id, &meta, now)?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn apply_tombstone_resurrection(
    tx: &Transaction<'_>,
    entity_type: TrainingEntityType,
    conflict: &SyncConflict,
    val: &Value,
    actor_platform: &str,
    actor_device_id: &str,
    rev: i64,
    now: &str,
) -> Result<()> {
    // Remove entity tombstone if present.
    tx.execute(
        "DELETE FROM training_tombstones WHERE entity_type = ?1 AND entity_id = ?2",
        params![entity_type.as_str(), &conflict.entity_id],
    )?;

    let pre_snap = conflict
        .accepted_value
        .get("pre_delete_snapshot")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();

    match entity_type {
        TrainingEntityType::Gym => {
            let p: GymUpsertPayload = serde_json::from_value(val.clone())
                .context("parsing gym payload for tombstone resolution")?;
            let mut merged = pre_snap;
            for (k, v) in gym_payload_to_patch(&p) {
                merged.insert(k, v);
            }
            persist_gym_fields(tx, &conflict.entity_id, &merged, actor_platform, actor_device_id, rev, now)?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&merged, rev, actor_device_id), now)?;
        }
        TrainingEntityType::Routine => {
            let p: RoutineUpsertPayload = serde_json::from_value(val.clone())
                .context("parsing routine payload for tombstone resolution")?;
            let mut merged = pre_snap;
            for (k, v) in routine_payload_to_patch(&p) {
                merged.insert(k, v);
            }
            persist_routine_fields(tx, &conflict.entity_id, &merged, actor_platform, actor_device_id, rev, now)?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&merged, rev, actor_device_id), now)?;
        }
        TrainingEntityType::Workout => {
            let p: WorkoutUpsertPayload = serde_json::from_value(val.clone())
                .context("parsing workout payload for tombstone resolution")?;
            let mut merged = pre_snap;
            for (k, v) in workout_payload_to_patch(&p) {
                merged.insert(k, v);
            }
            persist_workout_fields(tx, &conflict.entity_id, &merged, actor_platform, actor_device_id, rev, now)?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&merged, rev, actor_device_id), now)?;
        }
        TrainingEntityType::Set => {
            let p: SetUpsertPayload = serde_json::from_value(val.clone())
                .context("parsing set payload for tombstone resolution")?;
            // If parent workout was tombstoned, restore parent workout first so FK and live state stay consistent.
            if load_tombstone(tx, TrainingEntityType::Workout, &p.workout_id)?.is_some() {
                tx.execute(
                    "DELETE FROM training_tombstones WHERE entity_type = 'workout' AND entity_id = ?1",
                    [&p.workout_id],
                )?;
                tx.execute(
                    "UPDATE training_workouts SET is_deleted = 0, revision = ?1, updated_at = ?2 WHERE id = ?3",
                    params![rev, now, &p.workout_id],
                )?;
            }
            let mut merged = pre_snap;
            merged.remove("workout_id");
            for (k, v) in set_payload_to_patch(&p) {
                merged.insert(k, v);
            }
            persist_set_fields(
                tx,
                &conflict.entity_id,
                &p.workout_id,
                &merged,
                actor_platform,
                actor_device_id,
                rev,
                now,
            )?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&merged, rev, actor_device_id), now)?;
        }
        TrainingEntityType::Preference => {
            let (scope, pref_key) = split_preference_entity_id(&conflict.entity_id)?;
            let pref_val = val.get("value").cloned().unwrap_or_else(|| val.clone());
            let mut fields = Map::new();
            fields.insert("value".into(), pref_val);
            persist_preference_fields(tx, scope, pref_key, &fields, actor_platform, actor_device_id, rev, now)?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&fields, rev, actor_device_id), now)?;
        }
        TrainingEntityType::Review => {
            let p: ReviewUpsertPayload = serde_json::from_value(val.clone())
                .context("parsing review payload for tombstone resolution")?;
            if let Some(Some(ref wid)) = p.training_workout_id {
                if load_tombstone(tx, TrainingEntityType::Workout, wid)?.is_some() {
                    tx.execute(
                        "DELETE FROM training_tombstones WHERE entity_type = 'workout' AND entity_id = ?1",
                        [wid],
                    )?;
                    tx.execute(
                        "UPDATE training_workouts SET is_deleted = 0, revision = ?1, updated_at = ?2 WHERE id = ?3",
                        params![rev, now, wid],
                    )?;
                }
            }
            let mut merged = pre_snap;
            for (k, v) in review_payload_to_patch(&p) {
                merged.insert(k, v);
            }
            persist_review_fields(tx, &conflict.entity_id, &merged, actor_platform, actor_device_id, rev, now)?;
            save_entity_revision_meta(tx, entity_type, &conflict.entity_id, &make_initial_meta(&merged, rev, actor_device_id), now)?;
        }
        TrainingEntityType::TriageDecision => {
            bail!("triage decisions cannot be tombstoned");
        }
        TrainingEntityType::DayPlanOverride => {
            validate_day_plan_date(&conflict.entity_id)?;
            let resolved_kind = val
                .as_str()
                .map(ToString::to_string)
                .or_else(|| {
                    val.get("day_plan_kind")
                        .and_then(|v| v.as_str())
                        .map(ToString::to_string)
                })
                .or_else(|| {
                    val.get("kind")
                        .and_then(|v| v.as_str())
                        .map(ToString::to_string)
                })
                .or_else(|| {
                    pre_snap
                        .get("kind")
                        .and_then(|v| v.as_str())
                        .map(ToString::to_string)
                })
                .ok_or_else(|| anyhow!("missing day_plan_kind for tombstone resolution"))?;
            validate_day_plan_kind(&resolved_kind)?;
            let mut fields = Map::new();
            fields.insert("kind".into(), Value::String(resolved_kind));
            persist_day_plan_override_fields(
                tx,
                &conflict.entity_id,
                &fields,
                actor_platform,
                actor_device_id,
                rev,
                now,
            )?;
            save_entity_revision_meta(
                tx,
                entity_type,
                &conflict.entity_id,
                &make_initial_meta(&fields, rev, actor_device_id),
                now,
            )?;
        }
    }
    Ok(())
}

/// Pulls all training + triage deltas strictly newer than `since_revision`, along with
/// ALL currently open conflicts (and conflicts resolved after `since_revision`) so every
/// synced phone observes the exact same accepted state and conflict set.
pub fn pull_training_delta(db: &Database, since_revision: i64) -> Result<TrainingSyncPullResponse> {
    let tx = db.conn().unchecked_transaction()?;
    let mut batch = LazyBatchRevision::new(&tx, Utc::now().to_rfc3339())?;
    cleanup_preferences(&tx, &mut batch)?;
    tx.commit()?;
    let current_revision = current_vault_revision(db)?;
    let conn = db.conn();

    let workouts = {
        let mut stmt = conn.prepare(
            "SELECT id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
                    prepared_set_json, rest_started_at, rest_until,
                    source_platform, source_device_id, origin_record_id, revision, updated_at
             FROM training_workouts
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(WorkoutRecord {
                id: r.get(0)?,
                status: r.get(1)?,
                gym_id: r.get(2)?,
                split: r.get(3)?,
                minutes: r.get(4)?,
                plan: parse_json_str(&r.get::<_, String>(5)?, json!({})),
                started_at: r.get(6)?,
                finished_at: r.get(7)?,
                prepared_set: r
                    .get::<_, Option<String>>(8)?
                    .map(|s| parse_json_str(&s, Value::Null)),
                rest_started_at: r.get(9)?,
                rest_until: r.get(10)?,
                source_platform: r.get(11)?,
                source_device_id: r.get(12)?,
                origin_record_id: r.get(13)?,
                revision: r.get(14)?,
                updated_at: r.get(15)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let sets = {
        let mut stmt = conn.prepare(
            "SELECT id, workout_id, completed_index, exercise, load, reps, is_warmup,
                    reps_in_reserve, logged_at, source_platform, source_device_id, revision, updated_at
             FROM training_sets
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, workout_id ASC, completed_index ASC, id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(SetRecord {
                id: r.get(0)?,
                workout_id: r.get(1)?,
                completed_index: r.get(2)?,
                exercise: r.get(3)?,
                load: r.get(4)?,
                reps: r.get(5)?,
                is_warmup: r.get::<_, i64>(6)? != 0,
                reps_in_reserve: r.get(7)?,
                logged_at: r.get(8)?,
                source_platform: r.get(9)?,
                source_device_id: r.get(10)?,
                revision: r.get(11)?,
                updated_at: r.get(12)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let routines = {
        let mut stmt = conn.prepare(
            "SELECT id, name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
                    source_platform, source_device_id, revision, updated_at
             FROM training_routines
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(RoutineRecord {
                id: r.get(0)?,
                name: r.get(1)?,
                split: r.get(2)?,
                minutes: r.get(3)?,
                unit: r.get(4)?,
                source_gym_name: r.get(5)?,
                default_mode: r.get(6)?,
                lifts: parse_json_str(&r.get::<_, String>(7)?, json!([])),
                source_platform: r.get(8)?,
                source_device_id: r.get(9)?,
                revision: r.get(10)?,
                updated_at: r.get(11)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let gyms = {
        let mut stmt = conn.prepare(
            "SELECT id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                    single_dumbbell, bar_plates_json, bar_plate_pairs_json,
                    use_plate_increments, custom_ranges_json,
                    source_platform, source_device_id, revision, updated_at
             FROM training_gyms
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(GymRecord {
                id: r.get(0)?,
                name: r.get(1)?,
                unit: r.get(2)?,
                equipment: parse_json_str(&r.get::<_, String>(3)?, json!([])),
                bar_range: parse_json_str(&r.get::<_, String>(4)?, json!({})),
                dumbbell_range: parse_json_str(&r.get::<_, String>(5)?, json!({})),
                single_dumbbell: r.get::<_, Option<i64>>(6)?.map(|n| n != 0),
                bar_plates: r
                    .get::<_, Option<String>>(7)?
                    .map(|s| parse_json_str(&s, Value::Null)),
                bar_plate_pairs: r
                    .get::<_, Option<String>>(8)?
                    .map(|s| parse_json_str(&s, Value::Null)),
                use_plate_increments: r.get::<_, Option<i64>>(9)?.map(|n| n != 0),
                custom_ranges: r
                    .get::<_, Option<String>>(10)?
                    .map(|s| parse_json_str(&s, Value::Null)),
                source_platform: r.get(11)?,
                source_device_id: r.get(12)?,
                revision: r.get(13)?,
                updated_at: r.get(14)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let preferences = {
        let mut stmt = conn.prepare(
            "SELECT scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
             FROM training_preferences
             WHERE revision > ?1
             ORDER BY revision ASC, scope ASC, pref_key ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(PreferenceRecord {
                scope: r.get(0)?,
                pref_key: r.get(1)?,
                value: parse_json_str(&r.get::<_, String>(2)?, Value::Null),
                source_platform: r.get(3)?,
                source_device_id: r.get(4)?,
                revision: r.get(5)?,
                updated_at: r.get(6)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let reviews = {
        let mut stmt = conn.prepare(
            "SELECT review_id, target_kind, training_workout_id, ecosystem, external_workout_id,
                    review_namespace, opaque_key_hash, split, custom_muscles_json,
                    effort, feelings_json, notes, source_platform, source_device_id, revision, updated_at
             FROM training_reviews
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, review_id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(ReviewRecord {
                review_id: r.get(0)?,
                target_kind: r.get(1)?,
                training_workout_id: r.get(2)?,
                ecosystem: r.get(3)?,
                external_workout_id: r.get(4)?,
                review_namespace: r.get(5)?,
                opaque_key_hash: r.get(6)?,
                split: r.get(7)?,
                custom_muscles: parse_json_str(&r.get::<_, String>(8)?, json!([])),
                effort: r.get(9)?,
                feelings: parse_json_str(&r.get::<_, String>(10)?, json!({})),
                notes: r.get(11)?,
                source_platform: r.get(12)?,
                source_device_id: r.get(13)?,
                revision: r.get(14)?,
                updated_at: r.get(15)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let triage_decisions = {
        let mut stmt = conn.prepare(
            "SELECT pair_key, ios_workout_id, android_workout_id, decision,
                    vault_revision, decided_by_device_id, updated_at
             FROM triage_decision_log
             WHERE vault_revision > ?1
             ORDER BY vault_revision ASC, pair_key ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(TriageDecisionRecord {
                pair_key: r.get(0)?,
                ios_workout_id: r.get(1)?,
                android_workout_id: r.get(2)?,
                decision: r.get(3)?,
                vault_revision: r.get(4)?,
                decided_by_device_id: r.get(5)?,
                updated_at: r.get(6)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let day_plan_overrides = {
        let mut stmt = conn.prepare(
            "SELECT date, kind, source_platform, source_device_id, revision, updated_at
             FROM training_day_plan_overrides
             WHERE is_deleted = 0 AND revision > ?1
             ORDER BY revision ASC, date ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(DayPlanOverrideRecord {
                date: r.get(0)?,
                kind: r.get(1)?,
                source_platform: r.get(2)?,
                source_device_id: r.get(3)?,
                revision: r.get(4)?,
                updated_at: r.get(5)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let tombstones = {
        let mut stmt = conn.prepare(
            "SELECT entity_type, entity_id, deleted_revision, deleted_by_device_id,
                    pre_delete_snapshot_json, deleted_at
             FROM training_tombstones
             WHERE deleted_revision > ?1
             ORDER BY deleted_revision ASC, entity_type ASC, entity_id ASC",
        )?;
        let rows = stmt.query_map([since_revision], |r| {
            Ok(TombstoneRecord {
                entity_type: r.get(0)?,
                entity_id: r.get(1)?,
                deleted_revision: r.get(2)?,
                deleted_by_device_id: r.get(3)?,
                pre_delete_snapshot: parse_json_str(&r.get::<_, String>(4)?, json!({})),
                deleted_at: r.get(5)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let open_conflicts = {
        let mut stmt = conn.prepare(&format!(
            "SELECT {CONFLICT_SELECT_COLS} FROM sync_conflicts
             WHERE status = 'open'
             ORDER BY created_at ASC, conflict_id ASC"
        ))?;
        let rows = stmt.query_map([], parse_conflict_row)?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    let resolved_conflicts = {
        let mut stmt = conn.prepare(&format!(
            "SELECT {CONFLICT_SELECT_COLS} FROM sync_conflicts
             WHERE status != 'open' AND resolved_revision > ?1
             ORDER BY resolved_revision ASC, conflict_id ASC"
        ))?;
        let rows = stmt.query_map([since_revision], parse_conflict_row)?;
        rows.collect::<std::result::Result<Vec<_>, _>>()?
    };

    Ok(TrainingSyncPullResponse {
        current_revision,
        since_revision,
        workouts,
        sets,
        routines,
        gyms,
        preferences,
        reviews,
        triage_decisions,
        day_plan_overrides,
        tombstones,
        open_conflicts,
        resolved_conflicts,
    })
}

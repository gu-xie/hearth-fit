//! User-initiated full vault export (deterministic JSON snapshot of canonical views, raw health
//! records, Hearth Fit training data, and reconciliation/triage/conflict/tombstone state).
//!
//! Strictly excludes sensitive key material and credentials (`secrets`, `api_token_hash`,
//! `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, `master_key`).

use crate::db::Database;
use crate::dedupe_bridge::{get_canonical_revision, load_dedupe_engine};
use anyhow::{bail, Context, Result};
use chrono::Utc;
use hearth_dedupe::{
    CanonicalSleepEntry, CanonicalWorkout, EngineStateSnapshot, OrphanedReview,
    ReconciledPassiveInterval, TriageItem,
};
use rand::rngs::OsRng;
use rand::RngCore;
use rusqlite::Connection;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::Path;

pub const FULL_EXPORT_FORMAT_VERSION: u32 = 1;
pub const FULL_EXPORT_KIND: &str = "full_vault_export";

mod engine_state_json {
    use crate::dedupe_bridge::{deserialize_engine_snapshot, serialize_engine_snapshot};
    use hearth_dedupe::EngineStateSnapshot;
    use serde::{de, ser, Deserialize, Deserializer, Serialize, Serializer};

    pub fn serialize<S>(snapshot: &EngineStateSnapshot, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: Serializer,
    {
        let raw = serialize_engine_snapshot(snapshot).map_err(ser::Error::custom)?;
        let value: serde_json::Value = serde_json::from_str(&raw).map_err(ser::Error::custom)?;
        value.serialize(serializer)
    }

    pub fn deserialize<'de, D>(deserializer: D) -> Result<EngineStateSnapshot, D::Error>
    where
        D: Deserializer<'de>,
    {
        let value = serde_json::Value::deserialize(deserializer)?;
        let raw = serde_json::to_string(&value).map_err(de::Error::custom)?;
        deserialize_engine_snapshot(&raw).map_err(de::Error::custom)
    }
}

/// Safe device metadata exported in [`FullVaultExport`].
/// Never includes `api_token_hash` or `e2ee_public_key_hex`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportDevice {
    pub id: String,
    pub ecosystem: String,
    pub device_tier: String,
    pub display_name: String,
    pub watch_name: Option<String>,
    pub hardware_match_hints: Value,
    pub revoked_at: Option<String>,
    pub last_ack_at: Option<String>,
    pub created_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportPolicyVersion {
    pub version: i64,
    pub primary_watch_id: String,
    pub effective_from: String,
    pub created_at: String,
    pub note: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawWorkout {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    pub originating_app: Option<String>,
    pub device_kind: String,
    pub raw_activity_type: String,
    pub canonical_subtype: String,
    pub is_indoor: bool,
    pub title: String,
    pub start_time: String,
    pub end_time: String,
    pub start_zone_offset_sec: i32,
    pub end_zone_offset_sec: i32,
    pub elapsed_duration_sec: i64,
    pub active_duration_sec: i64,
    pub reported_distance_m: Option<f64>,
    pub gps_distance_m: Option<f64>,
    pub active_calories_kcal: Option<f64>,
    pub total_calories_kcal: Option<f64>,
    pub avg_hr_bpm: Option<f64>,
    pub max_hr_bpm: Option<f64>,
    pub elevation_gain_m: Option<f64>,
    pub route_status: String,
    pub route_revision: i64,
    pub source_route_revision: i64,
    pub sync_version: i64,
    pub source_revision: i64,
    pub is_deleted: bool,
    pub ingested_at: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_display_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub resolved_calories_kcal: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub calories_kind: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub calories_label: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub hr_zones_json: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportWorkoutStream {
    pub workout_id: String,
    pub hr_samples: Value,
    pub gps_points: Value,
    pub splits: Value,
    pub pause_intervals: Value,
    pub route_revision: i64,
    pub stream_sha256: String,
    pub updated_at: String,
}

fn default_device_kind() -> String {
    "unknown".to_string()
}

fn default_metadata_object() -> Value {
    serde_json::json!({})
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawActivitySample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    pub device_tier: String,
    #[serde(default = "default_device_kind")]
    pub device_kind: String,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub metric_type: String,
    pub start_time: String,
    pub end_time: String,
    pub start_zone_offset_sec: i32,
    pub end_zone_offset_sec: i32,
    pub tz_name: Option<String>,
    pub int_value: Option<i64>,
    pub real_value: Option<f64>,
    #[serde(default)]
    pub unit: Option<String>,
    pub recording_method: String,
    #[serde(default = "default_metadata_object")]
    pub metadata: Value,
    pub source_revision: i64,
    pub is_deleted: bool,
    pub ingested_at: String,
    #[serde(default)]
    pub updated_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawHrSample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub workout_origin_id: Option<String>,
    pub device_id: String,
    #[serde(default = "default_device_kind")]
    pub device_kind: String,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub sample_time: String,
    pub bpm: f64,
    #[serde(default)]
    pub zone_offset_sec: i32,
    #[serde(default)]
    pub tz_name: Option<String>,
    #[serde(default = "default_metadata_object")]
    pub metadata: Value,
    #[serde(default = "default_source_revision")]
    pub source_revision: i64,
    pub is_deleted: bool,
    pub ingested_at: String,
    #[serde(default)]
    pub updated_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawSleepSession {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub start_offset_supplied: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub end_offset_supplied: Option<bool>,
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    pub device_kind: String,
    pub originating_app: Option<String>,
    pub start_ms: i64,
    pub end_ms: i64,
    #[serde(default)]
    pub start_zone_offset_sec: i32,
    #[serde(default)]
    pub end_zone_offset_sec: i32,
    #[serde(default)]
    pub tz_name: Option<String>,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    pub stages: Value,
    pub source_revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawVitalSample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    #[serde(default = "default_device_kind")]
    pub device_kind: String,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub metric_type: String,
    pub value_kind: String,
    pub value: f64,
    #[serde(default)]
    pub secondary_value: Option<f64>,
    pub unit: String,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    #[serde(default)]
    pub end_at_ms: Option<i64>,
    #[serde(default)]
    pub zone_offset_sec: i32,
    #[serde(default)]
    pub tz_name: Option<String>,
    pub recording_method: String,
    #[serde(default = "default_metadata_object")]
    pub metadata: Value,
    #[serde(default = "default_source_revision")]
    pub source_revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawBodySample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    #[serde(default = "default_device_kind")]
    pub device_kind: String,
    #[serde(default)]
    pub originating_app: Option<String>,
    pub metric_type: String,
    pub value_kind: String,
    pub value: f64,
    #[serde(default)]
    pub secondary_value: Option<f64>,
    pub unit: String,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    #[serde(default)]
    pub zone_offset_sec: i32,
    #[serde(default)]
    pub tz_name: Option<String>,
    pub recording_method: String,
    #[serde(default = "default_metadata_object")]
    pub metadata: Value,
    #[serde(default = "default_source_revision")]
    pub source_revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

fn default_source_revision() -> i64 {
    1
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawHrvSample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    pub device_kind: String,
    pub originating_app: Option<String>,
    pub method: String,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    pub value_ms: f64,
    #[serde(default = "default_source_revision")]
    pub source_revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportRawRhrSample {
    pub id: String,
    pub ecosystem: String,
    pub origin_record_id: String,
    pub device_id: String,
    pub device_kind: String,
    pub originating_app: Option<String>,
    pub recorded_date: String,
    pub recorded_at_ms: i64,
    pub bpm: f64,
    #[serde(default = "default_source_revision")]
    pub source_revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingGym {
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
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingRoutine {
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
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingWorkout {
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
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingSet {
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
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingPreference {
    pub scope: String,
    pub pref_key: String,
    pub value: Value,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingReview {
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
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportHealthKitWorkoutLink {
    pub ecosystem: String,
    pub external_workout_id: String,
    pub canonical_workout_id: String,
    pub raw_workout_id: Option<String>,
    pub training_workout_id: Option<String>,
    pub link_source: String,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportTrainingDayPlanOverride {
    pub date: String,
    pub kind: String,
    pub source_platform: String,
    pub source_device_id: String,
    pub revision: i64,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportWorkoutPair {
    pub id: String,
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub match_status: String,
    pub overlap_a_ratio: f64,
    pub overlap_b_ratio: f64,
    pub reason: String,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportManualUnpairRule {
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub reason: String,
    pub created_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportComparisonReport {
    pub pair_id: String,
    pub algo_version: String,
    pub ios_sync_version: i64,
    pub android_sync_version: i64,
    pub route_revision: i64,
    pub summary: Value,
    pub hr_analysis: Value,
    pub gps_analysis: Value,
    pub splits: Value,
    pub computed_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportMirrorComponent {
    pub id: String,
    pub target_id: String,
    pub component_kind: String,
    pub sync_identifier: String,
    pub destination_record_type: String,
    pub destination_local_id: Option<String>,
    pub desired_revision: i64,
    pub applied_revision: i64,
    pub content_hash: String,
    pub is_deleted: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportTombstone {
    pub ecosystem: String,
    pub entity_type: String,
    pub origin_record_id: String,
    pub classification: String,
    pub revision: i64,
    pub deleted_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportTrainingTombstone {
    pub entity_type: String,
    pub entity_id: String,
    pub deleted_revision: i64,
    pub deleted_by_device_id: String,
    pub pre_delete_snapshot: Value,
    pub deleted_at: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportHealthSampleTombstone {
    pub ecosystem: String,
    pub entity_type: String,
    pub origin_record_id: String,
    pub revision: i64,
    pub deleted_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportCanonicalTriageDecision {
    pub target_key: String,
    pub decision_id: String,
    pub action: Value,
    pub decided_by_device_id: String,
    pub base_revision: i64,
    pub applied_revision: i64,
    pub status: String,
    pub decided_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportCanonicalTriageConflict {
    pub conflict_id: String,
    pub target_key: String,
    pub base_revision: i64,
    pub proposal_a_device_id: String,
    pub proposal_a_mutation_id: String,
    pub proposal_a_action: Value,
    pub proposal_a_decided_at: String,
    pub proposal_b_device_id: String,
    pub proposal_b_mutation_id: String,
    pub proposal_b_action: Value,
    pub proposal_b_decided_at: String,
    pub status: String,
    pub resolved_action: Option<Value>,
    pub resolved_by_device_id: Option<String>,
    pub created_revision: i64,
    pub resolved_revision: Option<i64>,
    pub created_at: String,
    pub resolved_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportTriageDecisionLogEntry {
    pub pair_key: String,
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub decision: String,
    pub vault_revision: i64,
    pub decided_by_device_id: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportSyncConflict {
    pub conflict_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub field_name: String,
    pub conflict_kind: String,
    pub base_revision: i64,
    pub accepted_revision: i64,
    pub accepted_value: Value,
    pub accepted_by_device_id: String,
    pub incoming_value: Value,
    pub incoming_by_device_id: String,
    pub incoming_mutation_id: String,
    pub status: String,
    pub resolved_value: Option<Value>,
    pub resolved_by_device_id: Option<String>,
    pub resolved_revision: Option<i64>,
    pub created_at: String,
    pub resolved_at: Option<String>,
}

/// Complete user-initiated export of all Vault health, training, reconciliation, and metadata
/// records in deterministic order, excluding all secrets and authentication credentials.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FullVaultExport {
    pub format_version: u32,
    pub export_kind: String,
    pub schema_version: i64,
    pub canonical_revision: i64,
    pub exported_at: String,
    pub counts: BTreeMap<String, usize>,

    pub devices: Vec<ExportDevice>,
    pub policy_versions: Vec<ExportPolicyVersion>,

    // Canonical reconciled views
    pub canonical_workouts: Vec<CanonicalWorkout>,
    pub reconciled_passive_intervals: Vec<ReconciledPassiveInterval>,
    pub reconciled_sleep_sessions: Vec<CanonicalSleepEntry>,
    pub canonical_triage_items: Vec<TriageItem>,
    pub orphaned_reviews: Vec<OrphanedReview>,

    // Raw health records
    pub raw_workouts: Vec<ExportRawWorkout>,
    pub workout_streams: Vec<ExportWorkoutStream>,
    pub raw_activity_samples: Vec<ExportRawActivitySample>,
    pub raw_hr_samples: Vec<ExportRawHrSample>,
    pub raw_sleep_sessions: Vec<ExportRawSleepSession>,
    pub raw_hrv_samples: Vec<ExportRawHrvSample>,
    pub raw_rhr_samples: Vec<ExportRawRhrSample>,
    #[serde(default)]
    pub raw_vital_samples: Vec<ExportRawVitalSample>,
    #[serde(default)]
    pub raw_body_samples: Vec<ExportRawBodySample>,

    // Hearth Fit training data
    pub training_gyms: Vec<ExportTrainingGym>,
    pub training_routines: Vec<ExportTrainingRoutine>,
    pub training_workouts: Vec<ExportTrainingWorkout>,
    pub training_sets: Vec<ExportTrainingSet>,
    pub training_preferences: Vec<ExportTrainingPreference>,
    pub training_reviews: Vec<ExportTrainingReview>,
    pub healthkit_workout_links: Vec<ExportHealthKitWorkoutLink>,
    #[serde(default)]
    pub training_day_plan_overrides: Vec<ExportTrainingDayPlanOverride>,

    // Reconciliation, triage, conflict, mirror & tombstone state
    #[serde(with = "engine_state_json")]
    pub dedupe_engine_state: EngineStateSnapshot,
    pub workout_pairs: Vec<ExportWorkoutPair>,
    pub manual_unpair_rules: Vec<ExportManualUnpairRule>,
    pub comparison_reports: Vec<ExportComparisonReport>,
    pub mirror_components: Vec<ExportMirrorComponent>,
    pub tombstones: Vec<ExportTombstone>,
    #[serde(default)]
    pub training_tombstones: Vec<ExportTrainingTombstone>,
    #[serde(default)]
    pub health_sample_tombstones: Vec<ExportHealthSampleTombstone>,
    pub canonical_triage_decisions: Vec<ExportCanonicalTriageDecision>,
    pub canonical_triage_conflicts: Vec<ExportCanonicalTriageConflict>,
    pub triage_decision_log: Vec<ExportTriageDecisionLogEntry>,
    pub sync_conflicts: Vec<ExportSyncConflict>,
}

fn table_exists(conn: &Connection, table: &str) -> Result<bool> {
    let exists: bool = conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1)",
        [table],
        |r| r.get(0),
    )?;
    Ok(exists)
}

fn column_exists(conn: &Connection, table: &str, column: &str) -> Result<bool> {
    let query = format!(
        "SELECT EXISTS(SELECT 1 FROM pragma_table_info('{}') WHERE name = ?1)",
        table.replace('\'', "''")
    );
    let exists: bool = conn.query_row(&query, [column], |r| r.get(0))?;
    Ok(exists)
}

fn parse_json_or_string(raw: String) -> Value {
    serde_json::from_str(&raw).unwrap_or(Value::String(raw))
}

fn unique_temp_suffix() -> String {
    let mut rand_bytes = [0u8; 8];
    OsRng.fill_bytes(&mut rand_bytes);
    format!("{}-{}", std::process::id(), hex::encode(rand_bytes))
}

/// Builds a complete, deterministically ordered [`FullVaultExport`] from `db`.
///
/// Never exports `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`,
/// `owner_token`, or `master_key`.
pub fn export_full_vault(db: &Database) -> Result<FullVaultExport> {
    let conn = db.conn();
    let schema_version = db.schema_version()?;
    let canonical_revision = get_canonical_revision(db)?;

    let engine = load_dedupe_engine(db)?;
    let dedupe_engine_state = engine.state_snapshot().clone();
    let canonical_workouts = engine.canonical_workouts().to_vec();
    let reconciled_passive_intervals =
        crate::dedupe_bridge::passive_intervals(db, &dedupe_engine_state, None)?;
    let reconciled_sleep_sessions = engine.reconcile_sleep();
    let canonical_triage_items = engine.triage_items().to_vec();
    let orphaned_reviews: Vec<OrphanedReview> = dedupe_engine_state
        .orphaned_reviews
        .values()
        .cloned()
        .collect();

    let devices = query_devices(conn)?;
    let policy_versions = query_policy_versions(conn)?;

    let raw_workouts = query_raw_workouts(conn)?;
    let workout_streams = query_workout_streams(conn)?;
    let raw_activity_samples = query_raw_activity_samples(conn)?;
    let raw_hr_samples = query_raw_hr_samples(conn)?;
    let raw_sleep_sessions = query_raw_sleep_sessions(conn)?;
    let raw_hrv_samples = query_raw_hrv_samples(conn)?;
    let raw_rhr_samples = query_raw_rhr_samples(conn)?;
    let raw_vital_samples = query_raw_vital_samples(conn)?;
    let raw_body_samples = query_raw_body_samples(conn)?;

    let training_gyms = query_training_gyms(conn)?;
    let training_routines = query_training_routines(conn)?;
    let training_workouts = query_training_workouts(conn)?;
    let training_sets = query_training_sets(conn)?;
    let training_preferences = query_training_preferences(conn)?;
    let training_reviews = query_training_reviews(conn)?;
    let healthkit_workout_links = query_healthkit_workout_links(conn)?;
    let training_day_plan_overrides = query_training_day_plan_overrides(conn)?;

    let workout_pairs = query_workout_pairs(conn)?;
    let manual_unpair_rules = query_manual_unpair_rules(conn)?;
    let comparison_reports = query_comparison_reports(conn)?;
    let mirror_components = query_mirror_components(conn)?;
    let tombstones = query_tombstones(conn)?;
    let training_tombstones = query_training_tombstones(conn)?;
    let health_sample_tombstones = query_health_sample_tombstones(conn)?;
    let canonical_triage_decisions = query_canonical_triage_decisions(conn)?;
    let canonical_triage_conflicts = query_canonical_triage_conflicts(conn)?;
    let triage_decision_log = query_triage_decision_log(conn)?;
    let sync_conflicts = query_sync_conflicts(conn)?;

    let mut counts = BTreeMap::new();
    counts.insert("devices".to_string(), devices.len());
    counts.insert("policy_versions".to_string(), policy_versions.len());
    counts.insert("canonical_workouts".to_string(), canonical_workouts.len());
    counts.insert(
        "reconciled_passive_intervals".to_string(),
        reconciled_passive_intervals.len(),
    );
    counts.insert(
        "reconciled_sleep_sessions".to_string(),
        reconciled_sleep_sessions.len(),
    );
    counts.insert(
        "canonical_triage_items".to_string(),
        canonical_triage_items.len(),
    );
    counts.insert("orphaned_reviews".to_string(), orphaned_reviews.len());
    counts.insert("raw_workouts".to_string(), raw_workouts.len());
    counts.insert("workout_streams".to_string(), workout_streams.len());
    counts.insert(
        "raw_activity_samples".to_string(),
        raw_activity_samples.len(),
    );
    counts.insert("raw_hr_samples".to_string(), raw_hr_samples.len());
    counts.insert("raw_sleep_sessions".to_string(), raw_sleep_sessions.len());
    counts.insert("raw_hrv_samples".to_string(), raw_hrv_samples.len());
    counts.insert("raw_rhr_samples".to_string(), raw_rhr_samples.len());
    counts.insert("raw_vital_samples".to_string(), raw_vital_samples.len());
    counts.insert("raw_body_samples".to_string(), raw_body_samples.len());
    counts.insert("training_gyms".to_string(), training_gyms.len());
    counts.insert("training_routines".to_string(), training_routines.len());
    counts.insert("training_workouts".to_string(), training_workouts.len());
    counts.insert("training_sets".to_string(), training_sets.len());
    counts.insert(
        "training_preferences".to_string(),
        training_preferences.len(),
    );
    counts.insert("training_reviews".to_string(), training_reviews.len());
    counts.insert(
        "healthkit_workout_links".to_string(),
        healthkit_workout_links.len(),
    );
    counts.insert(
        "training_day_plan_overrides".to_string(),
        training_day_plan_overrides.len(),
    );
    counts.insert("workout_pairs".to_string(), workout_pairs.len());
    counts.insert("manual_unpair_rules".to_string(), manual_unpair_rules.len());
    counts.insert("comparison_reports".to_string(), comparison_reports.len());
    counts.insert("mirror_components".to_string(), mirror_components.len());
    counts.insert("tombstones".to_string(), tombstones.len());
    counts.insert("training_tombstones".to_string(), training_tombstones.len());
    counts.insert(
        "health_sample_tombstones".to_string(),
        health_sample_tombstones.len(),
    );
    counts.insert(
        "canonical_triage_decisions".to_string(),
        canonical_triage_decisions.len(),
    );
    counts.insert(
        "canonical_triage_conflicts".to_string(),
        canonical_triage_conflicts.len(),
    );
    counts.insert("triage_decision_log".to_string(), triage_decision_log.len());
    counts.insert("sync_conflicts".to_string(), sync_conflicts.len());

    Ok(FullVaultExport {
        format_version: FULL_EXPORT_FORMAT_VERSION,
        export_kind: FULL_EXPORT_KIND.to_string(),
        schema_version,
        canonical_revision,
        exported_at: Utc::now().to_rfc3339(),
        counts,
        devices,
        policy_versions,
        canonical_workouts,
        reconciled_passive_intervals,
        reconciled_sleep_sessions,
        canonical_triage_items,
        orphaned_reviews,
        raw_workouts,
        workout_streams,
        raw_activity_samples,
        raw_hr_samples,
        raw_sleep_sessions,
        raw_hrv_samples,
        raw_rhr_samples,
        raw_vital_samples,
        raw_body_samples,
        training_gyms,
        training_routines,
        training_workouts,
        training_sets,
        training_preferences,
        training_reviews,
        healthkit_workout_links,
        training_day_plan_overrides,
        dedupe_engine_state,
        workout_pairs,
        manual_unpair_rules,
        comparison_reports,
        mirror_components,
        tombstones,
        training_tombstones,
        health_sample_tombstones,
        canonical_triage_decisions,
        canonical_triage_conflicts,
        triage_decision_log,
        sync_conflicts,
    })
}

fn create_restricted_staging_file(path: &Path) -> Result<fs::File> {
    let mut open_opts = OpenOptions::new();
    open_opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        open_opts.mode(0o600);
    }
    open_opts
        .open(path)
        .with_context(|| format!("creating 0600 staging export file {}", path.display()))
}

/// Exports the full vault as pretty-printed JSON atomically to `out_path` without overwriting an
/// existing file. Use [`write_full_vault_export_with_options`] with `allow_overwrite = true` to
/// explicitly confirm replacing an existing export file.
pub fn write_full_vault_export(db: &Database, out_path: &Path) -> Result<FullVaultExport> {
    write_full_vault_export_with_options(db, out_path, false)
}

/// Exports the full vault as pretty-printed JSON atomically to `out_path`.
///
/// Security & safety invariants:
/// - Refuses to overwrite an existing file (or symlink) at `out_path` unless `allow_overwrite` is
///   `true`.
/// - Creates the staging file with `0600` permissions on Unix (`OpenOptionsExt::mode(0o600)` +
///   `create_new(true)`) *before* writing any plaintext bytes.
/// - Commits atomically via `hard_link` + unlink when `allow_overwrite` is `false` (preventing
///   TOCTOU silent overwrites) or `rename` when `allow_overwrite` is `true`.
pub fn write_full_vault_export_with_options(
    db: &Database,
    out_path: &Path,
    allow_overwrite: bool,
) -> Result<FullVaultExport> {
    if !allow_overwrite && fs::symlink_metadata(out_path).is_ok() {
        bail!(
            "export destination already exists at {}; refusing to overwrite without explicit confirmation (--force)",
            out_path.display()
        );
    }

    let export = export_full_vault(db)?;
    let mut bytes = serde_json::to_vec_pretty(&export)
        .context("serializing full vault export to pretty JSON")?;
    bytes.push(b'\n');

    if let Some(parent) = out_path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .with_context(|| format!("creating export parent dir {}", parent.display()))?;
        }
    }

    let staged = out_path.with_file_name(format!(
        "{}.staging-{}",
        out_path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("export.json"),
        unique_temp_suffix()
    ));

    let write_res = (|| -> Result<()> {
        let mut file = create_restricted_staging_file(&staged)?;
        file.write_all(&bytes)
            .with_context(|| format!("writing staging export file {}", staged.display()))?;
        file.sync_all()
            .with_context(|| format!("syncing staging export file {}", staged.display()))?;
        drop(file);

        if allow_overwrite {
            fs::rename(&staged, out_path).with_context(|| {
                format!("atomically committing export to {}", out_path.display())
            })?;
        } else {
            match fs::hard_link(&staged, out_path) {
                Ok(()) => {}
                Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => {
                    bail!(
                        "export destination already exists at {}; refusing to overwrite without explicit confirmation (--force)",
                        out_path.display()
                    );
                }
                Err(err) => {
                    return Err(err).with_context(|| {
                        format!(
                            "atomically committing export to {} without overwriting",
                            out_path.display()
                        )
                    });
                }
            }
            fs::remove_file(&staged)
                .with_context(|| format!("cleaning up staging export file {}", staged.display()))?;
        }
        Ok(())
    })();

    if write_res.is_err() {
        let _ = fs::remove_file(&staged);
    }
    write_res?;

    Ok(export)
}

fn query_devices(conn: &Connection) -> Result<Vec<ExportDevice>> {
    if !table_exists(conn, "devices")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, ecosystem, device_tier, display_name, watch_name,
                hardware_match_hints, revoked_at, last_ack_at, created_at
         FROM devices
         ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportDevice {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            device_tier: r.get(2)?,
            display_name: r.get(3)?,
            watch_name: r.get(4)?,
            hardware_match_hints: parse_json_or_string(r.get::<_, String>(5)?),
            revoked_at: r.get(6)?,
            last_ack_at: r.get(7)?,
            created_at: r.get(8)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying devices for full export")
}

fn query_policy_versions(conn: &Connection) -> Result<Vec<ExportPolicyVersion>> {
    if !table_exists(conn, "policy_versions")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT version, primary_watch_id, effective_from, created_at, note
         FROM policy_versions
         ORDER BY version ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportPolicyVersion {
            version: r.get(0)?,
            primary_watch_id: r.get(1)?,
            effective_from: r.get(2)?,
            created_at: r.get(3)?,
            note: r.get(4)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying policy_versions for full export")
}

fn query_raw_workouts(conn: &Connection) -> Result<Vec<ExportRawWorkout>> {
    if !table_exists(conn, "raw_workouts")? {
        return Ok(Vec::new());
    }
    let has_originating_app = column_exists(conn, "raw_workouts", "originating_app")?;
    let has_device_kind = column_exists(conn, "raw_workouts", "device_kind")?;
    let has_source_route_rev = column_exists(conn, "raw_workouts", "source_route_revision")?;
    let has_source_display = column_exists(conn, "raw_workouts", "source_display_name")?;
    let has_resolved_kcal = column_exists(conn, "raw_workouts", "resolved_calories_kcal")?;
    let has_cal_kind = column_exists(conn, "raw_workouts", "calories_kind")?;
    let has_cal_label = column_exists(conn, "raw_workouts", "calories_label")?;
    let has_hr_zones = column_exists(conn, "raw_workouts", "hr_zones_json")?;

    let orig_app_expr = if has_originating_app {
        "originating_app"
    } else {
        "NULL"
    };
    let dev_kind_expr = if has_device_kind {
        "device_kind"
    } else {
        "'unknown'"
    };
    let src_route_expr = if has_source_route_rev {
        "source_route_revision"
    } else {
        "route_revision"
    };
    let src_display_expr = if has_source_display {
        "source_display_name"
    } else {
        "NULL"
    };
    let resolved_kcal_expr = if has_resolved_kcal {
        "resolved_calories_kcal"
    } else {
        "NULL"
    };
    let cal_kind_expr = if has_cal_kind {
        "calories_kind"
    } else {
        "NULL"
    };
    let cal_label_expr = if has_cal_label {
        "calories_label"
    } else {
        "NULL"
    };
    let hr_zones_expr = if has_hr_zones {
        "hr_zones_json"
    } else {
        "NULL"
    };

    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, device_id, {orig_app_expr}, {dev_kind_expr},
                raw_activity_type, canonical_subtype, is_indoor, title, start_time, end_time,
                start_zone_offset_sec, end_zone_offset_sec, elapsed_duration_sec,
                active_duration_sec, reported_distance_m, gps_distance_m, active_calories_kcal,
                total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m, route_status,
                route_revision, {src_route_expr}, sync_version, source_revision, is_deleted,
                ingested_at, {src_display_expr}, {resolved_kcal_expr}, {cal_kind_expr},
                {cal_label_expr}, {hr_zones_expr}
         FROM raw_workouts
         ORDER BY start_time ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawWorkout {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            originating_app: r.get(4)?,
            device_kind: r.get(5)?,
            raw_activity_type: r.get(6)?,
            canonical_subtype: r.get(7)?,
            is_indoor: r.get::<_, i64>(8)? != 0,
            title: r.get(9)?,
            start_time: r.get(10)?,
            end_time: r.get(11)?,
            start_zone_offset_sec: r.get(12)?,
            end_zone_offset_sec: r.get(13)?,
            elapsed_duration_sec: r.get(14)?,
            active_duration_sec: r.get(15)?,
            reported_distance_m: r.get(16)?,
            gps_distance_m: r.get(17)?,
            active_calories_kcal: r.get(18)?,
            total_calories_kcal: r.get(19)?,
            avg_hr_bpm: r.get(20)?,
            max_hr_bpm: r.get(21)?,
            elevation_gain_m: r.get(22)?,
            route_status: r.get(23)?,
            route_revision: r.get(24)?,
            source_route_revision: r.get(25)?,
            sync_version: r.get(26)?,
            source_revision: r.get(27)?,
            is_deleted: r.get::<_, i64>(28)? != 0,
            ingested_at: r.get(29)?,
            source_display_name: r.get(30)?,
            resolved_calories_kcal: r.get(31)?,
            calories_kind: r.get(32)?,
            calories_label: r.get(33)?,
            hr_zones_json: r.get(34)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_workouts for full export")
}

fn query_workout_streams(conn: &Connection) -> Result<Vec<ExportWorkoutStream>> {
    if !table_exists(conn, "workout_streams")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT workout_id, hr_samples_json, gps_points_json, splits_json,
                pause_intervals_json, route_revision, stream_sha256, updated_at
         FROM workout_streams
         ORDER BY workout_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportWorkoutStream {
            workout_id: r.get(0)?,
            hr_samples: parse_json_or_string(r.get::<_, String>(1)?),
            gps_points: parse_json_or_string(r.get::<_, String>(2)?),
            splits: parse_json_or_string(r.get::<_, String>(3)?),
            pause_intervals: parse_json_or_string(r.get::<_, String>(4)?),
            route_revision: r.get(5)?,
            stream_sha256: r.get(6)?,
            updated_at: r.get(7)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying workout_streams for full export")
}

fn query_raw_activity_samples(conn: &Connection) -> Result<Vec<ExportRawActivitySample>> {
    if !table_exists(conn, "raw_activity_samples")? {
        return Ok(Vec::new());
    }
    let dev_kind_expr = if column_exists(conn, "raw_activity_samples", "device_kind")? {
        "device_kind"
    } else {
        "'unknown'"
    };
    let orig_app_expr = if column_exists(conn, "raw_activity_samples", "originating_app")? {
        "originating_app"
    } else {
        "NULL"
    };
    let unit_expr = if column_exists(conn, "raw_activity_samples", "unit")? {
        "unit"
    } else {
        "NULL"
    };
    let metadata_expr = if column_exists(conn, "raw_activity_samples", "metadata_json")? {
        "metadata_json"
    } else {
        "'{}'"
    };
    let updated_at_expr = if column_exists(conn, "raw_activity_samples", "updated_at")? {
        "CASE WHEN id GLOB 's3:*' THEN coalesce(updated_at,ingested_at) ELSE updated_at END"
    } else {
        "NULL"
    };
    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, device_id, device_tier, {dev_kind_expr},
                {orig_app_expr}, metric_type, start_time, end_time, start_zone_offset_sec,
                end_zone_offset_sec, tz_name, int_value, real_value, {unit_expr},
                recording_method, {metadata_expr}, source_revision, is_deleted, ingested_at,
                {updated_at_expr}
         FROM raw_activity_samples
         ORDER BY start_time ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawActivitySample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_tier: r.get(4)?,
            device_kind: r.get(5)?,
            originating_app: r.get(6)?,
            metric_type: r.get(7)?,
            start_time: r.get(8)?,
            end_time: r.get(9)?,
            start_zone_offset_sec: r.get(10)?,
            end_zone_offset_sec: r.get(11)?,
            tz_name: r.get(12)?,
            int_value: r.get(13)?,
            real_value: r.get(14)?,
            unit: r.get(15)?,
            recording_method: r.get(16)?,
            metadata: parse_json_or_string(r.get::<_, String>(17)?),
            source_revision: r.get(18)?,
            is_deleted: r.get::<_, i64>(19)? != 0,
            ingested_at: r.get(20)?,
            updated_at: r.get(21)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_activity_samples for full export")
}

fn query_raw_hr_samples(conn: &Connection) -> Result<Vec<ExportRawHrSample>> {
    if !table_exists(conn, "raw_hr_samples")? {
        return Ok(Vec::new());
    }
    let dev_kind_expr = if column_exists(conn, "raw_hr_samples", "device_kind")? {
        "device_kind"
    } else {
        "'unknown'"
    };
    let orig_app_expr = if column_exists(conn, "raw_hr_samples", "originating_app")? {
        "originating_app"
    } else {
        "NULL"
    };
    let zone_expr = if column_exists(conn, "raw_hr_samples", "zone_offset_sec")? {
        "zone_offset_sec"
    } else {
        "0"
    };
    let tz_expr = if column_exists(conn, "raw_hr_samples", "tz_name")? {
        "tz_name"
    } else {
        "NULL"
    };
    let metadata_expr = if column_exists(conn, "raw_hr_samples", "metadata_json")? {
        "metadata_json"
    } else {
        "'{}'"
    };
    let rev_expr = if column_exists(conn, "raw_hr_samples", "source_revision")? {
        "source_revision"
    } else {
        "1"
    };
    let updated_at_expr = if column_exists(conn, "raw_hr_samples", "updated_at")? {
        "CASE WHEN id GLOB 's3:*' THEN coalesce(updated_at,ingested_at) ELSE updated_at END"
    } else {
        "NULL"
    };
    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, workout_origin_id, device_id,
                {dev_kind_expr}, {orig_app_expr}, sample_time, bpm, {zone_expr}, {tz_expr},
                {metadata_expr}, {rev_expr}, is_deleted, ingested_at, {updated_at_expr}
         FROM raw_hr_samples
         ORDER BY sample_time ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawHrSample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            workout_origin_id: r.get(3)?,
            device_id: r.get(4)?,
            device_kind: r.get(5)?,
            originating_app: r.get(6)?,
            sample_time: r.get(7)?,
            bpm: r.get(8)?,
            zone_offset_sec: r.get(9)?,
            tz_name: r.get(10)?,
            metadata: parse_json_or_string(r.get::<_, String>(11)?),
            source_revision: r.get(12)?,
            is_deleted: r.get::<_, i64>(13)? != 0,
            ingested_at: r.get(14)?,
            updated_at: r.get(15)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_hr_samples for full export")
}

fn query_raw_sleep_sessions(conn: &Connection) -> Result<Vec<ExportRawSleepSession>> {
    if !table_exists(conn, "raw_sleep_sessions")? {
        return Ok(Vec::new());
    }
    let flags = if column_exists(conn, "raw_sleep_sessions", "start_offset_supplied")? {
        "start_offset_supplied, end_offset_supplied"
    } else {
        "NULL, NULL"
    };
    let start_zone_expr = if column_exists(conn, "raw_sleep_sessions", "start_zone_offset_sec")? {
        "start_zone_offset_sec"
    } else {
        "0"
    };
    let end_zone_expr = if column_exists(conn, "raw_sleep_sessions", "end_zone_offset_sec")? {
        "end_zone_offset_sec"
    } else {
        "0"
    };
    let tz_expr = if column_exists(conn, "raw_sleep_sessions", "tz_name")? {
        "tz_name"
    } else {
        "NULL"
    };
    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                start_ms, end_ms, {start_zone_expr}, {end_zone_expr}, {tz_expr},
                asleep_duration_ms, in_bed_duration_ms, stages_json,
                source_revision, is_deleted, updated_at, {flags}
         FROM raw_sleep_sessions
         ORDER BY start_ms ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawSleepSession {
            start_offset_supplied: r.get(17)?,
            end_offset_supplied: r.get(18)?,
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_kind: r.get(4)?,
            originating_app: r.get(5)?,
            start_ms: r.get(6)?,
            end_ms: r.get(7)?,
            start_zone_offset_sec: r.get(8)?,
            end_zone_offset_sec: r.get(9)?,
            tz_name: r.get(10)?,
            asleep_duration_ms: r.get(11)?,
            in_bed_duration_ms: r.get(12)?,
            stages: parse_json_or_string(r.get::<_, String>(13)?),
            source_revision: r.get(14)?,
            is_deleted: r.get::<_, i64>(15)? != 0,
            updated_at: r.get(16)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_sleep_sessions for full export")
}

fn query_raw_vital_samples(conn: &Connection) -> Result<Vec<ExportRawVitalSample>> {
    if !table_exists(conn, "raw_vital_samples")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, end_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
         FROM raw_vital_samples
         ORDER BY metric_type ASC, recorded_date ASC, recorded_at_ms ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawVitalSample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_kind: r.get(4)?,
            originating_app: r.get(5)?,
            metric_type: r.get(6)?,
            value_kind: r.get(7)?,
            value: r.get(8)?,
            secondary_value: r.get(9)?,
            unit: r.get(10)?,
            recorded_date: r.get(11)?,
            recorded_at_ms: r.get(12)?,
            end_at_ms: r.get(13)?,
            zone_offset_sec: r.get(14)?,
            tz_name: r.get(15)?,
            recording_method: r.get(16)?,
            metadata: parse_json_or_string(r.get::<_, String>(17)?),
            source_revision: r.get(18)?,
            is_deleted: r.get::<_, i64>(19)? != 0,
            updated_at: r.get(20)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_vital_samples for full export")
}

fn query_raw_body_samples(conn: &Connection) -> Result<Vec<ExportRawBodySample>> {
    if !table_exists(conn, "raw_body_samples")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
         FROM raw_body_samples
         ORDER BY metric_type ASC, recorded_date ASC, recorded_at_ms ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawBodySample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_kind: r.get(4)?,
            originating_app: r.get(5)?,
            metric_type: r.get(6)?,
            value_kind: r.get(7)?,
            value: r.get(8)?,
            secondary_value: r.get(9)?,
            unit: r.get(10)?,
            recorded_date: r.get(11)?,
            recorded_at_ms: r.get(12)?,
            zone_offset_sec: r.get(13)?,
            tz_name: r.get(14)?,
            recording_method: r.get(15)?,
            metadata: parse_json_or_string(r.get::<_, String>(16)?),
            source_revision: r.get(17)?,
            is_deleted: r.get::<_, i64>(18)? != 0,
            updated_at: r.get(19)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_body_samples for full export")
}

fn query_raw_hrv_samples(conn: &Connection) -> Result<Vec<ExportRawHrvSample>> {
    if !table_exists(conn, "raw_hrv_samples")? {
        return Ok(Vec::new());
    }
    let rev_expr = if column_exists(conn, "raw_hrv_samples", "source_revision")? {
        "source_revision"
    } else {
        "1"
    };
    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                method, recorded_date, recorded_at_ms, value_ms, {rev_expr}, is_deleted, updated_at
         FROM raw_hrv_samples
         ORDER BY recorded_date ASC, recorded_at_ms ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawHrvSample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_kind: r.get(4)?,
            originating_app: r.get(5)?,
            method: r.get(6)?,
            recorded_date: r.get(7)?,
            recorded_at_ms: r.get(8)?,
            value_ms: r.get(9)?,
            source_revision: r.get(10)?,
            is_deleted: r.get::<_, i64>(11)? != 0,
            updated_at: r.get(12)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_hrv_samples for full export")
}

fn query_raw_rhr_samples(conn: &Connection) -> Result<Vec<ExportRawRhrSample>> {
    if !table_exists(conn, "raw_rhr_samples")? {
        return Ok(Vec::new());
    }
    let rev_expr = if column_exists(conn, "raw_rhr_samples", "source_revision")? {
        "source_revision"
    } else {
        "1"
    };
    let sql = format!(
        "SELECT id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                recorded_date, recorded_at_ms, bpm, {rev_expr}, is_deleted, updated_at
         FROM raw_rhr_samples
         ORDER BY recorded_date ASC, recorded_at_ms ASC, id ASC"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportRawRhrSample {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            device_id: r.get(3)?,
            device_kind: r.get(4)?,
            originating_app: r.get(5)?,
            recorded_date: r.get(6)?,
            recorded_at_ms: r.get(7)?,
            bpm: r.get(8)?,
            source_revision: r.get(9)?,
            is_deleted: r.get::<_, i64>(10)? != 0,
            updated_at: r.get(11)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_rhr_samples for full export")
}

fn query_training_gyms(conn: &Connection) -> Result<Vec<ExportTrainingGym>> {
    if !table_exists(conn, "training_gyms")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                single_dumbbell, bar_plates_json, bar_plate_pairs_json, use_plate_increments,
                custom_ranges_json, source_platform, source_device_id, revision, is_deleted,
                updated_at
         FROM training_gyms
         ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingGym {
            id: r.get(0)?,
            name: r.get(1)?,
            unit: r.get(2)?,
            equipment: parse_json_or_string(r.get::<_, String>(3)?),
            bar_range: parse_json_or_string(r.get::<_, String>(4)?),
            dumbbell_range: parse_json_or_string(r.get::<_, String>(5)?),
            single_dumbbell: r.get::<_, Option<i64>>(6)?.map(|v| v != 0),
            bar_plates: r.get::<_, Option<String>>(7)?.map(parse_json_or_string),
            bar_plate_pairs: r.get::<_, Option<String>>(8)?.map(parse_json_or_string),
            use_plate_increments: r.get::<_, Option<i64>>(9)?.map(|v| v != 0),
            custom_ranges: r.get::<_, Option<String>>(10)?.map(parse_json_or_string),
            source_platform: r.get(11)?,
            source_device_id: r.get(12)?,
            revision: r.get(13)?,
            is_deleted: r.get::<_, i64>(14)? != 0,
            updated_at: r.get(15)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_gyms for full export")
}

fn query_training_routines(conn: &Connection) -> Result<Vec<ExportTrainingRoutine>> {
    if !table_exists(conn, "training_routines")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
                source_platform, source_device_id, revision, is_deleted, updated_at
         FROM training_routines
         ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingRoutine {
            id: r.get(0)?,
            name: r.get(1)?,
            split: r.get(2)?,
            minutes: r.get(3)?,
            unit: r.get(4)?,
            source_gym_name: r.get(5)?,
            default_mode: r.get(6)?,
            lifts: parse_json_or_string(r.get::<_, String>(7)?),
            source_platform: r.get(8)?,
            source_device_id: r.get(9)?,
            revision: r.get(10)?,
            is_deleted: r.get::<_, i64>(11)? != 0,
            updated_at: r.get(12)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_routines for full export")
}

fn query_training_workouts(conn: &Connection) -> Result<Vec<ExportTrainingWorkout>> {
    if !table_exists(conn, "training_workouts")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
                prepared_set_json, rest_started_at, rest_until, source_platform, source_device_id,
                origin_record_id, revision, is_deleted, updated_at
         FROM training_workouts
         ORDER BY started_at ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingWorkout {
            id: r.get(0)?,
            status: r.get(1)?,
            gym_id: r.get(2)?,
            split: r.get(3)?,
            minutes: r.get(4)?,
            plan: parse_json_or_string(r.get::<_, String>(5)?),
            started_at: r.get(6)?,
            finished_at: r.get(7)?,
            prepared_set: r.get::<_, Option<String>>(8)?.map(parse_json_or_string),
            rest_started_at: r.get(9)?,
            rest_until: r.get(10)?,
            source_platform: r.get(11)?,
            source_device_id: r.get(12)?,
            origin_record_id: r.get(13)?,
            revision: r.get(14)?,
            is_deleted: r.get::<_, i64>(15)? != 0,
            updated_at: r.get(16)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_workouts for full export")
}

fn query_training_sets(conn: &Connection) -> Result<Vec<ExportTrainingSet>> {
    if !table_exists(conn, "training_sets")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, workout_id, completed_index, exercise, load, reps, is_warmup,
                reps_in_reserve, logged_at, source_platform, source_device_id, revision,
                is_deleted, updated_at
         FROM training_sets
         ORDER BY workout_id ASC, completed_index ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingSet {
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
            is_deleted: r.get::<_, i64>(12)? != 0,
            updated_at: r.get(13)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_sets for full export")
}

fn query_training_preferences(conn: &Connection) -> Result<Vec<ExportTrainingPreference>> {
    if !table_exists(conn, "training_preferences")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT scope, pref_key, value_json, source_platform, source_device_id, revision,
                updated_at
         FROM training_preferences
         ORDER BY scope ASC, pref_key ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingPreference {
            scope: r.get(0)?,
            pref_key: r.get(1)?,
            value: parse_json_or_string(r.get::<_, String>(2)?),
            source_platform: r.get(3)?,
            source_device_id: r.get(4)?,
            revision: r.get(5)?,
            updated_at: r.get(6)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_preferences for full export")
}

fn query_training_reviews(conn: &Connection) -> Result<Vec<ExportTrainingReview>> {
    if !table_exists(conn, "training_reviews")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT review_id, target_kind, training_workout_id, ecosystem, external_workout_id,
                review_namespace, opaque_key_hash, split, custom_muscles_json, effort,
                feelings_json, notes, source_platform, source_device_id, revision, is_deleted,
                updated_at
         FROM training_reviews
         ORDER BY review_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingReview {
            review_id: r.get(0)?,
            target_kind: r.get(1)?,
            training_workout_id: r.get(2)?,
            ecosystem: r.get(3)?,
            external_workout_id: r.get(4)?,
            review_namespace: r.get(5)?,
            opaque_key_hash: r.get(6)?,
            split: r.get(7)?,
            custom_muscles: parse_json_or_string(r.get::<_, String>(8)?),
            effort: r.get(9)?,
            feelings: parse_json_or_string(r.get::<_, String>(10)?),
            notes: r.get(11)?,
            source_platform: r.get(12)?,
            source_device_id: r.get(13)?,
            revision: r.get(14)?,
            is_deleted: r.get::<_, i64>(15)? != 0,
            updated_at: r.get(16)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_reviews for full export")
}

fn query_healthkit_workout_links(conn: &Connection) -> Result<Vec<ExportHealthKitWorkoutLink>> {
    if !table_exists(conn, "healthkit_workout_links")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT ecosystem, external_workout_id, canonical_workout_id, raw_workout_id,
                training_workout_id, link_source, created_at, updated_at
         FROM healthkit_workout_links
         ORDER BY ecosystem ASC, external_workout_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportHealthKitWorkoutLink {
            ecosystem: r.get(0)?,
            external_workout_id: r.get(1)?,
            canonical_workout_id: r.get(2)?,
            raw_workout_id: r.get(3)?,
            training_workout_id: r.get(4)?,
            link_source: r.get(5)?,
            created_at: r.get(6)?,
            updated_at: r.get(7)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying healthkit_workout_links for full export")
}

fn query_training_day_plan_overrides(conn: &Connection) -> Result<Vec<ExportTrainingDayPlanOverride>> {
    if !table_exists(conn, "training_day_plan_overrides")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
         FROM training_day_plan_overrides
         ORDER BY date ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingDayPlanOverride {
            date: r.get(0)?,
            kind: r.get(1)?,
            source_platform: r.get(2)?,
            source_device_id: r.get(3)?,
            revision: r.get(4)?,
            is_deleted: r.get::<_, i64>(5)? != 0,
            updated_at: r.get(6)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_day_plan_overrides for full export")
}

fn query_workout_pairs(conn: &Connection) -> Result<Vec<ExportWorkoutPair>> {
    if !table_exists(conn, "workout_pairs")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio,
                overlap_b_ratio, reason, created_at, updated_at
         FROM workout_pairs
         ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportWorkoutPair {
            id: r.get(0)?,
            ios_workout_id: r.get(1)?,
            android_workout_id: r.get(2)?,
            match_status: r.get(3)?,
            overlap_a_ratio: r.get(4)?,
            overlap_b_ratio: r.get(5)?,
            reason: r.get(6)?,
            created_at: r.get(7)?,
            updated_at: r.get(8)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying workout_pairs for full export")
}

fn query_manual_unpair_rules(conn: &Connection) -> Result<Vec<ExportManualUnpairRule>> {
    if !table_exists(conn, "manual_unpair_rules")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT ios_workout_id, android_workout_id, reason, created_at
         FROM manual_unpair_rules
         ORDER BY ios_workout_id ASC, android_workout_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportManualUnpairRule {
            ios_workout_id: r.get(0)?,
            android_workout_id: r.get(1)?,
            reason: r.get(2)?,
            created_at: r.get(3)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying manual_unpair_rules for full export")
}

fn query_comparison_reports(conn: &Connection) -> Result<Vec<ExportComparisonReport>> {
    if !table_exists(conn, "comparison_reports")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT pair_id, algo_version, ios_sync_version, android_sync_version, route_revision,
                summary_json, hr_analysis_json, gps_analysis_json, splits_json, computed_at
         FROM comparison_reports
         ORDER BY pair_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportComparisonReport {
            pair_id: r.get(0)?,
            algo_version: r.get(1)?,
            ios_sync_version: r.get(2)?,
            android_sync_version: r.get(3)?,
            route_revision: r.get(4)?,
            summary: parse_json_or_string(r.get::<_, String>(5)?),
            hr_analysis: parse_json_or_string(r.get::<_, String>(6)?),
            gps_analysis: parse_json_or_string(r.get::<_, String>(7)?),
            splits: parse_json_or_string(r.get::<_, String>(8)?),
            computed_at: r.get(9)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying comparison_reports for full export")
}

fn query_mirror_components(conn: &Connection) -> Result<Vec<ExportMirrorComponent>> {
    if !table_exists(conn, "mirror_components")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT id, target_id, component_kind, sync_identifier, destination_record_type,
                destination_local_id, desired_revision, applied_revision, content_hash,
                is_deleted, updated_at
         FROM mirror_components
         ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportMirrorComponent {
            id: r.get(0)?,
            target_id: r.get(1)?,
            component_kind: r.get(2)?,
            sync_identifier: r.get(3)?,
            destination_record_type: r.get(4)?,
            destination_local_id: r.get(5)?,
            desired_revision: r.get(6)?,
            applied_revision: r.get(7)?,
            content_hash: r.get(8)?,
            is_deleted: r.get::<_, i64>(9)? != 0,
            updated_at: r.get(10)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying mirror_components for full export")
}

fn query_tombstones(conn: &Connection) -> Result<Vec<ExportTombstone>> {
    if !table_exists(conn, "tombstones")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT ecosystem, entity_type, origin_record_id, classification, revision, deleted_at
         FROM tombstones
         ORDER BY ecosystem ASC, entity_type ASC, origin_record_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTombstone {
            ecosystem: r.get(0)?,
            entity_type: r.get(1)?,
            origin_record_id: r.get(2)?,
            classification: r.get(3)?,
            revision: r.get(4)?,
            deleted_at: r.get(5)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying tombstones for full export")
}

fn query_training_tombstones(conn: &Connection) -> Result<Vec<ExportTrainingTombstone>> {
    if !table_exists(conn, "training_tombstones")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT entity_type, entity_id, deleted_revision, deleted_by_device_id,
                pre_delete_snapshot_json, deleted_at
         FROM training_tombstones
         ORDER BY entity_type ASC, entity_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTrainingTombstone {
            entity_type: r.get(0)?,
            entity_id: r.get(1)?,
            deleted_revision: r.get(2)?,
            deleted_by_device_id: r.get(3)?,
            pre_delete_snapshot: parse_json_or_string(r.get::<_, String>(4)?),
            deleted_at: r.get(5)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying training_tombstones for full export")
}

fn query_health_sample_tombstones(conn: &Connection) -> Result<Vec<ExportHealthSampleTombstone>> {
    if !table_exists(conn, "health_sample_tombstones")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT ecosystem, entity_type, origin_record_id, revision, deleted_at
         FROM health_sample_tombstones
         ORDER BY ecosystem ASC, entity_type ASC, origin_record_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportHealthSampleTombstone {
            ecosystem: r.get(0)?,
            entity_type: r.get(1)?,
            origin_record_id: r.get(2)?,
            revision: r.get(3)?,
            deleted_at: r.get(4)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying health_sample_tombstones for full export")
}

fn query_canonical_triage_decisions(
    conn: &Connection,
) -> Result<Vec<ExportCanonicalTriageDecision>> {
    if !table_exists(conn, "canonical_triage_decisions")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT target_key, decision_id, action_json, decided_by_device_id, base_revision,
                applied_revision, status, decided_at, updated_at
         FROM canonical_triage_decisions
         ORDER BY target_key ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportCanonicalTriageDecision {
            target_key: r.get(0)?,
            decision_id: r.get(1)?,
            action: parse_json_or_string(r.get::<_, String>(2)?),
            decided_by_device_id: r.get(3)?,
            base_revision: r.get(4)?,
            applied_revision: r.get(5)?,
            status: r.get(6)?,
            decided_at: r.get(7)?,
            updated_at: r.get(8)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying canonical_triage_decisions for full export")
}

fn query_canonical_triage_conflicts(
    conn: &Connection,
) -> Result<Vec<ExportCanonicalTriageConflict>> {
    if !table_exists(conn, "canonical_triage_conflicts")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT conflict_id, target_key, base_revision, proposal_a_device_id,
                proposal_a_mutation_id, proposal_a_action_json, proposal_a_decided_at,
                proposal_b_device_id, proposal_b_mutation_id, proposal_b_action_json,
                proposal_b_decided_at, status, resolved_action_json, resolved_by_device_id,
                created_revision, resolved_revision, created_at, resolved_at
         FROM canonical_triage_conflicts
         ORDER BY created_at ASC, conflict_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportCanonicalTriageConflict {
            conflict_id: r.get(0)?,
            target_key: r.get(1)?,
            base_revision: r.get(2)?,
            proposal_a_device_id: r.get(3)?,
            proposal_a_mutation_id: r.get(4)?,
            proposal_a_action: parse_json_or_string(r.get::<_, String>(5)?),
            proposal_a_decided_at: r.get(6)?,
            proposal_b_device_id: r.get(7)?,
            proposal_b_mutation_id: r.get(8)?,
            proposal_b_action: parse_json_or_string(r.get::<_, String>(9)?),
            proposal_b_decided_at: r.get(10)?,
            status: r.get(11)?,
            resolved_action: r.get::<_, Option<String>>(12)?.map(parse_json_or_string),
            resolved_by_device_id: r.get(13)?,
            created_revision: r.get(14)?,
            resolved_revision: r.get(15)?,
            created_at: r.get(16)?,
            resolved_at: r.get(17)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying canonical_triage_conflicts for full export")
}

fn query_triage_decision_log(conn: &Connection) -> Result<Vec<ExportTriageDecisionLogEntry>> {
    if !table_exists(conn, "triage_decision_log")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT pair_key, ios_workout_id, android_workout_id, decision, vault_revision,
                decided_by_device_id, updated_at
         FROM triage_decision_log
         ORDER BY vault_revision ASC, pair_key ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportTriageDecisionLogEntry {
            pair_key: r.get(0)?,
            ios_workout_id: r.get(1)?,
            android_workout_id: r.get(2)?,
            decision: r.get(3)?,
            vault_revision: r.get(4)?,
            decided_by_device_id: r.get(5)?,
            updated_at: r.get(6)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying triage_decision_log for full export")
}

fn query_sync_conflicts(conn: &Connection) -> Result<Vec<ExportSyncConflict>> {
    if !table_exists(conn, "sync_conflicts")? {
        return Ok(Vec::new());
    }
    let mut stmt = conn.prepare(
        "SELECT conflict_id, entity_type, entity_id, field_name, conflict_kind, base_revision,
                accepted_revision, accepted_value_json, accepted_by_device_id,
                incoming_value_json, incoming_by_device_id, incoming_mutation_id, status,
                resolved_value_json, resolved_by_device_id, resolved_revision, created_at,
                resolved_at
         FROM sync_conflicts
         ORDER BY created_at ASC, conflict_id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ExportSyncConflict {
            conflict_id: r.get(0)?,
            entity_type: r.get(1)?,
            entity_id: r.get(2)?,
            field_name: r.get(3)?,
            conflict_kind: r.get(4)?,
            base_revision: r.get(5)?,
            accepted_revision: r.get(6)?,
            accepted_value: parse_json_or_string(r.get::<_, String>(7)?),
            accepted_by_device_id: r.get(8)?,
            incoming_value: parse_json_or_string(r.get::<_, String>(9)?),
            incoming_by_device_id: r.get(10)?,
            incoming_mutation_id: r.get(11)?,
            status: r.get(12)?,
            resolved_value: r.get::<_, Option<String>>(13)?.map(parse_json_or_string),
            resolved_by_device_id: r.get(14)?,
            resolved_revision: r.get(15)?,
            created_at: r.get(16)?,
            resolved_at: r.get(17)?,
        })
    })?;
    rows.collect::<rusqlite::Result<Vec<_>>>()
        .context("querying sync_conflicts for full export")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn create_restricted_staging_file_sets_0600_before_writing_plaintext() {
        let tmp = tempfile::tempdir().unwrap();
        let staged_path = tmp.path().join("export.json.staging-test");

        let mut file = create_restricted_staging_file(&staged_path)
            .expect("create restricted 0600 staging file");

        // Immediately after creation — before any plaintext byte is written — the file must be
        // empty and already restricted to owner read/write (0600) on Unix.
        let meta_before_write = fs::metadata(&staged_path).unwrap();
        assert_eq!(meta_before_write.len(), 0);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = meta_before_write.permissions().mode() & 0o777;
            assert_eq!(
                mode, 0o600,
                "staging export file must be created with 0600 permissions before writing plaintext"
            );
        }

        // Creating again at the same path must fail closed (O_EXCL / create_new).
        assert!(create_restricted_staging_file(&staged_path).is_err());

        file.write_all(b"{\"synthetic\":true}\n").unwrap();
        file.sync_all().unwrap();
        drop(file);

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode_after = fs::metadata(&staged_path).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode_after, 0o600);
        }
    }
}

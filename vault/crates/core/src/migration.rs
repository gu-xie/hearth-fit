//! Hearth Fit v1 (iOS & Android) + Vault v0.2.0 -> Schema v3 idempotent migration engine.
//!
//! Supports both Swift Codable (`LocalLog.swift`) and Kotlin serialization (`Serialization.kt`)
//! wire encodings:
//! - Dates encoded as either Apple Reference Epoch floats (`unix - 978307200.0`) or RFC-3339 /
//!   ISO-8601 strings.
//! - Maps encoded as either Swift flat alternating JSON arrays (`[k1, v1, k2, v2]`) or standard
//!   JSON objects (`{"k1": v1}`).
//! - Legacy `LoggedSet` records lacking an explicit `id` receive a deterministic UUIDv5.
//! - `ImportedReviews` opaque SHA-256 keys (`base64(SHA256(namespace.UPPER + workoutUUID.UPPER))`)
//!   are resolved against Vault `raw_workouts` and linked into `healthkit_workout_links` and
//!   `training_reviews`, while preserving unresolved reviews losslessly.

use crate::db::{Database, LATEST_SCHEMA_VERSION};
use crate::sync_conflicts::{preference_entity_id, LazyBatchRevision};
use anyhow::{bail, Context, Result};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use chrono::{DateTime, SecondsFormat, TimeZone, Utc};
use rusqlite::{params, OptionalExtension, Transaction, TransactionBehavior};
use serde::de::{self, DeserializeOwned, Deserializer, MapAccess, SeqAccess, Visitor};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::fmt;
use std::fs;
use std::marker::PhantomData;
use std::path::Path;
use uuid::Uuid;

/// Seconds between Unix epoch (1970-01-01T00:00:00Z) and Apple Reference Date (2001-01-01T00:00:00Z).
pub const APPLE_REFERENCE_EPOCH_SECONDS: f64 = 978_307_200.0;

/// Fixed UUIDv5 namespace for deterministic IDs derived during migration.
const MIGRATION_UUID_NAMESPACE: Uuid = Uuid::from_bytes([
    0x6a, 0x92, 0x4c, 0x10, 0x8e, 0x3f, 0x4b, 0x51, 0xa2, 0x74, 0x90, 0x1d, 0x5e, 0x3b, 0x8c, 0x22,
]);

/// Flexible timestamp matching both iOS Swift Codable (`Double` seconds since 2001-01-01T00:00:00Z)
/// and ISO-8601 / RFC-3339 strings.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct HearthDate(pub DateTime<Utc>);

impl HearthDate {
    pub fn to_rfc3339_utc(&self) -> String {
        self.0.to_rfc3339_opts(SecondsFormat::AutoSi, true)
    }

    pub fn from_apple_reference_seconds(ref_seconds: f64) -> Result<Self> {
        if !ref_seconds.is_finite() || ref_seconds.abs() >= 1e11 {
            bail!("invalid Apple Reference Epoch timestamp: {ref_seconds}");
        }
        let unix_seconds = ref_seconds + APPLE_REFERENCE_EPOCH_SECONDS;
        let mut whole = unix_seconds.floor() as i64;
        let mut nanos = ((unix_seconds - whole as f64) * 1_000_000_000.0).round() as i64;
        if nanos >= 1_000_000_000 {
            whole += 1;
            nanos -= 1_000_000_000;
        } else if nanos < 0 {
            whole -= 1;
            nanos += 1_000_000_000;
        }
        let dt = Utc
            .timestamp_opt(whole, nanos as u32)
            .single()
            .ok_or_else(|| anyhow::anyhow!("timestamp out of range: {ref_seconds}"))?;
        Ok(Self(dt))
    }
}

impl Serialize for HearthDate {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error> {
        serializer.serialize_str(&self.to_rfc3339_utc())
    }
}

impl<'de> Deserialize<'de> for HearthDate {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> std::result::Result<Self, D::Error> {
        struct DateVisitor;
        impl<'de> Visitor<'de> for DateVisitor {
            type Value = HearthDate;

            fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                formatter.write_str("an Apple Reference Epoch number or RFC-3339 timestamp string")
            }

            fn visit_f64<E: de::Error>(self, v: f64) -> std::result::Result<Self::Value, E> {
                HearthDate::from_apple_reference_seconds(v).map_err(E::custom)
            }

            fn visit_i64<E: de::Error>(self, v: i64) -> std::result::Result<Self::Value, E> {
                HearthDate::from_apple_reference_seconds(v as f64).map_err(E::custom)
            }

            fn visit_u64<E: de::Error>(self, v: u64) -> std::result::Result<Self::Value, E> {
                HearthDate::from_apple_reference_seconds(v as f64).map_err(E::custom)
            }

            fn visit_str<E: de::Error>(self, v: &str) -> std::result::Result<Self::Value, E> {
                let dt = DateTime::parse_from_rfc3339(v)
                    .map_err(|e| E::custom(format!("invalid RFC-3339 date '{v}': {e}")))?;
                Ok(HearthDate(dt.with_timezone(&Utc)))
            }
        }
        deserializer.deserialize_any(DateVisitor)
    }
}

/// Map wrapper that accepts BOTH Swift Codable flat alternating JSON arrays
/// (`[k1, v1, k2, v2]`) and standard JSON objects (`{"k1": v1}`).
#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(transparent)]
pub struct SwiftOrObjectMap<V>(pub BTreeMap<String, V>);

impl<V> Default for SwiftOrObjectMap<V> {
    fn default() -> Self {
        Self(BTreeMap::new())
    }
}

fn json_key_to_string(key_val: &serde_json::Value) -> Result<String> {
    match key_val {
        serde_json::Value::String(s) => Ok(s.clone()),
        serde_json::Value::Number(n) => {
            if let Some(f) = n.as_f64() {
                format_canonical_plate_key(f)
            } else {
                Ok(n.to_string())
            }
        }
        other => bail!("unsupported Swift map key token: {other}"),
    }
}

fn format_canonical_plate_key(value: f64) -> Result<String> {
    if !value.is_finite() {
        bail!("non-finite numeric map key: {value}");
    }
    let rounded = (value * 100.0).round() / 100.0;
    let as_i64 = rounded.round() as i64;
    if (rounded - as_i64 as f64).abs() < 1e-7 {
        Ok(as_i64.to_string())
    } else {
        let formatted = format!("{rounded:.2}");
        Ok(formatted
            .trim_end_matches('0')
            .trim_end_matches('.')
            .to_string())
    }
}

impl<'de, V: DeserializeOwned> Deserialize<'de> for SwiftOrObjectMap<V> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> std::result::Result<Self, D::Error> {
        struct SwiftMapVisitor<V>(PhantomData<V>);

        impl<'de, V: DeserializeOwned> Visitor<'de> for SwiftMapVisitor<V> {
            type Value = SwiftOrObjectMap<V>;

            fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                formatter.write_str("a JSON object or Swift alternating-key/value JSON array")
            }

            fn visit_map<A: MapAccess<'de>>(
                self,
                mut access: A,
            ) -> std::result::Result<Self::Value, A::Error> {
                let mut map = BTreeMap::new();
                while let Some((k, v)) = access.next_entry::<String, V>()? {
                    map.insert(k, v);
                }
                Ok(SwiftOrObjectMap(map))
            }

            fn visit_seq<A: SeqAccess<'de>>(
                self,
                mut seq: A,
            ) -> std::result::Result<Self::Value, A::Error> {
                let mut map = BTreeMap::new();
                while let Some(key_raw) = seq.next_element::<serde_json::Value>()? {
                    let val = seq
                        .next_element::<V>()?
                        .ok_or_else(|| de::Error::custom("Swift map array has odd length"))?;
                    let key = json_key_to_string(&key_raw).map_err(de::Error::custom)?;
                    map.insert(key, val);
                }
                Ok(SwiftOrObjectMap(map))
            }
        }

        deserializer.deserialize_any(SwiftMapVisitor(PhantomData))
    }
}

/// Plate-pair map (`[Double: Int]`) normalizing numeric keys like `45.0` and `"45"` identically.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(transparent)]
pub struct PlatePairMap(pub BTreeMap<String, i64>);

impl<'de> Deserialize<'de> for PlatePairMap {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> std::result::Result<Self, D::Error> {
        let raw = SwiftOrObjectMap::<i64>::deserialize(deserializer)?;
        let mut normalized = BTreeMap::new();
        for (k, v) in raw.0 {
            let parsed: f64 = k
                .parse()
                .map_err(|_| de::Error::custom(format!("invalid plate weight key '{k}'")))?;
            let canon = format_canonical_plate_key(parsed).map_err(de::Error::custom)?;
            normalized.insert(canon, v);
        }
        Ok(PlatePairMap(normalized))
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthLoadRange {
    pub minimum: f64,
    pub increment: f64,
    pub maximum: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub available: Option<Vec<f64>>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthGym {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub equipment: Vec<String>,
    pub unit: String,
    pub bar: HearthLoadRange,
    pub dumbbell: HearthLoadRange,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub single_dumbbell: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bar_plates: Option<Vec<f64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bar_plate_pairs: Option<PlatePairMap>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub use_plate_increments: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub custom_ranges: Option<SwiftOrObjectMap<HearthLoadRange>>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthSetTarget {
    pub load: f64,
    pub reps: i64,
    #[serde(default)]
    pub is_warmup: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthPlannedLift {
    pub exercise: String,
    pub sets: Vec<HearthSetTarget>,
    #[serde(default, rename = "supersetID", skip_serializing_if = "Option::is_none")]
    pub superset_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthWorkoutPlan {
    pub gym: HearthGym,
    pub split: String,
    pub minutes: i64,
    pub lifts: Vec<HearthPlannedLift>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub is_replay: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub is_custom: Option<bool>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthSetAdjustment {
    pub workout: String,
    pub exercise: String,
    pub set: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub load: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reps: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthLoggedSet {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
    pub exercise: String,
    pub actual: HearthSetTarget,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reps_in_reserve: Option<i64>,
    pub logged_at: HearthDate,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthWorkoutReview {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub split: Option<String>,
    #[serde(default)]
    pub custom_muscles: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub effort: Option<i64>,
    #[serde(default)]
    pub feelings: SwiftOrObjectMap<String>,
    #[serde(default)]
    pub notes: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthTrainingSession {
    pub id: String,
    pub plan: HearthWorkoutPlan,
    pub started_at: HearthDate,
    #[serde(default)]
    pub completed: Vec<HearthLoggedSet>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub prepared_set: Option<HearthSetAdjustment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rest_started_at: Option<HearthDate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rest_until: Option<HearthDate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub finished_at: Option<HearthDate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub review: Option<HearthWorkoutReview>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthSavedRoutineLift {
    pub id: String,
    pub exercise: String,
    #[serde(default)]
    pub pinned: bool,
    pub sets: Vec<HearthSetTarget>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub weight_unconfirmed: Option<bool>,
    #[serde(default, rename = "supersetID", skip_serializing_if = "Option::is_none")]
    pub superset_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthSavedRoutine {
    pub id: String,
    pub name: String,
    pub split: String,
    pub minutes: i64,
    pub unit: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_gym_name: Option<String>,
    #[serde(default = "default_routine_mode")]
    pub default_mode: String,
    pub lifts: Vec<HearthSavedRoutineLift>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub updated_at: Option<HearthDate>,
}

fn default_routine_mode() -> String {
    "adapt".to_string()
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthStrengthReference {
    pub load: f64,
    pub unit: String,
    pub reps: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthStrengthProfile {
    #[serde(default)]
    pub experience: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub age: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sex: Option<String>,
    #[serde(default)]
    pub references: SwiftOrObjectMap<HearthStrengthReference>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preferred_name: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthHealthSettings {
    #[serde(default)]
    pub import_workouts: bool,
    #[serde(default = "default_true")]
    pub use_for_recovery: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub include_metrics: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub remind_to_track: Option<bool>,
    #[serde(default, rename = "reviewStoreID", skip_serializing_if = "Option::is_none")]
    pub review_store_id: Option<String>,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthManualRecoveryOverride {
    pub value: i64,
    pub set_at: HearthDate,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthCoachPriority {
    pub split: String,
    pub exercise: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthStationNote {
    #[serde(rename = "gymID")]
    pub gym_id: String,
    pub exercise: String,
    pub station: String,
    pub seat: i64,
    pub grip: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthDayPlanOverride {
    pub date: String,
    pub kind: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HearthTrainingLog {
    pub version: i64,
    #[serde(default)]
    pub gyms: Vec<HearthGym>,
    #[serde(default, rename = "selectedGymID", skip_serializing_if = "Option::is_none")]
    pub selected_gym_id: Option<String>,
    #[serde(default, rename = "setupGymID", skip_serializing_if = "Option::is_none")]
    pub setup_gym_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub default_split: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub paused_days: Option<SwiftOrObjectMap<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub strength_profile: Option<HearthStrengthProfile>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub health: Option<HearthHealthSettings>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub routines: Option<Vec<HearthSavedRoutine>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub minutes: Option<i64>,
    #[serde(default)]
    pub preferences: SwiftOrObjectMap<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preference_notes: Option<SwiftOrObjectMap<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub loading_schemes: Option<SwiftOrObjectMap<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recovery_overrides: Option<SwiftOrObjectMap<HearthManualRecoveryOverride>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub variability: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub goal: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub training_days_per_week: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub start_with_suggestions: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rest_alerts_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub anchor_heavy_barbell_first: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub coach_priority: Option<HearthCoachPriority>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub station_notes: Option<Vec<HearthStationNote>>,
    #[serde(
        default,
        rename = "temporaryGymReturnID",
        skip_serializing_if = "Option::is_none"
    )]
    pub temporary_gym_return_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub day_plan_override: Option<HearthDayPlanOverride>,
    #[serde(default)]
    pub weekly_goal: SwiftOrObjectMap<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub active: Option<HearthTrainingSession>,
    #[serde(default)]
    pub history: Vec<HearthTrainingSession>,
}

/// One phone's Hearth Fit v1 export bundle (`training.json` + optional `ImportedReviews` JSON).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PhoneTrainingExport {
    pub platform: String,
    pub device_id: String,
    pub training_log_json: String,
    pub imported_reviews_json: Option<String>,
    pub review_namespace: Option<String>,
}

impl PhoneTrainingExport {
    pub fn from_files(
        platform: impl Into<String>,
        device_id: impl Into<String>,
        training_path: &Path,
        reviews_path: Option<&Path>,
        review_namespace: Option<String>,
    ) -> Result<Self> {
        let training_log_json = fs::read_to_string(training_path)
            .with_context(|| format!("reading training log {}", training_path.display()))?;
        let (imported_reviews_json, inferred_ns) = match reviews_path {
            Some(path) => {
                let raw = fs::read_to_string(path)
                    .with_context(|| format!("reading imported reviews {}", path.display()))?;
                let stem_ns = path
                    .file_stem()
                    .and_then(|s| s.to_str())
                    .and_then(|s| Uuid::parse_str(s).ok())
                    .map(|u| u.to_string());
                (Some(raw), stem_ns)
            }
            None => (None, None),
        };
        Ok(Self {
            platform: platform.into(),
            device_id: device_id.into(),
            training_log_json,
            imported_reviews_json,
            review_namespace: review_namespace.or(inferred_ns),
        })
    }
}

/// Optional explicit link between an Apple Health / Health Connect workout ID and a Vault
/// canonical/training workout ID.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExplicitWorkoutLink {
    pub ecosystem: String,
    pub external_workout_id: String,
    pub canonical_workout_id: Option<String>,
    pub raw_workout_id: Option<String>,
    pub training_workout_id: Option<String>,
    pub link_source: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct MigrationInput {
    pub exports: Vec<PhoneTrainingExport>,
    pub explicit_links: Vec<ExplicitWorkoutLink>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct EntityCounts {
    pub inserted: usize,
    pub updated: usize,
    pub unchanged: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MigrationReport {
    pub run_id: String,
    pub input_fingerprint_sha256: String,
    pub from_schema_version: i64,
    pub to_schema_version: i64,
    pub gyms: EntityCounts,
    pub routines: EntityCounts,
    pub workouts: EntityCounts,
    pub sets: EntityCounts,
    pub preferences: EntityCounts,
    pub reviews: EntityCounts,
    pub healthkit_links: EntityCounts,
    #[serde(default)]
    pub day_plan_overrides: EntityCounts,
    pub resolved_imported_reviews: usize,
    pub unresolved_imported_reviews: usize,
    pub legacy_sets_assigned_uuidv5: usize,
}

impl MigrationReport {
    pub fn total_inserted(&self) -> usize {
        self.gyms.inserted
            + self.routines.inserted
            + self.workouts.inserted
            + self.sets.inserted
            + self.preferences.inserted
            + self.reviews.inserted
            + self.healthkit_links.inserted
            + self.day_plan_overrides.inserted
    }

    pub fn total_updated(&self) -> usize {
        self.gyms.updated
            + self.routines.updated
            + self.workouts.updated
            + self.sets.updated
            + self.preferences.updated
            + self.reviews.updated
            + self.healthkit_links.updated
            + self.day_plan_overrides.updated
    }

    pub fn total_unchanged(&self) -> usize {
        self.gyms.unchanged
            + self.routines.unchanged
            + self.workouts.unchanged
            + self.sets.unchanged
            + self.preferences.unchanged
            + self.reviews.unchanged
            + self.healthkit_links.unchanged
            + self.day_plan_overrides.unchanged
    }
}

/// Computes the exact opaque key used by Hearth Fit iOS (`WorkoutReview.swift`) and Android
/// (`WorkoutReview.kt`): `base64(SHA256(namespace.UPPER + workoutId.UPPER))`.
pub fn imported_review_lookup_key(namespace: &str, external_workout_id: &str) -> String {
    let ns_upper = normalize_uuid_upper_or_raw(namespace);
    let id_upper = normalize_uuid_upper_or_raw(external_workout_id);
    let mut hasher = Sha256::new();
    hasher.update(ns_upper.as_bytes());
    hasher.update(id_upper.as_bytes());
    BASE64.encode(hasher.finalize())
}

/// Derives a deterministic UUIDv5 for legacy `LoggedSet` entries whose `id` is `None`.
pub fn deterministic_legacy_set_id(
    workout_id: &str,
    completed_index: usize,
    exercise: &str,
    logged_at_rfc3339: &str,
    is_warmup: bool,
) -> String {
    let name = format!(
        "legacy_set|workout:{workout_id}|idx:{completed_index}|ex:{exercise}|logged_at:{logged_at_rfc3339}|warmup:{is_warmup}"
    );
    Uuid::new_v5(&MIGRATION_UUID_NAMESPACE, name.as_bytes()).to_string()
}

/// Parses a Hearth Fit v1 `training.json` string from either iOS or Android.
pub fn parse_hearthfit_training_log(raw_json: &str) -> Result<HearthTrainingLog> {
    let log: HearthTrainingLog =
        serde_json::from_str(raw_json).context("parsing Hearth Fit v1 training log JSON")?;
    if log.version != 1 {
        bail!(
            "unsupported Hearth Fit training log version {} (expected 1)",
            log.version
        );
    }
    Ok(log)
}

/// Parses a Hearth Fit `ImportedReviews` JSON map (`{ "<base64_sha256_key>": WorkoutReview }`).
pub fn parse_imported_reviews(raw_json: &str) -> Result<BTreeMap<String, HearthWorkoutReview>> {
    let parsed: BTreeMap<String, HearthWorkoutReview> =
        serde_json::from_str(raw_json).context("parsing Hearth Fit imported reviews JSON")?;
    Ok(parsed)
}

fn normalize_uuid_lower_or_raw(raw: &str) -> String {
    let trimmed = raw.trim();
    Uuid::parse_str(trimmed)
        .map(|u| u.hyphenated().to_string())
        .unwrap_or_else(|_| trimmed.to_string())
}

fn normalize_uuid_upper_or_raw(raw: &str) -> String {
    let trimmed = raw.trim();
    Uuid::parse_str(trimmed)
        .map(|u| u.hyphenated().to_string().to_uppercase())
        .unwrap_or_else(|_| trimmed.to_string())
}

fn validate_platform(platform: &str) -> Result<()> {
    match platform {
        "ios" | "android" => Ok(()),
        other => bail!("invalid source platform '{other}': expected 'ios' or 'android'"),
    }
}

fn canonical_equipment_json(equipment: &[String]) -> Result<String> {
    let sorted: BTreeSet<&str> = equipment.iter().map(String::as_str).collect();
    Ok(serde_json::to_string(&sorted)?)
}

fn canonical_muscles_json(muscles: &[String]) -> Result<String> {
    let sorted: BTreeSet<&str> = muscles.iter().map(String::as_str).collect();
    Ok(serde_json::to_string(&sorted)?)
}

fn canonical_gym_json_value(gym: &HearthGym) -> HearthGym {
    let mut normalized = gym.clone();
    normalized.id = normalize_uuid_lower_or_raw(&gym.id);
    let eq: Vec<String> = gym
        .equipment
        .iter()
        .cloned()
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect();
    normalized.equipment = eq;
    normalized
}

fn canonical_plan_json(plan: &HearthWorkoutPlan) -> Result<String> {
    let mut normalized = plan.clone();
    normalized.gym = canonical_gym_json_value(&plan.gym);
    for lift in &mut normalized.lifts {
        if let Some(sup) = &lift.superset_id {
            lift.superset_id = Some(normalize_uuid_lower_or_raw(sup));
        }
    }
    Ok(serde_json::to_string(&normalized)?)
}

fn canonical_routine_lifts_json(lifts: &[HearthSavedRoutineLift]) -> Result<String> {
    let mut normalized: Vec<HearthSavedRoutineLift> = lifts.to_vec();
    for lift in &mut normalized {
        lift.id = normalize_uuid_lower_or_raw(&lift.id);
        if let Some(sup) = &lift.superset_id {
            lift.superset_id = Some(normalize_uuid_lower_or_raw(sup));
        }
    }
    Ok(serde_json::to_string(&normalized)?)
}

fn canonical_prepared_set_json(prepared: &Option<HearthSetAdjustment>) -> Result<Option<String>> {
    match prepared {
        None => Ok(None),
        Some(adj) => {
            let mut copy = adj.clone();
            copy.workout = normalize_uuid_lower_or_raw(&adj.workout);
            Ok(Some(serde_json::to_string(&copy)?))
        }
    }
}

struct ParsedExport {
    platform: String,
    device_id: String,
    log: HearthTrainingLog,
    imported_reviews: Option<BTreeMap<String, HearthWorkoutReview>>,
    review_namespace: Option<String>,
}

struct MergedGym {
    id: String,
    name: String,
    unit: String,
    equipment_json: String,
    bar_range_json: String,
    dumbbell_range_json: String,
    single_dumbbell: Option<i64>,
    bar_plates_json: Option<String>,
    bar_plate_pairs_json: Option<String>,
    use_plate_increments: Option<i64>,
    custom_ranges_json: Option<String>,
    source_platform: String,
    source_device_id: String,
}

struct MergedRoutine {
    id: String,
    name: String,
    split: String,
    minutes: i64,
    unit: String,
    source_gym_name: Option<String>,
    default_mode: String,
    lifts_json: String,
    source_platform: String,
    source_device_id: String,
    updated_at: String,
}

struct MergedWorkout {
    id: String,
    status: String,
    gym_id: String,
    split: String,
    minutes: i64,
    plan_json: String,
    started_at: String,
    finished_at: Option<String>,
    prepared_set_json: Option<String>,
    rest_started_at: Option<String>,
    rest_until: Option<String>,
    source_platform: String,
    source_device_id: String,
    origin_record_id: String,
    updated_at: String,
}

struct MergedSet {
    id: String,
    workout_id: String,
    completed_index: i64,
    exercise: String,
    load: f64,
    reps: i64,
    is_warmup: i64,
    reps_in_reserve: Option<i64>,
    logged_at: String,
    source_platform: String,
    source_device_id: String,
}

struct MergedPreference {
    scope: String,
    pref_key: String,
    value_json: String,
    source_platform: String,
    source_device_id: String,
}

struct MergedReview {
    review_id: String,
    target_kind: String,
    training_workout_id: Option<String>,
    ecosystem: Option<String>,
    external_workout_id: Option<String>,
    review_namespace: Option<String>,
    opaque_key_hash: Option<String>,
    split: Option<String>,
    custom_muscles_json: String,
    effort: Option<i64>,
    feelings_json: String,
    notes: String,
    source_platform: String,
    source_device_id: String,
}

struct MergedHealthLink {
    ecosystem: String,
    external_workout_id: String,
    canonical_workout_id: String,
    raw_workout_id: Option<String>,
    training_workout_id: Option<String>,
    link_source: String,
}

struct MergedDayPlanOverride {
    date: String,
    kind: String,
    source_platform: String,
    source_device_id: String,
}

/// Upgrades a Vault SQLCipher database (e.g. v0.2.0 schema v2) to schema v3 and idempotently
/// migrates all Hearth Fit v1 iOS & Android training logs, imported reviews, and HealthKit/Health
/// Connect workout links inside a single immediate transaction.
///
/// All incoming exports are deterministically merged in memory before database writes, so
/// overlapping keys across iOS and Android never ping-pong and re-running migration with the
/// same inputs yields `total_inserted() == 0` and `total_updated() == 0`.
///
/// Preserves 100% of existing Vault v0.2.0 tables (`raw_workouts`, `workout_pairs`,
/// `manual_unpair_rules`, `mirror_components`, `sync_targets`, `tombstones`, etc.) verbatim.
pub fn migrate_vault_and_hearthfit_snapshots(
    db: &mut Database,
    input: &MigrationInput,
) -> Result<MigrationReport> {
    let from_schema_version = db.schema_version()?;

    // Parse and validate every export BEFORE altering schema or opening write transaction.
    let mut parsed_exports = Vec::with_capacity(input.exports.len());
    let mut fingerprint_hasher = Sha256::new();
    fingerprint_hasher.update(b"hearthfit-migration-v3|");

    for export in &input.exports {
        validate_platform(&export.platform)?;
        if export.device_id.trim().is_empty() {
            bail!("export device_id must not be empty");
        }
        let log = parse_hearthfit_training_log(&export.training_log_json).with_context(|| {
            format!(
                "parsing training log for {} ({})",
                export.platform, export.device_id
            )
        })?;
        let imported_reviews = match &export.imported_reviews_json {
            Some(raw) => Some(parse_imported_reviews(raw).with_context(|| {
                format!(
                    "parsing imported reviews for {} ({})",
                    export.platform, export.device_id
                )
            })?),
            None => None,
        };
        let review_namespace = export
            .review_namespace
            .clone()
            .or_else(|| log.health.as_ref().and_then(|h| h.review_store_id.clone()))
            .map(|ns| normalize_uuid_lower_or_raw(&ns));

        if let Some(ref reviews) = imported_reviews {
            if !reviews.is_empty() && review_namespace.is_none() {
                bail!(
                    "imported_reviews_json provided for {} ({}) without review_namespace or health.reviewStoreID",
                    export.platform,
                    export.device_id
                );
            }
        }

        fingerprint_hasher.update(export.platform.as_bytes());
        fingerprint_hasher.update(b"|");
        fingerprint_hasher.update(export.device_id.as_bytes());
        fingerprint_hasher.update(b"|");
        fingerprint_hasher.update(export.training_log_json.as_bytes());
        fingerprint_hasher.update(b"|");
        if let Some(ref raw_rev) = export.imported_reviews_json {
            fingerprint_hasher.update(raw_rev.as_bytes());
        }
        fingerprint_hasher.update(b"|");
        if let Some(ref ns) = review_namespace {
            fingerprint_hasher.update(ns.as_bytes());
        }
        fingerprint_hasher.update(b"\n");

        parsed_exports.push(ParsedExport {
            platform: export.platform.clone(),
            device_id: export.device_id.clone(),
            log,
            imported_reviews,
            review_namespace,
        });
    }

    for link in &input.explicit_links {
        validate_platform(&link.ecosystem)?;
        fingerprint_hasher.update(b"link|");
        fingerprint_hasher.update(link.ecosystem.as_bytes());
        fingerprint_hasher.update(b"|");
        fingerprint_hasher.update(link.external_workout_id.as_bytes());
        fingerprint_hasher.update(b"|");
        if let Some(ref c) = link.canonical_workout_id {
            fingerprint_hasher.update(c.as_bytes());
        }
        fingerprint_hasher.update(b"|");
        if let Some(ref t) = link.training_workout_id {
            fingerprint_hasher.update(t.as_bytes());
        }
        fingerprint_hasher.update(b"\n");
    }

    let input_fingerprint_sha256 = hex::encode(fingerprint_hasher.finalize());
    let run_id = Uuid::new_v5(
        &MIGRATION_UUID_NAMESPACE,
        format!("migration_run|{input_fingerprint_sha256}").as_bytes(),
    )
    .to_string();

    // Stage and deterministically merge all exports in memory before touching SQLite.
    let now_rfc3339 = Utc::now().to_rfc3339_opts(SecondsFormat::AutoSi, true);
    let mut merged_gyms: BTreeMap<String, MergedGym> = BTreeMap::new();
    let mut merged_routines: BTreeMap<String, MergedRoutine> = BTreeMap::new();
    let mut merged_workouts: BTreeMap<String, MergedWorkout> = BTreeMap::new();
    let mut merged_sets: BTreeMap<String, MergedSet> = BTreeMap::new();
    let mut merged_prefs: BTreeMap<(String, String), MergedPreference> = BTreeMap::new();
    let mut merged_reviews: BTreeMap<String, MergedReview> = BTreeMap::new();
    let mut merged_day_plan_overrides: BTreeMap<String, MergedDayPlanOverride> = BTreeMap::new();
    let mut legacy_sets_assigned_uuidv5: usize = 0;

    for export in &parsed_exports {
        for gym in &export.log.gyms {
            let id = normalize_uuid_lower_or_raw(&gym.id);
            merged_gyms.insert(
                id.clone(),
                MergedGym {
                    id,
                    name: gym.name.clone(),
                    unit: gym.unit.clone(),
                    equipment_json: canonical_equipment_json(&gym.equipment)?,
                    bar_range_json: serde_json::to_string(&gym.bar)?,
                    dumbbell_range_json: serde_json::to_string(&gym.dumbbell)?,
                    single_dumbbell: gym.single_dumbbell.map(i64::from),
                    bar_plates_json: gym
                        .bar_plates
                        .as_ref()
                        .map(serde_json::to_string)
                        .transpose()?,
                    bar_plate_pairs_json: gym
                        .bar_plate_pairs
                        .as_ref()
                        .map(serde_json::to_string)
                        .transpose()?,
                    use_plate_increments: gym.use_plate_increments.map(i64::from),
                    custom_ranges_json: gym
                        .custom_ranges
                        .as_ref()
                        .map(serde_json::to_string)
                        .transpose()?,
                    source_platform: export.platform.clone(),
                    source_device_id: export.device_id.clone(),
                },
            );
        }

        if let Some(ref routines) = export.log.routines {
            for routine in routines {
                let id = normalize_uuid_lower_or_raw(&routine.id);
                let updated_at = routine
                    .updated_at
                    .as_ref()
                    .map(HearthDate::to_rfc3339_utc)
                    .unwrap_or_else(|| now_rfc3339.clone());
                let candidate = MergedRoutine {
                    id: id.clone(),
                    name: routine.name.clone(),
                    split: routine.split.clone(),
                    minutes: routine.minutes,
                    unit: routine.unit.clone(),
                    source_gym_name: routine.source_gym_name.clone(),
                    default_mode: routine.default_mode.clone(),
                    lifts_json: canonical_routine_lifts_json(&routine.lifts)?,
                    source_platform: export.platform.clone(),
                    source_device_id: export.device_id.clone(),
                    updated_at,
                };
                match merged_routines.get(&id) {
                    Some(prev) if prev.updated_at > candidate.updated_at => {}
                    _ => {
                        merged_routines.insert(id, candidate);
                    }
                }
            }
        }

        let sessions_iter = export
            .log
            .history
            .iter()
            .map(|s| (s, "completed"))
            .chain(export.log.active.iter().map(|s| (s, "active")));
        for (session, status) in sessions_iter {
            let workout_id = normalize_uuid_lower_or_raw(&session.id);
            let gym_id = normalize_uuid_lower_or_raw(&session.plan.gym.id);
            let started_at = session.started_at.to_rfc3339_utc();
            let finished_at = session.finished_at.as_ref().map(HearthDate::to_rfc3339_utc);
            let updated_at = finished_at.clone().unwrap_or_else(|| started_at.clone());
            merged_workouts.insert(
                workout_id.clone(),
                MergedWorkout {
                    id: workout_id.clone(),
                    status: status.to_string(),
                    gym_id,
                    split: session.plan.split.clone(),
                    minutes: session.plan.minutes,
                    plan_json: canonical_plan_json(&session.plan)?,
                    started_at,
                    finished_at,
                    prepared_set_json: canonical_prepared_set_json(&session.prepared_set)?,
                    rest_started_at: session
                        .rest_started_at
                        .as_ref()
                        .map(HearthDate::to_rfc3339_utc),
                    rest_until: session.rest_until.as_ref().map(HearthDate::to_rfc3339_utc),
                    source_platform: export.platform.clone(),
                    source_device_id: export.device_id.clone(),
                    origin_record_id: session.id.trim().to_string(),
                    updated_at,
                },
            );

            for (completed_index, set) in session.completed.iter().enumerate() {
                let logged_at = set.logged_at.to_rfc3339_utc();
                let set_id = match &set.id {
                    Some(raw_id) if !raw_id.trim().is_empty() => {
                        normalize_uuid_lower_or_raw(raw_id)
                    }
                    _ => {
                        legacy_sets_assigned_uuidv5 += 1;
                        deterministic_legacy_set_id(
                            &workout_id,
                            completed_index,
                            &set.exercise,
                            &logged_at,
                            set.actual.is_warmup,
                        )
                    }
                };
                let normalized_load = if set.actual.load == 0.0 {
                    0.0
                } else {
                    set.actual.load
                };
                merged_sets.insert(
                    set_id.clone(),
                    MergedSet {
                        id: set_id,
                        workout_id: workout_id.clone(),
                        completed_index: completed_index as i64,
                        exercise: set.exercise.clone(),
                        load: normalized_load,
                        reps: set.actual.reps,
                        is_warmup: i64::from(set.actual.is_warmup),
                        reps_in_reserve: set.reps_in_reserve,
                        logged_at,
                        source_platform: export.platform.clone(),
                        source_device_id: export.device_id.clone(),
                    },
                );
            }

            if let Some(ref review) = session.review {
                let review_id = Uuid::new_v5(
                    &MIGRATION_UUID_NAMESPACE,
                    format!("training_review|{workout_id}").as_bytes(),
                )
                .to_string();
                merged_reviews.insert(
                    review_id.clone(),
                    MergedReview {
                        review_id,
                        target_kind: "training_workout".to_string(),
                        training_workout_id: Some(workout_id.clone()),
                        ecosystem: None,
                        external_workout_id: None,
                        review_namespace: None,
                        opaque_key_hash: None,
                        split: review.split.clone(),
                        custom_muscles_json: canonical_muscles_json(&review.custom_muscles)?,
                        effort: review.effort,
                        feelings_json: serde_json::to_string(&review.feelings)?,
                        notes: review.notes.clone(),
                        source_platform: export.platform.clone(),
                        source_device_id: export.device_id.clone(),
                    },
                );
            }
        }

        collect_preferences(
            &export.log,
            &export.platform,
            &export.device_id,
            &mut merged_prefs,
        )?;

        if let Some(ref ov) = export.log.day_plan_override {
            crate::sync_conflicts::validate_day_plan_date(&ov.date)?;
            crate::sync_conflicts::validate_day_plan_kind(&ov.kind)?;
            merged_day_plan_overrides.insert(
                ov.date.clone(),
                MergedDayPlanOverride {
                    date: ov.date.clone(),
                    kind: ov.kind.clone(),
                    source_platform: export.platform.clone(),
                    source_device_id: export.device_id.clone(),
                },
            );
        }
    }

    // Upgrade Vault schema (e.g. v2 -> v3) without disturbing existing v0.2.0 tables.
    db.apply_migrations_up_to(LATEST_SCHEMA_VERSION)?;
    let to_schema_version = db.schema_version()?;

    let mut report = MigrationReport {
        run_id: run_id.clone(),
        input_fingerprint_sha256: input_fingerprint_sha256.clone(),
        from_schema_version,
        to_schema_version,
        gyms: EntityCounts::default(),
        routines: EntityCounts::default(),
        workouts: EntityCounts::default(),
        sets: EntityCounts::default(),
        preferences: EntityCounts::default(),
        reviews: EntityCounts::default(),
        healthkit_links: EntityCounts::default(),
        day_plan_overrides: EntityCounts::default(),
        resolved_imported_reviews: 0,
        unresolved_imported_reviews: 0,
        legacy_sets_assigned_uuidv5,
    };

    let tx = db
        .conn_mut()
        .transaction_with_behavior(TransactionBehavior::Immediate)?;
    let mut batch_rev = LazyBatchRevision::new(&tx, now_rfc3339.clone())?;

    // 1-4. Upsert merged gyms, routines, workouts, sets, preferences, and day-plan overrides.
    for gym in merged_gyms.values() {
        upsert_gym(&tx, gym, &now_rfc3339, &mut batch_rev, &mut report.gyms)?;
    }
    for routine in merged_routines.values() {
        upsert_routine(&tx, routine, &mut batch_rev, &mut report.routines)?;
    }
    for workout in merged_workouts.values() {
        upsert_workout(&tx, workout, &mut batch_rev, &mut report.workouts)?;
    }
    for set in merged_sets.values() {
        upsert_set(&tx, set, &now_rfc3339, &mut batch_rev, &mut report.sets)?;
    }
    for pref in merged_prefs.values() {
        upsert_preference(
            &tx,
            pref,
            &now_rfc3339,
            &mut batch_rev,
            &mut report.preferences,
        )?;
    }
    for ov in merged_day_plan_overrides.values() {
        upsert_day_plan_override(
            &tx,
            ov,
            &now_rfc3339,
            &mut batch_rev,
            &mut report.day_plan_overrides,
        )?;
    }

    // 5. Merge HealthKit / Health Connect links across Vault raw_workouts + workout_pairs +
    //    time-overlap matching + explicit links before upserting once per key.
    let raw_workouts = load_live_raw_workouts(&tx)?;
    let pair_map = load_active_workout_pairs(&tx)?;
    let completed_sessions = load_completed_training_workouts(&tx)?;
    let time_matches = match_training_to_raw_workouts(&completed_sessions, &raw_workouts);

    let mut merged_links: BTreeMap<(String, String), MergedHealthLink> = BTreeMap::new();
    for raw in &raw_workouts {
        let ext_norm = normalize_uuid_lower_or_raw(&raw.origin_record_id);
        let canonical_id = pair_map
            .get(&raw.id)
            .cloned()
            .unwrap_or_else(|| raw.id.clone());
        let matched_training = time_matches.get(&raw.id).cloned();
        let link_source = if matched_training.is_some() {
            "raw_workout_time_match"
        } else {
            "vault_raw_workout"
        };
        merged_links.insert(
            (raw.ecosystem.clone(), ext_norm.clone()),
            MergedHealthLink {
                ecosystem: raw.ecosystem.clone(),
                external_workout_id: ext_norm,
                canonical_workout_id: canonical_id,
                raw_workout_id: Some(raw.id.clone()),
                training_workout_id: matched_training,
                link_source: link_source.to_string(),
            },
        );
    }

    for link in &input.explicit_links {
        let ext_norm = normalize_uuid_lower_or_raw(&link.external_workout_id);
        let raw_match = raw_workouts.iter().find(|r| {
            r.ecosystem == link.ecosystem
                && normalize_uuid_lower_or_raw(&r.origin_record_id) == ext_norm
        });
        let raw_id = link
            .raw_workout_id
            .clone()
            .or_else(|| raw_match.map(|r| r.id.clone()));
        let canonical_id = link
            .canonical_workout_id
            .clone()
            .or_else(|| {
                raw_id
                    .as_ref()
                    .and_then(|rid| pair_map.get(rid).cloned().or_else(|| Some(rid.clone())))
            })
            .unwrap_or_else(|| ext_norm.clone());
        let training_id = link
            .training_workout_id
            .as_deref()
            .map(normalize_uuid_lower_or_raw)
            .or_else(|| raw_id.as_ref().and_then(|rid| time_matches.get(rid).cloned()));
        merged_links.insert(
            (link.ecosystem.clone(), ext_norm.clone()),
            MergedHealthLink {
                ecosystem: link.ecosystem.clone(),
                external_workout_id: ext_norm,
                canonical_workout_id: canonical_id,
                raw_workout_id: raw_id,
                training_workout_id: training_id,
                link_source: link.link_source.clone(),
            },
        );
    }

    for link in merged_links.values() {
        upsert_healthkit_link(&tx, link, &now_rfc3339, &mut report.healthkit_links)?;
    }

    // 6. Resolve ImportedReviews (`base64(SHA256(namespace + external_uuid))`) -> training_reviews.
    for export in &parsed_exports {
        let Some(ref reviews_map) = export.imported_reviews else {
            continue;
        };
        if reviews_map.is_empty() {
            continue;
        }
        let namespace = export
            .review_namespace
            .as_deref()
            .context("missing review namespace for imported reviews")?;

        let mut hash_to_target: HashMap<String, (String, Option<String>)> = HashMap::new();
        for ((eco, ext_id), link) in &merged_links {
            if eco == &export.platform {
                let hash_key = imported_review_lookup_key(namespace, ext_id);
                hash_to_target.insert(hash_key, (ext_id.clone(), link.training_workout_id.clone()));
            }
        }
        for raw in &raw_workouts {
            if raw.ecosystem == export.platform {
                let ext_norm = normalize_uuid_lower_or_raw(&raw.origin_record_id);
                let hash_raw = imported_review_lookup_key(namespace, &raw.origin_record_id);
                hash_to_target
                    .entry(hash_raw)
                    .or_insert_with(|| (ext_norm, time_matches.get(&raw.id).cloned()));
            }
        }

        for (opaque_hash, review) in reviews_map {
            if let Some((ext_id, training_id)) = hash_to_target.get(opaque_hash) {
                report.resolved_imported_reviews += 1;
                let review_id = Uuid::new_v5(
                    &MIGRATION_UUID_NAMESPACE,
                    format!("imported_review|{}|{}", export.platform, ext_id).as_bytes(),
                )
                .to_string();
                merged_reviews.insert(
                    review_id.clone(),
                    MergedReview {
                        review_id,
                        target_kind: "imported_workout".to_string(),
                        training_workout_id: training_id.clone(),
                        ecosystem: Some(export.platform.clone()),
                        external_workout_id: Some(ext_id.clone()),
                        review_namespace: Some(namespace.to_string()),
                        opaque_key_hash: Some(opaque_hash.clone()),
                        split: review.split.clone(),
                        custom_muscles_json: canonical_muscles_json(&review.custom_muscles)?,
                        effort: review.effort,
                        feelings_json: serde_json::to_string(&review.feelings)?,
                        notes: review.notes.clone(),
                        source_platform: export.platform.clone(),
                        source_device_id: export.device_id.clone(),
                    },
                );
            } else {
                report.unresolved_imported_reviews += 1;
                let review_id = Uuid::new_v5(
                    &MIGRATION_UUID_NAMESPACE,
                    format!(
                        "imported_review_opaque|{}|{}|{}",
                        export.platform, namespace, opaque_hash
                    )
                    .as_bytes(),
                )
                .to_string();
                merged_reviews.insert(
                    review_id.clone(),
                    MergedReview {
                        review_id,
                        target_kind: "imported_workout".to_string(),
                        training_workout_id: None,
                        ecosystem: Some(export.platform.clone()),
                        external_workout_id: None,
                        review_namespace: Some(namespace.to_string()),
                        opaque_key_hash: Some(opaque_hash.clone()),
                        split: review.split.clone(),
                        custom_muscles_json: canonical_muscles_json(&review.custom_muscles)?,
                        effort: review.effort,
                        feelings_json: serde_json::to_string(&review.feelings)?,
                        notes: review.notes.clone(),
                        source_platform: export.platform.clone(),
                        source_device_id: export.device_id.clone(),
                    },
                );
            }
        }
    }

    for review in merged_reviews.values() {
        upsert_review(
            &tx,
            review,
            &now_rfc3339,
            &mut batch_rev,
            &mut report.reviews,
        )?;
    }

    // 7. Record deterministic migration_runs audit entry (idempotent per input fingerprint).
    let summary_json = serde_json::to_string(&report)?;
    tx.execute(
        "INSERT INTO migration_runs (run_id, input_fingerprint_sha256, from_schema_version, to_schema_version, summary_json, executed_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)
         ON CONFLICT(run_id) DO UPDATE SET
            from_schema_version = excluded.from_schema_version,
            to_schema_version = excluded.to_schema_version,
            summary_json = excluded.summary_json,
            executed_at = excluded.executed_at",
        params![
            report.run_id,
            report.input_fingerprint_sha256,
            report.from_schema_version,
            report.to_schema_version,
            summary_json,
            now_rfc3339
        ],
    )?;

    tx.commit()?;
    crate::dedupe_bridge::sync_vault_to_dedupe_engine(db)?;
    Ok(report)
}

fn collect_preferences(
    log: &HearthTrainingLog,
    platform: &str,
    device_id: &str,
    out: &mut BTreeMap<(String, String), MergedPreference>,
) -> Result<()> {
    let mut put = |scope: &str, key: &str, value_json: String| {
        out.insert(
            (scope.to_string(), key.to_string()),
            MergedPreference {
                scope: scope.to_string(),
                pref_key: key.to_string(),
                value_json,
                source_platform: platform.to_string(),
                source_device_id: device_id.to_string(),
            },
        );
    };

    if let Some(ref gym_id) = log.selected_gym_id {
        put(
            "setting",
            "selectedGymID",
            serde_json::to_string(&normalize_uuid_lower_or_raw(gym_id))?,
        );
    }
    if let Some(ref gym_id) = log.setup_gym_id {
        put(
            "setting",
            "setupGymID",
            serde_json::to_string(&normalize_uuid_lower_or_raw(gym_id))?,
        );
    }
    if let Some(ref split) = log.default_split {
        put("setting", "defaultSplit", serde_json::to_string(split)?);
    }
    if let Some(minutes) = log.minutes {
        put("setting", "minutes", serde_json::to_string(&minutes)?);
    }
    if let Some(ref variability) = log.variability {
        put(
            "setting",
            "variability",
            serde_json::to_string(variability)?,
        );
    }
    if let Some(ref goal) = log.goal {
        put("setting", "goal", serde_json::to_string(goal)?);
    }
    if let Some(days) = log.training_days_per_week {
        put(
            "setting",
            "trainingDaysPerWeek",
            serde_json::to_string(&days)?,
        );
    }
    if let Some(flag) = log.start_with_suggestions {
        put(
            "setting",
            "startWithSuggestions",
            serde_json::to_string(&flag)?,
        );
    }
    if let Some(flag) = log.rest_alerts_enabled {
        put(
            "setting",
            "restAlertsEnabled",
            serde_json::to_string(&flag)?,
        );
    }
    if let Some(flag) = log.anchor_heavy_barbell_first {
        put(
            "setting",
            "anchorHeavyBarbellFirst",
            serde_json::to_string(&flag)?,
        );
    }
    if let Some(ref temp_id) = log.temporary_gym_return_id {
        put(
            "setting",
            "temporaryGymReturnID",
            serde_json::to_string(&normalize_uuid_lower_or_raw(temp_id))?,
        );
    }

    for (exercise, pref) in &log.preferences.0 {
        put("exercise_pref", exercise, serde_json::to_string(pref)?);
    }
    if let Some(ref notes) = log.preference_notes {
        for (exercise, note) in &notes.0 {
            put("exercise_note", exercise, serde_json::to_string(note)?);
        }
    }
    if let Some(ref schemes) = log.loading_schemes {
        for (exercise, scheme) in &schemes.0 {
            put("loading_scheme", exercise, serde_json::to_string(scheme)?);
        }
    }
    for (group, target) in &log.weekly_goal.0 {
        put("weekly_goal", group, serde_json::to_string(target)?);
    }
    if let Some(ref paused) = log.paused_days {
        for (method, day) in &paused.0 {
            put("paused_day", method, serde_json::to_string(day)?);
        }
    }
    if let Some(ref overrides) = log.recovery_overrides {
        for (muscle, ov) in &overrides.0 {
            put("recovery_override", muscle, serde_json::to_string(ov)?);
        }
    }
    if let Some(ref profile) = log.strength_profile {
        put("strength_profile", "default", serde_json::to_string(profile)?);
    }
    if let Some(ref health) = log.health {
        let mut normalized = health.clone();
        if let Some(ref ns) = health.review_store_id {
            normalized.review_store_id = Some(normalize_uuid_lower_or_raw(ns));
        }
        put(
            "health_settings",
            platform,
            serde_json::to_string(&normalized)?,
        );
    }
    if let Some(ref priority) = log.coach_priority {
        put("coach_priority", "default", serde_json::to_string(priority)?);
    }
    if let Some(ref notes) = log.station_notes {
        for note in notes {
            let mut normalized = note.clone();
            normalized.gym_id = normalize_uuid_lower_or_raw(&note.gym_id);
            let key = format!(
                "{}|{}|{}",
                normalized.gym_id,
                normalized.exercise,
                normalized.station.trim().to_lowercase()
            );
            put("station_notes", &key, serde_json::to_string(&normalized)?);
        }
    }

    Ok(())
}

fn has_training_tombstone(
    tx: &Transaction<'_>,
    entity_type: &str,
    entity_id: &str,
) -> Result<bool> {
    let exists: bool = tx.query_row(
        "SELECT EXISTS(
            SELECT 1 FROM training_tombstones
            WHERE entity_type = ?1 AND entity_id = ?2
        )",
        params![entity_type, entity_id],
        |r| r.get::<_, i64>(0).map(|n| n != 0),
    )?;
    Ok(exists)
}

fn is_workout_deleted_or_missing(tx: &Transaction<'_>, workout_id: &str) -> Result<bool> {
    if has_training_tombstone(tx, "workout", workout_id)? {
        return Ok(true);
    }
    let is_deleted: Option<i64> = tx
        .query_row(
            "SELECT is_deleted FROM training_workouts WHERE id = ?1",
            [workout_id],
            |r| r.get(0),
        )
        .optional()?;
    Ok(match is_deleted {
        None => true,
        Some(flag) => flag != 0,
    })
}

fn clear_entity_revision_meta(
    tx: &Transaction<'_>,
    entity_type: &str,
    entity_id: &str,
) -> Result<()> {
    tx.execute(
        "DELETE FROM training_entity_revisions
         WHERE entity_type = ?1 AND entity_id = ?2",
        params![entity_type, entity_id],
    )?;
    Ok(())
}

fn upsert_gym(
    tx: &Transaction<'_>,
    gym: &MergedGym,
    now: &str,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "gym", &gym.id)? {
        counts.unchanged += 1;
        return Ok(());
    }

    type GymRow = (
        String,
        String,
        String,
        String,
        String,
        Option<i64>,
        Option<String>,
        Option<String>,
        Option<i64>,
        Option<String>,
        i64,
    );

    let existing: Option<GymRow> = tx
        .query_row(
            "SELECT name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                    single_dumbbell, bar_plates_json, bar_plate_pairs_json,
                    use_plate_increments, custom_ranges_json, is_deleted
             FROM training_gyms WHERE id = ?1",
            [&gym.id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                    r.get(8)?,
                    r.get(9)?,
                    r.get(10)?,
                ))
            },
        )
        .optional()?;

    let incoming: GymRow = (
        gym.name.clone(),
        gym.unit.clone(),
        gym.equipment_json.clone(),
        gym.bar_range_json.clone(),
        gym.dumbbell_range_json.clone(),
        gym.single_dumbbell,
        gym.bar_plates_json.clone(),
        gym.bar_plate_pairs_json.clone(),
        gym.use_plate_increments,
        gym.custom_ranges_json.clone(),
        0,
    );

    match existing {
        Some(prev) if prev.10 != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_gyms (
                    id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                    single_dumbbell, bar_plates_json, bar_plate_pairs_json, use_plate_increments,
                    custom_ranges_json, source_platform, source_device_id, revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, 0, ?15)",
                params![
                    gym.id,
                    gym.name,
                    gym.unit,
                    gym.equipment_json,
                    gym.bar_range_json,
                    gym.dumbbell_range_json,
                    gym.single_dumbbell,
                    gym.bar_plates_json,
                    gym.bar_plate_pairs_json,
                    gym.use_plate_increments,
                    gym.custom_ranges_json,
                    gym.source_platform,
                    gym.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "gym", &gym.id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_gyms SET
                    name = ?2, unit = ?3, equipment_json = ?4, bar_range_json = ?5,
                    dumbbell_range_json = ?6, single_dumbbell = ?7, bar_plates_json = ?8,
                    bar_plate_pairs_json = ?9, use_plate_increments = ?10, custom_ranges_json = ?11,
                    source_platform = ?12, source_device_id = ?13, revision = ?14,
                    is_deleted = 0, updated_at = ?15
                 WHERE id = ?1",
                params![
                    gym.id,
                    gym.name,
                    gym.unit,
                    gym.equipment_json,
                    gym.bar_range_json,
                    gym.dumbbell_range_json,
                    gym.single_dumbbell,
                    gym.bar_plates_json,
                    gym.bar_plate_pairs_json,
                    gym.use_plate_increments,
                    gym.custom_ranges_json,
                    gym.source_platform,
                    gym.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "gym", &gym.id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_routine(
    tx: &Transaction<'_>,
    routine: &MergedRoutine,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "routine", &routine.id)? {
        counts.unchanged += 1;
        return Ok(());
    }

    type RoutineRow = (
        String,
        String,
        i64,
        String,
        Option<String>,
        String,
        String,
        i64,
    );

    let existing: Option<RoutineRow> = tx
        .query_row(
            "SELECT name, split, minutes, unit, source_gym_name, default_mode, lifts_json, is_deleted
             FROM training_routines WHERE id = ?1",
            [&routine.id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                ))
            },
        )
        .optional()?;

    let incoming: RoutineRow = (
        routine.name.clone(),
        routine.split.clone(),
        routine.minutes,
        routine.unit.clone(),
        routine.source_gym_name.clone(),
        routine.default_mode.clone(),
        routine.lifts_json.clone(),
        0,
    );

    match existing {
        Some(prev) if prev.7 != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_routines (
                    id, name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
                    source_platform, source_device_id, revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0, ?12)",
                params![
                    routine.id,
                    routine.name,
                    routine.split,
                    routine.minutes,
                    routine.unit,
                    routine.source_gym_name,
                    routine.default_mode,
                    routine.lifts_json,
                    routine.source_platform,
                    routine.source_device_id,
                    rev,
                    routine.updated_at
                ],
            )?;
            clear_entity_revision_meta(tx, "routine", &routine.id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_routines SET
                    name = ?2, split = ?3, minutes = ?4, unit = ?5, source_gym_name = ?6,
                    default_mode = ?7, lifts_json = ?8, source_platform = ?9,
                    source_device_id = ?10, revision = ?11, is_deleted = 0, updated_at = ?12
                 WHERE id = ?1",
                params![
                    routine.id,
                    routine.name,
                    routine.split,
                    routine.minutes,
                    routine.unit,
                    routine.source_gym_name,
                    routine.default_mode,
                    routine.lifts_json,
                    routine.source_platform,
                    routine.source_device_id,
                    rev,
                    routine.updated_at
                ],
            )?;
            clear_entity_revision_meta(tx, "routine", &routine.id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_workout(
    tx: &Transaction<'_>,
    workout: &MergedWorkout,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "workout", &workout.id)? {
        counts.unchanged += 1;
        return Ok(());
    }

    type WorkoutRow = (
        String,
        String,
        String,
        i64,
        String,
        String,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<String>,
        String,
        i64,
    );

    let existing: Option<WorkoutRow> = tx
        .query_row(
            "SELECT status, gym_id, split, minutes, plan_json, started_at, finished_at,
                    prepared_set_json, rest_started_at, rest_until, origin_record_id, is_deleted
             FROM training_workouts WHERE id = ?1",
            [&workout.id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                    r.get(8)?,
                    r.get(9)?,
                    r.get(10)?,
                    r.get(11)?,
                ))
            },
        )
        .optional()?;

    let incoming: WorkoutRow = (
        workout.status.clone(),
        workout.gym_id.clone(),
        workout.split.clone(),
        workout.minutes,
        workout.plan_json.clone(),
        workout.started_at.clone(),
        workout.finished_at.clone(),
        workout.prepared_set_json.clone(),
        workout.rest_started_at.clone(),
        workout.rest_until.clone(),
        workout.origin_record_id.clone(),
        0,
    );

    match existing {
        Some(prev) if prev.11 != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_workouts (
                    id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
                    prepared_set_json, rest_started_at, rest_until, source_platform,
                    source_device_id, origin_record_id, revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, ?16)",
                params![
                    workout.id,
                    workout.status,
                    workout.gym_id,
                    workout.split,
                    workout.minutes,
                    workout.plan_json,
                    workout.started_at,
                    workout.finished_at,
                    workout.prepared_set_json,
                    workout.rest_started_at,
                    workout.rest_until,
                    workout.source_platform,
                    workout.source_device_id,
                    workout.origin_record_id,
                    rev,
                    workout.updated_at
                ],
            )?;
            clear_entity_revision_meta(tx, "workout", &workout.id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_workouts SET
                    status = ?2, gym_id = ?3, split = ?4, minutes = ?5, plan_json = ?6,
                    started_at = ?7, finished_at = ?8, prepared_set_json = ?9,
                    rest_started_at = ?10, rest_until = ?11, source_platform = ?12,
                    source_device_id = ?13, origin_record_id = ?14, revision = ?15,
                    is_deleted = 0, updated_at = ?16
                 WHERE id = ?1",
                params![
                    workout.id,
                    workout.status,
                    workout.gym_id,
                    workout.split,
                    workout.minutes,
                    workout.plan_json,
                    workout.started_at,
                    workout.finished_at,
                    workout.prepared_set_json,
                    workout.rest_started_at,
                    workout.rest_until,
                    workout.source_platform,
                    workout.source_device_id,
                    workout.origin_record_id,
                    rev,
                    workout.updated_at
                ],
            )?;
            clear_entity_revision_meta(tx, "workout", &workout.id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_set(
    tx: &Transaction<'_>,
    set: &MergedSet,
    now: &str,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "set", &set.id)?
        || is_workout_deleted_or_missing(tx, &set.workout_id)?
    {
        counts.unchanged += 1;
        return Ok(());
    }

    type SetRow = (String, i64, String, u64, i64, i64, Option<i64>, String, i64);

    let existing_set: Option<SetRow> = tx
        .query_row(
            "SELECT workout_id, completed_index, exercise, load, reps, is_warmup,
                    reps_in_reserve, logged_at, is_deleted
             FROM training_sets WHERE id = ?1",
            [&set.id],
            |r| {
                let load: f64 = r.get(3)?;
                let normalized_load = if load == 0.0 { 0.0 } else { load };
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    normalized_load.to_bits(),
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                    r.get(8)?,
                ))
            },
        )
        .optional()?;

    let incoming_set: SetRow = (
        set.workout_id.clone(),
        set.completed_index,
        set.exercise.clone(),
        set.load.to_bits(),
        set.reps,
        set.is_warmup,
        set.reps_in_reserve,
        set.logged_at.clone(),
        0,
    );

    match existing_set {
        Some(prev) if prev.8 != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_sets (
                    id, workout_id, completed_index, exercise, load, reps, is_warmup,
                    reps_in_reserve, logged_at, source_platform, source_device_id,
                    revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, 0, ?13)",
                params![
                    set.id,
                    set.workout_id,
                    set.completed_index,
                    set.exercise,
                    set.load,
                    set.reps,
                    set.is_warmup,
                    set.reps_in_reserve,
                    set.logged_at,
                    set.source_platform,
                    set.source_device_id,
                    rev,
                    set.logged_at
                ],
            )?;
            clear_entity_revision_meta(tx, "set", &set.id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming_set => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_sets SET
                    workout_id = ?2, completed_index = ?3, exercise = ?4, load = ?5,
                    reps = ?6, is_warmup = ?7, reps_in_reserve = ?8, logged_at = ?9,
                    source_platform = ?10, source_device_id = ?11, revision = ?12,
                    is_deleted = 0, updated_at = ?13
                 WHERE id = ?1",
                params![
                    set.id,
                    set.workout_id,
                    set.completed_index,
                    set.exercise,
                    set.load,
                    set.reps,
                    set.is_warmup,
                    set.reps_in_reserve,
                    set.logged_at,
                    set.source_platform,
                    set.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "set", &set.id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_preference(
    tx: &Transaction<'_>,
    pref: &MergedPreference,
    now: &str,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    let entity_id = preference_entity_id(&pref.scope, &pref.pref_key);
    if has_training_tombstone(tx, "preference", &entity_id)? {
        counts.unchanged += 1;
        return Ok(());
    }

    let existing: Option<String> = tx
        .query_row(
            "SELECT value_json FROM training_preferences WHERE scope = ?1 AND pref_key = ?2",
            params![pref.scope, pref.pref_key],
            |r| r.get(0),
        )
        .optional()?;

    match existing {
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_preferences (
                    scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![
                    pref.scope,
                    pref.pref_key,
                    pref.value_json,
                    pref.source_platform,
                    pref.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "preference", &entity_id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == pref.value_json => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_preferences SET
                    value_json = ?3, source_platform = ?4, source_device_id = ?5,
                    revision = ?6, updated_at = ?7
                 WHERE scope = ?1 AND pref_key = ?2",
                params![
                    pref.scope,
                    pref.pref_key,
                    pref.value_json,
                    pref.source_platform,
                    pref.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "preference", &entity_id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_review(
    tx: &Transaction<'_>,
    review: &MergedReview,
    now: &str,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "review", &review.review_id)? {
        counts.unchanged += 1;
        return Ok(());
    }
    if let Some(ref wid) = review.training_workout_id {
        if is_workout_deleted_or_missing(tx, wid)? {
            counts.unchanged += 1;
            return Ok(());
        }
    }

    type ReviewRow = (
        String,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<String>,
        String,
        Option<i64>,
        String,
        String,
        i64,
    );

    let existing: Option<ReviewRow> = tx
        .query_row(
            "SELECT target_kind, training_workout_id, ecosystem, external_workout_id,
                    review_namespace, opaque_key_hash, split, custom_muscles_json,
                    effort, feelings_json, notes, is_deleted
             FROM training_reviews WHERE review_id = ?1",
            [&review.review_id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                    r.get(8)?,
                    r.get(9)?,
                    r.get(10)?,
                    r.get(11)?,
                ))
            },
        )
        .optional()?;

    let incoming: ReviewRow = (
        review.target_kind.clone(),
        review.training_workout_id.clone(),
        review.ecosystem.clone(),
        review.external_workout_id.clone(),
        review.review_namespace.clone(),
        review.opaque_key_hash.clone(),
        review.split.clone(),
        review.custom_muscles_json.clone(),
        review.effort,
        review.feelings_json.clone(),
        review.notes.clone(),
        0,
    );

    match existing {
        Some(prev) if prev.11 != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_reviews (
                    review_id, target_kind, training_workout_id, ecosystem, external_workout_id,
                    review_namespace, opaque_key_hash, split, custom_muscles_json, effort,
                    feelings_json, notes, source_platform, source_device_id, revision,
                    is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, ?16)",
                params![
                    review.review_id,
                    review.target_kind,
                    review.training_workout_id,
                    review.ecosystem,
                    review.external_workout_id,
                    review.review_namespace,
                    review.opaque_key_hash,
                    review.split,
                    review.custom_muscles_json,
                    review.effort,
                    review.feelings_json,
                    review.notes,
                    review.source_platform,
                    review.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "review", &review.review_id)?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_reviews SET
                    target_kind = ?2, training_workout_id = ?3, ecosystem = ?4,
                    external_workout_id = ?5, review_namespace = ?6, opaque_key_hash = ?7,
                    split = ?8, custom_muscles_json = ?9, effort = ?10, feelings_json = ?11,
                    notes = ?12, source_platform = ?13, source_device_id = ?14,
                    revision = ?15, is_deleted = 0, updated_at = ?16
                 WHERE review_id = ?1",
                params![
                    review.review_id,
                    review.target_kind,
                    review.training_workout_id,
                    review.ecosystem,
                    review.external_workout_id,
                    review.review_namespace,
                    review.opaque_key_hash,
                    review.split,
                    review.custom_muscles_json,
                    review.effort,
                    review.feelings_json,
                    review.notes,
                    review.source_platform,
                    review.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "review", &review.review_id)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_healthkit_link(
    tx: &Transaction<'_>,
    link: &MergedHealthLink,
    now: &str,
    counts: &mut EntityCounts,
) -> Result<()> {
    type LinkRow = (String, Option<String>, Option<String>, String);

    let existing: Option<LinkRow> = tx
        .query_row(
            "SELECT canonical_workout_id, raw_workout_id, training_workout_id, link_source
             FROM healthkit_workout_links
             WHERE ecosystem = ?1 AND external_workout_id = ?2",
            params![link.ecosystem, link.external_workout_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()?;

    let incoming: LinkRow = (
        link.canonical_workout_id.clone(),
        link.raw_workout_id.clone(),
        link.training_workout_id.clone(),
        link.link_source.clone(),
    );

    match existing {
        None => {
            tx.execute(
                "INSERT INTO healthkit_workout_links (
                    ecosystem, external_workout_id, canonical_workout_id, raw_workout_id,
                    training_workout_id, link_source, created_at, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7)",
                params![
                    link.ecosystem,
                    link.external_workout_id,
                    link.canonical_workout_id,
                    link.raw_workout_id,
                    link.training_workout_id,
                    link.link_source,
                    now
                ],
            )?;
            counts.inserted += 1;
        }
        Some(prev) if prev == incoming => {
            counts.unchanged += 1;
        }
        Some(_) => {
            tx.execute(
                "UPDATE healthkit_workout_links SET
                    canonical_workout_id = ?3,
                    raw_workout_id = COALESCE(?4, raw_workout_id),
                    training_workout_id = COALESCE(?5, training_workout_id),
                    link_source = ?6,
                    updated_at = ?7
                 WHERE ecosystem = ?1 AND external_workout_id = ?2",
                params![
                    link.ecosystem,
                    link.external_workout_id,
                    link.canonical_workout_id,
                    link.raw_workout_id,
                    link.training_workout_id,
                    link.link_source,
                    now
                ],
            )?;
            counts.updated += 1;
        }
    }
    Ok(())
}

fn upsert_day_plan_override(
    tx: &Transaction<'_>,
    ov: &MergedDayPlanOverride,
    now: &str,
    batch_rev: &mut LazyBatchRevision,
    counts: &mut EntityCounts,
) -> Result<()> {
    if has_training_tombstone(tx, "day_plan_override", &ov.date)? {
        counts.unchanged += 1;
        return Ok(());
    }

    let existing: Option<(String, i64)> = tx
        .query_row(
            "SELECT kind, is_deleted FROM training_day_plan_overrides WHERE date = ?1",
            [&ov.date],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;

    match existing {
        Some((_, is_deleted)) if is_deleted != 0 => {
            counts.unchanged += 1;
        }
        None => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "INSERT INTO training_day_plan_overrides (
                    date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, 0, ?6)",
                params![
                    ov.date,
                    ov.kind,
                    ov.source_platform,
                    ov.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "day_plan_override", &ov.date)?;
            counts.inserted += 1;
        }
        Some((prev_kind, 0)) if prev_kind == ov.kind => {
            counts.unchanged += 1;
        }
        Some(_) => {
            let rev = batch_rev.allocate(tx)?;
            tx.execute(
                "UPDATE training_day_plan_overrides SET
                    kind = ?2,
                    source_platform = ?3,
                    source_device_id = ?4,
                    revision = ?5,
                    is_deleted = 0,
                    updated_at = ?6
                 WHERE date = ?1",
                params![
                    ov.date,
                    ov.kind,
                    ov.source_platform,
                    ov.source_device_id,
                    rev,
                    now
                ],
            )?;
            clear_entity_revision_meta(tx, "day_plan_override", &ov.date)?;
            counts.updated += 1;
        }
    }
    Ok(())
}

struct LiveRawWorkout {
    id: String,
    ecosystem: String,
    origin_record_id: String,
    raw_activity_type: String,
    canonical_subtype: String,
    start_time: Option<DateTime<Utc>>,
    end_time: Option<DateTime<Utc>>,
}

impl LiveRawWorkout {
    fn is_strength_or_core(&self) -> bool {
        let a = self.canonical_subtype.to_lowercase();
        let b = self.raw_activity_type.to_lowercase();
        a.contains("strength")
            || a.contains("core")
            || b.contains("strength")
            || b.contains("core")
            || b.contains("weight")
    }
}

fn load_live_raw_workouts(tx: &Transaction<'_>) -> Result<Vec<LiveRawWorkout>> {
    let mut stmt = tx.prepare(
        "SELECT id, ecosystem, origin_record_id, raw_activity_type, canonical_subtype, start_time, end_time
         FROM raw_workouts
         WHERE is_deleted = 0
         ORDER BY start_time ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        let start_str: String = r.get(5)?;
        let end_str: String = r.get(6)?;
        Ok(LiveRawWorkout {
            id: r.get(0)?,
            ecosystem: r.get(1)?,
            origin_record_id: r.get(2)?,
            raw_activity_type: r.get(3)?,
            canonical_subtype: r.get(4)?,
            start_time: DateTime::parse_from_rfc3339(&start_str)
                .ok()
                .map(|dt| dt.with_timezone(&Utc)),
            end_time: DateTime::parse_from_rfc3339(&end_str)
                .ok()
                .map(|dt| dt.with_timezone(&Utc)),
        })
    })?;
    let mut out = Vec::new();
    for row in rows {
        out.push(row?);
    }
    Ok(out)
}

fn load_active_workout_pairs(tx: &Transaction<'_>) -> Result<HashMap<String, String>> {
    let mut stmt = tx.prepare(
        "SELECT id, ios_workout_id, android_workout_id
         FROM workout_pairs
         WHERE match_status IN ('auto_matched', 'manual_paired')",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
        ))
    })?;
    let mut map = HashMap::new();
    for row in rows {
        let (pair_id, ios_id, android_id) = row?;
        map.insert(ios_id, pair_id.clone());
        map.insert(android_id, pair_id);
    }
    Ok(map)
}

struct CompletedTrainingWindow {
    id: String,
    start: DateTime<Utc>,
    end: DateTime<Utc>,
}

fn load_completed_training_workouts(tx: &Transaction<'_>) -> Result<Vec<CompletedTrainingWindow>> {
    let mut stmt = tx.prepare(
        "SELECT id, started_at, finished_at
         FROM training_workouts
         WHERE is_deleted = 0 AND status = 'completed' AND finished_at IS NOT NULL
         ORDER BY started_at ASC, id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
        ))
    })?;
    let mut out = Vec::new();
    for row in rows {
        let (id, start_s, end_s) = row?;
        if let (Ok(start), Ok(end)) = (
            DateTime::parse_from_rfc3339(&start_s),
            DateTime::parse_from_rfc3339(&end_s),
        ) {
            let start = start.with_timezone(&Utc);
            let end = end.with_timezone(&Utc);
            if end > start {
                out.push(CompletedTrainingWindow { id, start, end });
            }
        }
    }
    Ok(out)
}

/// Unambiguous per-ecosystem 1-to-1 60% time-overlap matcher mirroring Hearth Fit's `HealthMatches`.
/// Running per ecosystem allows paired iOS + Android watch recordings of the same lifting session
/// to both link cleanly to the corresponding `training_workout_id`, while still rejecting genuine
/// same-ecosystem overlaps as ambiguous.
/// Returns `raw_workout_id -> training_workout_id`.
fn match_training_to_raw_workouts(
    sessions: &[CompletedTrainingWindow],
    raws: &[LiveRawWorkout],
) -> HashMap<String, String> {
    let mut matched_raw_to_training = HashMap::new();

    for ecosystem in ["ios", "android"] {
        let mut candidates_by_session: HashMap<&str, Vec<&str>> = HashMap::new();
        let mut counts_by_raw: HashMap<&str, usize> = HashMap::new();

        for raw in raws {
            if raw.ecosystem != ecosystem || !raw.is_strength_or_core() {
                continue;
            }
            let (Some(raw_start), Some(raw_end)) = (raw.start_time, raw.end_time) else {
                continue;
            };
            if raw_end <= raw_start {
                continue;
            }
            let raw_elapsed = (raw_end - raw_start).num_milliseconds() as f64 / 1000.0;
            for session in sessions {
                if session.start >= raw_end || session.end <= raw_start {
                    continue;
                }
                let overlap_start = session.start.max(raw_start);
                let overlap_end = session.end.min(raw_end);
                let overlap_sec = (overlap_end - overlap_start).num_milliseconds() as f64 / 1000.0;
                let session_elapsed = (session.end - session.start).num_milliseconds() as f64 / 1000.0;
                let longest = session_elapsed.max(raw_elapsed);
                if longest > 0.0 && overlap_sec >= longest * 0.60 {
                    candidates_by_session
                        .entry(session.id.as_str())
                        .or_default()
                        .push(raw.id.as_str());
                    *counts_by_raw.entry(raw.id.as_str()).or_insert(0) += 1;
                }
            }
        }

        for (session_id, raw_ids) in candidates_by_session {
            if raw_ids.len() == 1 {
                let raw_id = raw_ids[0];
                if counts_by_raw.get(raw_id).copied() == Some(1) {
                    matched_raw_to_training.insert(raw_id.to_string(), session_id.to_string());
                }
            }
        }
    }

    matched_raw_to_training
}

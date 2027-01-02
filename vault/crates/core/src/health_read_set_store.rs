//! Schema v8 Bevel-parity health read-set persistence, Phase A debug health inventory,
//! and Phase B Sleep/HRV/RHR detail builders.
//!
//! Security & privacy invariants:
//! - NEVER logs or returns raw health measurements in error strings, audit logs, or debug inventory.
//! - Rejects deferred/excluded v1.1 metrics (nutrition, hydration/water, caffeine, blood glucose,
//!   height, body water/bone mass, basal metabolic rate, mindfulness, cycle, clinical records)
//!   before mutating any database row.
//! - Preserves strict `(device_id, method)` isolation for HRV (`sdnn` vs `rmssd` never merged).
//! - Delegates all §11 28-day / 7-day baseline calculations directly to `health_summary.rs`
//!   without altering any formula.

use crate::canonical_triage::{
    format_sample_source_label, hrv_inputs, query_health_sample_tombstone_rev, reconciled_nights,
    record_health_sample_tombstone, rhr_inputs, sleep_inputs, summary_policy,
    CanonicalTrendMetricBaseline, MAX_TRENDS_DAYS, MAX_TZ_OFFSET_MINUTES, MIN_TZ_OFFSET_MINUTES,
};
use crate::db::Database;
use crate::dedupe_bridge::{get_canonical_revision, report_state, PolicyState, SleepState};
use crate::health_read_set::{
    is_deferred_excluded_metric, load_health_read_set_contract, HealthMetricFamily,
    HealthReadPhase, HealthReadType,
};
use crate::health_summary::{
    compute_hrv_summary, compute_median, compute_resting_hr_summary, daily_hrv, daily_rhr,
    normalize_hrv_method, sleep_days, HealthDeviceKind, SleepStageSegmentInput, SleepStageTotalsMs,
    BASELINE_MIN_DAYS, BASELINE_WINDOW_DAYS,
};
use anyhow::{bail, Result};
use chrono::{DateTime, Duration, NaiveDate, SecondsFormat, TimeZone, Utc};
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};

// ---------------------------------------------------------------------------
// Extended Ingest Request DTOs (Schema v8)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalHeartRateIngestItem {
    pub origin_record_id: String,
    #[serde(default)]
    pub workout_origin_id: Option<String>,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    #[serde(default)]
    pub sample_time: String,
    #[serde(default)]
    pub bpm: f64,
    #[serde(default)]
    pub zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub tz_name: Option<String>,
    #[serde(default)]
    pub metadata: Option<Value>,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalVitalIngestItem {
    pub origin_record_id: String,
    pub metric_type: String,
    #[serde(default)]
    pub value_kind: Option<String>,
    #[serde(default)]
    pub value: f64,
    #[serde(default)]
    pub secondary_value: Option<f64>,
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub recorded_date: String,
    #[serde(default)]
    pub recorded_at_ms: i64,
    #[serde(default)]
    pub end_at_ms: Option<i64>,
    #[serde(default)]
    pub zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub tz_name: Option<String>,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    #[serde(default)]
    pub recording_method: Option<String>,
    #[serde(default)]
    pub metadata: Option<Value>,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalBodyIngestItem {
    pub origin_record_id: String,
    pub metric_type: String,
    #[serde(default)]
    pub value_kind: Option<String>,
    #[serde(default)]
    pub value: f64,
    #[serde(default)]
    pub secondary_value: Option<f64>,
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub recorded_date: String,
    #[serde(default)]
    pub recorded_at_ms: i64,
    #[serde(default)]
    pub zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub tz_name: Option<String>,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    #[serde(default)]
    pub recording_method: Option<String>,
    #[serde(default)]
    pub metadata: Option<Value>,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CanonicalActivityIngestItem {
    pub origin_record_id: String,
    pub metric_type: String,
    #[serde(default)]
    pub start_time: String,
    #[serde(default)]
    pub end_time: String,
    #[serde(default)]
    pub start_zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub end_zone_offset_sec: Option<i32>,
    #[serde(default)]
    pub tz_name: Option<String>,
    #[serde(default)]
    pub int_value: Option<i64>,
    #[serde(default)]
    pub real_value: Option<f64>,
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_tier: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
    #[serde(default)]
    pub originating_app: Option<String>,
    #[serde(default)]
    pub recording_method: Option<String>,
    #[serde(default)]
    pub metadata: Option<Value>,
    #[serde(default)]
    pub source_revision: Option<i64>,
    #[serde(default)]
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Copy, Default)]
pub(crate) struct ExtendedIngestCounts {
    pub accepted_heart_rate: usize,
    pub accepted_vitals: usize,
    pub accepted_body: usize,
    pub accepted_activity: usize,
    pub ignored_stale: usize,
    pub blocked_tombstoned: usize,
}

fn normalize_metric_key(raw: &str) -> String {
    raw.trim().to_ascii_lowercase().replace(['-', ' '], "_")
}

fn normalize_vital_metric(raw: &str) -> Result<(&'static str, &'static str)> {
    let norm = normalize_metric_key(raw);
    if is_deferred_excluded_metric(&norm) || is_deferred_excluded_metric(raw) {
        bail!("deferred_metric_excluded: metric_type '{norm}' is deferred and not accepted");
    }
    match norm.as_str() {
        "respiratory_rate" => Ok(("respiratory_rate", "breaths/min")),
        "oxygen_saturation" => Ok(("oxygen_saturation", "percent")),
        "skin_temperature" => Ok(("skin_temperature", "degC")),
        "body_temperature" => Ok(("body_temperature", "degC")),
        "vo2_max" => Ok(("vo2_max", "ml/kg/min")),
        "blood_pressure" => Ok(("blood_pressure", "mmHg")),
        "blood_pressure_systolic" => Ok(("blood_pressure_systolic", "mmHg")),
        "blood_pressure_diastolic" => Ok(("blood_pressure_diastolic", "mmHg")),
        "heart_rate_recovery_one_minute" => Ok(("heart_rate_recovery_one_minute", "bpm")),
        "workout_effort_score" => Ok(("workout_effort_score", "score")),
        "estimated_workout_effort_score" => Ok(("estimated_workout_effort_score", "score")),
        _ => bail!("invalid_metric_type: unsupported vital metric_type '{norm}'"),
    }
}

fn normalize_body_metric(raw: &str) -> Result<(&'static str, &'static str)> {
    let norm = normalize_metric_key(raw);
    if is_deferred_excluded_metric(&norm) || is_deferred_excluded_metric(raw) {
        bail!("deferred_metric_excluded: metric_type '{norm}' is deferred and not accepted");
    }
    match norm.as_str() {
        "body_mass" | "weight" => Ok(("body_mass", "kg")),
        "body_fat_percentage" | "body_fat" => Ok(("body_fat_percentage", "percent")),
        "lean_body_mass" => Ok(("lean_body_mass", "kg")),
        "blood_pressure" => Ok(("blood_pressure", "mmHg")),
        "blood_pressure_systolic" => Ok(("blood_pressure_systolic", "mmHg")),
        "blood_pressure_diastolic" => Ok(("blood_pressure_diastolic", "mmHg")),
        _ => bail!("invalid_metric_type: unsupported body metric_type '{norm}'"),
    }
}

fn normalize_activity_metric(raw: &str) -> Result<(&'static str, &'static str)> {
    let norm = normalize_metric_key(raw);
    if is_deferred_excluded_metric(&norm) || is_deferred_excluded_metric(raw) {
        bail!("deferred_metric_excluded: metric_type '{norm}' is deferred and not accepted");
    }
    match norm.as_str() {
        "active_energy_burned" => Ok(("active_energy_burned", "kcal")),
        "active_calories_kcal" => Ok(("active_calories_kcal", "kcal")),
        "basal_energy_burned" => Ok(("basal_energy_burned", "kcal")),
        "total_calories_burned" => Ok(("total_calories_burned", "kcal")),
        "total_calories_kcal" => Ok(("total_calories_kcal", "kcal")),
        "steps" => Ok(("steps", "count")),
        "distance" => Ok(("distance", "m")),
        "distance_walk_run_m" | "distance_meters" => Ok(("distance_walk_run_m", "m")),
        "distance_cycling_m" => Ok(("distance_cycling_m", "m")),
        "distance_swimming_m" => Ok(("distance_swimming_m", "m")),
        "flights_climbed" | "floors_climbed" => Ok(("flights_climbed", "floors")),
        "elevation_gained" => Ok(("elevation_gained", "m")),
        "activity_intensity" | "apple_exercise_time" => Ok(("activity_intensity", "min")),
        "speed" => Ok(("speed", "m/s")),
        "running_speed" => Ok(("running_speed", "m/s")),
        "cycling_speed" => Ok(("cycling_speed", "m/s")),
        "power" => Ok(("power", "W")),
        "running_power" => Ok(("running_power", "W")),
        "cycling_power" => Ok(("cycling_power", "W")),
        "cycling_cadence" => Ok(("cycling_cadence", "rpm")),
        _ => bail!("invalid_metric_type: unsupported activity metric_type '{norm}'"),
    }
}

fn normalize_device_tier(raw: Option<&str>, device_kind: &str) -> &'static str {
    if let Some(t) = raw.map(str::trim).filter(|s| !s.is_empty()) {
        match t.to_ascii_lowercase().as_str() {
            "watch" | "watch_or_wearable" | "wearable" => return "watch",
            "phone" => return "phone",
            "manual" => return "manual",
            _ => {}
        }
    }
    match device_kind.trim().to_ascii_lowercase().as_str() {
        "watch" | "watch_or_wearable" | "wearable" => "watch",
        "phone" => "phone",
        "manual" => "manual",
        _ => "unknown",
    }
}

fn normalize_value_kind(
    metric: &str,
    raw: Option<&str>,
    has_secondary: bool,
) -> Result<String> {
    let provided = raw
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_ascii_lowercase().replace(['-', ' '], "_"));

    match metric {
        "skin_temperature" => {
            let vk = provided.unwrap_or_else(|| "nightly_value".to_string());
            if vk != "nightly_value" && vk != "delta" {
                bail!("invalid_vital_sample: skin_temperature value_kind must be 'nightly_value' or 'delta'");
            }
            Ok(vk)
        }
        "blood_pressure" => {
            let vk = provided.unwrap_or_else(|| {
                if has_secondary {
                    "paired".to_string()
                } else {
                    "point".to_string()
                }
            });
            if !matches!(vk.as_str(), "paired" | "systolic" | "diastolic" | "point") {
                bail!("invalid_blood_pressure_sample: unsupported value_kind");
            }
            Ok(vk)
        }
        "blood_pressure_systolic" => Ok(provided.unwrap_or_else(|| "systolic".to_string())),
        "blood_pressure_diastolic" => Ok(provided.unwrap_or_else(|| "diastolic".to_string())),
        _ => Ok(provided.unwrap_or_else(|| "point".to_string())),
    }
}

fn composite_tombstone_key(metric: &str, value_kind: &str, origin: &str) -> String {
    if value_kind == "point" {
        format!("{metric}:{origin}")
    } else {
        format!("{metric}:{value_kind}:{origin}")
    }
}

fn validate_vital_value(
    metric: &str,
    value_kind: &str,
    value: f64,
    secondary: Option<f64>,
) -> Result<()> {
    if !value.is_finite() {
        bail!("invalid_vital_sample: value must be finite for {metric}");
    }
    if let Some(sec) = secondary {
        if !sec.is_finite() || sec <= 0.0 {
            bail!("invalid_vital_sample: secondary_value must be finite and positive for {metric}");
        }
    }
    match metric {
        "skin_temperature" => {
            if value_kind == "nightly_value" && value <= 0.0 {
                bail!("invalid_vital_sample: skin_temperature nightly_value must be positive");
            }
            // "delta" explicitly permits negative, zero, or positive finite deltas.
        }
        "oxygen_saturation" => {
            if !(0.0..=100.0).contains(&value) {
                bail!("invalid_vital_sample: oxygen_saturation must be within 0..=100");
            }
        }
        "heart_rate_recovery_one_minute"
        | "workout_effort_score"
        | "estimated_workout_effort_score" => {
            if value < 0.0 {
                bail!("invalid_vital_sample: value must not be negative for {metric}");
            }
        }
        _ => {
            if value <= 0.0 {
                bail!("invalid_vital_sample: value must be positive for {metric}");
            }
        }
    }
    Ok(())
}

fn validate_body_value(metric: &str, value: f64, secondary: Option<f64>) -> Result<()> {
    if !value.is_finite() {
        bail!("invalid_body_sample: value must be finite for {metric}");
    }
    if let Some(sec) = secondary {
        if !sec.is_finite() || sec <= 0.0 {
            bail!("invalid_body_sample: secondary_value must be finite and positive for {metric}");
        }
    }
    match metric {
        "body_fat_percentage" => {
            if !(0.0..=100.0).contains(&value) {
                bail!("invalid_body_sample: body_fat_percentage must be within 0..=100");
            }
        }
        _ => {
            if value <= 0.0 {
                bail!("invalid_body_sample: value must be positive for {metric}");
            }
        }
    }
    Ok(())
}

fn serialize_metadata_json(meta: &Option<Value>) -> Result<String> {
    match meta {
        Some(v) => Ok(serde_json::to_string(v)?),
        None => Ok("{}".to_string()),
    }
}

/// Pre-validates ALL extended ingest items (heart rate, vitals, body, activity) BEFORE
/// any database row is mutated so deferred/excluded or invalid payloads fail atomically.
pub(crate) fn validate_extended_health_ingest_items(
    heart_rate_samples: &[CanonicalHeartRateIngestItem],
    vital_samples: &[CanonicalVitalIngestItem],
    body_samples: &[CanonicalBodyIngestItem],
    activity_samples: &[CanonicalActivityIngestItem],
) -> Result<()> {
    for item in heart_rate_samples {
        if item.origin_record_id.trim().is_empty() {
            bail!("invalid_heart_rate_sample: origin_record_id must not be empty");
        }
        if !item.is_deleted {
            if DateTime::parse_from_rfc3339(item.sample_time.trim()).is_err() {
                bail!("invalid_heart_rate_sample: sample_time must be valid RFC3339");
            }
            if !item.bpm.is_finite() || item.bpm <= 0.0 {
                bail!("invalid_heart_rate_sample: bpm must be finite and positive");
            }
        } else if !item.sample_time.trim().is_empty()
            && DateTime::parse_from_rfc3339(item.sample_time.trim()).is_err()
        {
            bail!("invalid_heart_rate_sample: sample_time must be valid RFC3339");
        }
    }

    for item in vital_samples {
        let (metric, _) = normalize_vital_metric(&item.metric_type)?;
        if item.origin_record_id.trim().is_empty() {
            bail!("invalid_vital_sample: origin_record_id must not be empty for {metric}");
        }
        let value_kind =
            normalize_value_kind(metric, item.value_kind.as_deref(), item.secondary_value.is_some())?;
        if !item.is_deleted {
            if NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d").is_err() {
                bail!("invalid_vital_sample: recorded_date must be YYYY-MM-DD for {metric}");
            }
            validate_vital_value(metric, &value_kind, item.value, item.secondary_value)?;
            if let Some(end_ms) = item.end_at_ms {
                if end_ms < item.recorded_at_ms {
                    bail!("invalid_vital_sample: end_at_ms must be >= recorded_at_ms for {metric}");
                }
            }
        }
    }

    for item in body_samples {
        let (metric, _) = normalize_body_metric(&item.metric_type)?;
        if item.origin_record_id.trim().is_empty() {
            bail!("invalid_body_sample: origin_record_id must not be empty for {metric}");
        }
        let _ =
            normalize_value_kind(metric, item.value_kind.as_deref(), item.secondary_value.is_some())?;
        if !item.is_deleted {
            if NaiveDate::parse_from_str(item.recorded_date.trim(), "%Y-%m-%d").is_err() {
                bail!("invalid_body_sample: recorded_date must be YYYY-MM-DD for {metric}");
            }
            validate_body_value(metric, item.value, item.secondary_value)?;
        }
    }

    for item in activity_samples {
        let (metric, _) = normalize_activity_metric(&item.metric_type)?;
        if item.origin_record_id.trim().is_empty() {
            bail!("invalid_activity_sample: origin_record_id must not be empty for {metric}");
        }
        if !item.is_deleted {
            let start_dt = DateTime::parse_from_rfc3339(item.start_time.trim())
                .map_err(|_| anyhow::anyhow!("invalid_activity_sample: start_time must be RFC3339 for {metric}"))?;
            let end_dt = DateTime::parse_from_rfc3339(item.end_time.trim())
                .map_err(|_| anyhow::anyhow!("invalid_activity_sample: end_time must be RFC3339 for {metric}"))?;
            if end_dt < start_dt {
                bail!("invalid_activity_sample: end_time must be >= start_time for {metric}");
            }
            if item.int_value.is_none() && item.real_value.is_none() {
                bail!("invalid_activity_sample: int_value or real_value is required for {metric}");
            }
            if let Some(iv) = item.int_value {
                if iv < 0 {
                    bail!("invalid_activity_sample: int_value must not be negative for {metric}");
                }
            }
            if let Some(rv) = item.real_value {
                if !rv.is_finite() || rv < 0.0 {
                    bail!("invalid_activity_sample: real_value must be finite and non-negative for {metric}");
                }
            }
        }
    }

    Ok(())
}

/// Applies extended Schema v8 health ingest items inside the caller's active SQLite transaction.
#[allow(clippy::too_many_arguments)]
pub(crate) fn apply_extended_health_ingest_in_tx(
    tx: &Transaction<'_>,
    ecosystem: &str,
    default_device_id: &str,
    now: &str,
    heart_rate_samples: &[CanonicalHeartRateIngestItem],
    vital_samples: &[CanonicalVitalIngestItem],
    body_samples: &[CanonicalBodyIngestItem],
    activity_samples: &[CanonicalActivityIngestItem],
) -> Result<ExtendedIngestCounts> {
    let mut counts = ExtendedIngestCounts::default();
    // A local ID is never the sync identity. Keep the source keys and
    // revision checks intact. Allocate only on new rows, committing the
    // high water once with the page, including across restart and rollback.
    let compact = crate::canonical_v1::archive::installed(tx)?;
    let first_key: i64 = if compact {
        tx.query_row("SELECT last_key FROM sample_key_sequence", [], |row| row.get(0))?
    } else {
        0
    };
    let mut last_key = first_key;
    let mut sample_id = |new: bool| -> Result<String> {
        let candidate = last_key.checked_add(1).ok_or_else(|| anyhow::anyhow!("sample key exhausted"))?;
        if new {
            last_key = candidate;
        }
        Ok(format!("s3:{candidate:08x}"))
    };

    // 1. Heart Rate samples (`raw_hr_samples`)
    for item in heart_rate_samples {
        let origin = item.origin_record_id.trim();
        let sample_time = item.sample_time.trim();
        let incoming_rev = item.source_revision.unwrap_or(1).max(1);

        let record_tomb =
            query_health_sample_tombstone_rev(tx, ecosystem, "heart_rate", origin)?;
        let point_tomb_key = if sample_time.is_empty() {
            origin.to_string()
        } else {
            format!("{origin}|{sample_time}")
        };
        let point_tomb = if sample_time.is_empty() {
            None
        } else {
            query_health_sample_tombstone_rev(tx, ecosystem, "heart_rate", &point_tomb_key)?
        };

        if item.is_deleted {
            let max_existing_rev: Option<i64> = if sample_time.is_empty() {
                tx.query_row(
                    "SELECT MAX(source_revision) FROM raw_hr_samples
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem, origin],
                    |r| r.get(0),
                )
                .optional()?
                .flatten()
            } else {
                tx.query_row(
                    "SELECT source_revision FROM raw_hr_samples
                     WHERE ecosystem = ?1 AND origin_record_id = ?2 AND sample_time = ?3",
                    params![ecosystem, origin, sample_time],
                    |r| r.get(0),
                )
                .optional()?
            };
            let effective_rev = incoming_rev
                .max(record_tomb.unwrap_or(0))
                .max(point_tomb.unwrap_or(0))
                .max(max_existing_rev.unwrap_or(0))
                .max(1);
            let tomb_key = if sample_time.is_empty() {
                origin
            } else {
                point_tomb_key.as_str()
            };
            record_health_sample_tombstone(
                tx,
                ecosystem,
                "heart_rate",
                tomb_key,
                effective_rev,
                now,
            )?;
            if sample_time.is_empty() {
                tx.execute(
                    "UPDATE raw_hr_samples
                     SET is_deleted = 1,
                         source_revision = MAX(source_revision, ?1),
                         updated_at = ?2
                     WHERE ecosystem = ?3 AND origin_record_id = ?4
                       AND (is_deleted = 0 OR source_revision < ?1)",
                    params![effective_rev, now, ecosystem, origin],
                )?;
            } else {
                tx.execute(
                    "UPDATE raw_hr_samples
                     SET is_deleted = 1,
                         source_revision = MAX(source_revision, ?1),
                         updated_at = ?2
                     WHERE ecosystem = ?3 AND origin_record_id = ?4 AND sample_time = ?5
                       AND (is_deleted = 0 OR source_revision < ?1)",
                    params![effective_rev, now, ecosystem, origin, sample_time],
                )?;
            }
            counts.accepted_heart_rate += 1;
            continue;
        }

        let existing: Option<(i64, bool)> = tx
            .prepare_cached(
                "SELECT source_revision, is_deleted FROM raw_hr_samples
                 WHERE ecosystem = ?1 AND origin_record_id = ?2 AND sample_time = ?3",
            )?
            .query_row(params![ecosystem, origin, sample_time], |r| {
                Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0))
            })
            .optional()?;

        if record_tomb.is_some() || point_tomb.is_some() || existing.is_some_and(|(_, d)| d) {
            counts.blocked_tombstoned += 1;
            continue;
        }
        if let Some((existing_rev, false)) = existing {
            if existing_rev > incoming_rev {
                counts.ignored_stale += 1;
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
        let meta_json = serialize_metadata_json(&item.metadata)?;
        let row_id = if compact {
            sample_id(existing.is_none())?
        } else {
            format!("hr2:{ecosystem}:{sample_time}:{origin}")
        };

        tx.prepare_cached(
            "INSERT INTO raw_hr_samples (
                id, ecosystem, origin_record_id, workout_origin_id, device_id, device_kind,
                originating_app, sample_time, bpm, zone_offset_sec, tz_name, metadata_json,
                source_revision, is_deleted, ingested_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, 0, ?14, ?15)
             ON CONFLICT(ecosystem, origin_record_id, sample_time) DO UPDATE SET
                workout_origin_id = excluded.workout_origin_id,
                device_id = excluded.device_id,
                device_kind = excluded.device_kind,
                originating_app = excluded.originating_app,
                bpm = excluded.bpm,
                zone_offset_sec = excluded.zone_offset_sec,
                tz_name = excluded.tz_name,
                metadata_json = excluded.metadata_json,
                source_revision = excluded.source_revision,
                is_deleted = 0,
                updated_at = excluded.ingested_at
             WHERE (workout_origin_id, device_id, device_kind, originating_app, bpm, zone_offset_sec,
                    tz_name, metadata_json, source_revision)
                IS NOT (excluded.workout_origin_id, excluded.device_id, excluded.device_kind,
                        excluded.originating_app, excluded.bpm, excluded.zone_offset_sec,
                        excluded.tz_name, excluded.metadata_json, excluded.source_revision)",
        )?
        .execute(params![
            row_id,
            ecosystem,
            origin,
            item.workout_origin_id,
            dev_id,
            dev_kind,
            item.originating_app,
            sample_time,
            item.bpm,
            item.zone_offset_sec.unwrap_or(0),
            item.tz_name,
            meta_json,
            incoming_rev,
            now,
            (!compact).then_some(now),
        ])?;
        counts.accepted_heart_rate += 1;
    }

    // 2. Vital samples (`raw_vital_samples`)
    for item in vital_samples {
        let (metric, default_unit) = normalize_vital_metric(&item.metric_type)?;
        let origin = item.origin_record_id.trim();
        let explicit_value_kind = item
            .value_kind
            .as_deref()
            .map(str::trim)
            .is_some_and(|s| !s.is_empty());
        let value_kind =
            normalize_value_kind(metric, item.value_kind.as_deref(), item.secondary_value.is_some())?;
        let incoming_rev = item.source_revision.unwrap_or(1).max(1);
        let tomb_key = composite_tombstone_key(metric, &value_kind, origin);
        let metric_origin_key = format!("{metric}:{origin}");

        let tomb_exact = query_health_sample_tombstone_rev(tx, ecosystem, "vital", &tomb_key)?;
        let tomb_metric =
            query_health_sample_tombstone_rev(tx, ecosystem, "vital", &metric_origin_key)?;
        let tomb_origin = query_health_sample_tombstone_rev(tx, ecosystem, "vital", origin)?;

        if item.is_deleted {
            if !explicit_value_kind {
                let max_existing_rev: Option<i64> = tx
                    .query_row(
                        "SELECT MAX(source_revision) FROM raw_vital_samples
                         WHERE ecosystem = ?1 AND metric_type = ?2 AND origin_record_id = ?3",
                        params![ecosystem, metric, origin],
                        |r| r.get(0),
                    )
                    .optional()?
                    .flatten();
                let effective_rev = incoming_rev
                    .max(tomb_exact.unwrap_or(0))
                    .max(tomb_metric.unwrap_or(0))
                    .max(tomb_origin.unwrap_or(0))
                    .max(max_existing_rev.unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(
                    tx,
                    ecosystem,
                    "vital",
                    &metric_origin_key,
                    effective_rev,
                    now,
                )?;
                tx.execute(
                    "UPDATE raw_vital_samples
                     SET is_deleted = 1,
                         source_revision = MAX(source_revision, ?1),
                         updated_at = ?2
                     WHERE ecosystem = ?3 AND metric_type = ?4 AND origin_record_id = ?5
                       AND (is_deleted = 0 OR source_revision < ?1)",
                    params![effective_rev, now, ecosystem, metric, origin],
                )?;
            } else {
                let existing_rev: Option<i64> = tx
                    .query_row(
                        "SELECT source_revision FROM raw_vital_samples
                         WHERE ecosystem = ?1 AND metric_type = ?2 AND value_kind = ?3 AND origin_record_id = ?4",
                        params![ecosystem, metric, value_kind, origin],
                        |r| r.get(0),
                    )
                    .optional()?;
                let effective_rev = incoming_rev
                    .max(tomb_exact.unwrap_or(0))
                    .max(tomb_metric.unwrap_or(0))
                    .max(tomb_origin.unwrap_or(0))
                    .max(existing_rev.unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(
                    tx,
                    ecosystem,
                    "vital",
                    &tomb_key,
                    effective_rev,
                    now,
                )?;
                if existing_rev.is_some() {
                    tx.execute(
                        "UPDATE raw_vital_samples
                         SET is_deleted = 1,
                             source_revision = MAX(source_revision, ?1),
                             updated_at = ?2
                         WHERE ecosystem = ?3 AND metric_type = ?4 AND value_kind = ?5 AND origin_record_id = ?6
                       AND (is_deleted = 0 OR source_revision < ?1)",
                        params![effective_rev, now, ecosystem, metric, value_kind, origin],
                    )?;
                }
            }
            counts.accepted_vitals += 1;
            continue;
        }

        let existing: Option<(i64, bool)> = tx.prepare_cached("SELECT source_revision, is_deleted FROM raw_vital_samples
                 WHERE ecosystem = ?1 AND metric_type = ?2 AND value_kind = ?3 AND origin_record_id = ?4")?.query_row(
                params![ecosystem, metric, value_kind, origin],
                |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0)),
            )
            .optional()?;

        if tomb_exact.is_some()
            || tomb_metric.is_some()
            || tomb_origin.is_some()
            || existing.is_some_and(|(_, d)| d)
        {
            counts.blocked_tombstoned += 1;
            continue;
        }
        if let Some((existing_rev, false)) = existing {
            if existing_rev > incoming_rev {
                counts.ignored_stale += 1;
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
        let unit = item
            .unit
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(default_unit);
        let recording_method = item
            .recording_method
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("unknown");
        let meta_json = serialize_metadata_json(&item.metadata)?;
        let row_id = format!("vital:{ecosystem}:{metric}:{value_kind}:{origin}");

        tx.prepare_cached("INSERT INTO raw_vital_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, end_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
             ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, 0, ?20
             )
             ON CONFLICT(ecosystem, metric_type, value_kind, origin_record_id) DO UPDATE SET
                device_id = excluded.device_id,
                device_kind = excluded.device_kind,
                originating_app = excluded.originating_app,
                value = excluded.value,
                secondary_value = excluded.secondary_value,
                unit = excluded.unit,
                recorded_date = excluded.recorded_date,
                recorded_at_ms = excluded.recorded_at_ms,
                end_at_ms = excluded.end_at_ms,
                zone_offset_sec = excluded.zone_offset_sec,
                tz_name = excluded.tz_name,
                recording_method = excluded.recording_method,
                metadata_json = excluded.metadata_json,
                source_revision = excluded.source_revision,
                is_deleted = 0,
                updated_at = excluded.updated_at
             WHERE (device_id, device_kind, originating_app, value, secondary_value, unit,
                    recorded_date, recorded_at_ms, end_at_ms, zone_offset_sec, tz_name,
                    recording_method, metadata_json, source_revision)
                IS NOT (excluded.device_id, excluded.device_kind, excluded.originating_app,
                        excluded.value, excluded.secondary_value, excluded.unit,
                        excluded.recorded_date, excluded.recorded_at_ms, excluded.end_at_ms,
                        excluded.zone_offset_sec, excluded.tz_name, excluded.recording_method,
                        excluded.metadata_json, excluded.source_revision)")?.execute(params![
                row_id,
                ecosystem,
                origin,
                dev_id,
                dev_kind,
                item.originating_app,
                metric,
                value_kind,
                item.value,
                item.secondary_value,
                unit,
                item.recorded_date.trim(),
                item.recorded_at_ms,
                item.end_at_ms,
                item.zone_offset_sec.unwrap_or(0),
                item.tz_name,
                recording_method,
                meta_json,
                incoming_rev,
                now,
            ],
        )?;
        counts.accepted_vitals += 1;
    }

    // 3. Body samples (`raw_body_samples`)
    for item in body_samples {
        let (metric, default_unit) = normalize_body_metric(&item.metric_type)?;
        let origin = item.origin_record_id.trim();
        let explicit_value_kind = item
            .value_kind
            .as_deref()
            .map(str::trim)
            .is_some_and(|s| !s.is_empty());
        let value_kind =
            normalize_value_kind(metric, item.value_kind.as_deref(), item.secondary_value.is_some())?;
        let incoming_rev = item.source_revision.unwrap_or(1).max(1);
        let tomb_key = composite_tombstone_key(metric, &value_kind, origin);
        let metric_origin_key = format!("{metric}:{origin}");

        let tomb_exact = query_health_sample_tombstone_rev(tx, ecosystem, "body", &tomb_key)?;
        let tomb_metric =
            query_health_sample_tombstone_rev(tx, ecosystem, "body", &metric_origin_key)?;
        let tomb_origin = query_health_sample_tombstone_rev(tx, ecosystem, "body", origin)?;

        if item.is_deleted {
            if !explicit_value_kind {
                let max_existing_rev: Option<i64> = tx
                    .query_row(
                        "SELECT MAX(source_revision) FROM raw_body_samples
                         WHERE ecosystem = ?1 AND metric_type = ?2 AND origin_record_id = ?3",
                        params![ecosystem, metric, origin],
                        |r| r.get(0),
                    )
                    .optional()?
                    .flatten();
                let effective_rev = incoming_rev
                    .max(tomb_exact.unwrap_or(0))
                    .max(tomb_metric.unwrap_or(0))
                    .max(tomb_origin.unwrap_or(0))
                    .max(max_existing_rev.unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(
                    tx,
                    ecosystem,
                    "body",
                    &metric_origin_key,
                    effective_rev,
                    now,
                )?;
                tx.execute(
                    "UPDATE raw_body_samples
                     SET is_deleted = 1,
                         source_revision = MAX(source_revision, ?1),
                         updated_at = ?2
                     WHERE ecosystem = ?3 AND metric_type = ?4 AND origin_record_id = ?5
                       AND (is_deleted = 0 OR source_revision < ?1)",
                    params![effective_rev, now, ecosystem, metric, origin],
                )?;
            } else {
                let existing_rev: Option<i64> = tx
                    .query_row(
                        "SELECT source_revision FROM raw_body_samples
                         WHERE ecosystem = ?1 AND metric_type = ?2 AND value_kind = ?3 AND origin_record_id = ?4",
                        params![ecosystem, metric, value_kind, origin],
                        |r| r.get(0),
                    )
                    .optional()?;
                let effective_rev = incoming_rev
                    .max(tomb_exact.unwrap_or(0))
                    .max(tomb_metric.unwrap_or(0))
                    .max(tomb_origin.unwrap_or(0))
                    .max(existing_rev.unwrap_or(0))
                    .max(1);
                record_health_sample_tombstone(
                    tx,
                    ecosystem,
                    "body",
                    &tomb_key,
                    effective_rev,
                    now,
                )?;
                if existing_rev.is_some() {
                    tx.execute(
                        "UPDATE raw_body_samples
                         SET is_deleted = 1,
                             source_revision = MAX(source_revision, ?1),
                             updated_at = ?2
                         WHERE ecosystem = ?3 AND metric_type = ?4 AND value_kind = ?5 AND origin_record_id = ?6
                       AND (is_deleted = 0 OR source_revision < ?1)",
                        params![effective_rev, now, ecosystem, metric, value_kind, origin],
                    )?;
                }
            }
            counts.accepted_body += 1;
            continue;
        }

        let existing: Option<(i64, bool)> = tx.prepare_cached("SELECT source_revision, is_deleted FROM raw_body_samples
                 WHERE ecosystem = ?1 AND metric_type = ?2 AND value_kind = ?3 AND origin_record_id = ?4")?.query_row(
                params![ecosystem, metric, value_kind, origin],
                |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0)),
            )
            .optional()?;

        if tomb_exact.is_some()
            || tomb_metric.is_some()
            || tomb_origin.is_some()
            || existing.is_some_and(|(_, d)| d)
        {
            counts.blocked_tombstoned += 1;
            continue;
        }
        if let Some((existing_rev, false)) = existing {
            if existing_rev > incoming_rev {
                counts.ignored_stale += 1;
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
        let unit = item
            .unit
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(default_unit);
        let recording_method = item
            .recording_method
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("unknown");
        let meta_json = serialize_metadata_json(&item.metadata)?;
        let row_id = format!("body:{ecosystem}:{metric}:{value_kind}:{origin}");

        tx.prepare_cached("INSERT INTO raw_body_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
             ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, 0, ?19
             )
             ON CONFLICT(ecosystem, metric_type, value_kind, origin_record_id) DO UPDATE SET
                device_id = excluded.device_id,
                device_kind = excluded.device_kind,
                originating_app = excluded.originating_app,
                value = excluded.value,
                secondary_value = excluded.secondary_value,
                unit = excluded.unit,
                recorded_date = excluded.recorded_date,
                recorded_at_ms = excluded.recorded_at_ms,
                zone_offset_sec = excluded.zone_offset_sec,
                tz_name = excluded.tz_name,
                recording_method = excluded.recording_method,
                metadata_json = excluded.metadata_json,
                source_revision = excluded.source_revision,
                is_deleted = 0,
                updated_at = excluded.updated_at
             WHERE (device_id, device_kind, originating_app, value, secondary_value, unit,
                    recorded_date, recorded_at_ms, zone_offset_sec, tz_name, recording_method,
                    metadata_json, source_revision)
                IS NOT (excluded.device_id, excluded.device_kind, excluded.originating_app,
                        excluded.value, excluded.secondary_value, excluded.unit,
                        excluded.recorded_date, excluded.recorded_at_ms, excluded.zone_offset_sec,
                        excluded.tz_name, excluded.recording_method, excluded.metadata_json,
                        excluded.source_revision)")?.execute(params![
                row_id,
                ecosystem,
                origin,
                dev_id,
                dev_kind,
                item.originating_app,
                metric,
                value_kind,
                item.value,
                item.secondary_value,
                unit,
                item.recorded_date.trim(),
                item.recorded_at_ms,
                item.zone_offset_sec.unwrap_or(0),
                item.tz_name,
                recording_method,
                meta_json,
                incoming_rev,
                now,
            ],
        )?;
        counts.accepted_body += 1;
    }

    // 4. Activity samples (`raw_activity_samples`)
    for item in activity_samples {
        let (metric, default_unit) = normalize_activity_metric(&item.metric_type)?;
        let origin = item.origin_record_id.trim();
        let incoming_rev = item.source_revision.unwrap_or(1).max(1);
        let metric_origin_key = format!("{metric}:{origin}");
        let tomb_metric =
            query_health_sample_tombstone_rev(tx, ecosystem, "activity", &metric_origin_key)?;
        let tomb_rev = query_health_sample_tombstone_rev(tx, ecosystem, "activity", origin)?;
        let existing: Option<(i64, bool)> = tx
            .prepare_cached(
                "SELECT source_revision, is_deleted FROM raw_activity_samples
                 WHERE ecosystem = ?1 AND origin_record_id = ?2",
            )?
            .query_row(params![ecosystem, origin], |r| {
                Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)? != 0))
            })
            .optional()?;

        if item.is_deleted {
            let effective_rev = incoming_rev
                .max(tomb_metric.unwrap_or(0))
                .max(tomb_rev.unwrap_or(0))
                .max(existing.map(|(r, _)| r).unwrap_or(0))
                .max(1);
            record_health_sample_tombstone(
                tx,
                ecosystem,
                "activity",
                &metric_origin_key,
                effective_rev,
                now,
            )?;
            if existing.is_some() {
                tx.execute(
                    "UPDATE raw_activity_samples
                     SET is_deleted = 1,
                         source_revision = MAX(source_revision, ?1),
                         updated_at = ?2
                     WHERE ecosystem = ?3 AND origin_record_id = ?4
                       AND (is_deleted = 0 OR source_revision < ?1)",
                    params![effective_rev, now, ecosystem, origin],
                )?;
            }
            counts.accepted_activity += 1;
            continue;
        }

        if tomb_metric.is_some() || tomb_rev.is_some() || existing.is_some_and(|(_, d)| d) {
            counts.blocked_tombstoned += 1;
            continue;
        }
        if let Some((existing_rev, false)) = existing {
            if existing_rev > incoming_rev {
                counts.ignored_stale += 1;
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
        let dev_tier = normalize_device_tier(item.device_tier.as_deref(), dev_kind);
        let unit = item
            .unit
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(default_unit);
        let recording_method = item
            .recording_method
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("unknown");
        let meta_json = serialize_metadata_json(&item.metadata)?;
        let row_id = if compact {
            sample_id(existing.is_none())?
        } else {
            let minute = item.start_time.trim().get(..16).unwrap_or_default();
            format!("act2:{ecosystem}:{minute}:{origin}")
        };

        tx.prepare_cached("INSERT INTO raw_activity_samples (
                id, ecosystem, origin_record_id, device_id, device_tier, device_kind,
                originating_app, metric_type, start_time, end_time, start_zone_offset_sec,
                end_zone_offset_sec, tz_name, int_value, real_value, unit, recording_method,
                metadata_json, source_revision, is_deleted, ingested_at, updated_at
             ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, 0, ?20, ?21
             )
             ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                device_id = excluded.device_id,
                device_tier = excluded.device_tier,
                device_kind = excluded.device_kind,
                originating_app = excluded.originating_app,
                metric_type = excluded.metric_type,
                start_time = excluded.start_time,
                end_time = excluded.end_time,
                start_zone_offset_sec = excluded.start_zone_offset_sec,
                end_zone_offset_sec = excluded.end_zone_offset_sec,
                tz_name = excluded.tz_name,
                int_value = excluded.int_value,
                real_value = excluded.real_value,
                unit = excluded.unit,
                recording_method = excluded.recording_method,
                metadata_json = excluded.metadata_json,
                source_revision = excluded.source_revision,
                is_deleted = 0,
                updated_at = excluded.ingested_at
             WHERE (device_id, device_tier, device_kind, originating_app, metric_type, start_time,
                    end_time, start_zone_offset_sec, end_zone_offset_sec, tz_name, int_value,
                    real_value, unit, recording_method, metadata_json, source_revision)
                IS NOT (excluded.device_id, excluded.device_tier, excluded.device_kind,
                        excluded.originating_app, excluded.metric_type, excluded.start_time,
                        excluded.end_time, excluded.start_zone_offset_sec,
                        excluded.end_zone_offset_sec, excluded.tz_name, excluded.int_value,
                        excluded.real_value, excluded.unit, excluded.recording_method,
                        excluded.metadata_json, excluded.source_revision)")?.execute(params![
                row_id,
                ecosystem,
                origin,
                dev_id,
                dev_tier,
                dev_kind,
                item.originating_app,
                metric,
                item.start_time.trim(),
                item.end_time.trim(),
                item.start_zone_offset_sec.unwrap_or(0),
                item.end_zone_offset_sec.unwrap_or(0),
                item.tz_name,
                item.int_value,
                item.real_value,
                unit,
                recording_method,
                meta_json,
                incoming_rev,
                now,
                (!compact).then_some(now),
            ],
        )?;
        counts.accepted_activity += 1;
    }

    if last_key != first_key {
        tx.execute("UPDATE sample_key_sequence SET last_key=?1", [last_key])?;
    }
    Ok(counts)
}

// ---------------------------------------------------------------------------
// Phase A: Debug-Only Health Inventory (counts & bounds only, zero raw values)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HealthInventoryDeviceBreakdown {
    pub device_id: String,
    pub ecosystem: String,
    pub device_kind: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub originating_app: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub method: Option<String>,
    pub count: usize,
    pub first_recorded_at: Option<String>,
    pub last_recorded_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HealthInventoryTypeSummary {
    pub id: HealthReadType,
    pub display_name: String,
    pub family: HealthMetricFamily,
    pub vault_table: String,
    pub canonical_unit: String,
    pub phase: HealthReadPhase,
    pub foreground_consent_only: bool,
    pub total_count: usize,
    pub tombstone_count: usize,
    pub first_recorded_at: Option<String>,
    pub last_recorded_at: Option<String>,
    pub per_device: Vec<HealthInventoryDeviceBreakdown>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CanonicalDebugHealthInventoryResponse {
    pub vault_revision: i64,
    pub schema_version: i64,
    pub contract_schema_version: u32,
    pub read_only_health: bool,
    pub types: Vec<HealthInventoryTypeSummary>,
}

type DeviceKey = (String, String, String, Option<String>, Option<String>);

#[derive(Default)]
struct TypeAccumulator {
    total_count: usize,
    tombstone_count: usize,
    first_ms: Option<i64>,
    last_ms: Option<i64>,
    by_device: BTreeMap<DeviceKey, (usize, Option<i64>, Option<i64>)>,
}

impl TypeAccumulator {
    fn record(&mut self, key: DeviceKey, ts_ms: Option<i64>) {
        self.total_count += 1;
        if let Some(ts) = ts_ms {
            self.first_ms = Some(self.first_ms.map_or(ts, |c| c.min(ts)));
            self.last_ms = Some(self.last_ms.map_or(ts, |c| c.max(ts)));
        }
        let entry = self.by_device.entry(key).or_insert((0, None, None));
        entry.0 += 1;
        if let Some(ts) = ts_ms {
            entry.1 = Some(entry.1.map_or(ts, |c| c.min(ts)));
            entry.2 = Some(entry.2.map_or(ts, |c| c.max(ts)));
        }
    }
}

fn format_utc_ms(ts_ms: i64) -> String {
    Utc.timestamp_millis_opt(ts_ms)
        .single()
        .unwrap_or_else(|| Utc.timestamp_opt(0, 0).single().unwrap())
        .to_rfc3339_opts(SecondsFormat::Secs, true)
}

fn parse_rfc3339_to_ms(raw: &str) -> Option<i64> {
    DateTime::parse_from_rfc3339(raw.trim())
        .ok()
        .map(|dt| dt.timestamp_millis())
}

fn map_raw_metric_to_read_type(raw: &str) -> Option<HealthReadType> {
    match normalize_metric_key(raw).as_str() {
        "workout" => Some(HealthReadType::Workout),
        "workout_effort_score" => Some(HealthReadType::WorkoutEffortScore),
        "estimated_workout_effort_score" => Some(HealthReadType::EstimatedWorkoutEffortScore),
        "workout_route" => Some(HealthReadType::WorkoutRoute),
        "sleep" => Some(HealthReadType::Sleep),
        "hrv" => Some(HealthReadType::Hrv),
        "resting_heart_rate" => Some(HealthReadType::RestingHeartRate),
        "heart_rate" | "heart_rate_bpm" => Some(HealthReadType::HeartRate),
        "heart_rate_recovery_one_minute" => Some(HealthReadType::HeartRateRecoveryOneMinute),
        "respiratory_rate" => Some(HealthReadType::RespiratoryRate),
        "oxygen_saturation" => Some(HealthReadType::OxygenSaturation),
        "skin_temperature" => Some(HealthReadType::SkinTemperature),
        "body_temperature" => Some(HealthReadType::BodyTemperature),
        "vo2_max" => Some(HealthReadType::Vo2Max),
        "blood_pressure" | "blood_pressure_systolic" | "blood_pressure_diastolic" => {
            Some(HealthReadType::BloodPressure)
        }
        "body_mass" | "weight" => Some(HealthReadType::BodyMass),
        "body_fat_percentage" | "body_fat" => Some(HealthReadType::BodyFatPercentage),
        "lean_body_mass" => Some(HealthReadType::LeanBodyMass),
        "active_energy_burned" | "active_calories_kcal" => Some(HealthReadType::ActiveEnergyBurned),
        "basal_energy_burned" => Some(HealthReadType::BasalEnergyBurned),
        "total_calories_burned" | "total_calories_kcal" => {
            Some(HealthReadType::TotalCaloriesBurned)
        }
        "steps" => Some(HealthReadType::Steps),
        "distance"
        | "distance_walk_run_m"
        | "distance_meters"
        | "distance_cycling_m"
        | "distance_swimming_m" => Some(HealthReadType::Distance),
        "flights_climbed" | "floors_climbed" => Some(HealthReadType::FlightsClimbed),
        "elevation_gained" => Some(HealthReadType::ElevationGained),
        "activity_intensity" | "apple_exercise_time" => Some(HealthReadType::ActivityIntensity),
        "speed" | "running_speed" | "cycling_speed" => Some(HealthReadType::Speed),
        "power" | "running_power" | "cycling_power" => Some(HealthReadType::Power),
        "cycling_cadence" => Some(HealthReadType::CyclingCadence),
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

fn clean_opt(raw: Option<String>) -> Option<String> {
    raw.map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

/// Builds the Phase A debug-only health inventory covering EVERY `HealthReadType` in
/// `vault/contracts/health-read-set.json`. Emits counts, tombstone counts, date bounds, and
/// device/app/method provenance ONLY — zero raw health measurements.
pub fn build_debug_health_inventory(
    db: &Database,
) -> Result<CanonicalDebugHealthInventoryResponse> {
    let conn = db.conn();
    let contract = load_health_read_set_contract();
    let vault_revision = get_canonical_revision(db)?;
    let schema_version = db.schema_version()?;

    let mut acc: BTreeMap<HealthReadType, TypeAccumulator> = BTreeMap::new();
    for entry in &contract.types {
        acc.insert(entry.id, TypeAccumulator::default());
    }

    // 1. raw_workouts + workout_streams (routes)
    if table_exists(conn, "raw_workouts")? {
        let mut stmt = conn.prepare(
            "SELECT w.ecosystem, w.device_id, w.device_kind, w.originating_app, w.start_time,
                    w.route_status, s.gps_points_json
             FROM raw_workouts w
             LEFT JOIN workout_streams s ON s.workout_id = w.id
             WHERE w.is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, Option<String>>(6)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, start_time, route_status, gps_json) = row?;
            let ts_ms = parse_rfc3339_to_ms(&start_time);
            let app_clean = clean_opt(app);
            let key: DeviceKey = (eco.clone(), dev_id.clone(), dev_kind.clone(), app_clean.clone(), None);
            if let Some(a) = acc.get_mut(&HealthReadType::Workout) {
                a.record(key, ts_ms);
            }
            let has_route = route_status == "complete"
                || gps_json
                    .as_deref()
                    .map(str::trim)
                    .is_some_and(|s| !s.is_empty() && s != "[]");
            if has_route {
                let rkey: DeviceKey = (eco, dev_id, dev_kind, app_clean, None);
                if let Some(a) = acc.get_mut(&HealthReadType::WorkoutRoute) {
                    a.record(rkey, ts_ms);
                }
            }
        }
    }

    // 2. raw_sleep_sessions
    if table_exists(conn, "raw_sleep_sessions")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, start_ms
             FROM raw_sleep_sessions
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, i64>(4)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, start_ms) = row?;
            if let Some(a) = acc.get_mut(&HealthReadType::Sleep) {
                a.record((eco, dev_id, dev_kind, clean_opt(app), None), Some(start_ms));
            }
        }
    }

    // 3. raw_hrv_samples (preserve method in breakdown!)
    if table_exists(conn, "raw_hrv_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, method, recorded_at_ms
             FROM raw_hrv_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, i64>(5)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, method, ts_ms) = row?;
            let norm_method = normalize_hrv_method(&method);
            let method_opt = (!norm_method.is_empty()).then_some(norm_method);
            if let Some(a) = acc.get_mut(&HealthReadType::Hrv) {
                a.record((eco, dev_id, dev_kind, clean_opt(app), method_opt), Some(ts_ms));
            }
        }
    }

    // 4. raw_rhr_samples
    if table_exists(conn, "raw_rhr_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, recorded_at_ms
             FROM raw_rhr_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, i64>(4)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, ts_ms) = row?;
            if let Some(a) = acc.get_mut(&HealthReadType::RestingHeartRate) {
                a.record((eco, dev_id, dev_kind, clean_opt(app), None), Some(ts_ms));
            }
        }
    }

    // 5. raw_hr_samples
    if table_exists(conn, "raw_hr_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, sample_time
             FROM raw_hr_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, sample_time) = row?;
            if let Some(a) = acc.get_mut(&HealthReadType::HeartRate) {
                a.record(
                    (eco, dev_id, dev_kind, clean_opt(app), None),
                    parse_rfc3339_to_ms(&sample_time),
                );
            }
        }
    }

    // 6. raw_vital_samples
    if table_exists(conn, "raw_vital_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, metric_type, value_kind, recorded_at_ms
             FROM raw_vital_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, i64>(6)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, metric_type, value_kind, ts_ms) = row?;
            let Some(read_type) = map_raw_metric_to_read_type(&metric_type) else {
                continue;
            };
            let method_opt = (value_kind != "point" && !value_kind.trim().is_empty())
                .then_some(value_kind);
            if let Some(a) = acc.get_mut(&read_type) {
                a.record((eco, dev_id, dev_kind, clean_opt(app), method_opt), Some(ts_ms));
            }
        }
    }

    // 7. raw_body_samples
    if table_exists(conn, "raw_body_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, metric_type, value_kind, recorded_at_ms
             FROM raw_body_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, i64>(6)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, metric_type, value_kind, ts_ms) = row?;
            let Some(read_type) = map_raw_metric_to_read_type(&metric_type) else {
                continue;
            };
            let method_opt = (value_kind != "point" && !value_kind.trim().is_empty())
                .then_some(value_kind);
            if let Some(a) = acc.get_mut(&read_type) {
                a.record((eco, dev_id, dev_kind, clean_opt(app), method_opt), Some(ts_ms));
            }
        }
    }

    // 8. raw_activity_samples
    if table_exists(conn, "raw_activity_samples")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, device_id, device_kind, originating_app, metric_type, start_time
             FROM raw_activity_samples
             WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
            ))
        })?;
        for row in rows {
            let (eco, dev_id, dev_kind, app, metric_type, start_time) = row?;
            let Some(read_type) = map_raw_metric_to_read_type(&metric_type) else {
                continue;
            };
            if let Some(a) = acc.get_mut(&read_type) {
                a.record(
                    (eco, dev_id, dev_kind, clean_opt(app), None),
                    parse_rfc3339_to_ms(&start_time),
                );
            }
        }
    }

    // 9. Tombstone counts (`tombstones` + `health_sample_tombstones`)
    if table_exists(conn, "tombstones")? {
        let mut stmt = conn.prepare("SELECT entity_type, COUNT(*) FROM tombstones GROUP BY entity_type")?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, usize>(1)?)))?;
        for row in rows {
            let (entity_type, cnt) = row?;
            match entity_type.as_str() {
                "workout" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::Workout) {
                        a.tombstone_count += cnt;
                    }
                }
                "route" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::WorkoutRoute) {
                        a.tombstone_count += cnt;
                    }
                }
                _ => {}
            }
        }
    }
    if table_exists(conn, "health_sample_tombstones")? {
        let mut stmt = conn.prepare(
            "SELECT ecosystem, entity_type, origin_record_id FROM health_sample_tombstones",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
            ))
        })?;
        for row in rows {
            let (eco, entity_type, origin_id) = row?;
            match entity_type.as_str() {
                "sleep" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::Sleep) {
                        a.tombstone_count += 1;
                    }
                }
                "hrv" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::Hrv) {
                        a.tombstone_count += 1;
                    }
                }
                "rhr" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::RestingHeartRate) {
                        a.tombstone_count += 1;
                    }
                }
                "heart_rate" => {
                    if let Some(a) = acc.get_mut(&HealthReadType::HeartRate) {
                        a.tombstone_count += 1;
                    }
                }
                "vital" | "body" => {
                    if let Some((metric_prefix, _)) = origin_id.split_once(':') {
                        if let Some(rt) = map_raw_metric_to_read_type(metric_prefix) {
                            if let Some(a) = acc.get_mut(&rt) {
                                a.tombstone_count += 1;
                            }
                        }
                    }
                }
                "activity" => {
                    // Prefer `{metric}:{origin}` encoded tombstones (works for delete-before-insert),
                    // falling back to ecosystem-scoped lookup in `raw_activity_samples` for bare legacy keys.
                    let resolved = origin_id
                        .split_once(':')
                        .and_then(|(metric_prefix, _)| map_raw_metric_to_read_type(metric_prefix));
                    let read_type = if let Some(rt) = resolved {
                        Some(rt)
                    } else {
                        let metric_opt: Option<String> = conn
                            .query_row(
                                "SELECT metric_type FROM raw_activity_samples
                                 WHERE ecosystem = ?1 AND origin_record_id = ?2 LIMIT 1",
                                params![&eco, &origin_id],
                                |r| r.get(0),
                            )
                            .optional()?;
                        metric_opt.as_deref().and_then(map_raw_metric_to_read_type)
                    };
                    if let Some(rt) = read_type {
                        if let Some(a) = acc.get_mut(&rt) {
                            a.tombstone_count += 1;
                        }
                    }
                }
                _ => {}
            }
        }
    }

    let types = contract
        .types
        .into_iter()
        .map(|entry| {
            let bucket = acc.remove(&entry.id).unwrap_or_default();
            let per_device = bucket
                .by_device
                .into_iter()
                .map(
                    |((ecosystem, device_id, device_kind, originating_app, method), (count, first, last))| {
                        HealthInventoryDeviceBreakdown {
                            device_id,
                            ecosystem,
                            device_kind,
                            originating_app,
                            method,
                            count,
                            first_recorded_at: first.map(format_utc_ms),
                            last_recorded_at: last.map(format_utc_ms),
                        }
                    },
                )
                .collect();
            HealthInventoryTypeSummary {
                id: entry.id,
                display_name: entry.display_name,
                family: entry.family,
                vault_table: entry.vault_table,
                canonical_unit: entry.canonical_unit,
                phase: entry.phase,
                foreground_consent_only: entry.foreground_consent_only,
                total_count: bucket.total_count,
                tombstone_count: bucket.tombstone_count,
                first_recorded_at: bucket.first_ms.map(format_utc_ms),
                last_recorded_at: bucket.last_ms.map(format_utc_ms),
                per_device,
            }
        })
        .collect();

    Ok(CanonicalDebugHealthInventoryResponse {
        vault_revision,
        schema_version,
        contract_schema_version: contract.schema_version,
        read_only_health: true,
        types,
    })
}

// ---------------------------------------------------------------------------
// Phase B: Sleep, HRV, and RHR Detail Endpoints (§11 baselines unchanged!)
// ---------------------------------------------------------------------------

fn validate_health_range(
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
) -> Result<i64> {
    if from > through {
        bail!("invalid_date_range: 'from' must be on or before 'through'");
    }
    let span = (through - from).num_days() + 1;
    if !(1..=MAX_TRENDS_DAYS).contains(&span) {
        bail!(
            "invalid_date_range: requested span must be between 1 and {MAX_TRENDS_DAYS} inclusive days"
        );
    }
    if !(MIN_TZ_OFFSET_MINUTES..=MAX_TZ_OFFSET_MINUTES).contains(&tz_offset_minutes) {
        bail!(
            "invalid_tz_offset: tz_offset_minutes must be between {MIN_TZ_OFFSET_MINUTES} and {MAX_TZ_OFFSET_MINUTES}"
        );
    }
    Ok(span)
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalSleepBaseline {
    pub window_days: i64,
    pub min_days: usize,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub median_asleep_minutes: Option<f64>,
    pub days_count: usize,
    pub days_needed: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalSleepSessionDetail {
    #[serde(default)]
    pub start_offset_supplied: bool,
    #[serde(default)]
    pub end_offset_supplied: bool,
    #[serde(default)]
    pub report: Option<crate::sleep_report::Report>,
    pub date: NaiveDate,
    pub start_ms: i64,
    pub end_ms: i64,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    pub efficiency: Option<f64>,
    pub stages: Vec<SleepStageSegmentInput>,
    pub stage_totals_ms: Option<SleepStageTotalsMs>,
    pub start_zone_offset_sec: i32,
    pub end_zone_offset_sec: i32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tz_name: Option<String>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalSleepDayDetail {
    #[serde(default)]
    pub headline: String,
    pub date: NaiveDate,
    pub main_sleep: Option<CanonicalSleepSessionDetail>,
    pub naps: Vec<CanonicalSleepSessionDetail>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHealthSleepResponse {
    #[serde(default)]
    pub latest_completed: Option<NaiveDate>,
    #[serde(default)]
    pub schedule: Option<crate::sleep_report::Schedule>,
    pub vault_revision: i64,
    pub read_only_health: bool,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub tz_offset_minutes: i32,
    pub sleep_goal_hours: f64,
    pub is_estimate: bool,
    pub baseline: CanonicalSleepBaseline,
    pub days: Vec<CanonicalSleepDayDetail>,
    pub sources: Vec<String>,
}

pub fn build_canonical_health_sleep(
    db: &Database,
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
    sleep_goal_hours: f64,
) -> Result<CanonicalHealthSleepResponse> {
    build_sleep(db, from, through, tz_offset_minutes, sleep_goal_hours, true)
}

pub(crate) fn build_sleep(
    db: &Database,
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
    sleep_goal_hours: f64,
    include_vitals: bool,
) -> Result<CanonicalHealthSleepResponse> {
    let span = validate_health_range(from, through, tz_offset_minutes)?;
    if !sleep_goal_hours.is_finite() || sleep_goal_hours <= 0.0 {
        bail!("invalid_sleep_goal: sleep_goal_hours must be finite and positive");
    }

    let (state, vault_revision) = report_state::<SleepState>(db)?;
    let sessions = state.sleep_sessions.into_iter().collect();
    let winners = reconciled_nights(&sessions, &state.policy);

    let baseline_from = through - Duration::days(BASELINE_WINDOW_DAYS);
    let baseline_through = through - Duration::days(1);
    let compute_start = from - Duration::days(30);

    let entries = sleep_inputs(&winners, tz_offset_minutes, compute_start, through);
    let mut selected = sleep_days(&entries, tz_offset_minutes);
    let total_days = (through - compute_start).num_days() + 1;
    let mut baseline_sleep_minutes_vals = Vec::new();
    let mut days = Vec::with_capacity(total_days as usize);

    for offset in 0..total_days {
        let date = compute_start + Duration::days(offset);
        let (night, naps) = selected.remove(&date).unwrap_or_default();

        if date >= baseline_from && date <= baseline_through {
            if let Some(night) = &night {
                baseline_sleep_minutes_vals.push(night.asleep_duration_ms as f64 / 60_000.0);
            }
        }

        let map_session =
            |s: crate::health_summary::SleepNightSummary| CanonicalSleepSessionDetail {
                start_offset_supplied: false,
                end_offset_supplied: false,
                report: None,
                start_zone_offset_sec: tz_offset_minutes * 60,
                end_zone_offset_sec: tz_offset_minutes * 60,
                tz_name: None,
                date: s.date,
                start_ms: s.start_ms,
                end_ms: s.end_ms,
                asleep_duration_ms: s.asleep_duration_ms,
                in_bed_duration_ms: s.in_bed_duration_ms,
                efficiency: s.efficiency,
                stages: s.stages,
                stage_totals_ms: s.stage_totals_ms,
                sources: s.sources,
            };

        let main_sleep = night.map(map_session);
        let naps = naps.into_iter().map(map_session).collect();

        days.push(CanonicalSleepDayDetail {
            headline: String::new(),
            date,
            main_sleep,
            naps,
        });
    }

    crate::sleep_report::enrich(
        db,
        &sessions,
        &winners,
        &mut days,
        sleep_goal_hours,
        tz_offset_minutes * 60,
        include_vitals,
    )?;
    days.drain(..days.len() - span as usize);
    let now = Utc::now().timestamp_millis();
    let latest_completed = days
        .iter()
        .rev()
        .find(|d| d.main_sleep.as_ref().is_some_and(|s| s.end_ms <= now))
        .map(|d| d.date);
    let all_sources: BTreeSet<_> = days
        .iter()
        .flat_map(|d| d.main_sleep.iter().chain(&d.naps))
        .flat_map(|s| s.sources.iter().cloned())
        .collect();
    let sleep_baseline = CanonicalTrendMetricBaseline::from_samples(&baseline_sleep_minutes_vals);
    Ok(CanonicalHealthSleepResponse {
        latest_completed,
        schedule: Some(crate::sleep_report::schedule(&days)),
        vault_revision,
        read_only_health: true,
        from,
        through,
        tz_offset_minutes,
        sleep_goal_hours,
        is_estimate: true,
        baseline: CanonicalSleepBaseline {
            window_days: BASELINE_WINDOW_DAYS,
            min_days: BASELINE_MIN_DAYS,
            from: baseline_from,
            through: baseline_through,
            median_asleep_minutes: sleep_baseline.median,
            days_count: sleep_baseline.days_count,
            days_needed: sleep_baseline.days_needed,
        },
        days,
        sources: all_sources.into_iter().collect(),
    })
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHrvRawPoint {
    pub origin_record_id: String,
    pub recorded_date: NaiveDate,
    pub recorded_at_ms: i64,
    pub value_ms: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub originating_app: Option<String>,
    pub source_revision: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHrvDailyPoint {
    pub date: NaiveDate,
    pub value_ms: f64,
    pub sample_count: usize,
    pub source_label: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHrvSeriesDetail {
    pub device_id: String,
    pub ecosystem: String,
    pub device_kind: HealthDeviceKind,
    pub method: String,
    pub source_label: String,
    pub originating_apps: Vec<String>,
    pub baseline_median_ms: Option<f64>,
    pub baseline_days: usize,
    pub days_needed: usize,
    pub latest_value_ms: Option<f64>,
    pub daily: Vec<CanonicalHrvDailyPoint>,
    pub samples: Vec<CanonicalHrvRawPoint>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHealthHrvResponse {
    pub vault_revision: i64,
    pub read_only_health: bool,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub tz_offset_minutes: i32,
    pub baseline_window_days: i64,
    pub baseline_min_days: usize,
    pub baseline_from: NaiveDate,
    pub baseline_through: NaiveDate,
    pub series: Vec<CanonicalHrvSeriesDetail>,
    pub sources: Vec<String>,
}

pub fn build_canonical_health_hrv(
    db: &Database,
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
) -> Result<CanonicalHealthHrvResponse> {
    let _ = validate_health_range(from, through, tz_offset_minutes)?;

    let (state, vault_revision) = report_state::<PolicyState>(db)?;
    let policy = summary_policy(&state.policy);

    let baseline_from = through - Duration::days(BASELINE_WINDOW_DAYS);
    let baseline_through = through - Duration::days(1);
    let samples = hrv_inputs(db, baseline_from, through)?;
    let hrv = compute_hrv_summary(through, &daily_hrv(&samples), &policy);

    // Exact §11 per-(device_id, method) baselines anchored at `through`!
    struct HrvBaselineInfo {
        median_ms: Option<f64>,
        baseline_days: usize,
        latest_value_ms: Option<f64>,
        source_label: String,
        device_kind: HealthDeviceKind,
    }
    let mut baseline_by_key: BTreeMap<(String, String), HrvBaselineInfo> = BTreeMap::new();
    for b in hrv.baselines {
        let norm_method = normalize_hrv_method(&b.method);
        let median = if b.baseline_days >= BASELINE_MIN_DAYS {
            b.baseline_median_ms.filter(|v| v.is_finite())
        } else {
            None
        };
        baseline_by_key.insert(
            (b.device_id, norm_method),
            HrvBaselineInfo {
                median_ms: median,
                baseline_days: b.baseline_days,
                latest_value_ms: b.latest_value_ms,
                source_label: b.source_label,
                device_kind: b.device_kind,
            },
        );
    }

    // Load raw HRV rows in [from, through], strictly partitioned by `(device_id, method)`.
    let from_s = from.format("%Y-%m-%d").to_string();
    let through_s = through.format("%Y-%m-%d").to_string();

    struct SeriesAccum {
        ecosystem: String,
        device_kind: HealthDeviceKind,
        apps: BTreeSet<String>,
        samples: Vec<CanonicalHrvRawPoint>,
        by_date: BTreeMap<NaiveDate, Vec<f64>>,
    }
    let mut grouped: BTreeMap<(String, String), SeriesAccum> = BTreeMap::new();

    if table_exists(db.conn(), "raw_hrv_samples")? {
        let mut stmt = db.conn().prepare(
            "SELECT ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    method, recorded_date, recorded_at_ms, value_ms, source_revision
             FROM raw_hrv_samples
             WHERE is_deleted = 0 AND recorded_date >= ?1 AND recorded_date <= ?2
             ORDER BY device_id ASC, method ASC, recorded_date ASC, recorded_at_ms ASC, origin_record_id ASC",
        )?;
        let rows = stmt.query_map(params![from_s, through_s], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, Option<String>>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, String>(6)?,
                r.get::<_, i64>(7)?,
                r.get::<_, f64>(8)?,
                r.get::<_, i64>(9)?,
            ))
        })?;
        for row in rows {
            let (eco, origin, dev_id, dev_kind_raw, app, method_raw, date_s, ts_ms, val, rev) =
                row?;
            if !val.is_finite() || val <= 0.0 {
                continue;
            }
            let Ok(rec_date) = NaiveDate::parse_from_str(&date_s, "%Y-%m-%d") else {
                continue;
            };
            let method = normalize_hrv_method(&method_raw);
            if method.is_empty() {
                continue;
            }
            let app_clean = clean_opt(app);
            let acc = grouped
                .entry((dev_id, method))
                .or_insert_with(|| SeriesAccum {
                    ecosystem: eco,
                    device_kind: HealthDeviceKind::parse_lossy(&dev_kind_raw),
                    apps: BTreeSet::new(),
                    samples: Vec::new(),
                    by_date: BTreeMap::new(),
                });
            if let Some(ref a) = app_clean {
                acc.apps.insert(a.clone());
            }
            acc.by_date.entry(rec_date).or_default().push(val);
            acc.samples.push(CanonicalHrvRawPoint {
                origin_record_id: origin,
                recorded_date: rec_date,
                recorded_at_ms: ts_ms,
                value_ms: val,
                originating_app: app_clean,
                source_revision: rev,
            });
        }
    }

    // Ensure any series present only in the 28-day baseline window is also included.
    let mut all_keys: BTreeSet<(String, String)> = grouped.keys().cloned().collect();
    for k in baseline_by_key.keys() {
        all_keys.insert(k.clone());
    }

    let mut series = Vec::with_capacity(all_keys.len());
    let mut all_sources = BTreeSet::new();

    for (device_id, method) in all_keys {
        let base_info = baseline_by_key.get(&(device_id.clone(), method.clone()));
        let acc = grouped.remove(&(device_id.clone(), method.clone()));

        let (ecosystem, device_kind, apps, samples, by_date) = match acc {
            Some(a) => (a.ecosystem, a.device_kind, a.apps, a.samples, a.by_date),
            None => (
                "unknown".to_string(),
                base_info
                    .map(|b| b.device_kind)
                    .unwrap_or(HealthDeviceKind::Unknown),
                BTreeSet::new(),
                Vec::new(),
                BTreeMap::new(),
            ),
        };
        let first_app = apps.iter().next().map(String::as_str);
        let source_label = base_info
            .map(|b| b.source_label.clone())
            .unwrap_or_else(|| format_sample_source_label(first_app, &device_id));
        all_sources.insert(source_label.clone());

        let daily: Vec<CanonicalHrvDailyPoint> = by_date
            .into_iter()
            .filter_map(|(date, vals)| {
                let med = compute_median(&vals)?;
                Some(CanonicalHrvDailyPoint {
                    date,
                    value_ms: med,
                    sample_count: vals.len(),
                    source_label: source_label.clone(),
                })
            })
            .collect();

        let latest_value_ms = daily
            .last()
            .map(|d| d.value_ms)
            .or_else(|| base_info.and_then(|b| b.latest_value_ms));
        let (baseline_median_ms, baseline_days) = base_info
            .map(|b| (b.median_ms, b.baseline_days))
            .unwrap_or((None, 0));

        series.push(CanonicalHrvSeriesDetail {
            device_id,
            ecosystem,
            device_kind,
            method,
            source_label,
            originating_apps: apps.into_iter().collect(),
            baseline_median_ms,
            baseline_days,
            days_needed: BASELINE_MIN_DAYS.saturating_sub(baseline_days),
            latest_value_ms,
            daily,
            samples,
        });
    }

    Ok(CanonicalHealthHrvResponse {
        vault_revision,
        read_only_health: true,
        from,
        through,
        tz_offset_minutes,
        baseline_window_days: BASELINE_WINDOW_DAYS,
        baseline_min_days: BASELINE_MIN_DAYS,
        baseline_from,
        baseline_through,
        series,
        sources: all_sources.into_iter().collect(),
    })
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalRhrBaseline {
    pub window_days: i64,
    pub min_days: usize,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub median_bpm: Option<f64>,
    pub days_count: usize,
    pub days_needed: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalRhrRawPoint {
    pub origin_record_id: String,
    pub ecosystem: String,
    pub device_id: String,
    pub device_kind: HealthDeviceKind,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub originating_app: Option<String>,
    pub recorded_at_ms: i64,
    pub bpm: f64,
    pub source_revision: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalRhrDailyDetail {
    pub date: NaiveDate,
    pub selected_bpm: Option<f64>,
    pub selected_device_id: Option<String>,
    pub selected_source_label: Option<String>,
    pub samples: Vec<CanonicalRhrRawPoint>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalHealthRhrResponse {
    pub vault_revision: i64,
    pub read_only_health: bool,
    pub from: NaiveDate,
    pub through: NaiveDate,
    pub tz_offset_minutes: i32,
    pub baseline: CanonicalRhrBaseline,
    pub days: Vec<CanonicalRhrDailyDetail>,
    pub sources: Vec<String>,
}

pub fn build_canonical_health_rhr(
    db: &Database,
    from: NaiveDate,
    through: NaiveDate,
    tz_offset_minutes: i32,
) -> Result<CanonicalHealthRhrResponse> {
    let span = validate_health_range(from, through, tz_offset_minutes)?;

    let (state, vault_revision) = report_state::<PolicyState>(db)?;
    let policy = summary_policy(&state.policy);

    let baseline_from = through - Duration::days(BASELINE_WINDOW_DAYS);
    let baseline_through = through - Duration::days(1);
    let lookback_start = from.min(baseline_from);

    let samples = rhr_inputs(db, lookback_start, through)?;
    let selected = daily_rhr(&samples, &policy);

    // Load raw RHR samples in [from, through] grouped by date.
    let from_s = from.format("%Y-%m-%d").to_string();
    let through_s = through.format("%Y-%m-%d").to_string();
    let mut raw_by_date: BTreeMap<NaiveDate, Vec<CanonicalRhrRawPoint>> = BTreeMap::new();
    let mut all_sources = BTreeSet::new();

    if table_exists(db.conn(), "raw_rhr_samples")? {
        let mut stmt = db.conn().prepare(
            "SELECT ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    recorded_date, recorded_at_ms, bpm, source_revision
             FROM raw_rhr_samples
             WHERE is_deleted = 0 AND recorded_date >= ?1 AND recorded_date <= ?2
             ORDER BY recorded_date ASC, recorded_at_ms ASC, device_id ASC, origin_record_id ASC",
        )?;
        let rows = stmt.query_map(params![from_s, through_s], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, Option<String>>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, i64>(6)?,
                r.get::<_, f64>(7)?,
                r.get::<_, i64>(8)?,
            ))
        })?;
        for row in rows {
            let (eco, origin, dev_id, dev_kind_raw, app, date_s, ts_ms, bpm, rev) = row?;
            if !bpm.is_finite() || bpm <= 0.0 {
                continue;
            }
            let Ok(rec_date) = NaiveDate::parse_from_str(&date_s, "%Y-%m-%d") else {
                continue;
            };
            let app_clean = clean_opt(app);
            all_sources.insert(format_sample_source_label(app_clean.as_deref(), &dev_id));
            raw_by_date
                .entry(rec_date)
                .or_default()
                .push(CanonicalRhrRawPoint {
                    origin_record_id: origin,
                    ecosystem: eco,
                    device_id: dev_id,
                    device_kind: HealthDeviceKind::parse_lossy(&dev_kind_raw),
                    originating_app: app_clean,
                    recorded_at_ms: ts_ms,
                    bpm,
                    source_revision: rev,
                });
        }
    }

    let mut days = Vec::with_capacity(span as usize);
    let mut through_baseline = CanonicalTrendMetricBaseline::from_raw(None, 0);

    for offset in 0..span {
        let date = from + Duration::days(offset);
        let summary = compute_resting_hr_summary(date, &selected);
        if let Some(ref src) = summary.selected_source_label {
            all_sources.insert(src.clone());
        }
        if date == through {
            through_baseline = CanonicalTrendMetricBaseline::from_raw(
                summary.baseline_median_bpm,
                summary.baseline_days,
            );
        }
        days.push(CanonicalRhrDailyDetail {
            date,
            selected_bpm: summary.latest_bpm.filter(|v| v.is_finite() && *v > 0.0),
            selected_device_id: summary.selected_device_id,
            selected_source_label: summary.selected_source_label,
            samples: raw_by_date.remove(&date).unwrap_or_default(),
        });
    }

    Ok(CanonicalHealthRhrResponse {
        vault_revision,
        read_only_health: true,
        from,
        through,
        tz_offset_minutes,
        baseline: CanonicalRhrBaseline {
            window_days: BASELINE_WINDOW_DAYS,
            min_days: BASELINE_MIN_DAYS,
            from: baseline_from,
            through: baseline_through,
            median_bpm: through_baseline.median,
            days_count: through_baseline.days_count,
            days_needed: through_baseline.days_needed,
        },
        days,
        sources: all_sources.into_iter().collect(),
    })
}

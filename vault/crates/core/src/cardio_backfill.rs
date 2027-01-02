//! One-time, idempotent cardio workout backfill for Vault `raw_workouts` (#87 follow-up).
//!
//! Parity with iOS (`CardioWorkoutBackfill.swift`) and Android (`CardioWorkoutBackfill.kt`):
//! - Recomputes calories using active vs total fallback (50% coverage rule and per-activity
//!   kcal/min plausibility floor, proportionally slicing boundary-spanning activity samples).
//! - Resolves human-readable source names from package/bundle identifiers (`com.fitbit.FitbitMobile`
//!   -> `"Fitbit"`, etc.), falling back to the raw identifier when unknown.
//! - Computes HR zones 1–5 from `workout_streams.hr_samples_json` and/or `raw_hr_samples` in the
//!   workout window (gap-capped at 300s, respecting configured max HR or 220 - age default 190).
//! - Preserves all user-edited fields (`user_edited_fields_json`: title, type/activity, rating,
//!   notes, manually entered calories) and never mutates `training_reviews`.
//! - Tracks per-workout `cardio_backfill_version` and global `cardio_backfill_state` so the
//!   migration runs once and is strictly idempotent.

use anyhow::{Context, Result};
use chrono::{DateTime, Utc};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

use crate::db::Database;

pub const CURRENT_CARDIO_BACKFILL_VERSION: i64 = 1;
const MINIMUM_ACTIVE_COVERAGE_RATIO: f64 = 0.50;
const DEFAULT_MAX_HR_BPM: i32 = 190;
const DEFAULT_MAX_HR_GAP_SECONDS: f64 = 300.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VaultCaloriesKind {
    Active,
    Total,
    ActivePartial,
}

impl VaultCaloriesKind {
    pub const fn as_str(&self) -> &'static str {
        match self {
            Self::Active => "active",
            Self::Total => "total",
            Self::ActivePartial => "active_partial",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VaultResolvedCalories {
    pub kilocalories: f64,
    pub kind: VaultCaloriesKind,
    pub label: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VaultHeartRateZoneBucket {
    pub zone: u8,
    pub label: String,
    pub min_bpm: Option<i32>,
    pub max_bpm: Option<i32>,
    pub duration_seconds: f64,
    pub fraction: f64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct CardioBackfillReport {
    pub ran: bool,
    pub scanned_workouts: usize,
    pub updated_workouts: usize,
    pub skipped_already_migrated: usize,
    pub backfill_version: i64,
}

#[derive(Debug, Clone)]
struct EnergyInterval {
    start_sec: f64,
    end_sec: f64,
    kcal: f64,
    originating_app: Option<String>,
}

#[derive(Debug, Clone)]
struct EnergySummary {
    kcal: f64,
    coverage_ratio: f64,
}

/// Resolves a human-readable app/device name from a package/bundle identifier,
/// matching `WorkoutSourceName` on iOS and Android 1:1.
pub fn resolve_workout_source_name(originating_app: Option<&str>, device_id: &str) -> String {
    let raw = originating_app
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| device_id.trim());
    if raw.is_empty() {
        return "Unknown".to_string();
    }
    if let Some(known) = known_source_display_name(raw) {
        return known.to_string();
    }
    let lower = raw.to_ascii_lowercase();
    if lower.starts_with("com.apple.health") {
        if device_id.to_ascii_lowercase().contains("watch") {
            return "Apple Watch".to_string();
        }
        return "Apple Health".to_string();
    }
    if lower.starts_with("com.apple.fitness") {
        return "Apple Fitness".to_string();
    }
    raw.to_string()
}

pub fn known_source_display_name(identifier: &str) -> Option<&'static str> {
    match identifier.trim().to_ascii_lowercase().as_str() {
        "com.fitbit.fitbitmobile" | "com.fitbit.fitbit" => Some("Fitbit"),
        "com.google.android.wearable.fitbit"
        | "com.google.android.apps.wear.companion"
        | "com.google.android.wearable.healthservices"
        | "com.google.android.apps.pixel.watch" => Some("Pixel Watch"),
        "com.onepeloton.callisto" | "com.onepeloton.peloton" | "com.peloton.onepeloton" => {
            Some("Peloton")
        }
        "com.apple.sessiontrackerapp" => Some("Apple Watch"),
        "com.garmin.android.apps.connectmobile" | "com.garmin.connect.mobile" => Some("Garmin"),
        "com.strava" | "com.strava.stravaride" => Some("Strava"),
        "com.sec.android.app.shealth"
        | "com.samsung.android.app.shealth"
        | "com.samsung.shealth"
        | "com.samsung.android.wear.shealth" => Some("Samsung Health"),
        "com.google.android.apps.fitness" | "com.google.ios.fit" => Some("Google Fit"),
        "com.ouraring.oura" | "com.ouraring.ouraring" => Some("Oura"),
        "com.whoop.android" | "com.whoop.whoop" => Some("Whoop"),
        "fi.polar.polarflow" | "fi.polar.beat" | "fi.polar.polarbeat" => Some("Polar"),
        "com.coros.coros" | "com.yf.smart.coros" => Some("Coros"),
        "com.wahoofitness.fitness"
        | "com.wahoofitness.elemnt"
        | "com.wahoofitness.wahoofitness"
        | "com.wahoofitness.wahooutility" => Some("Wahoo"),
        "com.zwift.zwiftgame" | "com.zwift.android.prod" | "com.zwift.zgame" => Some("Zwift"),
        "com.nike.plusgps" | "com.nike.nikeplus-gps" => Some("Nike Run Club"),
        "com.runtastic.android" | "com.runtastic.android.pro2" | "com.runtastic.runtastic" => {
            Some("Adidas Running")
        }
        "com.mapmyrun.android2" | "com.mapmyfitness.mapmyrun" => Some("MapMyRun"),
        "com.mapmyride.android2" | "com.mapmyfitness.mapmyride" => Some("MapMyRide"),
        "com.mapmyfitness.android2" | "com.mapmyfitness.mapmyfitness" => Some("MapMyFitness"),
        "com.alltrails.alltrails" => Some("AllTrails"),
        "de.komoot.android" | "de.komoot.berlinbikeapp" => Some("Komoot"),
        "com.stt.android.suunto" | "com.suunto.movescount" | "com.amer.suunto" => Some("Suunto"),
        "com.runna.app" | "com.runna.runna" => Some("Runna"),
        "com.concept2.ergdata" => Some("Concept2"),
        "com.hevy" | "com.hevyapp.hevy" => Some("Hevy"),
        "io.strongapp.strong" | "com.strongapp.strong" => Some("Strong"),
        "com.myfitnesspal.android" | "com.myfitnesspal.mfp" => Some("MyFitnessPal"),
        "nl.appyhapps.healthsync" => Some("Health Sync"),
        "app.hearthfit.android" | "app.hearthfit.ios" | "com.hearthfit.hearthfit" => {
            Some("Hearth Fit")
        }
        _ => None,
    }
}

pub fn minimum_plausible_active_kcal_per_minute(canonical_subtype: &str) -> f64 {
    match canonical_subtype.trim().to_ascii_lowercase().as_str() {
        "running" | "run" | "swimming" | "swim" | "rowing" | "row" => 2.0,
        "cycling" | "ride" | "biking" | "hiking" | "elliptical" | "stair_climbing" | "hiit"
        | "mixed" | "mixed_cardio" | "legs" | "upper" => 1.5,
        "walking" | "walk" | "strength_training" | "strength" | "core" | "core_training" => 1.0,
        _ => 0.5,
    }
}

pub fn resolve_cardio_calories(
    canonical_subtype: &str,
    duration_seconds: f64,
    active_kcal: Option<f64>,
    active_coverage_ratio: Option<f64>,
    total_kcal: Option<f64>,
) -> Option<VaultResolvedCalories> {
    let valid_active = active_kcal.filter(|v| v.is_finite() && *v > 0.0);
    let valid_total = total_kcal.filter(|v| v.is_finite() && *v > 0.0);
    let duration_minutes = if duration_seconds.is_finite() && duration_seconds > 0.0 {
        duration_seconds / 60.0
    } else {
        0.0
    };
    let min_rate = minimum_plausible_active_kcal_per_minute(canonical_subtype);

    let Some(active) = valid_active else {
        return valid_total.map(|total| VaultResolvedCalories {
            kilocalories: total,
            kind: VaultCaloriesKind::Total,
            label: "Total calories".to_string(),
        });
    };

    let low_coverage = active_coverage_ratio
        .filter(|r| r.is_finite())
        .is_some_and(|r| r < MINIMUM_ACTIVE_COVERAGE_RATIO);
    let implausible_rate = duration_minutes > 0.0 && (active / duration_minutes) < min_rate;

    if !low_coverage && !implausible_rate {
        return Some(VaultResolvedCalories {
            kilocalories: active,
            kind: VaultCaloriesKind::Active,
            label: "Active calories".to_string(),
        });
    }

    if let Some(total) = valid_total {
        return Some(VaultResolvedCalories {
            kilocalories: total,
            kind: VaultCaloriesKind::Total,
            label: "Total calories".to_string(),
        });
    }

    let label = if low_coverage {
        "Active calories (partial)"
    } else {
        "Active calories (low)"
    };
    Some(VaultResolvedCalories {
        kilocalories: active,
        kind: VaultCaloriesKind::ActivePartial,
        label: label.to_string(),
    })
}

fn summarize_intervals(
    intervals: &[EnergyInterval],
    workout_start_sec: f64,
    workout_end_sec: f64,
    preferred_app: Option<&str>,
) -> Option<EnergySummary> {
    let workout_dur = workout_end_sec - workout_start_sec;
    if !workout_dur.is_finite() || workout_dur <= 0.0 || intervals.is_empty() {
        return None;
    }

    let pref = preferred_app
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_ascii_lowercase());

    let filtered: Vec<&EnergyInterval> = if let Some(ref p) = pref {
        let matching: Vec<&EnergyInterval> = intervals
            .iter()
            .filter(|i| {
                i.originating_app
                    .as_deref()
                    .map(|a| a.trim().to_ascii_lowercase() == *p)
                    .unwrap_or(false)
            })
            .collect();
        if matching.is_empty() {
            intervals.iter().collect()
        } else {
            matching
        }
    } else {
        intervals.iter().collect()
    };

    let mut total_kcal = 0.0;
    let mut clipped: Vec<(f64, f64)> = Vec::new();
    for item in filtered {
        if !item.kcal.is_finite() || item.kcal <= 0.0 {
            continue;
        }
        let span = item.end_sec - item.start_sec;
        if !span.is_finite() || span <= 0.0 {
            continue;
        }
        let overlap_start = item.start_sec.max(workout_start_sec);
        let overlap_end = item.end_sec.min(workout_end_sec);
        let overlap = overlap_end - overlap_start;
        if overlap <= 0.0 {
            continue;
        }
        total_kcal += item.kcal * (overlap / span);
        clipped.push((overlap_start, overlap_end));
    }

    if clipped.is_empty() || total_kcal <= 0.0 {
        return None;
    }

    clipped.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut covered = 0.0;
    let mut cur_s = clipped[0].0;
    let mut cur_e = clipped[0].1;
    for (s, e) in clipped.into_iter().skip(1) {
        if s <= cur_e {
            cur_e = cur_e.max(e);
        } else {
            covered += (cur_e - cur_s).max(0.0);
            cur_s = s;
            cur_e = e;
        }
    }
    covered += (cur_e - cur_s).max(0.0);

    Some(EnergySummary {
        kcal: total_kcal,
        coverage_ratio: (covered / workout_dur).clamp(0.0, 1.0),
    })
}

/// Computes HR Zones 1–5 from `(timestamp_sec, bpm)` samples, matching Swift/Kotlin 1:1.
pub fn compute_hr_zones(
    samples: &[(f64, f64)],
    workout_start_sec: f64,
    workout_end_sec: f64,
    max_hr_bpm: i32,
) -> Vec<VaultHeartRateZoneBucket> {
    if samples.is_empty() || workout_end_sec <= workout_start_sec {
        return Vec::new();
    }

    let mut valid: Vec<(f64, f64)> = samples
        .iter()
        .copied()
        .filter(|(t, bpm)| {
            t.is_finite()
                && bpm.is_finite()
                && *bpm >= 20.0
                && *bpm <= 260.0
                && *t >= workout_start_sec
                && *t <= workout_end_sec
        })
        .collect();
    if valid.is_empty() {
        return Vec::new();
    }
    valid.sort_by(|a, b| a.0.total_cmp(&b.0));

    let max_f = max_hr_bpm.clamp(100, 240) as f64;
    let z2_min = (max_f * 0.60).round() as i32;
    let z3_min = (max_f * 0.70).round() as i32;
    let z4_min = (max_f * 0.80).round() as i32;
    let z5_min = (max_f * 0.90).round() as i32;

    let mut durations = [0.0f64; 5];
    let mut last_step = 0.0f64;
    for i in 0..valid.len() {
        let (t, bpm) = valid[i];
        let dt = if i + 1 < valid.len() {
            let gap = (valid[i + 1].0 - t).max(0.0);
            let clamped = gap.min(DEFAULT_MAX_HR_GAP_SECONDS);
            if clamped > 0.0 {
                last_step = clamped;
            }
            clamped
        } else if valid.len() == 1 {
            (workout_end_sec - workout_start_sec).clamp(0.0, DEFAULT_MAX_HR_GAP_SECONDS)
        } else {
            let remaining = (workout_end_sec - t).max(0.0);
            remaining.min(if last_step > 0.0 { last_step } else { 1.0 })
        };
        if dt > 0.0 {
            let rounded = bpm.round() as i32;
            let idx = if rounded < z2_min {
                0
            } else if rounded < z3_min {
                1
            } else if rounded < z4_min {
                2
            } else if rounded < z5_min {
                3
            } else {
                4
            };
            durations[idx] += dt;
        }
    }

    let total: f64 = durations.iter().sum();
    if total <= 0.0 {
        return Vec::new();
    }

    let labels = ["Warm-up", "Easy", "Aerobic", "Threshold", "Peak"];
    let bounds: [(Option<i32>, Option<i32>); 5] = [
        (None, Some(z2_min - 1)),
        (Some(z2_min), Some(z3_min - 1)),
        (Some(z3_min), Some(z4_min - 1)),
        (Some(z4_min), Some(z5_min - 1)),
        (Some(z5_min), None),
    ];

    (0..5)
        .map(|i| VaultHeartRateZoneBucket {
            zone: (i + 1) as u8,
            label: labels[i].to_string(),
            min_bpm: bounds[i].0,
            max_bpm: bounds[i].1,
            duration_seconds: durations[i],
            fraction: durations[i] / total,
        })
        .collect()
}

pub fn parse_user_edited_fields(raw_json: Option<&str>) -> BTreeSet<String> {
    raw_json
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok())
        .unwrap_or_default()
        .into_iter()
        .map(|f| f.trim().to_ascii_lowercase())
        .filter(|f| !f.is_empty())
        .collect()
}

fn parse_rfc3339_sec(s: &str) -> Option<f64> {
    DateTime::parse_from_rfc3339(s)
        .ok()
        .map(|dt| dt.timestamp() as f64 + (dt.timestamp_subsec_nanos() as f64 / 1e9))
}

fn load_configured_max_hr(conn: &Connection) -> i32 {
    let has_prefs: bool = conn
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'training_preferences')",
            [],
            |r| r.get(0),
        )
        .unwrap_or(false);
    if !has_prefs {
        return DEFAULT_MAX_HR_BPM;
    }

    if let Ok(Some(raw)) = conn
        .query_row(
            "SELECT value_json FROM training_preferences WHERE pref_key = 'max_heart_rate_bpm' LIMIT 1",
            [],
            |r| r.get::<_, String>(0),
        )
        .optional()
    {
        if let Ok(val) = serde_json::from_str::<i32>(&raw) {
            if (100..=240).contains(&val) {
                return val;
            }
        }
    }

    if let Ok(Some(raw)) = conn
        .query_row(
            "SELECT value_json FROM training_preferences WHERE pref_key = 'age_years' LIMIT 1",
            [],
            |r| r.get::<_, String>(0),
        )
        .optional()
    {
        if let Ok(age) = serde_json::from_str::<i32>(&raw) {
            if (10..=110).contains(&age) {
                return (220 - age).clamp(100, 220);
            }
        }
    }

    DEFAULT_MAX_HR_BPM
}

fn load_workout_hr_samples(
    conn: &Connection,
    workout_id: &str,
    ecosystem: &str,
    start_time: &str,
    end_time: &str,
    start_sec: f64,
) -> Vec<(f64, f64)> {
    let mut points: Vec<(f64, f64)> = Vec::new();

    // 1. Check `workout_streams.hr_samples_json` if present.
    if let Ok(Some(hr_json)) = conn
        .query_row(
            "SELECT hr_samples_json FROM workout_streams WHERE workout_id = ?1",
            [workout_id],
            |r| r.get::<_, String>(0),
        )
        .optional()
    {
        if let Ok(items) = serde_json::from_str::<Vec<serde_json::Value>>(&hr_json) {
            for item in items {
                let bpm = item.get("bpm").and_then(|v| v.as_f64());
                let ts = item
                    .get("timestamp")
                    .or_else(|| item.get("sample_time"))
                    .or_else(|| item.get("time"))
                    .and_then(|v| v.as_str())
                    .and_then(parse_rfc3339_sec)
                    .or_else(|| {
                        item.get("offset_sec")
                            .or_else(|| item.get("offset_seconds"))
                            .and_then(|v| v.as_f64())
                            .map(|offset| start_sec + offset)
                    });
                if let (Some(t), Some(b)) = (ts, bpm) {
                    points.push((t, b));
                }
            }
        }
    }

    // 2. Also load from `raw_hr_samples` in the workout window when stream was empty.
    if points.is_empty() {
        if let Ok(mut stmt) = conn.prepare(
            "SELECT sample_time, bpm FROM raw_hr_samples
             WHERE is_deleted = 0 AND ecosystem = ?1
               AND julianday(sample_time) >= julianday(?2)
               AND julianday(sample_time) <= julianday(?3)
             ORDER BY sample_time ASC",
        ) {
            if let Ok(rows) = stmt.query_map(params![ecosystem, start_time, end_time], |r| {
                Ok((r.get::<_, String>(0)?, r.get::<_, f64>(1)?))
            }) {
                for row in rows.flatten() {
                    if let Some(ts) = parse_rfc3339_sec(&row.0) {
                        points.push((ts, row.1));
                    }
                }
            }
        }
    }

    points
}

fn load_workout_energy_intervals(
    conn: &Connection,
    ecosystem: &str,
    start_time: &str,
    end_time: &str,
) -> (Vec<EnergyInterval>, Vec<EnergyInterval>, Vec<EnergyInterval>) {
    let mut active = Vec::new();
    let mut total = Vec::new();
    let mut basal = Vec::new();

    let has_originating_app: bool = conn
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM pragma_table_info('raw_activity_samples') WHERE name = 'originating_app')",
            [],
            |r| r.get(0),
        )
        .unwrap_or(false);
    let app_expr = if has_originating_app {
        "originating_app"
    } else {
        "NULL"
    };

    let sql = format!(
        "SELECT metric_type, start_time, end_time, real_value, {app_expr}
         FROM raw_activity_samples
         WHERE is_deleted = 0 AND ecosystem = ?1
           AND real_value IS NOT NULL
           AND metric_type IN (
               'active_energy_burned', 'active_calories_kcal', 'active_calories',
               'total_calories_burned', 'total_calories', 'total_calories_kcal',
               'basal_energy_burned'
           )
           AND julianday(end_time) > julianday(?2)
           AND julianday(start_time) < julianday(?3)"
    );

    if let Ok(mut stmt) = conn.prepare(&sql) {
        if let Ok(rows) = stmt.query_map(params![ecosystem, start_time, end_time], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, f64>(3)?,
                r.get::<_, Option<String>>(4)?,
            ))
        }) {
            for row in rows.flatten() {
                let (metric, s_iso, e_iso, kcal, app) = row;
                let (Some(s_sec), Some(e_sec)) =
                    (parse_rfc3339_sec(&s_iso), parse_rfc3339_sec(&e_iso))
                else {
                    continue;
                };
                let interval = EnergyInterval {
                    start_sec: s_sec,
                    end_sec: e_sec,
                    kcal,
                    originating_app: app,
                };
                match metric.as_str() {
                    "active_energy_burned" | "active_calories_kcal" | "active_calories" => {
                        active.push(interval);
                    }
                    "total_calories_burned" | "total_calories" | "total_calories_kcal" => {
                        total.push(interval);
                    }
                    "basal_energy_burned" => {
                        basal.push(interval);
                    }
                    _ => {}
                }
            }
        }
    }

    (active, total, basal)
}

/// Runs the one-time, idempotent cardio workout backfill directly on a SQLite connection.
///
/// Only updates live rows in `raw_workouts` where `cardio_backfill_version < CURRENT_CARDIO_BACKFILL_VERSION`.
/// Strictly preserves user-edited fields recorded in `user_edited_fields_json` and never alters
/// `training_reviews`, `title`, or `canonical_subtype`.
pub fn run_cardio_workout_backfill_on_conn(conn: &Connection) -> Result<CardioBackfillReport> {
    let has_backfill_col: bool = conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM pragma_table_info('raw_workouts') WHERE name = 'cardio_backfill_version')",
        [],
        |r| r.get(0),
    )?;
    if !has_backfill_col {
        return Ok(CardioBackfillReport {
            ran: false,
            scanned_workouts: 0,
            updated_workouts: 0,
            skipped_already_migrated: 0,
            backfill_version: 0,
        });
    }

    let skipped_already_migrated: usize = conn.query_row(
        "SELECT COUNT(*) FROM raw_workouts WHERE is_deleted = 0 AND cardio_backfill_version >= ?1",
        [CURRENT_CARDIO_BACKFILL_VERSION],
        |r| r.get::<_, i64>(0),
    )? as usize;

    let mut stmt = conn.prepare(
        "SELECT id, ecosystem, device_id, originating_app, canonical_subtype,
                start_time, end_time, elapsed_duration_sec, active_duration_sec,
                active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm,
                resolved_calories_kcal, calories_kind, calories_label,
                user_edited_fields_json
         FROM raw_workouts
         WHERE is_deleted = 0 AND cardio_backfill_version < ?1
         ORDER BY start_time ASC, id ASC",
    )?;

    #[allow(clippy::type_complexity)]
    let pending: Vec<(
        String,
        String,
        String,
        Option<String>,
        String,
        String,
        String,
        i64,
        i64,
        Option<f64>,
        Option<f64>,
        Option<f64>,
        Option<f64>,
        Option<f64>,
        Option<String>,
        Option<String>,
        Option<String>,
    )> = stmt
        .query_map([CURRENT_CARDIO_BACKFILL_VERSION], |r| {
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
                r.get(12)?,
                r.get(13)?,
                r.get(14)?,
                r.get(15)?,
                r.get(16)?,
            ))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()
        .context("querying raw_workouts pending cardio backfill")?;
    drop(stmt);

    let max_hr_bpm = load_configured_max_hr(conn);
    let now = Utc::now().to_rfc3339();

    if pending.is_empty() {
        // Ensure global migration marker exists when schema v9 is initialized on an empty DB.
        let has_state_table: bool = conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'cardio_backfill_state')",
            [],
            |r| r.get(0),
        )?;
        if has_state_table {
            let state_ver: Option<i64> = conn
                .query_row(
                    "SELECT backfill_version FROM cardio_backfill_state WHERE id = 1",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if state_ver.unwrap_or(0) < CURRENT_CARDIO_BACKFILL_VERSION {
                conn.execute(
                    "INSERT INTO cardio_backfill_state (id, backfill_version, updated_workouts, completed_at)
                     VALUES (1, ?1, 0, ?2)
                     ON CONFLICT(id) DO UPDATE SET
                        backfill_version = MAX(cardio_backfill_state.backfill_version, excluded.backfill_version),
                        completed_at = excluded.completed_at",
                    params![CURRENT_CARDIO_BACKFILL_VERSION, now],
                )?;
            }
        }
        return Ok(CardioBackfillReport {
            ran: false,
            scanned_workouts: 0,
            updated_workouts: 0,
            skipped_already_migrated,
            backfill_version: CURRENT_CARDIO_BACKFILL_VERSION,
        });
    }

    let mut updated_workouts = 0usize;

    for row in &pending {
        let (
            id,
            ecosystem,
            device_id,
            originating_app,
            canonical_subtype,
            start_time,
            end_time,
            elapsed_duration_sec,
            active_duration_sec,
            active_calories_kcal,
            total_calories_kcal,
            existing_avg_hr,
            existing_max_hr,
            existing_resolved_kcal,
            existing_calories_kind,
            existing_calories_label,
            user_edited_fields_json,
        ) = row;

        let edited_fields = parse_user_edited_fields(user_edited_fields_json.as_deref());
        let calories_user_edited = edited_fields.contains("calories")
            || edited_fields.contains("kilocalories")
            || edited_fields.contains("manual_calories");

        // 1. Source display name
        let source_display_name =
            resolve_workout_source_name(originating_app.as_deref(), device_id);

        let start_sec = parse_rfc3339_sec(start_time).unwrap_or(0.0);
        let end_sec = parse_rfc3339_sec(end_time).unwrap_or(start_sec);
        let duration_sec = if *active_duration_sec > 0 {
            *active_duration_sec as f64
        } else if *elapsed_duration_sec > 0 {
            *elapsed_duration_sec as f64
        } else {
            (end_sec - start_sec).max(0.0)
        };

        // 2. Calories (skip overwriting if user manually edited calories!)
        let (resolved_kcal, calories_kind, calories_label, next_total_kcal) =
            if calories_user_edited {
                (
                    *existing_resolved_kcal,
                    existing_calories_kind.clone(),
                    existing_calories_label.clone(),
                    *total_calories_kcal,
                )
            } else {
                let (active_intervals, total_intervals, basal_intervals) =
                    load_workout_energy_intervals(conn, ecosystem, start_time, end_time);
                let active_summary = summarize_intervals(
                    &active_intervals,
                    start_sec,
                    end_sec,
                    originating_app.as_deref(),
                );
                let total_summary = summarize_intervals(
                    &total_intervals,
                    start_sec,
                    end_sec,
                    originating_app.as_deref(),
                );
                let basal_summary = summarize_intervals(
                    &basal_intervals,
                    start_sec,
                    end_sec,
                    originating_app.as_deref(),
                );

                let active_val = active_summary
                    .as_ref()
                    .map(|s| s.kcal)
                    .or(*active_calories_kcal);
                let derived_total_from_basal = basal_summary.as_ref().map(|b| {
                    if let Some(a) = active_val.filter(|v| v.is_finite() && *v > 0.0) {
                        a + b.kcal
                    } else {
                        b.kcal
                    }
                });
                let total_val = total_summary
                    .as_ref()
                    .map(|s| s.kcal)
                    .or(*total_calories_kcal)
                    .or(derived_total_from_basal);

                let resolved = resolve_cardio_calories(
                    canonical_subtype,
                    duration_sec,
                    active_val,
                    active_summary.as_ref().map(|s| s.coverage_ratio),
                    total_val,
                );
                match resolved {
                    Some(res) => (
                        Some(res.kilocalories),
                        Some(res.kind.as_str().to_string()),
                        Some(res.label),
                        total_val.or(*total_calories_kcal),
                    ),
                    None => (
                        *existing_resolved_kcal,
                        existing_calories_kind.clone(),
                        existing_calories_label.clone(),
                        *total_calories_kcal,
                    ),
                }
            };

        // 3. HR zones 1-5 from workout_streams / raw_hr_samples
        let hr_samples =
            load_workout_hr_samples(conn, id, ecosystem, start_time, end_time, start_sec);
        let zones = compute_hr_zones(&hr_samples, start_sec, end_sec, max_hr_bpm);
        let hr_zones_json = if zones.is_empty() {
            None
        } else {
            Some(serde_json::to_string(&zones)?)
        };
        let (computed_avg_hr, computed_max_hr) = if !hr_samples.is_empty() {
            let sum: f64 = hr_samples.iter().map(|(_, b)| *b).sum();
            let avg = sum / hr_samples.len() as f64;
            let peak = hr_samples
                .iter()
                .map(|(_, b)| *b)
                .fold(f64::NEG_INFINITY, f64::max);
            (
                Some(avg),
                if peak.is_finite() && peak > 0.0 {
                    Some(peak)
                } else {
                    None
                },
            )
        } else {
            (None, None)
        };

        conn.execute(
            "UPDATE raw_workouts
             SET source_display_name = ?1,
                 resolved_calories_kcal = ?2,
                 calories_kind = ?3,
                 calories_label = ?4,
                 total_calories_kcal = COALESCE(?5, total_calories_kcal),
                 hr_zones_json = COALESCE(?6, hr_zones_json),
                 avg_hr_bpm = COALESCE(?7, avg_hr_bpm),
                 max_hr_bpm = COALESCE(?8, max_hr_bpm),
                 cardio_backfill_version = ?9
             WHERE id = ?10",
            params![
                source_display_name,
                resolved_kcal,
                calories_kind,
                calories_label,
                next_total_kcal,
                hr_zones_json,
                existing_avg_hr.or(computed_avg_hr),
                existing_max_hr.or(computed_max_hr),
                CURRENT_CARDIO_BACKFILL_VERSION,
                id
            ],
        )?;
        updated_workouts += 1;
    }

    let has_state_table: bool = conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'cardio_backfill_state')",
        [],
        |r| r.get(0),
    )?;
    if has_state_table {
        conn.execute(
            "INSERT INTO cardio_backfill_state (id, backfill_version, updated_workouts, completed_at)
             VALUES (1, ?1, ?2, ?3)
             ON CONFLICT(id) DO UPDATE SET
                backfill_version = MAX(cardio_backfill_state.backfill_version, excluded.backfill_version),
                updated_workouts = cardio_backfill_state.updated_workouts + excluded.updated_workouts,
                completed_at = excluded.completed_at",
            params![
                CURRENT_CARDIO_BACKFILL_VERSION,
                updated_workouts as i64,
                now
            ],
        )?;
    }

    Ok(CardioBackfillReport {
        ran: true,
        scanned_workouts: pending.len(),
        updated_workouts,
        skipped_already_migrated,
        backfill_version: CURRENT_CARDIO_BACKFILL_VERSION,
    })
}

pub fn run_cardio_workout_backfill(db: &mut Database) -> Result<CardioBackfillReport> {
    let tx = db.conn_mut().transaction()?;
    let report = run_cardio_workout_backfill_on_conn(&tx)?;
    crate::dedupe_bridge::sync_in_transaction(&tx)?;
    tx.commit()?;
    Ok(report)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::MasterKey;

    #[test]
    fn vault_dec_31_fitbit_run_backfill_resolves_615_total_fitbit_and_zones_and_preserves_user_edits()
    {
        let key = MasterKey::from_bytes([0x42; 32]);
        // 1. Seed a genuine Schema v8 vault containing a pre-backfill Dec 31 50-min 2.01 mi Fitbit run
        //    imported with 40 kcal active energy and raw package name `com.fitbit.FitbitMobile`,
        //    plus a user review (rating + notes) and a user-edited title.
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("vault_backfill.db");
        let now = "2026-12-31T23:00:00Z";
        let start = "2026-12-31T21:39:00Z";
        let end = "2026-12-31T22:29:00Z";
        let distance_m = 2.01 * 1609.344;

        {
            let db = Database::open_file_up_to_version(&db_path, &key, 8).unwrap();
            assert_eq!(db.schema_version().unwrap(), 8);

            db.conn()
                .execute(
                    "INSERT INTO raw_workouts (
                        id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                        title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                        reported_distance_m, active_calories_kcal, total_calories_kcal,
                        route_status, originating_app, device_kind, ingested_at
                     ) VALUES (
                        'w_fitbit_dec31', 'android', 'hc-fitbit-dec31', 'pixel_watch_3', 'RUNNING', 'running',
                        'New Year Eve Tempo Run', ?1, ?2, 3000, 3000,
                        ?3, 40.0, NULL,
                        'none', 'com.fitbit.FitbitMobile', 'watch_or_wearable', ?4
                     )",
                    params![start, end, distance_m, now],
                )
                .unwrap();

            // Active 40 kcal (5-min slice = 10% coverage) + Total 615 kcal covering the 50-min window.
            db.conn()
                .execute(
                    "INSERT INTO raw_activity_samples (
                        id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                        start_time, end_time, real_value, originating_app, ingested_at
                     ) VALUES
                        ('act_active_1', 'android', 'hc-act-1', 'pixel_watch_3', 'watch', 'active_energy_burned',
                         '2026-12-31T21:49:00Z', '2026-12-31T21:54:00Z', 40.0, 'com.fitbit.FitbitMobile', ?1),
                        ('act_total_1', 'android', 'hc-tot-1', 'pixel_watch_3', 'watch', 'total_calories_burned',
                         ?2, ?3, 615.0, 'com.fitbit.FitbitMobile', ?1)",
                    params![now, start, end],
                )
                .unwrap();

            // Synthetic HR samples across Z2-Z4 inside the 50-min window.
            let bpms = [126.0, 140.0, 154.0, 166.0, 172.0, 158.0, 146.0];
            for (i, bpm) in bpms.iter().enumerate() {
                let ts = format!("2026-12-31T21:{:02}:00Z", 40 + i * 3);
                db.conn()
                    .execute(
                        "INSERT INTO raw_hr_samples (
                            id, ecosystem, origin_record_id, device_id, sample_time, bpm, ingested_at
                         ) VALUES (?1, 'android', ?2, 'pixel_watch_3', ?3, ?4, ?5)",
                        params![
                            format!("hr_fitbit_{i}"),
                            format!("hc-hr-{i}"),
                            ts,
                            bpm,
                            now
                        ],
                    )
                    .unwrap();
            }

            // User review (rating = 8, notes) on this imported workout.
            db.conn()
                .execute(
                    "INSERT INTO training_reviews (
                        review_id, target_kind, ecosystem, external_workout_id,
                        effort, notes, source_platform, source_device_id, updated_at
                     ) VALUES (
                        'rev_fitbit_1', 'imported_workout', 'android', 'hc-fitbit-dec31',
                        8, 'Paced well into the wind', 'android', 'pixel_9_pro', ?1
                     )",
                    [now],
                )
                .unwrap();
        }

        // 2. Open at latest schema: one-time backfill migration runs automatically!
        let mut db = Database::open_file(&db_path, &key).unwrap();
        assert_eq!(
            db.schema_version().unwrap(),
            crate::db::LATEST_SCHEMA_VERSION
        );

        #[allow(clippy::type_complexity)]
        let (
            title,
            subtype,
            source_name,
            resolved_kcal,
            cal_kind,
            cal_label,
            hr_zones_json,
            backfill_ver,
        ): (
            String,
            String,
            Option<String>,
            Option<f64>,
            Option<String>,
            Option<String>,
            Option<String>,
            i64,
        ) = db
            .conn()
            .query_row(
                "SELECT title, canonical_subtype, source_display_name, resolved_calories_kcal,
                        calories_kind, calories_label, hr_zones_json, cardio_backfill_version
                 FROM raw_workouts WHERE id = 'w_fitbit_dec31'",
                [],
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
            .unwrap();

        assert_eq!(source_name.as_deref(), Some("Fitbit"));
        assert_eq!(cal_kind.as_deref(), Some("total"));
        assert_eq!(cal_label.as_deref(), Some("Total calories"));
        assert!((resolved_kcal.unwrap() - 615.0).abs() <= 615.0 * 0.05);
        assert_eq!(backfill_ver, CURRENT_CARDIO_BACKFILL_VERSION);

        let zones: Vec<VaultHeartRateZoneBucket> =
            serde_json::from_str(hr_zones_json.as_deref().unwrap()).unwrap();
        assert_eq!(zones.len(), 5);
        assert!(zones.iter().map(|z| z.duration_seconds).sum::<f64>() > 0.0);

        // User-edited title, workout type, and review rating/notes survived untouched!
        assert_eq!(title, "New Year Eve Tempo Run");
        assert_eq!(subtype, "running");
        let (effort, notes): (Option<i64>, String) = db
            .conn()
            .query_row(
                "SELECT effort, notes FROM training_reviews WHERE review_id = 'rev_fitbit_1'",
                [],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .unwrap();
        assert_eq!(effort, Some(8));
        assert_eq!(notes, "Paced well into the wind");

        // 3. Running backfill again is strictly idempotent (no-op).
        let second = run_cardio_workout_backfill(&mut db).unwrap();
        assert!(!second.ran);
        assert_eq!(second.updated_workouts, 0);
        assert_eq!(second.skipped_already_migrated, 1);
    }

    #[test]
    fn vault_backfill_preserves_manually_edited_calories_while_updating_source_and_zones() {
        let key = MasterKey::from_bytes([0x43; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        let now = "2026-12-31T23:00:00Z";
        let start = "2026-12-31T21:39:00Z";
        let end = "2026-12-31T22:29:00Z";

        db.conn()
            .execute(
                "INSERT INTO raw_workouts (
                    id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                    title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                    active_calories_kcal, total_calories_kcal, resolved_calories_kcal,
                    calories_kind, calories_label, user_edited_fields_json, cardio_backfill_version,
                    route_status, originating_app, device_kind, ingested_at
                 ) VALUES (
                    'w_manual_cal', 'android', 'hc-manual-1', 'pixel_watch_3', 'RUNNING', 'running',
                    'User Manual Run', ?1, ?2, 3000, 3000,
                    550.0, 615.0, 550.0,
                    'active', 'Manual calories', '[\"title\",\"calories\"]', 0,
                    'none', 'com.fitbit.FitbitMobile', 'watch_or_wearable', ?3
                 )",
                params![start, end, now],
            )
            .unwrap();
        db.conn()
            .execute(
                "INSERT INTO raw_hr_samples (
                    id, ecosystem, origin_record_id, device_id, sample_time, bpm, ingested_at
                 ) VALUES
                    ('hr_m1', 'android', 'hc-hr-m1', 'pixel_watch_3', '2026-12-31T21:45:00Z', 150.0, ?1),
                    ('hr_m2', 'android', 'hc-hr-m2', 'pixel_watch_3', '2026-12-31T21:50:00Z', 162.0, ?1)",
                [now],
            )
            .unwrap();

        let report = run_cardio_workout_backfill(&mut db).unwrap();
        assert!(report.ran);
        assert_eq!(report.updated_workouts, 1);

        let (title, source_name, resolved_kcal, cal_label, hr_zones_json): (
            String,
            Option<String>,
            Option<f64>,
            Option<String>,
            Option<String>,
        ) = db
            .conn()
            .query_row(
                "SELECT title, source_display_name, resolved_calories_kcal, calories_label, hr_zones_json
                 FROM raw_workouts WHERE id = 'w_manual_cal'",
                [],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
            )
            .unwrap();

        // Manually entered calories & title were preserved!
        assert_eq!(title, "User Manual Run");
        assert_eq!(resolved_kcal, Some(550.0));
        assert_eq!(cal_label.as_deref(), Some("Manual calories"));
        // Source name and HR zones STILL got recomputed!
        assert_eq!(source_name.as_deref(), Some("Fitbit"));
        assert!(hr_zones_json.is_some());
    }
}

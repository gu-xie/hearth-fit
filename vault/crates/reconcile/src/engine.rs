use crate::cutover::lookup_mirrored_canonical_id;
use crate::intervals::{
    reconcile_passive_intervals, PassiveObservation, PolicyWindow, WorkoutCoverageWindow,
};
use crate::mapping::normalize_activity;
use crate::pairing::{evaluate_workout_pairing, WorkoutCandidate};
use anyhow::{bail, Context, Result};
use chrono::{DateTime, Utc};
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::sha256_hex;
use pulsebridge_core::types::{
    CanonicalSubtype, DeletionClass, DeviceTier, Ecosystem, GpsPoint, HrSamplePoint, MetricType,
    RouteStatus,
};
use rusqlite::{params, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PushActivitySample {
    pub origin_record_id: String,
    pub device_id: String,
    pub device_tier: DeviceTier,
    pub metric_type: MetricType,
    pub start_time: String,
    pub end_time: String,
    #[serde(default)]
    pub start_zone_offset_sec: i32,
    #[serde(default)]
    pub end_zone_offset_sec: i32,
    #[serde(default)]
    pub tz_name: Option<String>,
    pub int_value: Option<i64>,
    pub real_value: Option<f64>,
    #[serde(default = "default_recording_method")]
    pub recording_method: String,
    #[serde(default = "default_rev")]
    pub source_revision: i64,
}

fn default_recording_method() -> String {
    "unknown".to_string()
}

fn default_rev() -> i64 {
    1
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PushWorkout {
    pub origin_record_id: String,
    pub device_id: String,
    pub raw_activity_type: String,
    #[serde(default)]
    pub is_indoor: bool,
    pub title: String,
    pub start_time: String,
    pub end_time: String,
    #[serde(default)]
    pub start_zone_offset_sec: i32,
    #[serde(default)]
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
    pub route_status: RouteStatus,
    #[serde(default)]
    pub route_revision: i64,
    #[serde(default = "default_rev")]
    pub source_revision: i64,
    #[serde(default)]
    pub hr_samples: Vec<HrSamplePoint>,
    #[serde(default)]
    pub gps_points: Vec<GpsPoint>,
    #[serde(default)]
    pub pause_intervals: Vec<(i64, i64)>,
    #[serde(default)]
    pub originating_app: Option<String>,
    #[serde(default)]
    pub device_kind: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PushDeletion {
    pub entity_type: String, // "activity_sample" | "workout" | "route"
    pub origin_record_id: String,
    #[serde(default)]
    pub classification: Option<DeletionClass>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PushBatchRequest {
    pub batch_id: String,
    pub pushed_at: String,
    #[serde(default)]
    pub activity_samples: Vec<PushActivitySample>,
    #[serde(default)]
    pub workouts: Vec<PushWorkout>,
    #[serde(default)]
    pub deletions: Vec<PushDeletion>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PushBatchResponse {
    pub batch_id: String,
    pub duplicate_batch: bool,
    pub accepted_samples: usize,
    pub accepted_workouts: usize,
    pub processed_deletions: usize,
    #[serde(default)]
    pub collapsed_mirrors: usize,
    pub active_pairs: usize,
    pub needs_review_count: usize,
    pub has_outbound_changes: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RouteAttachRequest {
    pub route_revision: i64,
    pub gps_points: Vec<GpsPoint>,
    pub elevation_gain_m: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RouteAttachResponse {
    pub workout_id: String,
    pub route_revision: i64,
    pub emitted_route_outbox_seq: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OutboxOperation {
    pub seq: i64,
    pub target_id: String,
    pub op_kind: String, // "upsert" | "retract"
    pub entity_type: String,
    pub canonical_id: String,
    pub desired_revision: i64,
    pub payload: serde_json::Value,
    pub components: Vec<OutboxComponentSpec>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OutboxComponentSpec {
    pub component_kind: String,
    pub sync_identifier: String,
    pub destination_record_type: String,
    pub destination_local_id: Option<String>,
    pub desired_revision: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PullResponse {
    pub next_seq: i64,
    pub has_more: bool,
    pub operations: Vec<OutboxOperation>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ComponentAck {
    pub component_kind: String,
    pub sync_identifier: String,
    pub destination_local_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OutboxAckItem {
    pub outbox_seq: i64,
    pub target_id: String,
    pub applied_revision: i64,
    pub status: String, // "synced" | "retracted" | "failed"
    #[serde(default)]
    pub components: Vec<ComponentAck>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AckRequest {
    pub acks: Vec<OutboxAckItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AckResponse {
    pub applied: usize,
    pub ignored_stale: usize,
}

fn parse_epoch_sec(rfc3339: &str) -> Result<i64> {
    let dt = DateTime::parse_from_rfc3339(rfc3339)
        .with_context(|| format!("parsing RFC3339 timestamp '{rfc3339}'"))?;
    Ok(dt.timestamp())
}

fn fmt_epoch_sec(sec: i64) -> String {
    DateTime::<Utc>::from_timestamp(sec, 0)
        .unwrap_or_else(Utc::now)
        .to_rfc3339_opts(chrono::SecondsFormat::Secs, true)
}

pub struct SyncEngine;

impl SyncEngine {
    /// Ensures at least one baseline policy exists.
    pub fn ensure_default_policy(db: &Database) -> Result<()> {
        let count: i64 = db
            .conn()
            .query_row("SELECT count(*) FROM policy_versions", [], |r| r.get(0))?;
        if count == 0 {
            let now = Utc::now().to_rfc3339();
            let tx = db.conn().unchecked_transaction()?;
            tx.execute(
                "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
                 VALUES ('apple_watch_ultra_3', '2026-01-01T00:00:00Z', ?1, 'Initial primary watch policy')",
                [&now],
            )?;
            crate::dedupe_bridge::sync_in_transaction(&tx)?;
            tx.commit()?;
        }
        Ok(())
    }

    /// Appends a new immutable policy version and triggers full interval reconciliation.
    pub fn append_policy_version(
        db: &mut Database,
        primary_watch_id: &str,
        effective_from: &str,
        note: &str,
    ) -> Result<i64> {
        let _ = parse_epoch_sec(effective_from)?;
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;
        tx.execute(
            "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
             VALUES (?1, ?2, ?3, ?4)",
            params![primary_watch_id, effective_from, now, note],
        )?;
        let version = tx.last_insert_rowid();
        Self::reconcile_all_in_tx(&tx, &now)?;
        crate::dedupe_bridge::sync_in_transaction(&tx)?;
        tx.commit()?;
        Ok(version)
    }

    /// Transactional, idempotent read-only batch push: ingests samples, workouts, and deletions,
    /// collapses previously mirrored records via `mirror_components`, and runs pairing +
    /// boundary-partitioned interval reconciliation in ONE SQLite transaction with ZERO outbound
    /// health writes.
    pub fn push_batch(
        db: &mut Database,
        device_id: &str,
        ecosystem: Ecosystem,
        req: &PushBatchRequest,
    ) -> Result<PushBatchResponse> {
        Self::ensure_default_policy(db)?;
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;

        // 1. Batch idempotency check
        let existing: Option<(i64, i64, i64)> = tx
            .query_row(
                "SELECT accepted_samples, accepted_workouts, processed_deletions
                 FROM sync_batches WHERE batch_id = ?1",
                [&req.batch_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()?;
        if let Some((s, w, d)) = existing {
            let (active_pairs, needs_review, has_outbound) = Self::summary_counts(&tx, ecosystem)?;
            return Ok(PushBatchResponse {
                batch_id: req.batch_id.clone(),
                duplicate_batch: true,
                accepted_samples: s as usize,
                accepted_workouts: w as usize,
                processed_deletions: d as usize,
                collapsed_mirrors: 0,
                active_pairs,
                needs_review_count: needs_review,
                has_outbound_changes: has_outbound,
            });
        }

        let before = tx.total_changes();
        let mut accepted_samples = 0usize;
        let mut accepted_workouts = 0usize;
        let mut processed_deletions = 0usize;
        let mut collapsed_mirrors = 0usize;

        // 2. Process deletions first (classified tombstones prevent resurrection)
        for del in &req.deletions {
            let class = Self::classify_deletion(&tx, ecosystem, del, req)?;
            tx.execute(
                "INSERT INTO tombstones (ecosystem, entity_type, origin_record_id, classification, revision, deleted_at)
                 VALUES (?1, ?2, ?3, ?4, 1, ?5)
                 ON CONFLICT(ecosystem, entity_type, origin_record_id)
                 DO UPDATE SET classification = excluded.classification, revision = tombstones.revision + 1, deleted_at = excluded.deleted_at
                 WHERE classification IS NOT excluded.classification",
                params![
                    ecosystem.as_str(),
                    del.entity_type,
                    del.origin_record_id,
                    class.as_str(),
                    now
                ],
            )?;

            if matches!(class, DeletionClass::SourceDeletion | DeletionClass::UnknownDeletion) {
                match del.entity_type.as_str() {
                    "activity_sample" => {
                        // Match exact origin_record_id AND multi-sample child IDs (`<recordId>:<idx>`, e.g. Android HeartRateRecord),
                        // using exact prefix comparison so `_`/`%` in record IDs cannot act as SQL LIKE wildcards.
                        tx.execute(
                            "UPDATE raw_activity_samples SET is_deleted = 1
                             WHERE ecosystem = ?1 AND is_deleted = 0
                               AND (origin_record_id = ?2 OR substr(origin_record_id, 1, length(?2) + 1) = (?2 || ':'))",
                            params![ecosystem.as_str(), del.origin_record_id],
                        )?;
                    }
                    "workout" => {
                        tx.execute(
                            "UPDATE raw_workouts SET is_deleted = 1, sync_version = sync_version + 1
                             WHERE ecosystem = ?1 AND origin_record_id = ?2 AND is_deleted = 0",
                            params![ecosystem.as_str(), del.origin_record_id],
                        )?;
                    }
                    _ => {}
                }
            }
            processed_deletions += 1;
        }

        // 3. Ingest raw activity samples (respecting tombstones & source_revision, including parent record tombstones for `<recordId>:<idx>`
        //    and deletion-before-ingestion / unknown_deletion tombstones so deleted children can never resurrect — H7).
        for s in &req.activity_samples {
            let parent_origin = s
                .origin_record_id
                .rsplit_once(':')
                .map(|(p, _)| p)
                .unwrap_or(&s.origin_record_id);
            let tombstoned: Option<i64> = tx
                .query_row(
                    "SELECT revision FROM tombstones
                     WHERE ecosystem = ?1 AND entity_type = 'activity_sample'
                       AND origin_record_id IN (?2, ?3)
                       AND classification IN ('source_deletion', 'unknown_deletion')",
                    params![ecosystem.as_str(), s.origin_record_id, parent_origin],
                    |r| r.get(0),
                )
                .optional()?;
            if tombstoned.is_some() {
                continue;
            }
            if lookup_mirrored_canonical_id(&tx, ecosystem, &s.origin_record_id)?.is_some() {
                collapsed_mirrors += 1;
                continue;
            }
            let _ = parse_epoch_sec(&s.start_time)?;
            let _ = parse_epoch_sec(&s.end_time)?;
            let id = format!("as_{}", Uuid::new_v4().simple());
            tx.execute(
                "INSERT INTO raw_activity_samples (
                    id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, start_zone_offset_sec, end_zone_offset_sec, tz_name,
                    int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
                 ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,0,?16)
                 ON CONFLICT(ecosystem, origin_record_id) DO UPDATE SET
                    device_id = excluded.device_id,
                    device_tier = excluded.device_tier,
                    metric_type = excluded.metric_type,
                    start_zone_offset_sec = excluded.start_zone_offset_sec,
                    end_zone_offset_sec = excluded.end_zone_offset_sec,
                    tz_name = excluded.tz_name,
                    recording_method = excluded.recording_method,
                    start_time = excluded.start_time,
                    end_time = excluded.end_time,
                    int_value = excluded.int_value,
                    real_value = excluded.real_value,
                    source_revision = excluded.source_revision,
                    ingested_at = excluded.ingested_at
                 WHERE excluded.source_revision >= raw_activity_samples.source_revision
                   AND raw_activity_samples.is_deleted = 0
                   AND (device_id, device_tier, metric_type, start_time, end_time,
                        start_zone_offset_sec, end_zone_offset_sec, tz_name, int_value,
                        real_value, recording_method, source_revision)
                       IS NOT (?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)",
                params![
                    id,
                    ecosystem.as_str(),
                    s.origin_record_id,
                    s.device_id,
                    s.device_tier.as_str(),
                    s.metric_type.as_str(),
                    s.start_time,
                    s.end_time,
                    s.start_zone_offset_sec,
                    s.end_zone_offset_sec,
                    s.tz_name,
                    s.int_value,
                    s.real_value,
                    s.recording_method,
                    s.source_revision,
                    now
                ],
            )?;
            accepted_samples += 1;
        }

        // 4. Ingest raw workouts + streams (respecting tombstones & source_revision, including deletion-before-ingestion)
        for w in &req.workouts {
            let tombstoned: Option<i64> = tx
                .query_row(
                    "SELECT revision FROM tombstones
                     WHERE ecosystem = ?1 AND entity_type = 'workout'
                       AND origin_record_id = ?2
                       AND classification IN ('source_deletion', 'unknown_deletion')",
                    params![ecosystem.as_str(), w.origin_record_id],
                    |r| r.get(0),
                )
                .optional()?;
            if tombstoned.is_some() {
                continue;
            }
            if lookup_mirrored_canonical_id(&tx, ecosystem, &w.origin_record_id)?.is_some() {
                collapsed_mirrors += 1;
                continue;
            }
            let _ = parse_epoch_sec(&w.start_time)?;
            let _ = parse_epoch_sec(&w.end_time)?;
            let subtype = normalize_activity(ecosystem, &w.raw_activity_type, w.is_indoor);
            let existing_id: Option<(String, i64, i64, i64, Option<String>, bool)> = tx
                .query_row(
                    "SELECT id, source_revision, route_revision, source_route_revision, user_edited_fields_json, is_deleted FROM raw_workouts
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem.as_str(), w.origin_record_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
                )
                .optional()?;

            let workout_id = if let Some((id, cur_rev, cur_route_rev, cur_source_route_rev, user_edited_json, deleted)) = existing_id {
                if deleted || w.source_revision < cur_rev {
                    continue;
                }
                let edited_fields = pulsebridge_core::cardio_backfill::parse_user_edited_fields(
                    user_edited_json.as_deref(),
                );
                let preserve_title = edited_fields.contains("title");
                let preserve_type =
                    edited_fields.contains("type") || edited_fields.contains("activity");
                let preserve_calories = edited_fields.contains("calories")
                    || edited_fields.contains("kilocalories")
                    || edited_fields.contains("manual_calories");
                // Compare incoming external `w.route_revision` against `cur_source_route_rev`
                // (NOT the internally incremented `cur_route_rev`), so:
                // 1. A stale push (`w.route_revision = 1`) NEVER overwrites a newer Stage-2 attached route (`source_route_revision = 2`).
                // 2. Repeated changed inline GPS updates (A -> B -> C -> ...) all reporting `w.route_revision = 1`
                //    strictly increment internal `route_revision` (`1 -> 2 -> 3 -> ...`) without ever being discarded!
                let keep_route = cur_source_route_rev > w.route_revision
                    || (cur_source_route_rev == w.route_revision && cur_route_rev > 0 && w.gps_points.is_empty());
                let incoming_gps_json = serde_json::to_string(&w.gps_points)?;
                let stored_gps_json: Option<String> = tx
                    .query_row(
                        "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
                        [&id],
                        |r| r.get(0),
                    )
                    .optional()?;
                let gps_changed = !keep_route
                    && !w.gps_points.is_empty()
                    && stored_gps_json.as_deref() != Some(incoming_gps_json.as_str());
                // Keep an attached route's status and measurements together.
                let preserve_route = cur_source_route_rev > w.route_revision
                    || (keep_route && stored_gps_json.as_deref().is_some_and(|v| v != "[]"));
                let next_source_route_rev = cur_source_route_rev.max(w.route_revision);
                let next_route_rev = if gps_changed && cur_route_rev > 0 {
                    (cur_route_rev + 1).max(w.route_revision)
                } else {
                    cur_route_rev.max(w.route_revision)
                };
                let stream_changed = Self::upsert_workout_streams(
                    &tx, &id, w, next_route_rev, keep_route, &now,
                )?;
                tx.execute(
                    "UPDATE raw_workouts SET
                        device_id = ?1,
                        raw_activity_type = CASE WHEN ?24 = 1 THEN raw_activity_type ELSE ?2 END,
                        canonical_subtype = CASE WHEN ?24 = 1 THEN canonical_subtype ELSE ?3 END,
                        is_indoor = ?4,
                        title = CASE WHEN ?23 = 1 THEN title ELSE ?5 END,
                        start_time = ?6, end_time = ?7,
                        elapsed_duration_sec = ?8, active_duration_sec = ?9,
                        reported_distance_m = ?10, gps_distance_m = COALESCE(?11, gps_distance_m),
                        active_calories_kcal = CASE WHEN ?25 = 1 THEN active_calories_kcal ELSE ?12 END,
                        total_calories_kcal = CASE WHEN ?25 = 1 THEN total_calories_kcal ELSE ?13 END,
                        avg_hr_bpm = ?14, max_hr_bpm = ?15, elevation_gain_m = COALESCE(?16, elevation_gain_m),
                        route_status = COALESCE(?17, route_status), route_revision = ?18, source_route_revision = ?19,
                        sync_version = sync_version + 1, source_revision = ?20,
                        originating_app = COALESCE(?21, originating_app),
                        device_kind = COALESCE(?22, device_kind),
                        start_zone_offset_sec = ?27, end_zone_offset_sec = ?28,
                        source_metrics_known = 1, source_total_kcal = ?13,
                        source_avg_hr = ?14, source_max_hr = ?15,
                        cardio_backfill_version = 0
                     WHERE id = ?26 AND is_deleted = 0 AND (
                        ?29 OR
                        (device_id, is_indoor, start_time, end_time, elapsed_duration_sec,
                         active_duration_sec, reported_distance_m, gps_distance_m, elevation_gain_m,
                         route_status, route_revision, source_route_revision, source_revision,
                         originating_app, device_kind, start_zone_offset_sec, end_zone_offset_sec)
                        IS NOT (?1, ?4, ?6, ?7, ?8, ?9, ?10, COALESCE(?11, gps_distance_m),
                                COALESCE(?16, elevation_gain_m), COALESCE(?17, route_status), ?18, ?19, ?20,
                                COALESCE(?21, originating_app), COALESCE(?22, device_kind), ?27, ?28)
                        OR (NOT ?23 AND title IS NOT ?5)
                        OR (NOT ?24 AND (raw_activity_type, canonical_subtype) IS NOT (?2, ?3))
                        OR (NOT ?25 AND active_calories_kcal IS NOT ?12)
                        OR CASE WHEN source_metrics_known = 0 THEN
                            (NOT ?25 AND ?13 IS NOT NULL AND total_calories_kcal IS NOT ?13)
                            OR (?14 IS NOT NULL AND avg_hr_bpm IS NOT ?14)
                            OR (?15 IS NOT NULL AND max_hr_bpm IS NOT ?15)
                        ELSE
                            (NOT ?25 AND source_total_kcal IS NOT ?13)
                            OR source_avg_hr IS NOT ?14
                            OR source_max_hr IS NOT ?15
                        END
                     )",
                    params![
                        w.device_id,
                        w.raw_activity_type,
                        subtype.as_str(),
                        i32::from(w.is_indoor),
                        w.title,
                        w.start_time,
                        w.end_time,
                        w.elapsed_duration_sec,
                        w.active_duration_sec,
                        w.reported_distance_m,
                        w.gps_distance_m.filter(|_| !preserve_route),
                        w.active_calories_kcal,
                        w.total_calories_kcal,
                        w.avg_hr_bpm,
                        w.max_hr_bpm,
                        w.elevation_gain_m.filter(|_| !preserve_route),
                        (!preserve_route).then(|| w.route_status.as_str()),
                        next_route_rev,
                        next_source_route_rev,
                        w.source_revision,
                        w.originating_app,
                        w.device_kind,
                        i32::from(preserve_title),
                        i32::from(preserve_type),
                        i32::from(preserve_calories),
                        id,
                        w.start_zone_offset_sec,
                        w.end_zone_offset_sec,
                        stream_changed
                    ],
                )?;
                id
            } else {
                let id = format!("w_{}", Uuid::new_v4().simple());
                let device_kind = w.device_kind.as_deref().unwrap_or("unknown");
                tx.execute(
                    "INSERT INTO raw_workouts (
                        id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                        is_indoor, title, start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                        elapsed_duration_sec, active_duration_sec, reported_distance_m, gps_distance_m,
                        active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m,
                        route_status, route_revision, source_route_revision, sync_version, source_revision, is_deleted, ingested_at,
                        originating_app, device_kind, source_metrics_known, source_total_kcal, source_avg_hr, source_max_hr
                     ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,1,?25,0,?26,?27,?28,1,?17,?18,?19)",
                    params![
                        id,
                        ecosystem.as_str(),
                        w.origin_record_id,
                        w.device_id,
                        w.raw_activity_type,
                        subtype.as_str(),
                        i32::from(w.is_indoor),
                        w.title,
                        w.start_time,
                        w.end_time,
                        w.start_zone_offset_sec,
                        w.end_zone_offset_sec,
                        w.elapsed_duration_sec,
                        w.active_duration_sec,
                        w.reported_distance_m,
                        w.gps_distance_m,
                        w.active_calories_kcal,
                        w.total_calories_kcal,
                        w.avg_hr_bpm,
                        w.max_hr_bpm,
                        w.elevation_gain_m,
                        w.route_status.as_str(),
                        w.route_revision,
                        w.route_revision,
                        w.source_revision,
                        now,
                        w.originating_app,
                        device_kind
                    ],
                )?;
                Self::upsert_workout_streams(&tx, &id, w, w.route_revision, false, &now)?;
                id
            };
            let _ = workout_id;
            accepted_workouts += 1;
        }

        // A fresh transport ID alone must not create a receipt, acknowledge a
        // device, rerun backfill, rebuild intervals or publish a revision.
        if tx.total_changes() != before {
            let _ = pulsebridge_core::cardio_backfill::run_cardio_workout_backfill_on_conn(&tx)?;
            Self::reconcile_all_in_tx(&tx, &now)?;

            // 6. Record batch receipt and device last_ack_at
            tx.execute(
                "INSERT INTO sync_batches (batch_id, device_id, ecosystem, accepted_samples, accepted_workouts, processed_deletions, received_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![
                    req.batch_id,
                    device_id,
                    ecosystem.as_str(),
                    accepted_samples as i64,
                    accepted_workouts as i64,
                    processed_deletions as i64,
                    now
                ],
            )?;
            tx.execute(
                "UPDATE devices SET last_ack_at = ?1 WHERE id = ?2",
                params![now, device_id],
            )?;
            crate::dedupe_bridge::sync_in_transaction(&tx)?;
        }

        let (active_pairs, needs_review_count, has_outbound_changes) =
            Self::summary_counts(&tx, ecosystem)?;
        tx.commit()?;

        Ok(PushBatchResponse {
            batch_id: req.batch_id.clone(),
            duplicate_batch: false,
            accepted_samples,
            accepted_workouts,
            processed_deletions,
            collapsed_mirrors,
            active_pairs,
            needs_review_count,
            has_outbound_changes,
        })
    }

    /// Stage-2 foreground GPS route attachment:
    /// Rejects deleted workouts & stale route revisions; stores GPS points in `workout_streams`
    /// without emitting outbound health writes (`emitted_route_outbox_seq: None`).
    pub fn attach_route(
        db: &mut Database,
        ecosystem: Ecosystem,
        origin_record_id: &str,
        req: &RouteAttachRequest,
    ) -> Result<RouteAttachResponse> {
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;

        let tombstoned: Option<i64> = tx
            .query_row(
                "SELECT revision FROM tombstones
                 WHERE ecosystem = ?1 AND entity_type = 'workout'
                   AND origin_record_id = ?2
                   AND classification IN ('source_deletion', 'unknown_deletion')",
                params![ecosystem.as_str(), origin_record_id],
                |r| r.get(0),
            )
            .optional()?;
        if tombstoned.is_some() {
            bail!("workout_deleted: cannot attach route to deleted workout");
        }

        let row: Option<(String, i64, i64, i64)> = tx
            .query_row(
                "SELECT id, route_revision, source_route_revision, is_deleted FROM raw_workouts
                 WHERE ecosystem = ?1 AND origin_record_id = ?2",
                params![ecosystem.as_str(), origin_record_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;
        let Some((workout_id, cur_route_rev, cur_source_route_rev, is_deleted)) = row else {
            bail!("workout_not_found: {origin_record_id}");
        };
        if is_deleted != 0 {
            bail!("workout_deleted: cannot attach route to deleted workout");
        }
        let gps_json = serde_json::to_string(&req.gps_points)?;
        if req.route_revision < cur_source_route_rev {
            bail!(
                "stale_route: incoming revision {} < current {}",
                req.route_revision,
                cur_source_route_rev
            );
        }
        if req.route_revision == cur_source_route_rev {
            // Exact idempotent retry of an already-attached route revision succeeds cleanly.
            let existing_gps: Option<String> = tx
                .query_row(
                    "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
                    [&workout_id],
                    |r| r.get(0),
                )
                .optional()?;
            if cur_source_route_rev > 0 && existing_gps.as_deref() == Some(gps_json.as_str()) {
                return Ok(RouteAttachResponse {
                    workout_id,
                    route_revision: cur_route_rev,
                    emitted_route_outbox_seq: None,
                });
            }
            bail!(
                "stale_route: incoming revision {} <= current {}",
                req.route_revision,
                cur_source_route_rev
            );
        }

        let next_route_rev = (cur_route_rev + 1).max(req.route_revision);
        let sha = sha256_hex(gps_json.as_bytes());
        tx.execute(
            "UPDATE raw_workouts SET route_status = 'complete', route_revision = ?1, source_route_revision = ?2,
                elevation_gain_m = COALESCE(?3, elevation_gain_m)
             WHERE id = ?4",
            params![next_route_rev, req.route_revision, req.elevation_gain_m, workout_id],
        )?;
        tx.execute(
            "UPDATE workout_streams SET gps_points_json = ?1, route_revision = ?2, stream_sha256 = ?3, updated_at = ?4
             WHERE workout_id = ?5",
            params![gps_json, next_route_rev, sha, now, workout_id],
        )?;

        // Invalidate any cached comparison reports for this workout.
        tx.execute(
            "DELETE FROM comparison_reports WHERE pair_id IN (
                SELECT id FROM workout_pairs WHERE ios_workout_id = ?1 OR android_workout_id = ?1
             )",
            [&workout_id],
        )?;

        Self::reconcile_all_in_tx(&tx, &now)?;

        crate::dedupe_bridge::sync_in_transaction(&tx)?;
        tx.commit()?;
        Ok(RouteAttachResponse {
            workout_id,
            route_revision: req.route_revision,
            emitted_route_outbox_seq: None,
        })
    }

    /// Read-only cutover outbox pull: outbound health writes are permanently disabled, so this
    /// always returns an empty operation batch regardless of any legacy rows in `sync_outbox`.
    pub fn pull_outbox(
        _db: &Database,
        _target_ecosystem: Ecosystem,
        after_seq: i64,
        _max_items: usize,
        _max_bytes: usize,
    ) -> Result<PullResponse> {
        Ok(PullResponse {
            next_seq: after_seq,
            has_more: false,
            operations: Vec::new(),
        })
    }

    /// Read-only cutover ACK processor: ignores all stale/legacy ACKs without mutating
    /// `sync_targets`, `mirror_components`, or `sync_outbox`.
    pub fn ack_outbox(
        _db: &mut Database,
        _device_id: &str,
        _ecosystem: Ecosystem,
        req: &AckRequest,
    ) -> Result<AckResponse> {
        Ok(AckResponse {
            applied: 0,
            ignored_stale: req.acks.len(),
        })
    }

    /// Manual unpair: removes active pair, records permanent `manual_unpair_rules` tombstone,
    /// and reconciles so both workouts queue cleanly for cross-sync.
    pub fn unpair_workout(db: &mut Database, pair_id: &str, reason: &str) -> Result<()> {
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;
        let pair: Option<(String, String)> = tx
            .query_row(
                "SELECT ios_workout_id, android_workout_id FROM workout_pairs WHERE id = ?1",
                [pair_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((ios_id, and_id)) = pair else {
            bail!("pair not found: {pair_id}");
        };
        tx.execute("DELETE FROM workout_pairs WHERE id = ?1", [pair_id])?;
        tx.execute(
            "INSERT OR REPLACE INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![ios_id, and_id, reason, now],
        )?;
        Self::reconcile_all_in_tx(&tx, &now)?;
        crate::dedupe_bridge::sync_in_transaction(&tx)?;
        tx.commit()?;
        Ok(())
    }

    /// Manual pair / restore pair: clears any unpair rule, inserts `manual_paired`,
    /// and retracts any previously dispatched mirror workouts via `sync_outbox`.
    pub fn manual_pair(
        db: &mut Database,
        ios_workout_id: &str,
        android_workout_id: &str,
    ) -> Result<String> {
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;
        tx.execute(
            "DELETE FROM manual_unpair_rules WHERE ios_workout_id = ?1 AND android_workout_id = ?2",
            params![ios_workout_id, android_workout_id],
        )?;
        tx.execute(
            "DELETE FROM workout_pairs WHERE ios_workout_id = ?1 OR android_workout_id = ?2",
            params![ios_workout_id, android_workout_id],
        )?;
        let pair_id = format!("pair_{}", Uuid::new_v4().simple());
        tx.execute(
            "INSERT INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, reason, created_at, updated_at)
             VALUES (?1, ?2, ?3, 'manual_paired', 1.0, 1.0, 'Paired by user', ?4, ?4)",
            params![pair_id, ios_workout_id, android_workout_id, now],
        )?;
        Self::reconcile_all_in_tx(&tx, &now)?;
        crate::dedupe_bridge::sync_in_transaction(&tx)?;
        tx.commit()?;
        Ok(pair_id)
    }

    /// Resolves a `needs_review` triage candidate: `keep_separate` adds an unpair rule and queues export;
    /// `pair` promotes it to `manual_paired`; `undo` restores `needs_review`.
    pub fn resolve_triage(
        db: &mut Database,
        ios_workout_id: &str,
        android_workout_id: &str,
        decision: &str,
    ) -> Result<()> {
        match decision {
            "keep_separate" => {
                let now = Utc::now().to_rfc3339();
                let tx = db.conn_mut().transaction()?;
                tx.execute(
                    "DELETE FROM workout_pairs WHERE ios_workout_id = ?1 AND android_workout_id = ?2",
                    params![ios_workout_id, android_workout_id],
                )?;
                tx.execute(
                    "INSERT OR REPLACE INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
                     VALUES (?1, ?2, 'User chose keep_separate in Triage Inbox', ?3)",
                    params![ios_workout_id, android_workout_id, now],
                )?;
                Self::reconcile_all_in_tx(&tx, &now)?;
                crate::dedupe_bridge::sync_in_transaction(&tx)?;
                tx.commit()?;
                Ok(())
            }
            "pair" => {
                Self::manual_pair(db, ios_workout_id, android_workout_id)?;
                Ok(())
            }
            "undo" => {
                let now = Utc::now().to_rfc3339();
                let tx = db.conn_mut().transaction()?;
                tx.execute(
                    "DELETE FROM manual_unpair_rules WHERE ios_workout_id = ?1 AND android_workout_id = ?2",
                    params![ios_workout_id, android_workout_id],
                )?;
                tx.execute(
                    "DELETE FROM workout_pairs WHERE ios_workout_id = ?1 AND android_workout_id = ?2",
                    params![ios_workout_id, android_workout_id],
                )?;
                Self::reconcile_all_in_tx(&tx, &now)?;
                crate::dedupe_bridge::sync_in_transaction(&tx)?;
                tx.commit()?;
                Ok(())
            }
            other => bail!("unsupported triage decision: {other}"),
        }
    }

    fn classify_deletion(
        tx: &Transaction<'_>,
        ecosystem: Ecosystem,
        del: &PushDeletion,
        req: &PushBatchRequest,
    ) -> Result<DeletionClass> {
        if let Some(explicit) = del.classification {
            return Ok(explicit);
        }
        // Check if this record ID matches a preserved PulseBridge mirror component on this ecosystem
        // (including `<recordId>:<idx>` multi-sample HR children). Under read-only cutover, PulseBridge
        // never retracts mirrors, so deleting any preserved live mirror (`is_deleted == 0`) is always
        // classified as `UserDeletedMirror` and NEVER deletes the origin record!
        let parent_origin = del
            .origin_record_id
            .rsplit_once(':')
            .map(|(p, _)| p)
            .unwrap_or(&del.origin_record_id);
        let mirror_row: Option<i64> = tx
            .query_row(
                "SELECT c.is_deleted
                 FROM mirror_components c
                 JOIN sync_targets t ON t.id = c.target_id
                 WHERE t.target_ecosystem = ?1
                   AND c.destination_local_id IS NOT NULL
                   AND c.destination_local_id IN (?2, ?3)
                 ORDER BY c.is_deleted ASC, c.applied_revision DESC
                 LIMIT 1",
                params![ecosystem.as_str(), del.origin_record_id, parent_origin],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(is_del) = mirror_row {
            return Ok(if is_del != 0 {
                DeletionClass::ExpectedMirrorRetraction
            } else {
                DeletionClass::UserDeletedMirror
            });
        }

        // Check if this matches a known native origin record in DB OR in the same incoming batch (H7).
        let child_prefix = format!("{}:", del.origin_record_id);
        let is_origin: bool = match del.entity_type.as_str() {
            "workout" => {
                req.workouts.iter().any(|w| w.origin_record_id == del.origin_record_id)
                    || tx.query_row(
                        "SELECT EXISTS(SELECT 1 FROM raw_workouts WHERE ecosystem = ?1 AND origin_record_id = ?2)",
                        params![ecosystem.as_str(), del.origin_record_id],
                        |r| r.get(0),
                    )?
            }
            "activity_sample" => {
                req.activity_samples.iter().any(|s| {
                    s.origin_record_id == del.origin_record_id
                        || s.origin_record_id.starts_with(&child_prefix)
                }) || tx.query_row(
                    "SELECT EXISTS(
                        SELECT 1 FROM raw_activity_samples
                        WHERE ecosystem = ?1
                          AND (origin_record_id = ?2 OR substr(origin_record_id, 1, length(?2) + 1) = (?2 || ':'))
                    )",
                    params![ecosystem.as_str(), del.origin_record_id],
                    |r| r.get(0),
                )?
            }
            _ => false,
        };
        Ok(if is_origin {
            DeletionClass::SourceDeletion
        } else {
            DeletionClass::UnknownDeletion
        })
    }

    fn upsert_workout_streams(
        tx: &Transaction<'_>,
        workout_id: &str,
        w: &PushWorkout,
        route_rev: i64,
        preserve_existing_gps: bool,
        now: &str,
    ) -> Result<bool> {
        let hr_json = if w.hr_samples.is_empty() {
            tx.query_row(
                "SELECT hr_samples_json FROM workout_streams WHERE workout_id = ?1",
                [workout_id], |r| r.get::<_, String>(0),
            ).optional()?.unwrap_or_else(|| "[]".to_string())
        } else {
            serde_json::to_string(&w.hr_samples)?
        };
        let gps_json = if preserve_existing_gps {
            tx.query_row(
                "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
                [workout_id],
                |r| r.get::<_, String>(0),
            )
            .optional()?
            .unwrap_or_else(|| "[]".to_string())
        } else {
            serde_json::to_string(&w.gps_points)?
        };
        let pauses_json = serde_json::to_string(&w.pause_intervals)?;
        let sha = sha256_hex(format!("{hr_json}|{gps_json}|{pauses_json}").as_bytes());
        let changed = tx.execute(
            "INSERT INTO workout_streams (workout_id, hr_samples_json, gps_points_json, pause_intervals_json, route_revision, stream_sha256, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(workout_id) DO UPDATE SET
                hr_samples_json = excluded.hr_samples_json,
                gps_points_json = excluded.gps_points_json,
                pause_intervals_json = excluded.pause_intervals_json,
                route_revision = excluded.route_revision,
                stream_sha256 = excluded.stream_sha256,
                updated_at = excluded.updated_at
             WHERE (hr_samples_json, gps_points_json, pause_intervals_json, route_revision)
                IS NOT (?2, ?3, ?4, ?5)",
            params![workout_id, hr_json, gps_json, pauses_json, route_rev, sha, now],
        )?;
        Ok(changed != 0)
    }

    /// Re-runs pairing and boundary-partitioned interval reconciliation in read-only mode.
    /// Computes `workout_pairs` and `canonical_intervals` while NEVER mutating `sync_targets`,
    /// `mirror_components`, or `sync_outbox`.
    fn reconcile_all_in_tx(tx: &Transaction<'_>, now: &str) -> Result<()> {
        // 1. Load live workouts
        struct LiveWorkout {
            id: String,
            ecosystem: Ecosystem,
            subtype: CanonicalSubtype,
            start_sec: i64,
            end_sec: i64,
            active_duration_sec: i64,
        }

        let mut live_workouts = Vec::new();
        {
            let mut stmt = tx.prepare(
                "SELECT id, ecosystem, canonical_subtype, start_time, end_time, active_duration_sec
                 FROM raw_workouts WHERE is_deleted = 0 ORDER BY start_time ASC",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, String>(4)?,
                    r.get::<_, i64>(5)?,
                ))
            })?;
            for row in rows {
                let (id, eco_s, sub_s, start_time, end_time, active_dur) = row?;
                let ecosystem = Ecosystem::parse(&eco_s).unwrap_or(Ecosystem::Ios);
                live_workouts.push(LiveWorkout {
                    id,
                    ecosystem,
                    subtype: CanonicalSubtype::parse(&sub_s),
                    start_sec: parse_epoch_sec(&start_time)?,
                    end_sec: parse_epoch_sec(&end_time)?,
                    active_duration_sec: active_dur,
                });
            }
        }

        // Remove any stale pairs referencing deleted workouts
        tx.execute(
            "DELETE FROM workout_pairs
             WHERE ios_workout_id IN (SELECT id FROM raw_workouts WHERE is_deleted = 1)
                OR android_workout_id IN (SELECT id FROM raw_workouts WHERE is_deleted = 1)",
            [],
        )?;

        // Load manual_paired locks and manual_unpair_rules
        let mut manual_paired_ids = HashSet::new();
        {
            let mut stmt = tx.prepare(
                "SELECT ios_workout_id, android_workout_id FROM workout_pairs WHERE match_status = 'manual_paired'",
            )?;
            let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
            for r in rows {
                let (a, b) = r?;
                manual_paired_ids.insert(a);
                manual_paired_ids.insert(b);
            }
        }
        let mut manual_unpairs = HashSet::new();
        {
            let mut stmt = tx.prepare("SELECT ios_workout_id, android_workout_id FROM manual_unpair_rules")?;
            let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
            for r in rows {
                manual_unpairs.insert(r?);
            }
        }

        // Recompute non-manual pairings deterministically
        tx.execute(
            "DELETE FROM workout_pairs WHERE match_status IN ('auto_matched', 'needs_review')",
            [],
        )?;

        let ios_cands: Vec<WorkoutCandidate> = live_workouts
            .iter()
            .filter(|w| w.ecosystem == Ecosystem::Ios && !manual_paired_ids.contains(&w.id))
            .map(|w| WorkoutCandidate {
                id: w.id.clone(),
                ecosystem: w.ecosystem,
                subtype: w.subtype,
                start_sec: w.start_sec,
                end_sec: w.end_sec,
                active_duration_sec: w.active_duration_sec,
            })
            .collect();
        let and_cands: Vec<WorkoutCandidate> = live_workouts
            .iter()
            .filter(|w| w.ecosystem == Ecosystem::Android && !manual_paired_ids.contains(&w.id))
            .map(|w| WorkoutCandidate {
                id: w.id.clone(),
                ecosystem: w.ecosystem,
                subtype: w.subtype,
                start_sec: w.start_sec,
                end_sec: w.end_sec,
                active_duration_sec: w.active_duration_sec,
            })
            .collect();

        let decisions = evaluate_workout_pairing(&ios_cands, &and_cands, &manual_unpairs);
        for d in &decisions {
            let pid = format!("pair_{}", Uuid::new_v4().simple());
            tx.execute(
                "INSERT OR REPLACE INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, reason, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?8)",
                params![
                    pid,
                    d.ios_workout_id,
                    d.android_workout_id,
                    d.status.as_str(),
                    d.overlap_ios_ratio,
                    d.overlap_android_ratio,
                    d.reason,
                    now
                ],
            )?;
        }

        // 2. Reconcile passive intervals per metric with versioned policies & workout coverage exclusion.
        // Outbound health writes are permanently disabled: no `sync_targets`, `mirror_components`,
        // or `sync_outbox` rows are created, updated, or retracted.
        let policies = Self::load_policies_in_tx(tx)?;
        let workout_windows: Vec<WorkoutCoverageWindow> = live_workouts
            .iter()
            .map(|w| WorkoutCoverageWindow {
                workout_id: w.id.clone(),
                ecosystem: w.ecosystem,
                start_sec: w.start_sec,
                end_sec: w.end_sec,
                suppresses_passive_export_to_opposite: true,
            })
            .collect();

        let observations = Self::load_passive_observations_in_tx(tx)?;
        // Interval IDs encode metric and boundaries. Keep stable rows and
        // remove only boundaries that disappeared after a move or deletion.
        let mut stale = tx.prepare("SELECT id FROM canonical_intervals")?
            .query_map([], |row| row.get::<_, String>(0))?
            .collect::<rusqlite::Result<HashSet<_>>>()?;

        for metric in [
            MetricType::Steps,
            MetricType::ActiveCaloriesKcal,
            MetricType::DistanceWalkRunM,
            MetricType::DistanceCyclingM,
            MetricType::DistanceSwimmingM,
            MetricType::HeartRateBpm,
        ] {
            let intervals =
                reconcile_passive_intervals(metric, &observations, &policies, &workout_windows);
            for iv in intervals {
                let start_iso = fmt_epoch_sec(iv.start_sec);
                let end_iso = fmt_epoch_sec(iv.end_sec);
                let cid = format!("iv:{}:{}:{}", metric.as_str(), iv.start_sec, iv.end_sec);
                stale.remove(&cid);
                tx.prepare_cached(
                    "INSERT INTO canonical_intervals (
                        id, metric_type, start_time, end_time, policy_version,
                        winning_ecosystem, winning_device_id, int_value, real_value,
                        is_estimated, coverage_ios, coverage_android, export_ios, export_android, updated_at
                     ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)
                     ON CONFLICT(id) DO UPDATE SET
                        policy_version = ?5, winning_ecosystem = ?6, winning_device_id = ?7,
                        int_value = ?8, real_value = ?9, is_estimated = ?10,
                        coverage_ios = ?11, coverage_android = ?12, export_ios = ?13,
                        export_android = ?14, updated_at = ?15
                     WHERE (policy_version, winning_ecosystem, winning_device_id, int_value,
                            real_value, is_estimated, coverage_ios, coverage_android, export_ios, export_android)
                        IS NOT (?5,?6,?7,?8,?9,?10,?11,?12,?13,?14)",
                )?.execute(params![
                        cid,
                        metric.as_str(),
                        start_iso,
                        end_iso,
                        iv.policy_version,
                        iv.winning_ecosystem.as_str(),
                        iv.winning_device_id,
                        iv.int_value,
                        iv.real_value,
                        i32::from(iv.is_estimated),
                        i32::from(iv.coverage_ios),
                        i32::from(iv.coverage_android),
                        iv.export_ios.as_str(),
                        iv.export_android.as_str(),
                        now
                    ],
                )?;
            }
        }

        for id in stale {
            tx.prepare_cached("DELETE FROM canonical_intervals WHERE id=?1")?.execute([id])?;
        }
        Ok(())
    }

    fn load_policies_in_tx(tx: &Transaction<'_>) -> Result<Vec<PolicyWindow>> {
        let mut stmt = tx.prepare(
            "SELECT version, primary_watch_id, effective_from FROM policy_versions ORDER BY version ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (version, primary_watch_id, eff) = row?;
            out.push(PolicyWindow {
                version,
                primary_watch_id,
                effective_from_sec: parse_epoch_sec(&eff)?,
            });
        }
        Ok(out)
    }

    fn load_passive_observations_in_tx(tx: &Transaction<'_>) -> Result<Vec<PassiveObservation>> {
        let mut stmt = tx.prepare(
            "SELECT origin_record_id, ecosystem, device_id, device_tier, metric_type,
                    start_time, end_time, int_value, real_value
             FROM raw_activity_samples WHERE is_deleted = 0",
        )?;
        let rows = stmt.query_map([], |r| {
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
        let mut out = Vec::new();
        for row in rows {
            let (oid, eco_s, dev_id, tier_s, m_s, st, et, iv, rv) = row?;
            let Some(ecosystem) = Ecosystem::parse(&eco_s) else {
                continue;
            };
            let Some(metric_type) = MetricType::parse(&m_s) else {
                continue;
            };
            out.push(PassiveObservation {
                origin_id: oid,
                ecosystem,
                device_id: dev_id,
                device_tier: DeviceTier::parse(&tier_s),
                metric_type,
                start_sec: parse_epoch_sec(&st)?,
                end_sec: parse_epoch_sec(&et)?,
                int_value: iv,
                real_value: rv,
            });
        }
        Ok(out)
    }

    fn summary_counts(tx: &Transaction<'_>, _ecosystem: Ecosystem) -> Result<(usize, usize, bool)> {
        let active_pairs: i64 = tx.query_row(
            "SELECT count(*) FROM workout_pairs WHERE match_status IN ('auto_matched', 'manual_paired')",
            [],
            |r| r.get(0),
        )?;
        let needs_review: i64 = tx.query_row(
            "SELECT count(*) FROM workout_pairs WHERE match_status = 'needs_review'",
            [],
            |r| r.get(0),
        )?;
        Ok((active_pairs as usize, needs_review as usize, false))
    }
}

pub type TargetSnapshotMap = HashMap<String, (String, String, i64, i64, String)>;

/// Snapshot helper used by DST and integration tests to verify convergence invariants.
pub fn snapshot_sync_targets(db: &Database) -> Result<TargetSnapshotMap> {
    let mut stmt = db.conn().prepare(
        "SELECT id, target_ecosystem, desired_state, desired_revision, applied_revision, state FROM sync_targets",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok((
            r.get::<_, String>(0)?,
            (
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, i64>(3)?,
                r.get::<_, i64>(4)?,
                r.get::<_, String>(5)?,
            ),
        ))
    })?;
    let mut out = HashMap::new();
    for r in rows {
        let (k, v) = r?;
        out.insert(k, v);
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use pulsebridge_core::db::MasterKey;

    #[test]
    fn pairing_computes_while_outbox_remains_strictly_empty() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([1u8; 32])).unwrap();

        let p1 = PushBatchRequest {
            batch_id: "b-ios-1".to_string(),
            pushed_at: "2026-12-30T08:05:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![PushWorkout {
                origin_record_id: "hk-run-1".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                raw_activity_type: "running".to_string(),
                is_indoor: false,
                title: "Morning Run".to_string(),
                start_time: "2026-12-30T07:12:00Z".to_string(),
                end_time: "2026-12-30T07:54:15Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2535,
                active_duration_sec: 2535,
                reported_distance_m: Some(8050.0),
                gps_distance_m: Some(8010.0),
                active_calories_kcal: Some(584.0),
                total_calories_kcal: None,
                avg_hr_bpm: Some(152.0),
                max_hr_bpm: Some(186.0),
                elevation_gain_m: Some(42.0),
                route_status: RouteStatus::Complete,
                route_revision: 1,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: None,
            }],
            deletions: vec![],
        };
        let r1 = SyncEngine::push_batch(&mut db, "iphone_duo", Ecosystem::Ios, &p1).unwrap();
        assert!(!r1.has_outbound_changes);

        let pull1 = SyncEngine::pull_outbox(&db, Ecosystem::Android, 0, 50, 1_000_000).unwrap();
        assert!(pull1.operations.is_empty());
        assert!(!pull1.has_more);

        let p2 = PushBatchRequest {
            batch_id: "b-and-1".to_string(),
            pushed_at: "2026-12-30T08:20:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![PushWorkout {
                origin_record_id: "hc-run-1".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                is_indoor: false,
                title: "Morning Run".to_string(),
                start_time: "2026-12-30T07:12:08Z".to_string(),
                end_time: "2026-12-30T07:54:20Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2532,
                active_duration_sec: 2532,
                reported_distance_m: Some(8190.0),
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(642.0),
                avg_hr_bpm: Some(150.0),
                max_hr_bpm: Some(181.0),
                elevation_gain_m: None,
                route_status: RouteStatus::PendingForegroundConsent,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: None,
            }],
            deletions: vec![],
        };
        let r2 = SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &p2).unwrap();
        assert_eq!(r2.active_pairs, 1);
        assert!(!r2.has_outbound_changes);

        let pull2 = SyncEngine::pull_outbox(&db, Ecosystem::Android, 0, 50, 1_000_000).unwrap();
        assert!(pull2.operations.is_empty());
        assert!(!pull2.has_more);
    }

    #[test]
    fn route_attach_after_deletion_is_rejected_and_never_resurrects() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([2u8; 32])).unwrap();
        let p1 = PushBatchRequest {
            batch_id: "b-and-walk".to_string(),
            pushed_at: "2026-12-30T12:50:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![PushWorkout {
                origin_record_id: "hc-walk-1".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                is_indoor: false,
                title: "Lunch Walk".to_string(),
                start_time: "2026-12-30T12:20:00Z".to_string(),
                end_time: "2026-12-30T12:48:00Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 1680,
                active_duration_sec: 1680,
                reported_distance_m: Some(2140.0),
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(155.0),
                avg_hr_bpm: Some(106.0),
                max_hr_bpm: Some(118.0),
                elevation_gain_m: None,
                route_status: RouteStatus::PendingForegroundConsent,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: None,
            }],
            deletions: vec![],
        };
        SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &p1).unwrap();

        let del = PushBatchRequest {
            batch_id: "b-and-del".to_string(),
            pushed_at: "2026-12-30T12:55:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![],
            deletions: vec![PushDeletion {
                entity_type: "workout".to_string(),
                origin_record_id: "hc-walk-1".to_string(),
                classification: None,
            }],
        };
        SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &del).unwrap();

        let err = SyncEngine::attach_route(
            &mut db,
            Ecosystem::Android,
            "hc-walk-1",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: vec![GpsPoint {
                    offset_sec: 0.0,
                    lat: 41.88,
                    lon: -87.63,
                    alt_m: Some(180.0),
                    horiz_acc_m: Some(4.0),
                    speed_mps: Some(1.4),
                }],
                elevation_gain_m: Some(12.0),
            },
        );
        assert!(err.is_err());
    }

    #[test]
    fn ack_outbox_ignores_stale_acks_without_mutating_state() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([3u8; 32])).unwrap();
        let resp = SyncEngine::ack_outbox(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &AckRequest {
                acks: vec![
                    OutboxAckItem {
                        outbox_seq: 1,
                        target_id: "tgt_legacy_1".to_string(),
                        applied_revision: 1,
                        status: "synced".to_string(),
                        components: vec![],
                    },
                    OutboxAckItem {
                        outbox_seq: 2,
                        target_id: "tgt_legacy_2".to_string(),
                        applied_revision: 2,
                        status: "retracted".to_string(),
                        components: vec![],
                    },
                ],
            },
        )
        .unwrap();
        assert_eq!(resp.applied, 0);
        assert_eq!(resp.ignored_stale, 2);
    }

    #[test]
    fn route_attach_is_idempotent_stores_gps_and_emits_no_outbox() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([4u8; 32])).unwrap();
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-route-idem".to_string(),
                pushed_at: "2026-12-30T15:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-rev-w".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "Rev Test Run".to_string(),
                    start_time: "2026-12-30T14:00:00Z".to_string(),
                    end_time: "2026-12-30T14:20:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 1200,
                    active_duration_sec: 1200,
                    reported_distance_m: Some(3200.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::PendingForegroundConsent,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                    originating_app: None,
                    device_kind: None,
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        let gps1 = vec![GpsPoint {
            offset_sec: 0.0,
            lat: 37.7749,
            lon: -122.4194,
            alt_m: Some(12.0),
            horiz_acc_m: Some(5.0),
            speed_mps: Some(3.0),
        }];
        let first = SyncEngine::attach_route(
            &mut db,
            Ecosystem::Android,
            "hc-rev-w",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: gps1.clone(),
                elevation_gain_m: Some(10.0),
            },
        )
        .unwrap();
        assert_eq!(first.route_revision, 1);
        assert_eq!(first.emitted_route_outbox_seq, None);

        let retry = SyncEngine::attach_route(
            &mut db,
            Ecosystem::Android,
            "hc-rev-w",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: gps1,
                elevation_gain_m: Some(10.0),
            },
        )
        .unwrap();
        assert_eq!(retry.route_revision, 1);
        assert_eq!(retry.workout_id, first.workout_id);
        assert_eq!(retry.emitted_route_outbox_seq, None);

        let conflicting = SyncEngine::attach_route(
            &mut db,
            Ecosystem::Android,
            "hc-rev-w",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: vec![GpsPoint {
                    offset_sec: 5.0,
                    lat: 37.7750,
                    lon: -122.4195,
                    alt_m: Some(14.0),
                    horiz_acc_m: Some(5.0),
                    speed_mps: Some(3.1),
                }],
                elevation_gain_m: None,
            },
        );
        assert!(conflicting.is_err());
    }

    #[test]
    fn hr_prefix_deletion_and_deletion_before_ingestion_prevent_resurrection() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([5u8; 32])).unwrap();
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-hr-init".to_string(),
                pushed_at: "2026-12-30T14:00:00Z".to_string(),
                activity_samples: vec![
                    PushActivitySample {
                        origin_record_id: "hr-1:0".to_string(),
                        device_id: "fitbit_air".to_string(),
                        device_tier: DeviceTier::Watch,
                        metric_type: MetricType::HeartRateBpm,
                        start_time: "2026-12-30T14:00:00Z".to_string(),
                        end_time: "2026-12-30T14:00:00Z".to_string(),
                        start_zone_offset_sec: -21600,
                        end_zone_offset_sec: -21600,
                        tz_name: None,
                        int_value: None,
                        real_value: Some(128.0),
                        recording_method: "automatically_recorded".to_string(),
                        source_revision: 1,
                    },
                    PushActivitySample {
                        origin_record_id: "hr-1:1".to_string(),
                        device_id: "fitbit_air".to_string(),
                        device_tier: DeviceTier::Watch,
                        metric_type: MetricType::HeartRateBpm,
                        start_time: "2026-12-30T14:00:05Z".to_string(),
                        end_time: "2026-12-30T14:00:05Z".to_string(),
                        start_zone_offset_sec: -21600,
                        end_zone_offset_sec: -21600,
                        tz_name: None,
                        int_value: None,
                        real_value: Some(132.0),
                        recording_method: "automatically_recorded".to_string(),
                        source_revision: 1,
                    },
                ],
                workouts: vec![],
                deletions: vec![],
            },
        )
        .unwrap();

        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-hr-del".to_string(),
                pushed_at: "2026-12-30T14:30:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![],
                deletions: vec![
                    PushDeletion {
                        entity_type: "activity_sample".to_string(),
                        origin_record_id: "hr-1".to_string(),
                        classification: None,
                    },
                    PushDeletion {
                        entity_type: "activity_sample".to_string(),
                        origin_record_id: "hr-early".to_string(),
                        classification: None,
                    },
                ],
            },
        )
        .unwrap();

        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-hr-early-late-children".to_string(),
                pushed_at: "2026-12-30T14:45:00Z".to_string(),
                activity_samples: vec![PushActivitySample {
                    origin_record_id: "hr-early:0".to_string(),
                    device_id: "fitbit_air".to_string(),
                    device_tier: DeviceTier::Watch,
                    metric_type: MetricType::HeartRateBpm,
                    start_time: "2026-12-30T14:36:00Z".to_string(),
                    end_time: "2026-12-30T14:36:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    tz_name: None,
                    int_value: None,
                    real_value: Some(122.0),
                    recording_method: "automatically_recorded".to_string(),
                    source_revision: 1,
                }],
                workouts: vec![],
                deletions: vec![],
            },
        )
        .unwrap();

        let live: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM raw_activity_samples
                 WHERE is_deleted = 0
                   AND (origin_record_id LIKE 'hr-1:%' OR origin_record_id LIKE 'hr-early:%')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(live, 0);
    }
}

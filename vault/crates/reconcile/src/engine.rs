use crate::intervals::{
    reconcile_passive_intervals, PassiveObservation, PolicyWindow, WorkoutCoverageWindow,
};
use crate::mapping::{export_for_health_connect, export_for_healthkit, normalize_activity};
use crate::pairing::{evaluate_workout_pairing, WorkoutCandidate};
use anyhow::{bail, Context, Result};
use chrono::{DateTime, Utc};
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::sha256_hex;
use pulsebridge_core::types::{
    CanonicalSubtype, ComponentKind, DeletionClass, DeviceTier, Ecosystem, ExportDecision,
    GpsPoint, HrSamplePoint, MetricType, RouteStatus,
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
            db.conn().execute(
                "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
                 VALUES ('apple_watch_ultra_3', '2026-01-01T00:00:00Z', ?1, 'Initial primary watch policy')",
                [&now],
            )?;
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
        tx.commit()?;
        Ok(version)
    }

    /// Transactional, idempotent batch push: ingests samples, workouts, and deletions,
    /// runs pairing and boundary-partitioned interval reconciliation, and emits append-only
    /// `sync_outbox` entries + `mirror_components` in ONE SQLite transaction.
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
                active_pairs,
                needs_review_count: needs_review,
                has_outbound_changes: has_outbound,
            });
        }

        let mut accepted_samples = 0usize;
        let mut accepted_workouts = 0usize;
        let mut processed_deletions = 0usize;

        // 2. Process deletions first (classified tombstones prevent resurrection)
        for del in &req.deletions {
            let class = Self::classify_deletion(&tx, ecosystem, del, req)?;
            tx.execute(
                "INSERT INTO tombstones (ecosystem, entity_type, origin_record_id, classification, revision, deleted_at)
                 VALUES (?1, ?2, ?3, ?4, 1, ?5)
                 ON CONFLICT(ecosystem, entity_type, origin_record_id)
                 DO UPDATE SET classification = excluded.classification, revision = tombstones.revision + 1, deleted_at = excluded.deleted_at",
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
                             WHERE ecosystem = ?1
                               AND (origin_record_id = ?2 OR substr(origin_record_id, 1, length(?2) + 1) = (?2 || ':'))",
                            params![ecosystem.as_str(), del.origin_record_id],
                        )?;
                    }
                    "workout" => {
                        tx.execute(
                            "UPDATE raw_workouts SET is_deleted = 1, sync_version = sync_version + 1
                             WHERE ecosystem = ?1 AND origin_record_id = ?2",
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
                    start_time = excluded.start_time,
                    end_time = excluded.end_time,
                    int_value = excluded.int_value,
                    real_value = excluded.real_value,
                    source_revision = excluded.source_revision,
                    ingested_at = excluded.ingested_at
                 WHERE excluded.source_revision >= raw_activity_samples.source_revision
                   AND raw_activity_samples.is_deleted = 0",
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
            let _ = parse_epoch_sec(&w.start_time)?;
            let _ = parse_epoch_sec(&w.end_time)?;
            let subtype = normalize_activity(ecosystem, &w.raw_activity_type, w.is_indoor);
            let existing_id: Option<(String, i64, i64, i64)> = tx
                .query_row(
                    "SELECT id, source_revision, route_revision, source_route_revision FROM raw_workouts
                     WHERE ecosystem = ?1 AND origin_record_id = ?2",
                    params![ecosystem.as_str(), w.origin_record_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?;

            let workout_id = if let Some((id, cur_rev, cur_route_rev, cur_source_route_rev)) = existing_id {
                if w.source_revision < cur_rev {
                    continue;
                }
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
                let next_route_status = if keep_route {
                    RouteStatus::Complete.as_str()
                } else {
                    w.route_status.as_str()
                };
                let next_source_route_rev = cur_source_route_rev.max(w.route_revision);
                let next_route_rev = if gps_changed && cur_route_rev > 0 {
                    (cur_route_rev + 1).max(w.route_revision)
                } else {
                    cur_route_rev.max(w.route_revision)
                };
                tx.execute(
                    "UPDATE raw_workouts SET
                        device_id = ?1, raw_activity_type = ?2, canonical_subtype = ?3,
                        is_indoor = ?4, title = ?5, start_time = ?6, end_time = ?7,
                        elapsed_duration_sec = ?8, active_duration_sec = ?9,
                        reported_distance_m = ?10, gps_distance_m = COALESCE(?11, gps_distance_m),
                        active_calories_kcal = ?12, total_calories_kcal = ?13,
                        avg_hr_bpm = ?14, max_hr_bpm = ?15, elevation_gain_m = COALESCE(?16, elevation_gain_m),
                        route_status = ?17, route_revision = ?18, source_route_revision = ?19,
                        sync_version = sync_version + 1, source_revision = ?20
                     WHERE id = ?21 AND is_deleted = 0",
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
                        w.gps_distance_m,
                        w.active_calories_kcal,
                        w.total_calories_kcal,
                        w.avg_hr_bpm,
                        w.max_hr_bpm,
                        w.elevation_gain_m,
                        next_route_status,
                        next_route_rev,
                        next_source_route_rev,
                        w.source_revision,
                        id
                    ],
                )?;
                Self::upsert_workout_streams(&tx, &id, w, next_route_rev, keep_route, &now)?;
                id
            } else {
                let id = format!("w_{}", Uuid::new_v4().simple());
                tx.execute(
                    "INSERT INTO raw_workouts (
                        id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                        is_indoor, title, start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                        elapsed_duration_sec, active_duration_sec, reported_distance_m, gps_distance_m,
                        active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m,
                        route_status, route_revision, source_route_revision, sync_version, source_revision, is_deleted, ingested_at
                     ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,1,?25,0,?26)",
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
                        now
                    ],
                )?;
                Self::upsert_workout_streams(&tx, &id, w, w.route_revision, false, &now)?;
                id
            };
            let _ = workout_id;
            accepted_workouts += 1;
        }

        // 5. Reconcile pairings, unified intervals, sync_targets, sync_outbox, and mirror_components!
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

        let (active_pairs, needs_review_count, has_outbound_changes) =
            Self::summary_counts(&tx, ecosystem)?;
        tx.commit()?;

        Ok(PushBatchResponse {
            batch_id: req.batch_id.clone(),
            duplicate_batch: false,
            accepted_samples,
            accepted_workouts,
            processed_deletions,
            active_pairs,
            needs_review_count,
            has_outbound_changes,
        })
    }

    /// Stage-2 foreground GPS route attachment:
    /// Rejects deleted workouts & stale route revisions; emits a route-only component update
    /// so iOS attaches `HKWorkoutRoute` via `HKWorkoutRouteBuilder` without replacing parent `HKWorkout` UUID!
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
            // Exact idempotent retry of an already-attached route revision (e.g. after a local
            // queue-removal persistence failure on Android) succeeds without returning 409 stale_route.
            let existing_gps: Option<String> = tx
                .query_row(
                    "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
                    [&workout_id],
                    |r| r.get(0),
                )
                .optional()?;
            if cur_source_route_rev > 0 && existing_gps.as_deref() == Some(gps_json.as_str()) {
                let existing_seq: Option<i64> = tx
                    .query_row(
                        "SELECT seq FROM sync_outbox
                         WHERE entity_type = 'route' AND canonical_id = ?1
                         ORDER BY seq DESC LIMIT 1",
                        [&workout_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                return Ok(RouteAttachResponse {
                    workout_id,
                    route_revision: cur_route_rev,
                    emitted_route_outbox_seq: existing_seq,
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

        // Delegate route target emission to the single-source-of-truth planner so
        // paired workouts, review-held (`needs_review`) workouts, and user-deleted mirrors are all respected identically.
        let prev_max_seq: i64 = tx
            .query_row("SELECT COALESCE(MAX(seq), 0) FROM sync_outbox", [], |r| r.get(0))?;
        Self::reconcile_all_in_tx(&tx, &now)?;
        let emitted_seq: Option<i64> = tx
            .query_row(
                "SELECT seq FROM sync_outbox
                 WHERE entity_type = 'route' AND canonical_id = ?1 AND seq > ?2
                 ORDER BY seq DESC LIMIT 1",
                params![&workout_id, prev_max_seq],
                |r| r.get(0),
            )
            .optional()?;

        tx.commit()?;
        Ok(RouteAttachResponse {
            workout_id,
            route_revision: req.route_revision,
            emitted_route_outbox_seq: emitted_seq,
        })
    }

    /// Bounded immutable outbox pull (`seq > after_seq`, bounded by both `max_items` and `max_bytes`).
    /// Coalesces superseded outbox entries for the same `target_id` so clients always receive the latest
    /// revision with payload-consistent `mirror_components` (H6).
    pub fn pull_outbox(
        db: &Database,
        target_ecosystem: Ecosystem,
        after_seq: i64,
        max_items: usize,
        max_bytes: usize,
    ) -> Result<PullResponse> {
        let limit = max_items.clamp(1, 500) as i64;
        let mut stmt = db.conn().prepare(
            "SELECT o.seq, o.target_id, o.op_kind, o.entity_type, o.canonical_id, o.desired_revision, o.payload_json
             FROM sync_outbox o
             WHERE o.target_ecosystem = ?1
               AND o.seq > ?2
               AND o.seq = (
                   SELECT MAX(o2.seq) FROM sync_outbox o2
                   WHERE o2.target_id = o.target_id AND o2.target_ecosystem = o.target_ecosystem
               )
             ORDER BY o.seq ASC
             LIMIT ?3",
        )?;
        let rows = stmt.query_map(params![target_ecosystem.as_str(), after_seq, limit + 1], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, i64>(5)?,
                r.get::<_, String>(6)?,
            ))
        })?;

        let mut ops = Vec::new();
        let mut used_bytes = 0usize;
        let mut next_seq = after_seq;
        let mut has_more = false;

        for row in rows {
            let (seq, target_id, op_kind, entity_type, canonical_id, desired_revision, payload_str) =
                row?;
            if ops.len() >= max_items {
                has_more = true;
                break;
            }
            let est_bytes = payload_str.len() + 256;
            if !ops.is_empty() && used_bytes + est_bytes > max_bytes {
                has_more = true;
                break;
            }
            used_bytes += est_bytes;
            next_seq = seq;

            let payload: serde_json::Value =
                serde_json::from_str(&payload_str).unwrap_or(serde_json::Value::Null);

            let mut cstmt = db.conn().prepare(
                "SELECT component_kind, sync_identifier, destination_record_type, destination_local_id, desired_revision
                 FROM mirror_components WHERE target_id = ?1 ORDER BY id ASC",
            )?;
            let comps = cstmt
                .query_map([&target_id], |c| {
                    Ok(OutboxComponentSpec {
                        component_kind: c.get(0)?,
                        sync_identifier: c.get(1)?,
                        destination_record_type: c.get(2)?,
                        destination_local_id: c.get(3)?,
                        desired_revision: c.get(4)?,
                    })
                })?
                .collect::<rusqlite::Result<Vec<_>>>()?
                .into_iter()
                .filter(|c| {
                    if op_kind == "upsert" && entity_type == "workout" {
                        match c.component_kind.as_str() {
                            "distance" => !payload
                                .get("reported_distance_m")
                                .is_none_or(serde_json::Value::is_null),
                            "active_energy" => !payload
                                .get("active_calories_kcal")
                                .is_none_or(serde_json::Value::is_null),
                            _ => true,
                        }
                    } else {
                        true
                    }
                })
                .collect();

            ops.push(OutboxOperation {
                seq,
                target_id,
                op_kind,
                entity_type,
                canonical_id,
                desired_revision,
                payload,
                components: comps,
            });
        }

        Ok(PullResponse {
            next_seq,
            has_more,
            operations: ops,
        })
    }

    /// Revision-checked ACK processor:
    /// Stale ACKs (`applied_revision < desired_revision` or `applied_revision <= current applied_revision`)
    /// never regress `sync_targets` or resurrect retracted components.
    pub fn ack_outbox(
        db: &mut Database,
        device_id: &str,
        ecosystem: Ecosystem,
        req: &AckRequest,
    ) -> Result<AckResponse> {
        let now = Utc::now().to_rfc3339();
        let tx = db.conn_mut().transaction()?;
        let mut applied = 0usize;
        let mut ignored_stale = 0usize;

        for ack in &req.acks {
            // Reject any ACK containing duplicate `sync_identifier` entries (e.g. A followed by conflicting B)
            // before any validation or mutation!
            let mut seen_sync_ids = HashSet::with_capacity(ack.components.len());
            if ack
                .components
                .iter()
                .any(|c| !seen_sync_ids.insert(c.sync_identifier.as_str()))
            {
                ignored_stale += 1;
                continue;
            }

            let target_row: Option<(String, i64, i64, String)> = tx
                .query_row(
                    "SELECT target_ecosystem, desired_revision, applied_revision, desired_state
                     FROM sync_targets WHERE id = ?1",
                    [&ack.target_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?;
            let Some((tgt_eco, desired_rev, cur_applied_rev, desired_state)) = target_row else {
                ignored_stale += 1;
                continue;
            };
            if tgt_eco != ecosystem.as_str() {
                ignored_stale += 1;
                continue;
            }
            // Verify that outbox_seq actually belongs to (target_id, applied_revision, ecosystem)
            // and fetch its immutable (op_kind, entity_type, payload_json, acked_at).
            let outbox_row: Option<(String, String, String, Option<String>)> = tx
                .query_row(
                    "SELECT op_kind, entity_type, payload_json, acked_at FROM sync_outbox
                     WHERE seq = ?1 AND target_id = ?2 AND target_ecosystem = ?3 AND desired_revision = ?4",
                    params![ack.outbox_seq, ack.target_id, ecosystem.as_str(), ack.applied_revision],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?;
            let Some((outbox_op_kind, outbox_entity_type, outbox_payload_str, outbox_acked_at)) =
                outbox_row
            else {
                ignored_stale += 1;
                continue;
            };

            let status_matches_op = match ack.status.as_str() {
                "failed" => true,
                "retracted" => outbox_op_kind == "retract",
                "synced" => outbox_op_kind != "retract",
                _ => false,
            };
            if !status_matches_op {
                ignored_stale += 1;
                continue;
            }

            // Idempotent ACK replay — covers BOTH exact `outbox_seq` retries (lost HTTP response) AND
            // reissued equivalent outbox rows for the exact same `(target_id, desired_revision, op_kind)`.
            // Validates against IMMUTABLE outbox payload component coverage AND stored UUID identity
            // so subsequent retractions never break historical replays and changed UUIDs are never silently accepted.
            let equivalent_rev_already_acked = if outbox_acked_at.is_some() {
                true
            } else if ack.applied_revision <= cur_applied_rev && ack.status != "failed" {
                tx.query_row(
                    "SELECT EXISTS(
                        SELECT 1 FROM sync_outbox
                        WHERE target_id = ?1 AND target_ecosystem = ?2
                          AND desired_revision = ?3 AND op_kind = ?4 AND acked_at IS NOT NULL
                     )",
                    params![
                        ack.target_id,
                        ecosystem.as_str(),
                        ack.applied_revision,
                        outbox_op_kind
                    ],
                    |r| r.get::<_, bool>(0),
                )?
            } else {
                false
            };

            if equivalent_rev_already_acked
                && ack.applied_revision <= cur_applied_rev
                && ack.status != "failed"
            {
                let valid_replay = if ack.status == "retracted" {
                    let mut stmt = tx.prepare(
                        "SELECT sync_identifier, destination_local_id FROM mirror_components
                         WHERE target_id = ?1 AND destination_local_id IS NOT NULL",
                    )?;
                    let required: Vec<(String, String)> = stmt
                        .query_map([&ack.target_id], |r| Ok((r.get(0)?, r.get(1)?)))?
                        .collect::<std::result::Result<Vec<_>, _>>()?;
                    required.iter().all(|(req_id, req_local_id)| {
                        ack.components.iter().any(|c| {
                            c.sync_identifier == *req_id
                                && c.destination_local_id.as_deref() == Some(req_local_id.as_str())
                        })
                    }) && (required.is_empty() || !ack.components.is_empty())
                } else {
                    // H6a & H6b-2: Derive expected component set directly from the IMMUTABLE outbox payload_json
                    // (immune to subsequent component removals or retractions!) AND verify destination UUID matches
                    // the stored Vault UUID so divergent UUIDs (e.g. reissued route B != A) are never silently accepted.
                    let payload: serde_json::Value =
                        serde_json::from_str(&outbox_payload_str).unwrap_or(serde_json::Value::Null);
                    let mut stmt = tx.prepare(
                        "SELECT component_kind, sync_identifier, destination_local_id FROM mirror_components
                         WHERE target_id = ?1",
                    )?;
                    let expected: Vec<(String, Option<String>)> = stmt
                        .query_map([&ack.target_id], |r| {
                            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, Option<String>>(2)?))
                        })?
                        .collect::<std::result::Result<Vec<_>, _>>()?
                        .into_iter()
                        .filter(|(kind, _, _)| {
                            if outbox_entity_type == "workout" {
                                match kind.as_str() {
                                    "distance" => !payload
                                        .get("reported_distance_m")
                                        .is_none_or(serde_json::Value::is_null),
                                    "active_energy" => !payload
                                        .get("active_calories_kcal")
                                        .is_none_or(serde_json::Value::is_null),
                                    _ => true,
                                }
                            } else {
                                true
                            }
                        })
                        .map(|(_, sync_id, stored_local_id)| (sync_id, stored_local_id))
                        .collect();

                    let all_expected_covered = expected.iter().all(|(req_id, stored_local_id)| {
                        ack.components.iter().any(|c| {
                            c.sync_identifier == *req_id
                                && match stored_local_id {
                                    Some(stored) => c.destination_local_id.as_deref() == Some(stored.as_str()),
                                    None => true,
                                }
                        })
                    });
                    let no_unexpected = ack
                        .components
                        .iter()
                        .all(|c| expected.iter().any(|(req_id, _)| req_id == &c.sync_identifier));
                    all_expected_covered && no_unexpected && (expected.is_empty() || !ack.components.is_empty())
                };
                if valid_replay {
                    tx.execute(
                        "UPDATE sync_outbox SET acked_at = COALESCE(acked_at, ?1) WHERE seq = ?2 AND target_id = ?3",
                        params![now, ack.outbox_seq, ack.target_id],
                    )?;
                    applied += 1;
                } else {
                    ignored_stale += 1;
                }
                continue;
            }

            if ack.applied_revision <= cur_applied_rev || ack.applied_revision > desired_rev {
                ignored_stale += 1;
                continue;
            }

            // A failed ACK records failure state WITHOUT advancing applied_revision or consuming the outbox seq,
            // so a subsequent successful retry of that exact revision is accepted!
            if ack.status == "failed" {
                tx.execute(
                    "UPDATE sync_targets SET state = 'failed', updated_at = ?1 WHERE id = ?2",
                    params![now, ack.target_id],
                )?;
                applied += 1;
                continue;
            }

            // Reject mismatched status vs desired_state if desired has moved on.
            let is_retract_ack = ack.status == "retracted";
            if ack.applied_revision == desired_rev
                && ((desired_state == "retract" && !is_retract_ack)
                    || (desired_state == "upsert" && is_retract_ack))
            {
                ignored_stale += 1;
                continue;
            }

            // Pre-validate complete retraction component coverage AND matching materialized local IDs
            // BEFORE mutating a single row! Prevents both incomplete ACKs AND stale nil-UUID retract ACKs
            // arriving after a delayed upsert ACK from marking materialized mirrors deleted (H6b-1).
            if is_retract_ack {
                let mut stmt = tx.prepare(
                    "SELECT sync_identifier, destination_local_id FROM mirror_components
                     WHERE target_id = ?1 AND is_deleted = 0 AND destination_local_id IS NOT NULL",
                )?;
                let required: Vec<(String, String)> = stmt
                    .query_map([&ack.target_id], |r| Ok((r.get(0)?, r.get(1)?)))?
                    .collect::<std::result::Result<Vec<_>, _>>()?;
                let all_covered = required.iter().all(|(req_id, req_local_id)| {
                    ack.components.iter().any(|c| {
                        c.sync_identifier == *req_id
                            && c.destination_local_id.as_deref() == Some(req_local_id.as_str())
                    })
                });
                if !all_covered {
                    ignored_stale += 1;
                    continue;
                }
            }

            // Update component local IDs and revisions
            for c in &ack.components {
                tx.execute(
                    "UPDATE mirror_components
                     SET destination_local_id = COALESCE(?1, destination_local_id),
                         applied_revision = MAX(applied_revision, ?2),
                         is_deleted = CASE WHEN ?3 THEN 1 ELSE 0 END,
                         updated_at = ?4
                     WHERE target_id = ?5 AND sync_identifier = ?6",
                    params![
                        c.destination_local_id,
                        ack.applied_revision,
                        i32::from(is_retract_ack),
                        now,
                        ack.target_id,
                        c.sync_identifier
                    ],
                )?;
            }
            if is_retract_ack {
                // Clean up any never-materialized optional components (`destination_local_id IS NULL`) on full retraction.
                tx.execute(
                    "UPDATE mirror_components
                     SET is_deleted = 1, applied_revision = MAX(applied_revision, ?1), updated_at = ?2
                     WHERE target_id = ?3",
                    params![ack.applied_revision, now, ack.target_id],
                )?;
            }

            let next_state = if ack.applied_revision < desired_rev {
                // Newer desired revision already exists; advance applied_revision without marking final!
                if desired_state == "retract" {
                    "retract_pending"
                } else {
                    "queued"
                }
            } else if is_retract_ack {
                "retracted"
            } else {
                "synced"
            };

            tx.execute(
                "UPDATE sync_targets SET applied_revision = ?1, state = ?2, updated_at = ?3 WHERE id = ?4",
                params![ack.applied_revision, next_state, now, ack.target_id],
            )?;
            tx.execute(
                "UPDATE sync_outbox SET acked_at = ?1 WHERE seq = ?2 AND target_id = ?3",
                params![now, ack.outbox_seq, ack.target_id],
            )?;
            applied += 1;
        }

        tx.execute(
            "UPDATE devices SET last_ack_at = ?1 WHERE id = ?2",
            params![now, device_id],
        )?;
        tx.commit()?;
        Ok(AckResponse {
            applied,
            ignored_stale,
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
        // Check if this record ID matches a PulseBridge-owned mirror component on this ecosystem!
        let mirror_row: Option<(String, i64)> = tx
            .query_row(
                "SELECT t.desired_state, c.is_deleted
                 FROM mirror_components c
                 JOIN sync_targets t ON t.id = c.target_id
                 WHERE t.target_ecosystem = ?1 AND c.destination_local_id = ?2",
                params![ecosystem.as_str(), del.origin_record_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        if let Some((desired_state, is_del)) = mirror_row {
            return Ok(if desired_state == "retract" || is_del != 0 {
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
    ) -> Result<()> {
        let hr_json = serde_json::to_string(&w.hr_samples)?;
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
        tx.execute(
            "INSERT INTO workout_streams (workout_id, hr_samples_json, gps_points_json, pause_intervals_json, route_revision, stream_sha256, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(workout_id) DO UPDATE SET
                hr_samples_json = CASE WHEN excluded.hr_samples_json != '[]' THEN excluded.hr_samples_json ELSE workout_streams.hr_samples_json END,
                gps_points_json = excluded.gps_points_json,
                pause_intervals_json = excluded.pause_intervals_json,
                route_revision = excluded.route_revision,
                stream_sha256 = excluded.stream_sha256,
                updated_at = excluded.updated_at",
            params![workout_id, hr_json, gps_json, pauses_json, route_rev, sha, now],
        )?;
        Ok(())
    }

    /// Re-runs pairing, interval reconciliation, and desired-state target/outbox convergence.
    fn reconcile_all_in_tx(tx: &Transaction<'_>, now: &str) -> Result<()> {
        // 1. Load live workouts
        struct LiveWorkout {
            id: String,
            ecosystem: Ecosystem,
            subtype: CanonicalSubtype,
            title: String,
            start_time: String,
            end_time: String,
            start_sec: i64,
            end_sec: i64,
            active_duration_sec: i64,
            reported_distance_m: Option<f64>,
            active_calories_kcal: Option<f64>,
            route_status: RouteStatus,
            route_revision: i64,
            sync_version: i64,
        }

        let mut live_workouts = Vec::new();
        {
            let mut stmt = tx.prepare(
                "SELECT id, ecosystem, canonical_subtype, title, start_time, end_time,
                        active_duration_sec, reported_distance_m, active_calories_kcal,
                        route_status, route_revision, sync_version
                 FROM raw_workouts WHERE is_deleted = 0 ORDER BY start_time ASC",
            )?;
            let rows = stmt.query_map([], |r| {
                let start_time: String = r.get(4)?;
                let end_time: String = r.get(5)?;
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    start_time,
                    end_time,
                    r.get::<_, i64>(6)?,
                    r.get::<_, Option<f64>>(7)?,
                    r.get::<_, Option<f64>>(8)?,
                    r.get::<_, String>(9)?,
                    r.get::<_, i64>(10)?,
                    r.get::<_, i64>(11)?,
                ))
            })?;
            for row in rows {
                let (
                    id,
                    eco_s,
                    sub_s,
                    title,
                    start_time,
                    end_time,
                    active_dur,
                    dist_m,
                    act_kcal,
                    rstat_s,
                    rrev,
                    sver,
                ) = row?;
                let ecosystem = Ecosystem::parse(&eco_s).unwrap_or(Ecosystem::Ios);
                live_workouts.push(LiveWorkout {
                    id,
                    ecosystem,
                    subtype: CanonicalSubtype::parse(&sub_s),
                    title,
                    start_sec: parse_epoch_sec(&start_time)?,
                    end_sec: parse_epoch_sec(&end_time)?,
                    start_time,
                    end_time,
                    active_duration_sec: active_dur,
                    reported_distance_m: dist_m,
                    active_calories_kcal: act_kcal,
                    route_status: RouteStatus::parse(&rstat_s),
                    route_revision: rrev,
                    sync_version: sver,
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

        // Collect all actively paired workout IDs (auto_matched + manual_paired) and review-held workout IDs.
        let mut suppressed_workout_ids = HashSet::new();
        {
            let mut stmt = tx.prepare(
                "SELECT ios_workout_id, android_workout_id FROM workout_pairs
                 WHERE match_status IN ('auto_matched', 'manual_paired', 'needs_review')",
            )?;
            let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
            for r in rows {
                let (a, b) = r?;
                suppressed_workout_ids.insert(a);
                suppressed_workout_ids.insert(b);
            }
        }

        // 2. Desired workout & route targets
        let mut desired_workout_keys: HashSet<(String, String, String)> = HashSet::new();
        for w in &live_workouts {
            if suppressed_workout_ids.contains(&w.id) {
                continue;
            }
            let target_eco = w.ecosystem.opposite();
            let (hk_type, hk_indoor) = export_for_healthkit(w.subtype);
            let hc_type = export_for_health_connect(w.subtype);

            // Check if user intentionally deleted this mirror on target ecosystem -> honor user deletion!
            let user_deleted_mirror: bool = tx.query_row(
                "SELECT EXISTS(
                    SELECT 1 FROM mirror_components c
                    JOIN sync_targets t ON t.id = c.target_id
                    JOIN tombstones tb ON tb.ecosystem = t.target_ecosystem AND tb.origin_record_id = c.destination_local_id
                    WHERE t.entity_type = 'workout' AND t.canonical_id = ?1
                      AND t.target_ecosystem = ?2 AND tb.classification = 'user_deleted_mirror'
                 )",
                params![w.id, target_eco.as_str()],
                |r| r.get(0),
            )?;
            if user_deleted_mirror {
                continue;
            }

            // Parent workout payload intentionally excludes `route_status` so attaching Stage-2 GPS
            // never mutates the parent workout content_hash or emits a redundant parent workout update.
            let payload = serde_json::json!({
                "workout_id": w.id,
                "title": w.title,
                "canonical_subtype": w.subtype.as_str(),
                "healthkit_activity_type": hk_type,
                "healthkit_indoor": hk_indoor,
                "health_connect_exercise_type": hc_type,
                "start_time": w.start_time,
                "end_time": w.end_time,
                "active_duration_sec": w.active_duration_sec,
                "reported_distance_m": w.reported_distance_m,
                "active_calories_kcal": w.active_calories_kcal,
                "sync_version": w.sync_version,
            });
            let content_hash = sha256_hex(payload.to_string().as_bytes());

            let mut comps = vec![(
                ComponentKind::Workout,
                format!("pb:w:{}:workout", w.id),
                if target_eco == Ecosystem::Ios {
                    "HKWorkout"
                } else {
                    "ExerciseSessionRecord"
                },
            )];
            if w.active_calories_kcal.is_some() {
                comps.push((
                    ComponentKind::ActiveEnergy,
                    format!("pb:w:{}:energy", w.id),
                    if target_eco == Ecosystem::Ios {
                        "HKQuantityType.activeEnergyBurned"
                    } else {
                        "ActiveCaloriesBurnedRecord"
                    },
                ));
            }
            if w.reported_distance_m.is_some() {
                comps.push((
                    ComponentKind::Distance,
                    format!("pb:w:{}:distance", w.id),
                    if target_eco == Ecosystem::Ios {
                        "HKQuantityType.distance"
                    } else {
                        "DistanceRecord"
                    },
                ));
            }

            let workout_emitted_seq = Self::upsert_target_and_outbox(
                tx,
                "workout",
                &w.id,
                target_eco,
                "upsert",
                &content_hash,
                &payload,
                &comps,
                now,
            )?;
            desired_workout_keys.insert((
                "workout".to_string(),
                w.id.clone(),
                target_eco.as_str().to_string(),
            ));

            if w.route_status == RouteStatus::Complete && w.route_revision > 0 {
                // Also respect explicit route-specific user deletion tombstones on the destination store!
                let user_deleted_route: bool = tx.query_row(
                    "SELECT EXISTS(
                        SELECT 1 FROM mirror_components mc
                        JOIN sync_targets t ON t.id = mc.target_id
                        JOIN tombstones tb ON tb.ecosystem = t.target_ecosystem AND tb.origin_record_id = mc.destination_local_id
                        WHERE t.entity_type = 'route' AND t.canonical_id = ?1
                          AND t.target_ecosystem = ?2 AND tb.classification = 'user_deleted_mirror'
                     )",
                    params![w.id, target_eco.as_str()],
                    |r| r.get(0),
                )?;
                if user_deleted_route {
                    continue;
                }
                // Include stored GPS points from workout_streams consistently on every reconcile pass.
                let gps_json: String = tx
                    .query_row(
                        "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
                        [&w.id],
                        |r| r.get(0),
                    )
                    .optional()?
                    .unwrap_or_else(|| "[]".to_string());
                let gps_val: serde_json::Value =
                    serde_json::from_str(&gps_json).unwrap_or_else(|_| serde_json::json!([]));
                let route_payload = serde_json::json!({
                    "parent_workout_id": w.id,
                    "parent_workout_sync_id": format!("pb:w:{}:workout", w.id),
                    "route_revision": w.route_revision,
                    "gps_points": gps_val,
                    "preserve_parent_uuid": true,
                });
                let r_hash = sha256_hex(route_payload.to_string().as_bytes());
                let route_emitted_seq = Self::upsert_target_and_outbox(
                    tx,
                    "route",
                    &w.id,
                    target_eco,
                    "upsert",
                    &r_hash,
                    &route_payload,
                    &[(
                        ComponentKind::Route,
                        format!("pb:w:{}:route", w.id),
                        if target_eco == Ecosystem::Ios {
                            "HKWorkoutRoute"
                        } else {
                            "ExerciseRoute"
                        },
                    )],
                    now,
                )?;
                // H6b: Preserve strict parent-workout-before-route causal ordering across coalesced pages!
                // If the parent workout just emitted a newer outbox seq ahead of an unapplied route,
                // re-emit the route outbox entry at a higher seq so coalescing never orders route before parent.
                if let Some(w_seq) = workout_emitted_seq {
                    if route_emitted_seq.is_none() {
                        let parent_applied: i64 = tx
                            .query_row(
                                "SELECT applied_revision FROM sync_targets
                                 WHERE entity_type = 'workout' AND canonical_id = ?1 AND target_ecosystem = ?2",
                                params![&w.id, target_eco.as_str()],
                                |r| r.get(0),
                            )
                            .optional()?
                            .unwrap_or(0);
                        let route_row: Option<(String, i64, i64, i64)> = tx
                            .query_row(
                                "SELECT t.id, t.desired_revision, t.applied_revision,
                                        COALESCE((SELECT MAX(seq) FROM sync_outbox o WHERE o.target_id = t.id), 0)
                                 FROM sync_targets t
                                 WHERE t.entity_type = 'route' AND t.canonical_id = ?1 AND t.target_ecosystem = ?2",
                                params![&w.id, target_eco.as_str()],
                                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                            )
                            .optional()?;
                        if let Some((route_tid, r_desired, r_applied, r_max_seq)) = route_row {
                            if r_max_seq < w_seq && (r_applied < r_desired || parent_applied == 0) {
                                tx.execute(
                                    "INSERT INTO sync_outbox (target_id, target_ecosystem, op_kind, entity_type, canonical_id, desired_revision, payload_json, created_at)
                                     VALUES (?1, ?2, 'upsert', 'route', ?3, ?4, ?5, ?6)",
                                    params![
                                        route_tid,
                                        target_eco.as_str(),
                                        &w.id,
                                        r_desired,
                                        route_payload.to_string(),
                                        now
                                    ],
                                )?;
                            }
                        }
                    }
                }
                desired_workout_keys.insert((
                    "route".to_string(),
                    w.id.clone(),
                    target_eco.as_str().to_string(),
                ));
            }
        }

        // Retract any previously-desired workout/route target that is now deleted, paired, or suppressed!
        Self::retract_obsolete_targets(tx, &["workout", "route"], &desired_workout_keys, now)?;

        // 3. Reconcile passive intervals per metric with versioned policies & workout coverage exclusion!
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
        tx.execute("DELETE FROM canonical_intervals", [])?;

        let mut desired_interval_keys: HashSet<(String, String, String)> = HashSet::new();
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
                tx.execute(
                    "INSERT INTO canonical_intervals (
                        id, metric_type, start_time, end_time, policy_version,
                        winning_ecosystem, winning_device_id, int_value, real_value,
                        is_estimated, coverage_ios, coverage_android, export_ios, export_android, updated_at
                     ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)",
                    params![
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

                for (target_eco, decision) in [
                    (Ecosystem::Ios, iv.export_ios),
                    (Ecosystem::Android, iv.export_android),
                ] {
                    if decision != ExportDecision::GapFill {
                        continue;
                    }
                    let payload = serde_json::json!({
                        "canonical_id": cid,
                        "metric_type": metric.as_str(),
                        "start_time": start_iso,
                        "end_time": end_iso,
                        "int_value": iv.int_value,
                        "real_value": iv.real_value,
                        "is_estimated": iv.is_estimated,
                        "policy_version": iv.policy_version,
                    });
                    let content_hash = sha256_hex(payload.to_string().as_bytes());
                    let comp_kind = match metric {
                        MetricType::Steps => ComponentKind::Steps,
                        MetricType::ActiveCaloriesKcal | MetricType::TotalCaloriesKcal => {
                            ComponentKind::ActiveEnergy
                        }
                        MetricType::HeartRateBpm => ComponentKind::HeartRate,
                        _ => ComponentKind::Distance,
                    };
                    Self::upsert_target_and_outbox(
                        tx,
                        "interval",
                        &cid,
                        target_eco,
                        "upsert",
                        &content_hash,
                        &payload,
                        &[(
                            comp_kind,
                            // Include BOTH start_sec and end_sec so interval splits never collide on sync_identifier!
                            format!(
                                "pb:iv:{}:{}:{}:{}",
                                target_eco.as_str(),
                                metric.as_str(),
                                iv.start_sec,
                                iv.end_sec
                            ),
                            metric.as_str(),
                        )],
                        now,
                    )?;
                    desired_interval_keys.insert((
                        "interval".to_string(),
                        cid.clone(),
                        target_eco.as_str().to_string(),
                    ));
                }
            }
        }

        Self::retract_obsolete_targets(tx, &["interval"], &desired_interval_keys, now)?;
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn upsert_target_and_outbox(
        tx: &Transaction<'_>,
        entity_type: &str,
        canonical_id: &str,
        target_ecosystem: Ecosystem,
        desired_state: &str,
        content_hash: &str,
        payload: &serde_json::Value,
        components: &[(ComponentKind, String, &str)],
        now: &str,
    ) -> Result<Option<i64>> {
        let existing: Option<(String, String, i64, String)> = tx
            .query_row(
                "SELECT id, desired_state, desired_revision, content_hash
                 FROM sync_targets
                 WHERE entity_type = ?1 AND canonical_id = ?2 AND target_ecosystem = ?3",
                params![entity_type, canonical_id, target_ecosystem.as_str()],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;

        let (target_id, next_rev, changed) = if let Some((id, cur_state, cur_rev, cur_hash)) = existing {
            if cur_state == desired_state && cur_hash == content_hash {
                (id, cur_rev, false)
            } else {
                let next_rev = cur_rev + 1;
                let state_col = if desired_state == "retract" {
                    "retract_pending"
                } else {
                    "queued"
                };
                tx.execute(
                    "UPDATE sync_targets SET desired_state = ?1, desired_revision = ?2, content_hash = ?3, state = ?4, updated_at = ?5
                     WHERE id = ?6",
                    params![desired_state, next_rev, content_hash, state_col, now, id],
                )?;
                (id, next_rev, true)
            }
        } else {
            let id = format!("tgt_{}", Uuid::new_v4().simple());
            let state_col = if desired_state == "retract" {
                "retract_pending"
            } else {
                "queued"
            };
            tx.execute(
                "INSERT INTO sync_targets (id, entity_type, canonical_id, target_ecosystem, desired_state, desired_revision, applied_revision, content_hash, state, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, 1, 0, ?6, ?7, ?8)",
                params![
                    id,
                    entity_type,
                    canonical_id,
                    target_ecosystem.as_str(),
                    desired_state,
                    content_hash,
                    state_col,
                    now
                ],
            )?;
            (id, 1, true)
        };

        if !changed {
            return Ok(None);
        }

        for (kind, sync_id, dest_type) in components {
            let cid = format!("mc_{}", Uuid::new_v4().simple());
            tx.execute(
                "INSERT INTO mirror_components (id, target_id, component_kind, sync_identifier, destination_record_type, desired_revision, applied_revision, content_hash, is_deleted, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, ?7, 0, ?8)
                 ON CONFLICT(sync_identifier) DO UPDATE SET
                    desired_revision = excluded.desired_revision,
                    content_hash = excluded.content_hash,
                    is_deleted = 0,
                    updated_at = excluded.updated_at",
                params![
                    cid,
                    target_id,
                    kind.as_str(),
                    sync_id,
                    dest_type,
                    next_rev,
                    content_hash,
                    now
                ],
            )?;
        }

        tx.execute(
            "INSERT INTO sync_outbox (target_id, target_ecosystem, op_kind, entity_type, canonical_id, desired_revision, payload_json, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                target_id,
                target_ecosystem.as_str(),
                desired_state,
                entity_type,
                canonical_id,
                next_rev,
                payload.to_string(),
                now
            ],
        )?;
        Ok(Some(tx.last_insert_rowid()))
    }

    fn retract_obsolete_targets(
        tx: &Transaction<'_>,
        entity_types: &[&str],
        desired_keys: &HashSet<(String, String, String)>,
        now: &str,
    ) -> Result<()> {
        let mut to_retract = Vec::new();
        {
            let mut stmt = tx.prepare(
                "SELECT id, entity_type, canonical_id, target_ecosystem, desired_revision
                 FROM sync_targets WHERE desired_state = 'upsert'",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, i64>(4)?,
                ))
            })?;
            for row in rows {
                let (id, et, cid, eco, rev) = row?;
                if entity_types.contains(&et.as_str())
                    && !desired_keys.contains(&(et.clone(), cid.clone(), eco.clone()))
                {
                    to_retract.push((id, et, cid, eco, rev));
                }
            }
        }

        for (id, et, cid, eco, rev) in to_retract {
            let next_rev = rev + 1;
            let payload = serde_json::json!({
                "canonical_id": cid,
                "entity_type": et,
                "reason": "superseded_or_deleted"
            });
            let hash = sha256_hex(format!("retract:{et}:{cid}:{next_rev}").as_bytes());
            tx.execute(
                "UPDATE sync_targets SET desired_state = 'retract', desired_revision = ?1, content_hash = ?2, state = 'retract_pending', updated_at = ?3
                 WHERE id = ?4",
                params![next_rev, hash, now, id],
            )?;
            tx.execute(
                "UPDATE mirror_components SET desired_revision = ?1, updated_at = ?2 WHERE target_id = ?3",
                params![next_rev, now, id],
            )?;
            tx.execute(
                "INSERT INTO sync_outbox (target_id, target_ecosystem, op_kind, entity_type, canonical_id, desired_revision, payload_json, created_at)
                 VALUES (?1, ?2, 'retract', ?3, ?4, ?5, ?6, ?7)",
                params![id, eco, et, cid, next_rev, payload.to_string(), now],
            )?;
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

    fn summary_counts(tx: &Transaction<'_>, ecosystem: Ecosystem) -> Result<(usize, usize, bool)> {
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
        let pending_out: i64 = tx.query_row(
            "SELECT count(*) FROM sync_targets WHERE target_ecosystem = ?1 AND state IN ('queued', 'retract_pending')",
            [ecosystem.as_str()],
            |r| r.get(0),
        )?;
        Ok((active_pairs as usize, needs_review as usize, pending_out > 0))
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
    fn late_arrival_retraction_is_never_lost_behind_pull_cursor() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([1u8; 32])).unwrap();

        // 1. Apple Watch finishes a run first -> hub queues mirror to Android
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
            }],
            deletions: vec![],
        };
        SyncEngine::push_batch(&mut db, "iphone_duo", Ecosystem::Ios, &p1).unwrap();

        // 2. Android pulls, applies mirror, advances cursor, ACKs
        let pull1 = SyncEngine::pull_outbox(&db, Ecosystem::Android, 0, 50, 1_000_000).unwrap();
        assert!(!pull1.operations.is_empty());
        let cursor_after_pull1 = pull1.next_seq;
        let acks: Vec<OutboxAckItem> = pull1
            .operations
            .iter()
            .map(|op| OutboxAckItem {
                outbox_seq: op.seq,
                target_id: op.target_id.clone(),
                applied_revision: op.desired_revision,
                status: "synced".to_string(),
                components: op
                    .components
                    .iter()
                    .map(|c| ComponentAck {
                        component_kind: c.component_kind.clone(),
                        sync_identifier: c.sync_identifier.clone(),
                        destination_local_id: Some(format!("hc-mirror-{}", c.component_kind)),
                    })
                    .collect(),
            })
            .collect();
        SyncEngine::ack_outbox(&mut db, "pixel_phone", Ecosystem::Android, &AckRequest { acks })
            .unwrap();

        // 3. Late-arriving Fitbit run arrives -> auto-pairs -> emits NEW append-only retraction seq > cursor!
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
            }],
            deletions: vec![],
        };
        let r2 = SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &p2).unwrap();
        assert_eq!(r2.active_pairs, 1);

        // 4. Android pulls with after_seq = cursor_after_pull1 -> MUST see retraction!
        let pull2 =
            SyncEngine::pull_outbox(&db, Ecosystem::Android, cursor_after_pull1, 50, 1_000_000)
                .unwrap();
        assert!(
            pull2.operations.iter().any(|op| op.op_kind == "retract" && op.entity_type == "workout"),
            "retraction MUST appear with seq > cursor_after_pull1"
        );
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
            }],
            deletions: vec![],
        };
        SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &p1).unwrap();

        // Delete the walk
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

        // Late Stage-2 route attach MUST be rejected!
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
    fn failed_ack_does_not_consume_revision_and_retry_succeeds() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([3u8; 32])).unwrap();
        let batch = PushBatchRequest {
            batch_id: "b-ack-retry".to_string(),
            pushed_at: "2026-12-30T10:00:00Z".to_string(),
            activity_samples: vec![PushActivitySample {
                origin_record_id: "hk-step-retry".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: "2026-12-30T09:00:00Z".to_string(),
                end_time: "2026-12-30T09:10:00Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                tz_name: Some("America/Chicago".to_string()),
                int_value: Some(500),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            }],
            workouts: vec![],
            deletions: vec![],
        };
        SyncEngine::push_batch(&mut db, "iphone_duo", Ecosystem::Ios, &batch).unwrap();
        let pull = SyncEngine::pull_outbox(&db, Ecosystem::Android, 0, 50, 1_000_000).unwrap();
        assert_eq!(pull.operations.len(), 1);
        let op = &pull.operations[0];

        // 1. Report failed ACK for rev 1 -> must NOT advance applied_revision
        let fail_ack = SyncEngine::ack_outbox(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: op.seq,
                    target_id: op.target_id.clone(),
                    applied_revision: op.desired_revision,
                    status: "failed".to_string(),
                    components: vec![],
                }],
            },
        )
        .unwrap();
        assert_eq!(fail_ack.applied, 1);

        // 2. Subsequent successful retry of exact same rev 1 MUST be accepted (NOT ignored as stale)!
        let ok_ack = SyncEngine::ack_outbox(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: op.seq,
                    target_id: op.target_id.clone(),
                    applied_revision: op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: op.components[0].component_kind.clone(),
                        sync_identifier: op.components[0].sync_identifier.clone(),
                        destination_local_id: Some("hc-rec-1".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!(ok_ack.applied, 1);
        assert_eq!(ok_ack.ignored_stale, 0);
    }

    #[test]
    fn route_attach_preserves_parent_hash_and_suppresses_review_held_workouts() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([4u8; 32])).unwrap();
        // Push an iOS 52m run and an overlapping Android 14m cooldown walk (held for needs_review)
        SyncEngine::push_batch(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &PushBatchRequest {
                batch_id: "b-run".to_string(),
                pushed_at: "2026-12-30T01:20:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hk-long-run".to_string(),
                    device_id: "apple_watch_ultra_3".to_string(),
                    raw_activity_type: "running".to_string(),
                    is_indoor: false,
                    title: "Evening Run".to_string(),
                    start_time: "2026-12-30T00:24:00Z".to_string(),
                    end_time: "2026-12-30T01:16:00Z".to_string(),
                    start_zone_offset_sec: -21600,
                    end_zone_offset_sec: -21600,
                    elapsed_duration_sec: 3120,
                    active_duration_sec: 3120,
                    reported_distance_m: Some(9000.0),
                    gps_distance_m: None,
                    active_calories_kcal: Some(600.0),
                    total_calories_kcal: None,
                    avg_hr_bpm: Some(150.0),
                    max_hr_bpm: Some(170.0),
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-cool".to_string(),
                pushed_at: "2026-12-30T01:22:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-cool-walk".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                    is_indoor: false,
                    title: "Cooldown Walk".to_string(),
                    start_time: "2026-12-30T01:02:00Z".to_string(),
                    end_time: "2026-12-30T01:16:00Z".to_string(),
                    start_zone_offset_sec: -21600,
                    end_zone_offset_sec: -21600,
                    elapsed_duration_sec: 840,
                    active_duration_sec: 840,
                    reported_distance_m: Some(1100.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: Some(68.0),
                    avg_hr_bpm: Some(102.0),
                    max_hr_bpm: Some(112.0),
                    elevation_gain_m: None,
                    route_status: RouteStatus::PendingForegroundConsent,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        // Attaching Stage-2 GPS to a review-held workout MUST NOT emit a route outbox export!
        let r = SyncEngine::attach_route(
            &mut db,
            Ecosystem::Android,
            "hc-cool-walk",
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
                elevation_gain_m: Some(5.0),
            },
        )
        .unwrap();
        assert_eq!(r.emitted_route_outbox_seq, None);
    }

    #[test]
    fn incomplete_retract_ack_never_mutates_components_and_hr_prefix_deletion_matches_children() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([5u8; 32])).unwrap();
        // 1. Push Android workout with distance (creates 2 components: workout + distance) + multi-sample HR (`hr-1:0`, `hr-1:1`)
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-h6-h7".to_string(),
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
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-retract-w".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                    is_indoor: false,
                    title: "Retract Test Walk".to_string(),
                    start_time: "2026-12-30T14:00:00Z".to_string(),
                    end_time: "2026-12-30T14:20:00Z".to_string(),
                    start_zone_offset_sec: -21600,
                    end_zone_offset_sec: -21600,
                    elapsed_duration_sec: 1200,
                    active_duration_sec: 1200,
                    reported_distance_m: Some(1800.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: Some(120.0),
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        // Materialize workout + distance on iOS
        let pull1 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, 0, 50, 1_000_000).unwrap();
        let wop = pull1.operations.iter().find(|o| o.entity_type == "workout").unwrap();
        assert_eq!(wop.components.len(), 2);
        SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: wop.seq,
                    target_id: wop.target_id.clone(),
                    applied_revision: wop.desired_revision,
                    status: "synced".to_string(),
                    components: wop
                        .components
                        .iter()
                        .enumerate()
                        .map(|(i, c)| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: Some(format!("HK-ID-{i}")),
                        })
                        .collect(),
                }],
            },
        )
        .unwrap();

        // 2. Delete both workout AND unsuffixed HR record (`hr-1`) -> verifies H7 HR prefix deletion!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-del-h6-h7".to_string(),
                pushed_at: "2026-12-30T14:30:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![],
                deletions: vec![
                    PushDeletion {
                        entity_type: "workout".to_string(),
                        origin_record_id: "hc-retract-w".to_string(),
                        classification: None,
                    },
                    PushDeletion {
                        entity_type: "activity_sample".to_string(),
                        origin_record_id: "hr-1".to_string(),
                        classification: None,
                    },
                ],
            },
        )
        .unwrap();

        let live_hr: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM raw_activity_samples WHERE is_deleted = 0 AND origin_record_id LIKE 'hr-1:%'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(live_hr, 0, "H7: deleting unsuffixed hr-1 must delete hr-1:0 and hr-1:1");

        // 3. H6: Two individually incomplete retract ACKs MUST both be ignored and leave BOTH components live!
        let pull2 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, pull1.next_seq, 50, 1_000_000).unwrap();
        let rop = pull2
            .operations
            .iter()
            .find(|o| o.target_id == wop.target_id && o.op_kind == "retract")
            .unwrap();
        let partial1 = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rop.seq,
                    target_id: rop.target_id.clone(),
                    applied_revision: rop.desired_revision,
                    status: "retracted".to_string(),
                    components: vec![ComponentAck {
                        component_kind: rop.components[0].component_kind.clone(),
                        sync_identifier: rop.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-ID-0".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!(partial1.applied, 0);
        assert_eq!(partial1.ignored_stale, 1);

        let partial2 = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rop.seq,
                    target_id: rop.target_id.clone(),
                    applied_revision: rop.desired_revision,
                    status: "retracted".to_string(),
                    components: vec![ComponentAck {
                        component_kind: rop.components[1].component_kind.clone(),
                        sync_identifier: rop.components[1].sync_identifier.clone(),
                        destination_local_id: Some("HK-ID-1".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!(partial2.applied, 0);
        assert_eq!(partial2.ignored_stale, 1);

        let still_live: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM mirror_components WHERE target_id = ?1 AND is_deleted = 0",
                [&rop.target_id],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(still_live, 2, "H6: rejected partial retract ACKs must not mutate mirror_components");

        // 4. H6: Complete retract ACK succeeds, AND replaying the exact ACK (lost HTTP response) is idempotent
        //    (applied == 1, ignored_stale == 0) so the iOS cursor never deadlocks!
        let full_retract_req = AckRequest {
            acks: vec![OutboxAckItem {
                outbox_seq: rop.seq,
                target_id: rop.target_id.clone(),
                applied_revision: rop.desired_revision,
                status: "retracted".to_string(),
                components: rop
                    .components
                    .iter()
                    .enumerate()
                    .map(|(i, c)| ComponentAck {
                        component_kind: c.component_kind.clone(),
                        sync_identifier: c.sync_identifier.clone(),
                        destination_local_id: Some(format!("HK-ID-{i}")),
                    })
                    .collect(),
            }],
        };
        let full1 = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &full_retract_req).unwrap();
        assert_eq!(full1.applied, 1);
        assert_eq!(full1.ignored_stale, 0);

        let replay = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &full_retract_req).unwrap();
        assert_eq!(replay.applied, 1, "H6: lost-response complete ACK replay must confirm applied=1");
        assert_eq!(replay.ignored_stale, 0, "H6: lost-response complete ACK replay must not return ignored_stale=1");

        // H6a: Empty retraction ACK replay MUST STILL be rejected (applied=0, ignored_stale=1)!
        let empty_replay = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rop.seq,
                    target_id: rop.target_id.clone(),
                    applied_revision: rop.desired_revision,
                    status: "retracted".to_string(),
                    components: vec![],
                }],
            },
        )
        .unwrap();
        assert_eq!(empty_replay.applied, 0, "H6a: empty retract ACK replay must not return applied=1");
        assert_eq!(empty_replay.ignored_stale, 1, "H6a: empty retract ACK replay must be rejected");

        // 5. H7: Same-batch HR deletion AND deletion-before-ingestion MUST both keep deleted HR children non-live!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-hr-same-and-early".to_string(),
                pushed_at: "2026-12-30T14:40:00Z".to_string(),
                activity_samples: vec![PushActivitySample {
                    origin_record_id: "hr-same:0".to_string(),
                    device_id: "fitbit_air".to_string(),
                    device_tier: DeviceTier::Watch,
                    metric_type: MetricType::HeartRateBpm,
                    start_time: "2026-12-30T14:35:00Z".to_string(),
                    end_time: "2026-12-30T14:35:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    tz_name: None,
                    int_value: None,
                    real_value: Some(115.0),
                    recording_method: "automatically_recorded".to_string(),
                    source_revision: 1,
                }],
                workouts: vec![],
                deletions: vec![
                    PushDeletion {
                        entity_type: "activity_sample".to_string(),
                        origin_record_id: "hr-same".to_string(),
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

        // Now ingest children of `hr-early` in a LATER batch (deletion-before-ingestion)
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-hr-early-late-children".to_string(),
                pushed_at: "2026-12-30T14:45:00Z".to_string(),
                activity_samples: vec![
                    PushActivitySample {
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
                    },
                    PushActivitySample {
                        origin_record_id: "hr-early:1".to_string(),
                        device_id: "fitbit_air".to_string(),
                        device_tier: DeviceTier::Watch,
                        metric_type: MetricType::HeartRateBpm,
                        start_time: "2026-12-30T14:36:05Z".to_string(),
                        end_time: "2026-12-30T14:36:05Z".to_string(),
                        start_zone_offset_sec: 0,
                        end_zone_offset_sec: 0,
                        tz_name: None,
                        int_value: None,
                        real_value: Some(124.0),
                        recording_method: "automatically_recorded".to_string(),
                        source_revision: 1,
                    },
                ],
                workouts: vec![],
                deletions: vec![],
            },
        )
        .unwrap();

        let resurrected: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM raw_activity_samples
                 WHERE is_deleted = 0
                   AND (origin_record_id LIKE 'hr-same:%' OR origin_record_id LIKE 'hr-early:%')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(resurrected, 0, "H7: same-batch and deletion-before-ingestion HR children must never become live");
    }

    #[test]
    fn superseded_outbox_coalesces_components_and_route_attach_retry_is_idempotent() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x55; 32])).unwrap();
        // 1. H6b: Rev 1 has NO distance; Rev 2 adds distance BEFORE iOS ever pulls!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-r1-nodist".to_string(),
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
                    reported_distance_m: None,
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
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "b-r2-withdist".to_string(),
                pushed_at: "2026-12-30T15:01:00Z".to_string(),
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
                    source_revision: 2,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        let pull = SyncEngine::pull_outbox(&db, Ecosystem::Ios, 0, 50, 1_000_000).unwrap();
        let wops: Vec<_> = pull.operations.iter().filter(|o| o.entity_type == "workout").collect();
        assert_eq!(wops.len(), 1, "H6b: superseded rev 1 must coalesce into rev 2");
        assert_eq!(wops[0].desired_revision, 2);
        assert_eq!(wops[0].components.len(), 2);
        assert!(wops[0].payload.get("reported_distance_m").and_then(|v| v.as_f64()) == Some(3200.0));

        // 2. H7b: Exact idempotent retry of attach_route rev 1 succeeds instead of 409 stale_route;
        //    conflicting GPS payload at rev 1 still fails with stale_route!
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
        assert!(conflicting.is_err(), "conflicting GPS payload at same revision must fail with stale_route");
    }

    #[test]
    fn round8_upsert_replay_unmaterialized_retract_and_parent_before_route_across_pages() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x66; 32])).unwrap();

        // 1. H6a: Partial upsert ACK replay (1 of 2 components) MUST be rejected; full replay MUST succeed.
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-upsert".to_string(),
                pushed_at: "2026-12-30T16:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r8-up".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R8 Run".to_string(),
                    start_time: "2026-12-30T15:00:00Z".to_string(),
                    end_time: "2026-12-30T15:20:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 1200,
                    active_duration_sec: 1200,
                    reported_distance_m: Some(2500.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        let p1 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, 0, 100, 1_000_000).unwrap();
        let wop = p1.operations.iter().find(|o| o.entity_type == "workout").unwrap();
        assert_eq!(wop.components.len(), 2);
        let full_upsert_ack = AckRequest {
            acks: vec![OutboxAckItem {
                outbox_seq: wop.seq,
                target_id: wop.target_id.clone(),
                applied_revision: wop.desired_revision,
                status: "synced".to_string(),
                components: wop
                    .components
                    .iter()
                    .enumerate()
                    .map(|(i, c)| ComponentAck {
                        component_kind: c.component_kind.clone(),
                        sync_identifier: c.sync_identifier.clone(),
                        destination_local_id: Some(format!("HK-UP-{i}")),
                    })
                    .collect(),
            }],
        };
        let a1 = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &full_upsert_ack).unwrap();
        assert_eq!((a1.applied, a1.ignored_stale), (1, 0));

        // Replaying only 1 of 2 upsert components MUST be rejected!
        let partial_upsert_replay = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: wop.seq,
                    target_id: wop.target_id.clone(),
                    applied_revision: wop.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: wop.components[0].component_kind.clone(),
                        sync_identifier: wop.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-UP-0".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!((partial_upsert_replay.applied, partial_upsert_replay.ignored_stale), (0, 1));

        // Full upsert replay succeeds idempotently!
        let full_upsert_replay = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &full_upsert_ack).unwrap();
        assert_eq!((full_upsert_replay.applied, full_upsert_replay.ignored_stale), (1, 0));

        // 2. H6b-1: Created and deleted before first pull -> retract has empty components and ACKs cleanly!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-ephemeral-create".to_string(),
                pushed_at: "2026-12-30T16:05:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-ephemeral".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                    is_indoor: false,
                    title: "Ephemeral Walk".to_string(),
                    start_time: "2026-12-30T15:30:00Z".to_string(),
                    end_time: "2026-12-30T15:40:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 600,
                    active_duration_sec: 600,
                    reported_distance_m: Some(800.0),
                    gps_distance_m: None,
                    active_calories_kcal: Some(45.0),
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-ephemeral-del".to_string(),
                pushed_at: "2026-12-30T16:06:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![],
                deletions: vec![PushDeletion {
                    entity_type: "workout".to_string(),
                    origin_record_id: "hc-ephemeral".to_string(),
                    classification: None,
                }],
            },
        )
        .unwrap();
        let p2 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, p1.next_seq, 100, 1_000_000).unwrap();
        let eret = p2.operations.iter().find(|o| o.op_kind == "retract").unwrap();
        assert!(
            eret.components.iter().all(|c| c.destination_local_id.is_none()),
            "never-materialized retract must report destination_local_id=None for all components"
        );
        let eack = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: eret.seq,
                    target_id: eret.target_id.clone(),
                    applied_revision: eret.desired_revision,
                    status: "retracted".to_string(),
                    components: eret
                        .components
                        .iter()
                        .map(|c| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: None,
                        })
                        .collect(),
                }],
            },
        )
        .unwrap();
        assert_eq!((eack.applied, eack.ignored_stale), (1, 0));

        // 3. H6b-2: Parent workout updated AFTER route across 100-item page boundary MUST still deliver workout BEFORE route!
        let mut db_page = Database::open_in_memory(&MasterKey::from_bytes([0x77; 32])).unwrap();
        SyncEngine::push_batch(
            &mut db_page,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-parent-v1".to_string(),
                pushed_at: "2026-12-30T17:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-paged-w".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "Paged Run".to_string(),
                    start_time: "2026-12-30T08:00:00Z".to_string(),
                    end_time: "2026-12-30T08:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: None,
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
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        // Add 99 filler step intervals so route lands at seq 101 and workout rev 2 lands at seq 102!
        let mut fillers = Vec::new();
        for i in 0..99 {
            let start = chrono::DateTime::from_timestamp(1_798_620_000 + i * 60, 0)
                .unwrap()
                .to_rfc3339();
            let end = chrono::DateTime::from_timestamp(1_798_620_000 + (i + 1) * 60, 0)
                .unwrap()
                .to_rfc3339();
            fillers.push(PushActivitySample {
                origin_record_id: format!("filler-step-{i}"),
                device_id: "fitbit_air".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: start,
                end_time: end,
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: Some(10),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            });
        }
        SyncEngine::push_batch(
            &mut db_page,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-fillers".to_string(),
                pushed_at: "2026-12-30T17:01:00Z".to_string(),
                activity_samples: fillers,
                workouts: vec![],
                deletions: vec![],
            },
        )
        .unwrap();

        SyncEngine::attach_route(
            &mut db_page,
            Ecosystem::Android,
            "hc-paged-w",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: vec![GpsPoint {
                    offset_sec: 0.0,
                    lat: 37.7749,
                    lon: -122.4194,
                    alt_m: Some(12.0),
                    horiz_acc_m: Some(5.0),
                    speed_mps: Some(3.0),
                }],
                elevation_gain_m: None,
            },
        )
        .unwrap();

        // Now update parent workout rev 2 -> emits higher seq than route!
        SyncEngine::push_batch(
            &mut db_page,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r8-parent-v2".to_string(),
                pushed_at: "2026-12-30T17:02:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-paged-w".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "Paged Run Updated".to_string(),
                    start_time: "2026-12-30T08:00:00Z".to_string(),
                    end_time: "2026-12-30T08:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: Some(3000.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::Complete,
                    route_revision: 1,
                    source_revision: 2,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        let page1 = SyncEngine::pull_outbox(&db_page, Ecosystem::Ios, 0, 100, 10_000_000).unwrap();
        let page2 = SyncEngine::pull_outbox(&db_page, Ecosystem::Ios, page1.next_seq, 100, 10_000_000).unwrap();
        let all_ops: Vec<_> = page1.operations.iter().chain(page2.operations.iter()).collect();
        let w_pos = all_ops.iter().position(|o| o.entity_type == "workout").expect("workout present");
        let r_pos = all_ops.iter().position(|o| o.entity_type == "route").expect("route present");
        assert!(w_pos < r_pos, "H6b: parent workout (pos {w_pos}) MUST precede route (pos {r_pos}) across pages");
        assert!(page1.operations.iter().any(|o| o.entity_type == "workout"), "parent workout arrives on page 1");
        assert!(page2.operations.iter().any(|o| o.entity_type == "route"), "route arrives on page 2 after parent");
    }

    #[test]
    fn round9_component_removal_replay_stale_nil_retract_and_reissued_route_ack() {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x88; 32])).unwrap();

        // 1. H6a: Workout rev 1 (workout + distance) -> ACK -> rev 2 removes distance -> ACK -> replay rev 2!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r9-w-r1".to_string(),
                pushed_at: "2026-12-30T18:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r9-rm".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R9 Remove Dist".to_string(),
                    start_time: "2026-12-30T17:00:00Z".to_string(),
                    end_time: "2026-12-30T17:20:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 1200,
                    active_duration_sec: 1200,
                    reported_distance_m: Some(2000.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let p1 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, 0, 100, 1_000_000).unwrap();
        let op1 = &p1.operations[0];
        assert_eq!(op1.components.len(), 2);
        let a1 = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: op1.seq,
                    target_id: op1.target_id.clone(),
                    applied_revision: op1.desired_revision,
                    status: "synced".to_string(),
                    components: op1
                        .components
                        .iter()
                        .enumerate()
                        .map(|(i, c)| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: Some(format!("HK-R9-{i}")),
                        })
                        .collect(),
                }],
            },
        )
        .unwrap();
        assert_eq!((a1.applied, a1.ignored_stale), (1, 0));

        // Update workout removing distance (rev 2 -> workout-only)
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r9-w-r2".to_string(),
                pushed_at: "2026-12-30T18:01:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r9-rm".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R9 Remove Dist".to_string(),
                    start_time: "2026-12-30T17:00:00Z".to_string(),
                    end_time: "2026-12-30T17:20:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 1200,
                    active_duration_sec: 1200,
                    reported_distance_m: None,
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::None,
                    route_revision: 0,
                    source_revision: 2,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let p2 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, p1.next_seq, 100, 1_000_000).unwrap();
        let op2 = &p2.operations[0];
        assert_eq!(op2.components.len(), 1);
        let r2_ack = AckRequest {
            acks: vec![OutboxAckItem {
                outbox_seq: op2.seq,
                target_id: op2.target_id.clone(),
                applied_revision: op2.desired_revision,
                status: "synced".to_string(),
                components: vec![ComponentAck {
                    component_kind: op2.components[0].component_kind.clone(),
                    sync_identifier: op2.components[0].sync_identifier.clone(),
                    destination_local_id: Some("HK-R9-0".to_string()),
                }],
            }],
        };
        let a2 = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &r2_ack).unwrap();
        assert_eq!((a2.applied, a2.ignored_stale), (1, 0));
        // Identical rev 2 replay MUST succeed!
        let a2_replay = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &r2_ack).unwrap();
        assert_eq!((a2_replay.applied, a2_replay.ignored_stale), (1, 0));

        // 2. H6b-1: Stale nil-UUID retract ACK after delayed upsert ACK MUST be rejected without mutating DB!
        SyncEngine::push_batch(
            &mut db,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r9-w-del".to_string(),
                pushed_at: "2026-12-30T18:02:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![],
                deletions: vec![PushDeletion {
                    entity_type: "workout".to_string(),
                    origin_record_id: "hc-r9-rm".to_string(),
                    classification: None,
                }],
            },
        )
        .unwrap();
        let p3 = SyncEngine::pull_outbox(&db, Ecosystem::Ios, p2.next_seq, 100, 1_000_000).unwrap();
        let rop = &p3.operations[0];
        let stale_nil_retract = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rop.seq,
                    target_id: rop.target_id.clone(),
                    applied_revision: rop.desired_revision,
                    status: "retracted".to_string(),
                    components: rop
                        .components
                        .iter()
                        .map(|c| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: None,
                        })
                        .collect(),
                }],
            },
        )
        .unwrap();
        assert_eq!((stale_nil_retract.applied, stale_nil_retract.ignored_stale), (0, 1));
        let still_live: i64 = db
            .conn()
            .query_row(
                "SELECT count(*) FROM mirror_components WHERE target_id = ?1 AND is_deleted = 0",
                [&rop.target_id],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(still_live, 2, "H6b-1: stale nil-UUID retract must leave materialized mirrors live");

        // 3. H6b-2: Delayed original route ACK (seq 101) + updated parent ACK (seq 102) + reissued route ACK (seq 103)
        //    MUST ALL succeed cleanly and allow production cursor advancement!
        let mut db_r = Database::open_in_memory(&MasterKey::from_bytes([0x99; 32])).unwrap();
        SyncEngine::push_batch(
            &mut db_r,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r9-rt-w1".to_string(),
                pushed_at: "2026-12-30T19:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r9-rt".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R9 Route Reissue".to_string(),
                    start_time: "2026-12-30T18:00:00Z".to_string(),
                    end_time: "2026-12-30T18:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: None,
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
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let attach = SyncEngine::attach_route(
            &mut db_r,
            Ecosystem::Android,
            "hc-r9-rt",
            &RouteAttachRequest {
                route_revision: 1,
                gps_points: vec![GpsPoint {
                    offset_sec: 0.0,
                    lat: 37.7749,
                    lon: -122.4194,
                    alt_m: Some(12.0),
                    horiz_acc_m: Some(5.0),
                    speed_mps: Some(3.0),
                }],
                elevation_gain_m: None,
            },
        )
        .unwrap();
        let orig_route_seq = attach.emitted_route_outbox_seq.unwrap();
        let orig_pull = SyncEngine::pull_outbox(&db_r, Ecosystem::Ios, 0, 100, 1_000_000).unwrap();
        let orig_route_op = orig_pull.operations.iter().find(|o| o.seq == orig_route_seq).unwrap();

        // Update parent workout BEFORE delayed ACK for orig_route_seq arrives -> reissues route at seq > parent_seq!
        SyncEngine::push_batch(
            &mut db_r,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r9-rt-w2".to_string(),
                pushed_at: "2026-12-30T19:01:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r9-rt".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R9 Route Reissue v2".to_string(),
                    start_time: "2026-12-30T18:00:00Z".to_string(),
                    end_time: "2026-12-30T18:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: Some(2500.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::Complete,
                    route_revision: 1,
                    source_revision: 2,
                    hr_samples: vec![],
                    gps_points: vec![],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();

        // Now delayed ACK for original route seq arrives!
        let delayed_orig = SyncEngine::ack_outbox(
            &mut db_r,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: orig_route_op.seq,
                    target_id: orig_route_op.target_id.clone(),
                    applied_revision: orig_route_op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: "route".to_string(),
                        sync_identifier: orig_route_op.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-RT-1".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!((delayed_orig.applied, delayed_orig.ignored_stale), (1, 0));

        // Pull next batch -> gets updated parent AND reissued route seq!
        let next_pull = SyncEngine::pull_outbox(&db_r, Ecosystem::Ios, orig_route_seq, 100, 1_000_000).unwrap();
        let parent_op = next_pull.operations.iter().find(|o| o.entity_type == "workout").unwrap();
        let reissued_route_op = next_pull.operations.iter().find(|o| o.entity_type == "route").unwrap();
        assert!(reissued_route_op.seq > parent_op.seq);

        let reissued_acks = AckRequest {
            acks: vec![
                OutboxAckItem {
                    outbox_seq: parent_op.seq,
                    target_id: parent_op.target_id.clone(),
                    applied_revision: parent_op.desired_revision,
                    status: "synced".to_string(),
                    components: parent_op
                        .components
                        .iter()
                        .enumerate()
                        .map(|(i, c)| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: Some(format!("HK-P-{i}")),
                        })
                        .collect(),
                },
                OutboxAckItem {
                    outbox_seq: reissued_route_op.seq,
                    target_id: reissued_route_op.target_id.clone(),
                    applied_revision: reissued_route_op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: "route".to_string(),
                        sync_identifier: reissued_route_op.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-RT-1".to_string()),
                    }],
                },
            ],
        };
        let r_res = SyncEngine::ack_outbox(&mut db_r, "iphone_duo", Ecosystem::Ios, &reissued_acks).unwrap();
        assert_eq!((r_res.applied, r_res.ignored_stale), (2, 0));
        // Retry of reissued route ACK also succeeds idempotently!
        let r_retry = SyncEngine::ack_outbox(&mut db_r, "iphone_duo", Ecosystem::Ios, &reissued_acks).unwrap();
        assert_eq!((r_retry.applied, r_retry.ignored_stale), (2, 0));

        // 4. H6b-2 (Round 10): Reissued route ACK with a DIVERGENT UUID (`HK-RT-CHANGED != HK-RT-1`) MUST be rejected!
        let divergent_route_ack = SyncEngine::ack_outbox(
            &mut db_r,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: reissued_route_op.seq,
                    target_id: reissued_route_op.target_id.clone(),
                    applied_revision: reissued_route_op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: "route".to_string(),
                        sync_identifier: reissued_route_op.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-RT-CHANGED".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!((divergent_route_ack.applied, divergent_route_ack.ignored_stale), (0, 1));

        // 5. H6a (Round 10): Valid rev 3 retraction of `hc-r9-rm` MUST NOT break identical historical rev 2 replay!
        let valid_r3_retract = SyncEngine::ack_outbox(
            &mut db,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rop.seq,
                    target_id: rop.target_id.clone(),
                    applied_revision: rop.desired_revision,
                    status: "retracted".to_string(),
                    components: rop
                        .components
                        .iter()
                        .map(|c| ComponentAck {
                            component_kind: c.component_kind.clone(),
                            sync_identifier: c.sync_identifier.clone(),
                            destination_local_id: c.destination_local_id.clone(),
                        })
                        .collect(),
                }],
            },
        )
        .unwrap();
        assert_eq!((valid_r3_retract.applied, valid_r3_retract.ignored_stale), (1, 0));

        // Replay identical rev 2 ACK AFTER rev 3 retraction -> MUST STILL succeed via immutable outbox payload!
        let a2_after_retract = SyncEngine::ack_outbox(&mut db, "iphone_duo", Ecosystem::Ios, &r2_ack).unwrap();
        assert_eq!(
            (a2_after_retract.applied, a2_after_retract.ignored_stale),
            (1, 0),
            "H6a: rev 2 replay after rev 3 retraction must remain valid"
        );

        // 6. H6 (Round 11): Duplicate `sync_identifier` with conflicting UUIDs ([A, B]) MUST be rejected
        //    on BOTH equivalent upsert replay AND initial retraction without mutating stored UUID A!
        let dup_upsert_replay = SyncEngine::ack_outbox(
            &mut db_r,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: reissued_route_op.seq,
                    target_id: reissued_route_op.target_id.clone(),
                    applied_revision: reissued_route_op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![
                        ComponentAck {
                            component_kind: "route".to_string(),
                            sync_identifier: reissued_route_op.components[0].sync_identifier.clone(),
                            destination_local_id: Some("HK-RT-1".to_string()),
                        },
                        ComponentAck {
                            component_kind: "route".to_string(),
                            sync_identifier: reissued_route_op.components[0].sync_identifier.clone(),
                            destination_local_id: Some("HK-RT-CONFLICT".to_string()),
                        },
                    ],
                }],
            },
        )
        .unwrap();
        assert_eq!((dup_upsert_replay.applied, dup_upsert_replay.ignored_stale), (0, 1));

        // Genuine route revision 2 with updated GPS coordinates advances desired_revision -> 2 and updates UUID cleanly!
        let attach2 = SyncEngine::attach_route(
            &mut db_r,
            Ecosystem::Android,
            "hc-r9-rt",
            &RouteAttachRequest {
                route_revision: 2,
                gps_points: vec![
                    GpsPoint {
                        offset_sec: 0.0,
                        lat: 37.7751,
                        lon: -122.4190,
                        alt_m: Some(15.0),
                        horiz_acc_m: Some(4.0),
                        speed_mps: Some(3.2),
                    },
                    GpsPoint {
                        offset_sec: 10.0,
                        lat: 37.7755,
                        lon: -122.4185,
                        alt_m: Some(16.0),
                        horiz_acc_m: Some(4.0),
                        speed_mps: Some(3.3),
                    },
                ],
                elevation_gain_m: Some(12.0),
            },
        )
        .unwrap();
        assert_eq!(attach2.route_revision, 2);
        let p_rt2 = SyncEngine::pull_outbox(&db_r, Ecosystem::Ios, reissued_route_op.seq, 100, 1_000_000).unwrap();
        let rt2_op = p_rt2.operations.iter().find(|o| o.entity_type == "route").unwrap();
        assert_eq!(rt2_op.desired_revision, 2);
        let rt2_ack = SyncEngine::ack_outbox(
            &mut db_r,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rt2_op.seq,
                    target_id: rt2_op.target_id.clone(),
                    applied_revision: rt2_op.desired_revision,
                    status: "synced".to_string(),
                    components: vec![ComponentAck {
                        component_kind: "route".to_string(),
                        sync_identifier: rt2_op.components[0].sync_identifier.clone(),
                        destination_local_id: Some("HK-RT-2".to_string()),
                    }],
                }],
            },
        )
        .unwrap();
        assert_eq!((rt2_ack.applied, rt2_ack.ignored_stale), (1, 0));

        // Now delete workout -> try initial retraction with duplicate sync_identifier ([HK-RT-2, HK-RT-CONFLICT]) -> REJECTED!
        SyncEngine::push_batch(
            &mut db_r,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r11-rt-del".to_string(),
                pushed_at: "2026-12-30T19:05:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![],
                deletions: vec![PushDeletion {
                    entity_type: "workout".to_string(),
                    origin_record_id: "hc-r9-rt".to_string(),
                    classification: None,
                }],
            },
        )
        .unwrap();
        let p_rt_del = SyncEngine::pull_outbox(&db_r, Ecosystem::Ios, rt2_op.seq, 100, 1_000_000).unwrap();
        let rt_del_op = p_rt_del
            .operations
            .iter()
            .find(|o| o.entity_type == "route" && o.op_kind == "retract")
            .unwrap();
        let dup_retract = SyncEngine::ack_outbox(
            &mut db_r,
            "iphone_duo",
            Ecosystem::Ios,
            &AckRequest {
                acks: vec![OutboxAckItem {
                    outbox_seq: rt_del_op.seq,
                    target_id: rt_del_op.target_id.clone(),
                    applied_revision: rt_del_op.desired_revision,
                    status: "retracted".to_string(),
                    components: vec![
                        ComponentAck {
                            component_kind: "route".to_string(),
                            sync_identifier: rt_del_op.components[0].sync_identifier.clone(),
                            destination_local_id: Some("HK-RT-2".to_string()),
                        },
                        ComponentAck {
                            component_kind: "route".to_string(),
                            sync_identifier: rt_del_op.components[0].sync_identifier.clone(),
                            destination_local_id: Some("HK-RT-CONFLICT".to_string()),
                        },
                    ],
                }],
            },
        )
        .unwrap();
        assert_eq!((dup_retract.applied, dup_retract.ignored_stale), (0, 1));
        let stored_rt_uuid: String = db_r
            .conn()
            .query_row(
                "SELECT destination_local_id FROM mirror_components WHERE target_id = ?1",
                [&rt_del_op.target_id],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(stored_rt_uuid, "HK-RT-2", "rejected duplicate retract must never overwrite stored UUID");

        // 7. H6-A (Round 13): Changed non-empty GPS at unchanged source `route_revision = 1` MUST strictly
        //    increment both `route_revision` and `desired_revision` on the emitted route outbox operation!
        let mut db_gps = Database::open_in_memory(&MasterKey::from_bytes([0xaa; 32])).unwrap();
        SyncEngine::push_batch(
            &mut db_gps,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r13-gps-v1".to_string(),
                pushed_at: "2026-12-30T20:00:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r13-gps".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R13 GPS Run".to_string(),
                    start_time: "2026-12-30T19:00:00Z".to_string(),
                    end_time: "2026-12-30T19:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: Some(2500.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::Complete,
                    route_revision: 1,
                    source_revision: 1,
                    hr_samples: vec![],
                    gps_points: vec![GpsPoint {
                        offset_sec: 0.0,
                        lat: 37.7700,
                        lon: -122.4100,
                        alt_m: Some(10.0),
                        horiz_acc_m: Some(5.0),
                        speed_mps: Some(3.0),
                    }],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let g1 = SyncEngine::pull_outbox(&db_gps, Ecosystem::Ios, 0, 100, 1_000_000).unwrap();
        let gr1 = g1.operations.iter().find(|o| o.entity_type == "route").unwrap();
        assert_eq!(gr1.desired_revision, 1);
        assert_eq!(gr1.payload["route_revision"].as_i64(), Some(1));

        // Push changed GPS coordinates while Android still reports `route_revision: 1`!
        SyncEngine::push_batch(
            &mut db_gps,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r13-gps-v2".to_string(),
                pushed_at: "2026-12-30T20:01:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r13-gps".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R13 GPS Run".to_string(),
                    start_time: "2026-12-30T19:00:00Z".to_string(),
                    end_time: "2026-12-30T19:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: Some(2500.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::Complete,
                    route_revision: 1,
                    source_revision: 2,
                    hr_samples: vec![],
                    gps_points: vec![GpsPoint {
                        offset_sec: 0.0,
                        lat: 37.7850,
                        lon: -122.4250,
                        alt_m: Some(15.0),
                        horiz_acc_m: Some(4.0),
                        speed_mps: Some(3.4),
                    }],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let g2 = SyncEngine::pull_outbox(&db_gps, Ecosystem::Ios, g1.next_seq, 100, 1_000_000).unwrap();
        let gr2 = g2.operations.iter().find(|o| o.entity_type == "route").unwrap();
        assert_eq!(gr2.desired_revision, 2, "H6-A: changed GPS must strictly increment desired_revision");
        assert_eq!(
            gr2.payload["route_revision"].as_i64(),
            Some(2),
            "H6-A: changed GPS at unchanged source route_revision must strictly increment route_revision"
        );

        // Push a THIRD distinct GPS update (C) while Android still reports `route_revision: 1`!
        SyncEngine::push_batch(
            &mut db_gps,
            "pixel_phone",
            Ecosystem::Android,
            &PushBatchRequest {
                batch_id: "r14-gps-v3".to_string(),
                pushed_at: "2026-12-30T20:02:00Z".to_string(),
                activity_samples: vec![],
                workouts: vec![PushWorkout {
                    origin_record_id: "hc-r13-gps".to_string(),
                    device_id: "fitbit_air".to_string(),
                    raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                    is_indoor: false,
                    title: "R13 GPS Run".to_string(),
                    start_time: "2026-12-30T19:00:00Z".to_string(),
                    end_time: "2026-12-30T19:15:00Z".to_string(),
                    start_zone_offset_sec: 0,
                    end_zone_offset_sec: 0,
                    elapsed_duration_sec: 900,
                    active_duration_sec: 900,
                    reported_distance_m: Some(2500.0),
                    gps_distance_m: None,
                    active_calories_kcal: None,
                    total_calories_kcal: None,
                    avg_hr_bpm: None,
                    max_hr_bpm: None,
                    elevation_gain_m: None,
                    route_status: RouteStatus::Complete,
                    route_revision: 1,
                    source_revision: 3,
                    hr_samples: vec![],
                    gps_points: vec![GpsPoint {
                        offset_sec: 0.0,
                        lat: 37.7999,
                        lon: -122.4399,
                        alt_m: Some(22.0),
                        horiz_acc_m: Some(3.0),
                        speed_mps: Some(3.8),
                    }],
                    pause_intervals: vec![],
                }],
                deletions: vec![],
            },
        )
        .unwrap();
        let g3 = SyncEngine::pull_outbox(&db_gps, Ecosystem::Ios, g2.next_seq, 100, 1_000_000).unwrap();
        let gr3 = g3.operations.iter().find(|o| o.entity_type == "route").expect("3rd GPS update must emit route");
        assert_eq!(gr3.desired_revision, 3, "H6-A: 3rd changed GPS update must emit desired_revision=3");
        assert_eq!(gr3.payload["route_revision"].as_i64(), Some(3), "H6-A: 3rd changed GPS update must emit route_revision=3");
    }
}

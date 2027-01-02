use super::{activity, local, Dirty, Writer};
use crate::{
    canonical_triage::map_sleep_stage_kind, dedupe_bridge::load_dedupe_snapshot_on_conn,
    health_summary::*,
};
use anyhow::Result;
use chrono::{Days, NaiveDate};
use hearth_dedupe::{reconcile_sleep_sessions, DevicePriorityPolicy, EngineStateSnapshot};
use rusqlite::params;
use serde_json::{json, Value};
use std::collections::BTreeMap;

#[derive(Default)]
struct Input {
    night: Option<SleepEntryInput>,
    hrv: Vec<HrvSampleInput>,
    resting: Vec<RestingHrSampleInput>,
    workouts: Vec<CanonicalWorkoutSummaryInput>,
    counts: BTreeMap<String, usize>,
    activity: Option<activity::Activity>,
}
type History = BTreeMap<NaiveDate, Input>;

fn nights(w: &Writer<'_>, state: &EngineStateSnapshot, now: i64, h: &mut History) -> Result<()> {
    let mut candidates = Vec::new();
    for s in state.sleep_sessions.values() {
        if s.end_ms > now || s.asleep_duration_ms > s.end_ms.saturating_sub(s.start_ms) {
            continue;
        }
        let wake = local(w.zone, s.end_ms)?;
        if qualifies_at_wake(s.asleep_duration_ms, wake.time()) {
            candidates.push(s.clone());
        }
    }
    for n in reconcile_sleep_sessions(&candidates, &state.policy) {
        let date = local(w.zone, n.end_ms)?.date_naive();
        let mut stages = n
            .stages
            .into_iter()
            .filter(|s| s.end_ms > s.start_ms)
            .map(|s| SleepStageSegmentInput {
                start_ms: s.start_ms,
                end_ms: s.end_ms,
                stage: map_sleep_stage_kind(s.stage),
            })
            .collect::<Vec<_>>();
        stages.sort_by_key(|s| (s.start_ms, s.end_ms, format!("{:?}", s.stage)));
        let entry = SleepEntryInput {
            sleep_date: date,
            start_ms: n.start_ms,
            end_ms: n.end_ms,
            asleep_duration_ms: n.asleep_duration_ms,
            in_bed_duration_ms: n.in_bed_duration_ms,
            stages,
            source_label: n.winner_key.stable_key(),
        };
        let slot = &mut h.entry(date).or_default().night;
        let rank = |e: &SleepEntryInput| {
            (
                std::cmp::Reverse(e.asleep_duration_ms),
                e.stages.is_empty(),
                e.start_ms,
                e.source_label.clone(),
            )
        };
        if slot.as_ref().is_none_or(|other| rank(&entry) < rank(other)) {
            *slot = Some(entry);
        }
    }
    Ok(())
}

fn observations(
    w: &Writer<'_>,
    h: &mut History,
    first: Option<NaiveDate>,
    last: Option<NaiveDate>,
) -> Result<()> {
    let start = first
        .map(|d| {
            (d - Days::new(1))
                .and_hms_opt(0, 0, 0)
                .unwrap()
                .and_utc()
                .timestamp_millis()
        })
        .unwrap_or(i64::MIN);
    let end = last
        .map(|d| {
            (d + Days::new(2))
                .and_hms_opt(0, 0, 0)
                .unwrap()
                .and_utc()
                .timestamp_millis()
        })
        .unwrap_or(i64::MAX);
    let mut stmt=w.conn.prepare("SELECT recorded_at_ms,device_id,device_kind,method,value_ms,origin_record_id,ecosystem FROM raw_hrv_samples
        WHERE is_deleted=0 AND recorded_at_ms>=?1 AND recorded_at_ms<?2
        UNION ALL SELECT recorded_at_ms,device_id,device_kind,NULL,bpm,origin_record_id,ecosystem FROM raw_rhr_samples
        WHERE is_deleted=0 AND recorded_at_ms>=?1 AND recorded_at_ms<?2 ORDER BY 1,2,4,6,7")?;
    let mut rows = stmt.query(params![start, end])?;
    while let Some(r) = rows.next()? {
        let t = r.get(0)?;
        let date = local(w.zone, t)?.date_naive();
        let device_id = r.get(1)?;
        let device_kind = HealthDeviceKind::parse_lossy(&r.get::<_, String>(2)?);
        let v: f64 = r.get(4)?;
        if !v.is_finite() || v <= 0. {
            continue;
        }
        let entry = h.entry(date).or_default();
        if let Some(method) = r.get::<_, Option<String>>(3)? {
            entry.hrv.push(HrvSampleInput {
                recorded_date: date,
                recorded_at_ms: t,
                device_id,
                device_kind,
                method,
                value_ms: v,
                source_label: None,
            });
        } else {
            entry.resting.push(RestingHrSampleInput {
                recorded_date: date,
                recorded_at_ms: t,
                device_id,
                device_kind,
                bpm: v,
                source_label: None,
            });
        }
    }
    Ok(())
}

fn workouts(
    w: &Writer<'_>,
    h: &mut History,
    first: Option<NaiveDate>,
    last: Option<NaiveDate>,
) -> Result<()> {
    let mut stmt=w.conn.prepare("SELECT reporting_date,id,data_json FROM canonical_v1_records WHERE kind='workout' AND valid_to IS NULL AND data_json IS NOT NULL
        AND reporting_date BETWEEN coalesce(?1,'') AND coalesce(?2,'9999-12-31') ORDER BY reporting_date,id")?;
    let mut rows = stmt.query(params![first, last])?;
    while let Some(r) = rows.next()? {
        let date = r.get(0)?;
        let entry = h.entry(date).or_default();
        let v: Value = serde_json::from_str(&r.get::<_, String>(2)?)?;
        for s in v["sources"].as_array().into_iter().flatten() {
            *entry
                .counts
                .entry(s["ecosystem"].as_str().unwrap_or_default().to_owned())
                .or_default() += 1;
        }
        entry.workouts.push(CanonicalWorkoutSummaryInput {
            canonical_id: r.get(1)?,
            date,
            title: None,
            subtype: String::new(),
            duration_ms: serde_json::from_value(v["active_ms"].clone())?,
            review_effort: serde_json::from_value(v["effort"].clone())?,
            source_label: String::new(),
        });
    }
    Ok(())
}

fn sleep_data(night: Option<&SleepEntryInput>) -> Value {
    night
        .map(|n| {
            json!({"start_ms":n.start_ms,"end_ms":n.end_ms,"asleep_ms":n.asleep_duration_ms,
        "ecosystem":n.source_label.split(':').next(),"stages":n.stages})
        })
        .unwrap_or(Value::Null)
}

fn summary(
    h: &History,
    date: NaiveDate,
    policy: &DevicePriorityPolicy,
    goal: f64,
) -> Option<Value> {
    let day = h.get(&date)?;
    let mut input = HealthSummaryInput {
        config: HealthSummaryConfig {
            sleep_goal_hours: goal,
        },
        policy: WatchPriorityPolicy {
            versions: policy
                .versions
                .iter()
                .map(|v| WatchPriorityPolicyVersion {
                    version: v.version,
                    effective_from_ms: v.effective_from_ms,
                    primary_watch_device_id: v.primary_watch_device_id.clone(),
                })
                .collect(),
        },
        canonical_workouts: day.workouts.clone(),
        ..Default::default()
    };
    for (_, prior) in h.range((date - Days::new(BASELINE_WINDOW_DAYS as u64))..=date) {
        input.hrv_samples.extend_from_slice(&prior.hrv);
        input.resting_hr_samples.extend_from_slice(&prior.resting);
        input.sleep_entries.extend(prior.night.iter().cloned());
    }
    if let Some(a) = &day.activity {
        input.daily_activity.push(DailyActivityInput {
            date,
            steps: a.steps,
            distance_meters: a.distance,
            active_energy_kcal: a.energy,
            sources: Vec::new(),
        });
    }
    let s = compute_with_sleep_filter(date, &input, |_| true);
    let sleep = sleep_data(day.night.as_ref());
    let efforts = day
        .workouts
        .iter()
        .map(|x| json!({"id":x.canonical_id,"effort":x.review_effort}))
        .collect::<Vec<_>>();
    let milli = |x: f64| (x * 1000.).round() as i64;
    Some(json!({"date":date,"steps":s.daily_activity.steps,
        "distance_mm":s.daily_activity.distance_meters.map(milli),"active_energy_mkcal":s.daily_activity.active_energy_kcal.map(milli),
        "sleep":sleep,"hrv_milli_ms":s.hrv.selected.as_ref().map(|x|milli(x.value_ms)),
        "hrv_method":s.hrv.selected.map(|x|x.method),"rhr_milli_bpm":s.resting_hr.latest_bpm.map(milli),
        "readiness":s.readiness.score.map(|v|v.round() as i64),"strain_milli":s.strain.daily_load.map(milli),
        "workout_efforts":efforts,"source_counts":day.counts}))
}

pub(super) fn project(w: &Writer<'_>, dirty: &mut Dirty, now: i64) -> Result<()> {
    let state = load_dedupe_snapshot_on_conn(w.conn)?;
    let mut h = History::new();
    nights(w, &state, now, &mut h)?;
    // A newly completed or deleted member may change the winner of a
    // connected component on another wake date. Compare the selected inputs.
    if dirty.all {
        let mut stmt=w.conn.prepare("SELECT reporting_date FROM canonical_v1_records WHERE kind='day' AND valid_to IS NULL AND data_json IS NOT NULL")?;
        dirty.dates.extend(
            stmt.query_map([], |r| r.get::<_, NaiveDate>(0))?
                .collect::<rusqlite::Result<Vec<_>>>()?,
        );
    } else if dirty.families.contains("sleep") {
        let mut stmt=w.conn.prepare("SELECT reporting_date,json_extract(data_json,'$.sleep') FROM canonical_v1_records WHERE kind='day' AND valid_to IS NULL AND json_type(data_json,'$.sleep')='object'")?;
        let mut old = stmt
            .query_map([], |r| {
                Ok((r.get::<_, NaiveDate>(0)?, r.get::<_, String>(1)?))
            })?
            .collect::<rusqlite::Result<BTreeMap<_, _>>>()?;
        for (&date, day) in &h {
            if old.remove(&date).as_deref() != Some(&sleep_data(day.night.as_ref()).to_string()) {
                dirty
                    .dates
                    .extend(date.iter_days().take(BASELINE_WINDOW_DAYS as usize + 1));
            }
        }
        for date in old.keys() {
            dirty
                .dates
                .extend(date.iter_days().take(BASELINE_WINDOW_DAYS as usize + 1));
        }
    }
    let first = dirty
        .dates
        .first()
        .filter(|_| !dirty.all)
        .map(|d| *d - Days::new(BASELINE_WINDOW_DAYS as u64));
    let last = dirty.dates.last().filter(|_| !dirty.all).copied();
    observations(w, &mut h, first, last)?;
    workouts(w, &mut h, first, last)?;
    for (date, a) in activity::read(w, dirty, &state.policy)? {
        h.entry(date).or_default().activity = Some(a);
    }
    if dirty.all {
        dirty.dates.extend(h.keys().copied());
    }
    let goal = crate::workout_effort::preference(w.conn, "sleep_goal_minutes")?
        .filter(|minutes| (360..=600).contains(minutes))
        .unwrap_or(480) as f64
        / 60.;
    for &date in &dirty.dates {
        let value = summary(&h, date, &state.policy, goal);
        w.put("day", &date.to_string(), Some(date), value.as_ref(), None)?;
    }
    Ok(())
}

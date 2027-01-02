use super::{local, Dirty, Writer};
use crate::{canonical_triage::load_engine_on_conn, workout_effort as effort};
use anyhow::Result;
use chrono::{DateTime, Days, NaiveDate};
use hearth_dedupe::{CanonicalWorkout, Ecosystem, EngineStateSnapshot, RecordKey, TriageAction};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};

fn platform(key: &RecordKey) -> &'static str {
    match key.ecosystem {
        Ecosystem::AppleHealth => "ios",
        Ecosystem::HealthConnect => "android",
        Ecosystem::HearthFit => "hearth_fit",
    }
}

pub(super) fn ecosystem(platform: &str) -> &'static str {
    match platform {
        "ios" => "apple_health",
        "android" => "health_connect",
        _ => "hearth_fit",
    }
}

fn ms(s: &str) -> Option<i64> {
    DateTime::parse_from_rfc3339(s)
        .ok()
        .map(|d| d.timestamp_millis())
}

#[derive(Default)]
pub(crate) struct Heart {
    // Tie-break independent of insertion order, including stream vs raw data.
    points: BTreeMap<i64, (&'static str, String, f64)>,
}
impl Heart {
    fn add(&mut self, c: &CanonicalWorkout, t: i64, eco: &'static str, id: &str, bpm: f64) {
        if !(c.start_ms..c.end_ms).contains(&t) || !(30.0..=260.0).contains(&bpm) {
            return;
        }
        let candidate = (eco, id.to_owned(), bpm);
        let entry = self.points.entry(t).or_insert_with(|| candidate.clone());
        if candidate < *entry {
            *entry = candidate;
        }
    }

    pub(crate) fn stream(
        &mut self,
        c: &CanonicalWorkout,
        key: &RecordKey,
        start_ms: i64,
        raw: &str,
    ) {
        for point in serde_json::from_str::<Vec<Value>>(raw).unwrap_or_default() {
            let t = point["offset_sec"]
                .as_f64()
                .map(|s| start_ms.saturating_add((s * 1000.).round() as i64))
                .or_else(|| point["t"].as_str().and_then(ms));
            if let (Some(t), Some(bpm)) = (t, point["bpm"].as_f64()) {
                self.add(c, t, key.ecosystem.as_str(), &key.origin_record_id, bpm);
            }
        }
    }

    #[cfg(any(test, feature = "analytics-v2"))]
    pub(crate) fn series(&self, start: i64) -> Vec<(f64, f64)> {
        self.points
            .iter()
            .map(|(&t, (_, _, bpm))| ((t - start) as f64 / 1000., *bpm))
            .collect()
    }

    pub(crate) fn collect(&mut self, conn: &Connection, c: &CanonicalWorkout) -> Result<()> {
        let a = DateTime::from_timestamp_millis(c.start_ms)
            .unwrap()
            .date_naive()
            - Days::new(1);
        let b = DateTime::from_timestamp_millis(c.end_ms)
            .unwrap()
            .date_naive()
            + Days::new(2);
        // The indexed string bounds include legacy offset timestamps. Filter
        // exact instants below so unrelated workouts cannot donate linked HR.
        let mut stmt=conn.prepare_cached("SELECT sample_time,ecosystem,origin_record_id,bpm,workout_origin_id FROM raw_hr_samples
            WHERE is_deleted=0 AND sample_time>=?1 AND sample_time<?2")?;
        let mut rows = stmt.query(params![a, b])?;
        while let Some(r) = rows.next()? {
            let Some(t) = ms(&r.get::<_, String>(0)?) else {
                continue;
            };
            let eco = ecosystem(&r.get::<_, String>(1)?);
            if let Some(link) = r.get::<_, Option<String>>(4)?.filter(|s| !s.is_empty()) {
                if !c
                    .source_keys
                    .iter()
                    .any(|k| k.ecosystem.as_str() == eco && k.origin_record_id == link)
                {
                    continue;
                }
            }
            self.add(c, t, eco, &r.get::<_, String>(2)?, r.get(3)?);
        }
        Ok(())
    }

    pub(crate) fn summary(&self, c: &CanonicalWorkout, max_hr: u16) -> (Value, [f64; 5]) {
        let mut sources = BTreeSet::new();
        let mut zones = [0.; 5];
        let mut sum = 0.;
        let mut peak = 0_f64;
        let mut points = self.points.iter().peekable();
        while let Some((&t, (eco, _, bpm))) = points.next() {
            sum += bpm;
            peak = peak.max(*bpm);
            sources.insert(*eco);
            let next = points.peek().map_or(c.end_ms, |(&time, _)| time);
            zones[usize::from(effort::zone(*bpm, max_hr) - 1)] += (next - t) as f64 / 1000.;
        }
        let n = self.points.len();
        let (avg, high) = if n > 0 {
            (Some(sum / n as f64), Some(peak))
        } else {
            let mut metric = |m: &hearth_dedupe::AttributedValue<f64>| {
                if !(30.0..=260.0).contains(&m.value) {
                    return None;
                }
                sources.insert(m.source_key.ecosystem.as_str());
                Some(m.value)
            };
            (
                c.avg_hr_bpm.as_ref().and_then(&mut metric),
                c.max_hr_bpm.as_ref().and_then(metric),
            )
        };
        (
            json!({"sample_count":n,"mean_bpm":avg.map(|v|v.round() as i64),
            "peak_bpm":high.map(|v|v.round() as i64),"ecosystems":sources}),
            zones,
        )
    }
}

fn workout(
    conn: &Connection,
    c: &CanonicalWorkout,
    state: &EngineStateSnapshot,
    date: NaiveDate,
    max_hr: u16,
) -> Result<Value> {
    let mut active = c.duration_ms;
    let mut sources = Vec::new();
    let mut heart = Heart::default();
    let mut training = None;
    let mut keys = c.source_keys.clone();
    keys.sort_by_key(RecordKey::stable_key);
    for key in &keys {
        let record = &state.source_records[key];
        sources.push(json!({"ecosystem":key.ecosystem.as_str(),"origin_record_id":key.origin_record_id,
            "device_id":record.attribution.device_id.as_deref().unwrap_or_default(),"revision":record.revision}));
        if key.ecosystem == Ecosystem::HearthFit {
            let sets = training.get_or_insert_with(Vec::new);
            let mut stmt=conn.prepare_cached("SELECT reps,load,is_warmup,reps_in_reserve FROM training_sets WHERE workout_id=?1 AND is_deleted=0 ORDER BY completed_index,id")?;
            for set in stmt.query_map([&key.origin_record_id], |r| {
                Ok(effort::Set {
                    reps: r.get(0)?,
                    load: r.get(1)?,
                    warmup: r.get(2)?,
                    rir: r.get(3)?,
                })
            })? {
                sets.push(set?);
            }
            continue;
        }
        let details:Option<(i64,Option<String>)>=conn.prepare_cached("SELECT w.active_duration_sec,s.hr_samples_json
            FROM raw_workouts w LEFT JOIN workout_streams s ON s.workout_id=w.id WHERE w.ecosystem=?1 AND w.origin_record_id=?2 AND w.is_deleted=0")?
            .query_row(params![platform(key),key.origin_record_id],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
        if let Some((duration, raw)) = details {
            if key == &c.primary_key && duration > 0 {
                active = duration.saturating_mul(1000).min(c.duration_ms);
            }
            if let Some(raw) = raw {
                heart.stream(c, key, record.start_ms, &raw);
            }
        }
    }
    heart.collect(conn, c)?;
    let (hr, zones) = heart.summary(c, max_hr);
    let mut reviews = c.attached_reviews.iter().collect::<Vec<_>>();
    reviews.sort_by_key(|r| &r.review_id);
    let review = reviews
        .iter()
        .find_map(|r| r.effort.filter(|v| (1..=10).contains(v)));
    let (rating, method) = effort::rate(c, active, review, zones, max_hr, training.as_deref());
    let mut sets = c.attached_sets.iter().collect::<Vec<_>>();
    sets.sort_by_key(|s| &s.set_id);
    let sets = sets
        .iter()
        .map(|s| {
            json!({"id":s.set_id,"exercise":s.exercise,"reps":s.reps,
        "weight_g":s.weight_kg.map(|kg|(kg*1000.).round() as i64)})
        })
        .collect::<Vec<_>>();
    let scaled = |v: &hearth_dedupe::AttributedValue<f64>| (v.value * 1000.).round() as i64;
    Ok(
        json!({"date":date,"start_ms":c.start_ms,"end_ms":c.end_ms,"active_ms":active,
        "title":c.title,"subtype":c.subtype,"sources":sources,"sets":sets,
        "review_ids":reviews.iter().map(|r|&r.review_id).collect::<Vec<_>>(),
        "effort":rating,"effort_method":method,"hr":hr,
        "distance_mm":c.distance_meters.as_ref().map(scaled),"active_energy_mkcal":c.active_energy_kcal.as_ref().map(scaled)}),
    )
}

pub(super) fn project(w: &Writer<'_>, dirty: &mut Dirty) -> Result<()> {
    let conn = w.conn;
    let full = dirty.all || dirty.families.contains("workouts");
    let mut counts = BTreeMap::<String, usize>::new();
    let mut devices =
        conn.prepare("SELECT DISTINCT ecosystem FROM devices WHERE revoked_at IS NULL")?;
    for eco in devices.query_map([], |r| r.get::<_, String>(0))? {
        counts.insert(ecosystem(&eco?).to_owned(), 0);
    }
    if !full && dirty.hr.is_empty() {
        // Device enrollment/revocation changes only the zero-count entries.
        let raw: String = conn.query_row(
            "SELECT data_json FROM canonical_v1_records
            WHERE kind='sources' AND id='all' AND valid_to IS NULL",
            [],
            |r| r.get(0),
        )?;
        let current: Value = serde_json::from_str(&raw)?;
        let existing: BTreeMap<String, usize> =
            serde_json::from_value(current["source_counts"].clone())?;
        counts.extend(existing.into_iter().filter(|(_, n)| *n > 0));
        w.put(
            "sources",
            "all",
            None,
            Some(&json!({"source_counts":counts})),
            None,
        )?;
        return Ok(());
    }
    if !full && !dirty.families.contains("sources") {
        // Most HR backfill pages have no workout. Avoid rebuilding the
        // workout graph for them, including on large historical imports.
        let mut intersects = false;
        let mut q = conn.prepare(
            "SELECT EXISTS(SELECT 1 FROM canonical_v1_records
            WHERE kind='workout' AND valid_to IS NULL AND data_json IS NOT NULL
            AND json_extract(data_json,'$.end_ms')>?1 AND json_extract(data_json,'$.start_ms')<?2)",
        )?;
        for d in &dirty.hr {
            let start = d.and_hms_opt(0, 0, 0).unwrap().and_utc().timestamp_millis();
            if q.query_row(params![start, start + 86_400_000], |r| r.get::<_, bool>(0))? {
                intersects = true;
                break;
            }
        }
        if !intersects {
            return Ok(());
        }
    }
    let (mut engine, _) = load_engine_on_conn(conn)?;
    // Legacy pair decisions live outside the new triage log. Overlay them
    // in the projection only, so undo never mutates a canonical decision.
    let mut legacy=conn.prepare("WITH decisions(a,b,choice) AS (
        SELECT ios_workout_id,android_workout_id,'keep_separate' FROM manual_unpair_rules
        UNION ALL SELECT ios_workout_id,android_workout_id,'pair' FROM workout_pairs WHERE match_status='manual_paired'
        UNION ALL SELECT ios_workout_id,android_workout_id,decision FROM triage_decision_log)
        SELECT DISTINCT i.origin_record_id,a.origin_record_id,d.choice FROM decisions d
        JOIN raw_workouts i ON i.id=d.a JOIN raw_workouts a ON a.id=d.b
        WHERE i.is_deleted=0 AND a.is_deleted=0 AND d.choice!='undo' ORDER BY d.choice DESC,i.origin_record_id,a.origin_record_id")?;
    let mut rows = legacy.query([])?;
    while let Some(r) = rows.next()? {
        let keys = vec![
            RecordKey::new(Ecosystem::AppleHealth, r.get::<_, String>(0)?),
            RecordKey::new(Ecosystem::HealthConnect, r.get::<_, String>(1)?),
        ];
        let pair = RecordKey::normalized_pair(keys[0].clone(), keys[1].clone());
        if engine.state_snapshot().keep_separate_pairs.contains(&pair)
            || keys
                .iter()
                .any(|k| !engine.state_snapshot().source_records.contains_key(k))
        {
            continue;
        }
        if r.get::<_, String>(2)? == "keep_separate" {
            engine.apply_triage_action(TriageAction::KeepSeparate { keys })?;
        } else if !engine
            .canonical_workouts()
            .iter()
            .any(|c| keys.iter().all(|k| c.source_keys.contains(k)))
        {
            engine.apply_triage_action(TriageAction::Merge {
                keys,
                manual_primary: None,
            })?;
        }
    }
    let max_hr = effort::max_heart_rate(conn)?;
    let mut previous = BTreeMap::new();
    if full {
        let mut stmt=conn.prepare("SELECT id,reporting_date,data_json FROM canonical_v1_records WHERE kind='workout' AND valid_to IS NULL AND data_json IS NOT NULL")?;
        let mut rows = stmt.query([])?;
        while let Some(r) = rows.next()? {
            previous.insert(
                r.get::<_, String>(0)?,
                (r.get::<_, NaiveDate>(1)?, r.get::<_, String>(2)?),
            );
        }
    }
    let mut owners = BTreeMap::new();
    for c in engine.canonical_workouts() {
        let id = &c.id.0;
        for k in &c.source_keys {
            *counts.entry(k.ecosystem.as_str().to_owned()).or_default() += 1;
            owners.insert(
                (k.ecosystem.as_str(), k.origin_record_id.as_str()),
                id.as_str(),
            );
        }
        let date = local(w.zone, c.start_ms)?.date_naive();
        if !full
            && dirty
                .hr
                .range(date..=local(w.zone, c.end_ms)?.date_naive())
                .next()
                .is_none()
        {
            continue;
        }
        let old = previous.remove(id);
        let row = workout(conn, c, engine.state_snapshot(), date, max_hr)?;
        if w.put("workout", id, Some(date), Some(&row), None)? {
            dirty.dates.insert(date);
            if let Some((old_date, _)) = old {
                dirty.dates.insert(old_date);
            }
        }
    }
    for (id, (date, raw)) in previous {
        let old: Value = serde_json::from_str(&raw)?;
        let successors = old["sources"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|s| {
                owners
                    .get(&(s["ecosystem"].as_str()?, s["origin_record_id"].as_str()?))
                    .copied()
            })
            .collect::<BTreeSet<_>>();
        let replacement = if successors.len() == 1 {
            successors.first().copied()
        } else {
            None
        };
        w.put("workout", &id, Some(date), None, replacement)?;
        dirty.dates.insert(date);
    }
    w.put(
        "sources",
        "all",
        None,
        Some(&json!({"source_counts":counts})),
        None,
    )?;
    Ok(())
}

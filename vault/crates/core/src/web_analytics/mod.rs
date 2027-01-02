//! Browser-only projections. The caller pins a read transaction and keeps one
//! cache per authenticated socket. No canonical object is serialized directly.
mod canonical;
mod cardio;
mod effort;
mod strength;

use crate::{
    canonical_triage::{
        build_health_summary_input, earliest_history_date, CanonicalTrendMetricBaseline as Baseline,
    },
    db::Database,
    dedupe_bridge::{get_canonical_revision, load_dedupe_engine},
    health_summary::{
        compute_health_summary, date_from_timestamp_ms, HealthDeviceKind, HealthSummaryInput,
    },
};
use anyhow::{ensure, Context, Result};
use chrono::{Datelike, Duration, NaiveDate};
use hearth_dedupe::{CanonicalWorkout, DeviceKind, Ecosystem};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, Deserialize, Debug, PartialEq, Eq)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum Selector {
    Overview {},
    Workout { key: String },
    Daily(Range),
    Week(Range),
    Workouts(Range),
    Strength(Range),
    Cardio(Range),
}

#[derive(Clone, Deserialize, Debug, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct Range {
    #[serde(deserialize_with = "calendar_date")]
    from: NaiveDate,
    #[serde(deserialize_with = "calendar_date")]
    through: NaiveDate,
    page: usize,
}

fn calendar_date<'de, D: serde::Deserializer<'de>>(input: D) -> Result<NaiveDate, D::Error> {
    let raw = String::deserialize(input)?;
    raw.parse::<NaiveDate>()
        .ok()
        .filter(|d| d.to_string() == raw && raw.len() == 10)
        .ok_or_else(|| serde::de::Error::custom("invalid calendar date"))
}

impl Selector {
    pub fn valid(&self) -> bool {
        match self {
            Self::Overview {} => true,
            Self::Workout { key } => {
                key.len() == 35
                    && key.starts_with("wk_")
                    && key[3..]
                        .bytes()
                        .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
            }
            Self::Daily(r)
            | Self::Week(r)
            | Self::Workouts(r)
            | Self::Strength(r)
            | Self::Cardio(r) => {
                r.from <= r.through
                    && r.page <= 1_000_000
                    && r.from.year() >= 0
                    && r.through.year() <= 9999
            }
        }
    }
}

fn web_key(scope: &str, id: &str) -> String {
    let digest = Sha256::new()
        .chain_update(b"web-workout-v2\0")
        .chain_update(scope)
        .chain_update(b"\0")
        .chain_update(id)
        .finalize();
    format!("wk_{}", hex::encode(&digest[..16]))
}

// Resolve the selected gym inside the Vault. IDs, gym names and the rest of
// HealthSettings never enter the report. Missing preferences stay unknown.
fn display_units(db: &Database) -> Result<Value> {
    let selected: Option<String> = db.conn().query_row(
        "SELECT (SELECT value_json FROM training_preferences WHERE scope='setting' AND pref_key='selectedGymID')",
        [], |row| row.get(0))?;
    let gym = selected.and_then(|s| serde_json::from_str::<String>(&s).ok());
    let weight: Option<String> = db.conn().query_row(
        "SELECT (SELECT unit FROM training_gyms WHERE id=?1 COLLATE NOCASE AND is_deleted=0 AND unit IN ('lb','kg'))",
        [gym], |row| row.get(0))?;
    let mut stmt = db.conn().prepare(
        "SELECT value_json FROM training_preferences
         WHERE scope='health_settings' OR (scope='setting' AND pref_key='distanceUnit')
         ORDER BY updated_at DESC, revision DESC, pref_key",
    )?;
    let mut distance = None;
    for raw in stmt.query_map([], |row| row.get::<_, String>(0))? {
        let Ok(value) = serde_json::from_str::<Value>(&raw?) else {
            continue;
        };
        distance = match value.get("distanceUnit").unwrap_or(&value).as_str() {
            Some("miles" | "mi") => Some("mi"),
            Some("kilometers" | "km") => Some("km"),
            _ => continue,
        };
        break;
    }
    Ok(json!({"weight":weight,"distance":distance}))
}

struct Entry {
    workout: Option<CanonicalWorkout>,
    start: i64,
    date: NaiveDate,
    row: Value,
    session: strength::Session,
    streams: cardio::Streams,
}

struct Projection {
    revision: i64,
    data_version: i64,
    today: NaiveDate,
    first: NaiveDate,
    through: NaiveDate,
    max_hr: u16,
    goal: i64,
    input: HealthSummaryInput,
    entries: Vec<Entry>,
    loads: BTreeMap<NaiveDate, effort::Day>,
    planned: BTreeSet<NaiveDate>,
    series: BTreeMap<(String, String), usize>,
    days: BTreeMap<NaiveDate, Daily>,
    canonical: Option<canonical::History>,
    next_sleep: Option<i64>,
}

struct Daily {
    row: Value,
    kind: &'static str,
    target: f64,
    selected: Option<usize>,
    hrv_baselines: Vec<Value>,
}

pub struct Cache {
    scope: String,
    include_units: bool,
    canonical: bool,
    projection: Option<Projection>,
}

impl Cache {
    pub fn new(scope: String) -> Self {
        Self {
            scope,
            projection: None,
            include_units: false,
            canonical: false,
        }
    }

    // Older relays reject additional overview fields. Opt in per socket.
    pub fn with_display_units(mut self, enabled: bool) -> Self {
        self.include_units = enabled;
        self
    }

    pub fn with_canonical(mut self, enabled: bool) -> Self {
        self.canonical = enabled;
        self
    }

    pub fn read(
        &mut self,
        db: &Database,
        now: i64,
        offset: i32,
        selector: Option<&Selector>,
        night: Option<&str>,
    ) -> Result<Value> {
        ensure!((-720..=840).contains(&offset));
        if let Some(s) = selector {
            ensure!(night.is_none() && s.valid());
        }
        if self.canonical {
            let revision = canonical::revision(db)?;
            if self
                .projection
                .as_ref()
                .is_none_or(|p| p.revision != revision)
            {
                self.projection = Some(canonical::project(db, &self.scope, revision)?);
            }
        } else {
            // Compatibility with relays predating canonical v1.
            let today = date_from_timestamp_ms(now, offset);
            let revision = get_canonical_revision(db)?;
            let version = db
                .conn()
                .query_row("PRAGMA data_version", [], |r| r.get(0))?;
            if !self.projection.as_ref().is_some_and(|p| {
                p.revision == revision
                    && p.today == today
                    && p.data_version == version
                    && p.input.tz_offset_minutes == offset
                    && p.next_sleep.is_none_or(|end| now < end)
            }) {
                self.projection = Some(Projection::build(
                    db,
                    &self.scope,
                    now,
                    offset,
                    revision,
                    version,
                )?);
            }
        }
        let p = self.projection.as_mut().context("projection unavailable")?;
        let Some(selector) = selector else {
            return p.legacy(db, night, now);
        };
        let mut report = p.report(db, selector)?;
        if self.include_units && matches!(selector, Selector::Overview {}) {
            report["display_units"] = display_units(db)?;
        }
        if let (Some(history), Selector::Overview {}) = (&p.canonical, selector) {
            report["canonical"] = history.overview.clone();
        }
        report["vault_revision"] = json!(p.revision);
        report["snapshot_at"] = json!(now);
        ensure!(serde_json::to_vec(&report)?.len() <= 1_999_800);
        Ok(report)
    }
}

impl Projection {
    fn build(
        db: &Database,
        scope: &str,
        now: i64,
        offset: i32,
        revision: i64,
        data_version: i64,
    ) -> Result<Self> {
        let today = date_from_timestamp_ms(now, offset);
        let max_hr = crate::workout_effort::max_heart_rate(db.conn())?;
        let goal = crate::workout_effort::preference(db.conn(), "sleep_goal_minutes")?
            .filter(|n| (360..=600).contains(n))
            .unwrap_or(480);
        let engine = load_dedupe_engine(db)?;
        let snapshot = engine.state_snapshot();
        let mut first = earliest_history_date(db, snapshot, offset)?
            .unwrap_or(today)
            .min(today);
        let mut through = today;
        let workouts = engine.canonical_workouts();
        let mut sessions = strength::project(db, workouts)?;
        let mut input = build_health_summary_input(
            db,
            &engine,
            workouts,
            &[],
            first.min(today - Duration::days(102)) - Duration::days(30),
            today + Duration::days(2),
            offset,
            goal as f64 / 60.,
        )?;
        // Daily preview rows can precede every canonical source during initial import.
        if let Some(activity) = input.daily_activity.first() {
            first = first.min(activity.date);
        }
        let mut loads = BTreeMap::<NaiveDate, effort::Day>::new();
        let mut entries = Vec::with_capacity(workouts.len());
        for (w, local) in workouts.iter().zip(&mut input.canonical_workouts) {
            let record = |k| snapshot.source_records.get(k);
            let zone = record(&w.primary_key)
                .and_then(|r| r.tz_offset_minutes)
                .filter(|v| (-1080..=1080).contains(v))
                .unwrap_or(offset);
            let date = date_from_timestamp_ms(w.start_ms, zone);
            first = first.min(date);
            through = through.max(date);
            let mut sources = vec![];
            for k in std::iter::once(&w.primary_key).chain(&w.source_keys) {
                let label = match (k.ecosystem, record(k).map(|r| r.attribution.device_kind)) {
                    (Ecosystem::AppleHealth, Some(DeviceKind::WatchOrWearable)) => "Apple Watch",
                    (Ecosystem::AppleHealth, Some(DeviceKind::Phone)) => "iPhone",
                    (Ecosystem::HealthConnect, Some(DeviceKind::WatchOrWearable)) => {
                        "Android wearable"
                    }
                    _ => k.ecosystem.display_name(),
                };
                if !sources.contains(&label) {
                    sources.push(label);
                }
            }
            let training = sessions.remove(&w.id.0);
            let kind = if training.is_some() {
                "strength"
            } else {
                effort::kind(w.subtype)
            };
            let streams = cardio::load(db.conn(), w, max_hr, false, false)?;
            let duration = local.duration_ms.max(0);
            let (rating, method) = effort::rate(
                w,
                duration,
                local.review_effort,
                streams.zones,
                max_hr,
                training.as_ref().map(|s| s.rating_sets.as_slice()),
            );
            let strain = duration as f64 / 60_000. * f64::from(rating) / 5.;
            local.date = date;
            local.review_effort = Some(rating);
            let distance = w
                .distance_meters
                .as_ref()
                .map(|m| m.value)
                .filter(|d| *d >= 0.);
            loads
                .entry(date)
                .or_default()
                .add(kind, w.subtype, duration, distance, strain);
            let pace = distance
                .filter(|d| *d > 0. && duration > 0)
                .map(|d| duration as f64 / d);
            let session = training.unwrap_or_default();
            let names: Vec<_> = session.exercises.iter().map(|e| &e["exercise"]).collect();
            let logged = !session.sets.is_empty();
            let row = json!({
                "key":web_key(scope,&w.id.0),"date":date,"activity":w.subtype,"kind":kind,"start":w.start_ms,
                "duration":duration,"sources":sources,"possible_duplicate":w.possible_duplicate,
                "distance":distance,"energy":w.active_energy_kcal.as_ref().map(|m|m.value),
                "avg":streams.avg,"peak":streams.peak,
                "gain":w.elevation_gain_meters.as_ref().map(|m|m.value),"has_route":streams.has_route && kind=="cardio",
                "has_hr":streams.has_hr,"effort":rating,"effort_method":method,"strain":strain,
                "split":session.split,"working_sets":logged.then_some(session.working_sets),
                "volume":logged.then_some(session.volume),"exercises":names,"pace":pace,"speed":pace.map(|s|3600./s)
            });
            entries.push(Entry {
                workout: Some(w.clone()),
                start: w.start_ms,
                date,
                row,
                session,
                streams,
            });
        }
        entries.sort_by_key(|e| std::cmp::Reverse(e.start));
        let planned = db
            .conn()
            .prepare(
                "SELECT date FROM training_day_plan_overrides WHERE kind='cardio' AND is_deleted=0",
            )?
            .query_map([], |r| r.get::<_, String>(0))?
            .filter_map(|s| s.ok()?.parse().ok())
            .collect();
        let mut series = BTreeMap::new();
        for h in &input.hrv_samples {
            let number = series.len();
            series
                .entry((
                    h.device_id.trim().to_string(),
                    h.method.trim().to_ascii_lowercase(),
                ))
                .or_insert(number);
        }
        let mut next_sleep = None;
        input.sleep_entries.retain(|s| {
            if s.end_ms > now {
                next_sleep = Some(s.end_ms.min(next_sleep.unwrap_or(i64::MAX)));
                false
            } else {
                true
            }
        });
        input.sleep_entries.sort_by_key(|s| s.sleep_date);
        input.canonical_workouts.sort_by_key(|w| w.date);
        Ok(Self {
            revision,
            data_version,
            today,
            first,
            through,
            max_hr,
            goal,
            input,
            entries,
            loads,
            planned,
            series,
            days: BTreeMap::new(),
            next_sleep,
            canonical: None,
        })
    }

    // Reuse the phone's readiness and missing-value rules. Restrict each
    // calculation to its exact lookback, independent of total history length.
    fn daily(&mut self, date: NaiveDate) -> &Daily {
        if let Some(history) = &self.canonical {
            return self.days.entry(date).or_insert_with(|| {
                history.daily(date, self.loads.get(&date), self.planned.contains(&date))
            });
        }
        let source = &self.input;
        self.days.entry(date).or_insert_with(|| {
            let input = HealthSummaryInput {
                config: source.config.clone(),
                policy: source.policy.clone(),
                tz_offset_minutes: source.tz_offset_minutes,
                sleep_entries: window(&source.sleep_entries,date,|s|s.sleep_date),
                hrv_samples: window(&source.hrv_samples,date,|s|s.recorded_date),
                resting_hr_samples: window(&source.resting_hr_samples,date,|s|s.recorded_date),
                canonical_workouts: window(&source.canonical_workouts,date,|w|w.date),
                daily_activity: window(&source.daily_activity,date,|a|a.date),
                unresolved_triage_ids:vec![],
            };
            let h = compute_health_summary(date,&input);
            let mut hrv = vec![];
            let mut hrv_baselines = vec![];
            for s in h.hrv.baselines {
                let Some(series) = self.series.get(&(s.device_id,s.method.clone())) else { continue };
                let method = match s.method.as_str() { "rmssd"=>"rmssd","sdnn"=>"sdnn",_=>"other" };
                let label = match s.device_kind {
                    HealthDeviceKind::WatchOrWearable => "Wearable",
                    HealthDeviceKind::Phone => "Phone",
                    _ => "Health",
                };
                if let Some(value) = s.latest_value_ms {
                    hrv.push(json!({"series":series,"method":method,"source":label,"value":value}));
                }
                let b = Baseline::from_raw(s.baseline_median_ms,s.baseline_days);
                hrv_baselines.push(json!({"series":series,"median":b.median,"days_needed":b.days_needed}));
            }
            let selected = h.hrv.selected.and_then(|s| self.series.get(&(s.device_id,s.method)).copied());
            let sleep = h.sleep.last_night
                .filter(|n|n.asleep_duration_ms>0)
                .map(|n|(n.asleep_duration_ms as f64 / 60_000.).round() as i64);
            let readiness = h.readiness.score.map(|v|v.round());
            let steps = h.daily_activity.steps.filter(|s|*s>=0);
            let empty = effort::Day::default();
            let load = self.loads.get(&date).unwrap_or(&empty);
            let kind = load.classify(
                steps.is_some() || sleep.is_some() || readiness.is_some(), self.planned.contains(&date),
            );
            let target = effort::target(readiness,h.strain.seven_day_average);
            let row = json!({"date":date,"readiness":readiness.map(|v|v as i32),"sleep":sleep,"strain":h.strain.daily_load,
                "hrv":hrv,"resting":h.resting_hr.latest_bpm,"steps":steps,"kind":kind,
                "strength":load.strength,"cardio":load.cardio+steps.unwrap_or(0) as f64/1000.});
            Daily{row,kind,target,selected,hrv_baselines}
        })
    }

    fn day(&mut self, date: NaiveDate) -> Value {
        let history: Vec<_> = (0..14)
            .rev()
            .map(|i| self.daily(date - Duration::days(i)).kind)
            .collect();
        let mut row = self.daily(date).row.clone();
        row["tomorrow"] = json!(effort::suggest(
            &history,
            row["readiness"].as_f64(),
            "strength"
        ));
        row
    }

    fn recent(&mut self) -> Vec<Value> {
        (0..90)
            .rev()
            .map(|n| self.day(self.today - Duration::days(n)))
            .collect()
    }

    fn report(&mut self, db: &Database, selector: &Selector) -> Result<Value> {
        match selector {
            Selector::Overview {} => {
                let days = self.recent();
                let recent: Vec<_> = self.entries.iter().take(10).map(|e| &e.row).collect();
                Ok(
                    json!({"kind":"overview","from":self.first,"through":self.through,"days":days,
                    "workouts":recent,"total":self.entries.len(),"tomorrow":days[89]["tomorrow"],"sleep_goal_minutes":self.goal,
                    "baselines":{"strain":baseline(&days,"strain").median,"sleep":baseline(&days,"sleep").median,
                        "readiness":baseline(&days,"readiness").median}}),
                )
            }
            Selector::Workout { key } => {
                let i = self
                    .entries
                    .iter()
                    .position(|e| e.row["key"] == *key)
                    .context("unknown workout")?;
                let date = self.entries[i].date;
                let day = self.day(date);
                let target = self.daily(date).target;
                let entry = &self.entries[i];
                let before: f64 = self
                    .entries
                    .iter()
                    .filter(|e| e.date == date && e.start < entry.start)
                    .filter_map(|e| e.row["strain"].as_f64())
                    .sum();
                let mut detail = match &entry.workout {
                    Some(workout) => {
                        cardio::load(
                            db.conn(),
                            workout,
                            self.max_hr,
                            true,
                            self.canonical.is_some(),
                        )?
                        .detail
                    }
                    None => entry.streams.detail.clone(),
                };
                if entry.row["kind"] == "strength" {
                    detail["route_status"] = json!("indoor");
                    detail["route"] = json!([]);
                }
                Ok(
                    json!({"kind":"workout","workout":entry.row,"before":before.round() as i64,"target":target,
                    "tomorrow":day["tomorrow"],"sets":entry.session.sets,"exercises":entry.session.exercises,"cardio":detail}),
                )
            }
            Selector::Daily(r) | Selector::Week(r) => {
                let from = r.from.max(self.first);
                let end = r.through.min(self.through);
                let weekly = matches!(selector, Selector::Week(_));
                let (kind, field, start, stride, limit) = if weekly {
                    (
                        "week",
                        "weeks",
                        from - Duration::days(from.weekday().num_days_from_sunday().into()),
                        7,
                        104,
                    )
                } else {
                    ("daily", "days", from, 1, 366)
                };
                let total = if end < from {
                    0
                } else {
                    (end - start).num_days() as usize / stride + 1
                };
                let rows: Vec<_> = page(r, total, limit)
                    .map(|i| {
                        let date = start + Duration::days((i * stride) as i64);
                        if weekly {
                            self.week(date, from, end)
                        } else {
                            self.day(date)
                        }
                    })
                    .collect();
                Ok(paged(kind, field, r, total, limit, rows))
            }
            Selector::Workouts(r) | Selector::Strength(r) | Selector::Cardio(r) => {
                let (kind, limit) = match selector {
                    Selector::Strength(_) => ("strength", 80),
                    Selector::Cardio(_) => ("cardio", 250),
                    _ => ("workouts", 250),
                };
                let entries: Vec<_> = self
                    .entries
                    .iter()
                    .filter(|e| {
                        (r.from..=r.through).contains(&e.date)
                            && (kind == "workouts" || e.row["kind"] == kind)
                    })
                    .collect();
                let rows = page(r,entries.len(),limit).map(|i|{
                    let e = entries[i];
                    match selector {
                        Selector::Strength(_)=>json!({"key":e.row["key"],"date":e.date,"exercises":e.session.exercises,"muscles":e.session.muscles}),
                        Selector::Cardio(_)=>json!({"key":e.row["key"],"date":e.date,"zones":e.streams.zones,"efforts":e.streams.efforts}),
                        _=>e.row.clone(),
                    }
                }).collect();
                Ok(paged(kind, "workouts", r, entries.len(), limit, rows))
            }
        }
    }

    fn week(&mut self, sunday: NaiveDate, from: NaiveDate, through: NaiveDate) -> Value {
        let range = sunday.max(from)..=(sunday + Duration::days(6)).min(through);
        let mut strength = 0.;
        let mut cardio = 0.;
        let mut rest = 0;
        for date in range.start().iter_days().take_while(|d| range.contains(d)) {
            let d = self.daily(date);
            strength += d.row["strength"].as_f64().unwrap_or_default();
            cardio += d.row["cardio"].as_f64().unwrap_or_default();
            rest += usize::from(d.kind == "rest");
        }
        let mut volume = 0.;
        let mut distance = 0.;
        let mut duration = 0;
        let mut workouts = 0;
        let mut zones = [0.; 5];
        for e in self.entries.iter().filter(|e| range.contains(&e.date)) {
            workouts += 1;
            volume += e.session.volume;
            if e.row["kind"] == "cardio" {
                distance += e.row["distance"].as_f64().unwrap_or_default();
                duration += e.row["duration"].as_i64().unwrap_or_default();
                for (z, t) in zones.iter_mut().zip(e.streams.zones) {
                    *z += t;
                }
            }
        }
        json!({"date":sunday,"strength":strength,"cardio":cardio,"rest":rest,"workouts":workouts,
            "volume":volume,"distance":distance,"duration":duration,"zones":zones})
    }

    // Keep the original 90-day schema and Sleep selectors. Never pass through
    // canonical labels, which may contain a device ID or an originating app.
    fn legacy(&mut self, db: &Database, night: Option<&str>, now: i64) -> Result<Value> {
        let mut days = self.recent();
        let selected = (0..90).find_map(|i| self.daily(self.today - Duration::days(i)).selected);
        let hrv = self.daily(self.today).hrv_baselines.clone();
        for day in &mut days {
            day.as_object_mut().unwrap().retain(|k, _| {
                matches!(
                    k.as_str(),
                    "date" | "readiness" | "sleep" | "strain" | "hrv" | "resting" | "steps"
                )
            });
        }
        let workouts: Vec<_> = self
            .entries
            .iter()
            .map(|e| {
                let mut row = e.row.clone();
                row.as_object_mut().unwrap().retain(|k, _| {
                    matches!(
                        k.as_str(),
                        "activity"
                            | "start"
                            | "duration"
                            | "sources"
                            | "possible_duplicate"
                            | "distance"
                            | "energy"
                            | "avg"
                            | "peak"
                            | "gain"
                    )
                });
                if self.canonical.is_none() {
                    if let Some(w) = &e.workout {
                        row["duration"] = json!(w.duration_ms);
                    }
                }
                row
            })
            .collect();
        let sources = |metric: &str| {
            if days.iter().any(|d| !d[metric].is_null()) {
                vec!["Health"]
            } else {
                vec![]
            }
        };
        let mut report = json!({"vault_revision":self.revision,"days":days,"workouts":workouts,"selected":selected,
            "sources":{"readiness":sources("readiness"),"resting":sources("resting"),"strain":sources("strain"),"steps":sources("steps")},
            "baselines":{"readiness":baseline(&days,"readiness"),"strain":baseline(&days,"strain"),
                "resting":baseline(&days,"resting"),"steps":baseline(&days,"steps"),"hrv":hrv}});
        if let Some(raw) = night {
            let date = match raw {
                "trends" => self.today,
                "latest" => days
                    .iter()
                    .rev()
                    .find(|d| !d["sleep"].is_null())
                    .and_then(|d| d["date"].as_str()?.parse().ok())
                    .unwrap_or(self.today),
                _ => raw.parse()?,
            };
            ensure!((self.today - Duration::days(89)..=self.today).contains(&date));
            let goal = self.goal as f64 / 60.;
            let sleep = if let Some(history) = &self.canonical {
                crate::sleep_report::canonical_sleep(
                    db,
                    &history.days,
                    history.zone,
                    date,
                    goal,
                    now,
                    raw == "trends",
                )?
            } else {
                let (revision, sleep) = crate::sleep_report::dashboard_sleep(
                    db,
                    date,
                    self.input.tz_offset_minutes,
                    goal,
                    now,
                    raw == "trends",
                )?;
                ensure!(revision == self.revision);
                sleep
            };
            for (key, value) in sleep {
                report[key] = value;
            }
        }
        Ok(report)
    }
}

fn window<T: Clone>(rows: &[T], date: NaiveDate, day: impl Fn(&T) -> NaiveDate) -> Vec<T> {
    let start = date - Duration::days(28);
    rows[rows.partition_point(|x| day(x) < start)..rows.partition_point(|x| day(x) <= date)]
        .to_vec()
}

fn baseline(days: &[Value], key: &str) -> Baseline {
    Baseline::from_samples(
        &days
            .iter()
            .rev()
            .skip(1)
            .take(28)
            .filter_map(|d| d[key].as_f64())
            .collect::<Vec<_>>(),
    )
}

fn page(r: &Range, total: usize, limit: usize) -> std::ops::Range<usize> {
    let start = r.page * limit;
    start..(start + limit).min(total)
}

fn paged(
    kind: &str,
    field: &str,
    r: &Range,
    total: usize,
    limit: usize,
    rows: Vec<Value>,
) -> Value {
    let next = ((r.page + 1) * limit < total).then_some(r.page + 1);
    json!({"kind":kind,"total":total,"next":next,(field):rows})
}

#[cfg(test)]
mod tests;

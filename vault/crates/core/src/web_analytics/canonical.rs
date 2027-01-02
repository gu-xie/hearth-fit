//! Read the same committed rows as the paired clients. Only the closed web
//! schema crosses the relay. Stable record IDs, device IDs and titles stay here.
use super::*;
use chrono::{DateTime, TimeZone};
use chrono_tz::{GapInfo, Tz};
use hearth_dedupe::WorkoutSubtype;

pub(super) struct History {
    pub overview: Value,
    pub(super) zone: Tz,
    transition: i64,
    #[cfg(test)]
    pub inputs: BTreeMap<String, Value>,
    pub(super) days: BTreeMap<NaiveDate, Value>,
}

// The only clock changes that affect the canonical revision are a new
// reporting day or a previously incomplete sleep becoming eligible.
fn midnight(date: NaiveDate, zone: Tz) -> Result<i64> {
    let local = date.and_time(chrono::NaiveTime::MIN);
    Ok(zone
        .from_local_datetime(&local)
        .earliest()
        .or_else(|| GapInfo::new(&local, &zone).and_then(|gap| gap.end))
        .context("invalid reporting date")?
        .timestamp_millis())
}

impl Cache {
    pub fn needs_publication(&self, db: &Database, now: i64) -> Result<bool> {
        if !self.canonical {
            return Ok(false);
        }
        let (zone, today, wake, dirty) = db.conn().query_row(
            "SELECT reporting_time_zone, today, next_wake,
                    EXISTS(SELECT 1 FROM canonical_v1_dirty)
               FROM canonical_v1_meta WHERE id=1",
            [],
            |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, Option<NaiveDate>>(1)?,
                    r.get(2)?,
                    r.get::<_, bool>(3)?,
                ))
            },
        )?;
        let local = DateTime::from_timestamp_millis(now)
            .context("invalid clock")?
            .with_timezone(&zone.parse::<Tz>()?);
        Ok(dirty
            || today != Some(local.date_naive())
            || crate::canonical_v1::sleep_due(db.conn(), wake, now)?)
    }

    pub fn next_transition(&self) -> Option<i64> {
        self.projection
            .as_ref()?
            .canonical
            .as_ref()
            .map(|h| h.transition)
    }
}

pub(super) fn revision(db: &Database) -> Result<i64> {
    Ok(db.conn().query_row(
        "SELECT revision FROM canonical_v1_meta WHERE id=1",
        [],
        |r| r.get(0),
    )?)
}

fn scaled(value: &Value) -> Option<f64> {
    value.as_i64().map(|n| n as f64 / 1000.)
}

fn label(eco: &Value) -> Result<&'static str> {
    match eco.as_str() {
        Some("apple_health") => Ok("Apple Health"),
        Some("health_connect") => Ok("Health Connect"),
        Some("hearth_fit") => Ok("Hearth Fit"),
        _ => anyhow::bail!("unknown canonical source"),
    }
}

impl History {
    pub fn daily(&self, date: NaiveDate, load: Option<&effort::Day>, planned: bool) -> Daily {
        let day = self.days.get(&date).unwrap_or(&Value::Null);
        let empty = effort::Day::default();
        let load = load.unwrap_or(&empty);
        let kind = load.classify(!day.is_null(), planned);
        let steps = day["steps"].as_i64();
        let sleep = day["sleep"]["asleep_ms"]
            .as_i64()
            .map(|n| (n as f64 / 60_000.).round() as i64);
        let method = match day["hrv_method"].as_str() {
            Some("sdnn") => "sdnn",
            Some("rmssd") => "rmssd",
            _ => "other",
        };
        let series = match method {
            "sdnn" => 0,
            "rmssd" => 1,
            _ => 2,
        };
        let hrv = scaled(&day["hrv_milli_ms"]).map(|v| {
            json!({
                "series":series,"method":method,"source":"Health","value":v
            })
        });
        let selected = hrv.as_ref().map(|_| series);
        let row = json!({"date":date,"readiness":day["readiness"],"sleep":sleep,
            "strain":scaled(&day["strain_milli"]),"resting":scaled(&day["rhr_milli_bpm"]),
            "hrv":hrv.into_iter().collect::<Vec<_>>(),"steps":steps,"kind":kind,
            "strength":load.strength,"cardio":load.cardio+steps.unwrap_or(0) as f64/1000.});
        Daily {
            row,
            kind,
            selected,
            hrv_baselines: vec![],
            target: effort::target(day["readiness"].as_f64(), None),
        }
    }
}

pub(super) fn project(db: &Database, scope: &str, revision: i64) -> Result<Projection> {
    let conn = db.conn();
    let mut stmt = conn.prepare(
        "SELECT kind,id,data_json FROM canonical_v1_records
        WHERE valid_to IS NULL AND data_json IS NOT NULL ORDER BY kind,id",
    )?;
    let rows = stmt.query([])?;
    from_rows(db, scope, revision, rows)
}

pub(super) fn from_rows(
    db: &Database,
    scope: &str,
    revision: i64,
    mut rows: rusqlite::Rows<'_>,
) -> Result<Projection> {
    let conn = db.conn();
    let (zone, next_wake): (String, Option<i64>) = conn.query_row(
        "SELECT reporting_time_zone,next_wake FROM canonical_v1_meta WHERE id=1",
        [],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    let mut days = BTreeMap::new();
    let mut workouts = Vec::new();
    #[cfg(test)]
    let mut inputs = BTreeMap::new();
    let mut current = None;
    let mut counts = None;
    while let Some(row) = rows.next()? {
        let id: String = row.get(1)?;
        let data: Value = serde_json::from_str(&row.get::<_, String>(2)?)?;
        let kind = row.get::<_, String>(0)?;
        // Capture actual inputs before applying the relay allowlist. Test
        // builds only. Production never exports opaque identities or titles.
        #[cfg(test)]
        {
            let key = if kind == "workout" {
                web_key(scope, &id)
            } else {
                id.clone()
            };
            assert!(inputs
                .insert(key, json!({"kind":kind,"id":id,"data":data}))
                .is_none());
        }
        match kind.as_str() {
            "day" => {
                days.insert(id.parse::<NaiveDate>()?, data);
            }
            "sources" if id == "all" => counts = Some(data["source_counts"].clone()),
            "today" if id == "today" => current = Some(data),
            "workout" => workouts.push((id, data)),
            _ => anyhow::bail!("unknown canonical row"),
        }
    }
    let current = current.context("missing canonical Today")?;
    let today: NaiveDate = serde_json::from_value(current["date"].clone())?;
    let tz = zone.parse::<Tz>()?;
    let tomorrow = midnight(today.succ_opt().context("invalid date")?, tz)?;
    let transition = next_wake.map_or(tomorrow, |end| end.min(tomorrow));
    let sleep = &current["sleep"];
    let overview = json!({"version":1,"reporting_time_zone":zone,
        "source_counts":counts.context("missing canonical sources")?,
        "today":{"date":today,"steps":current["steps"],"strain_milli":current["strain_milli"],
        "readiness":current["readiness"],"message":current["message"],
        "sleep":(!sleep.is_null()).then(||json!({"end_ms":sleep["end_ms"],"asleep_ms":sleep["asleep_ms"]}))}});
    let mut first = days.keys().next().copied().unwrap_or(today).min(today);
    let mut entries = Vec::with_capacity(workouts.len());
    let mut loads = BTreeMap::<NaiveDate, effort::Day>::new();
    let max_hr = crate::workout_effort::max_heart_rate(conn)?;
    let engine = load_dedupe_engine(db)?;
    // V1 owns membership and facts. Look up extra web-only detail (consent,
    // splits, elevation and routes) by exact identity in this same transaction.
    let extras: BTreeMap<_, _> = engine
        .canonical_workouts()
        .iter()
        .map(|w| (&w.id.0, w))
        .collect();
    let mut history = strength::History::default();
    workouts.sort_by_key(|(_, w)| w["start_ms"].as_i64());
    for (id, w) in workouts {
        let date: NaiveDate = serde_json::from_value(w["date"].clone())?;
        if date > today {
            continue;
        }
        first = first.min(date);
        let extra = extras.get(&id).copied();
        let start = w["start_ms"].as_i64().context("missing start")?;
        let duration = w["active_ms"].as_i64().context("missing duration")?;
        let subtype: WorkoutSubtype = serde_json::from_value(w["subtype"].clone())?;
        let sets = w["sets"].as_array().context("missing sets")?;
        let session = history.session(db, sets, w["title"].as_str())?;
        let logged = !sets.is_empty();
        let kind = if logged {
            "strength"
        } else {
            effort::kind(subtype)
        };
        let distance = scaled(&w["distance_mm"]);
        let strain =
            duration as f64 / 60_000. * w["effort"].as_f64().context("missing effort")? / 5.;
        loads
            .entry(date)
            .or_default()
            .add(kind, subtype, duration, distance, strain);
        let pace = distance
            .filter(|d| *d > 0. && duration > 0)
            .map(|d| duration as f64 / d);
        let sources = w["sources"]
            .as_array()
            .context("missing sources")?
            .iter()
            .map(|s| label(&s["ecosystem"]))
            .collect::<Result<BTreeSet<_>>>()?;
        let hr = &w["hr"];
        let hr_sources = hr["ecosystems"]
            .as_array()
            .context("missing HR sources")?
            .iter()
            .map(label)
            .collect::<Result<Vec<_>>>()?;
        let streams = match extra {
            Some(raw) => cardio::load(conn, raw, max_hr, false, true)?,
            None => cardio::Streams {
                detail: json!({"max_hr":max_hr,"zones":[0,0,0,0,0],"efforts":[],
                "hr":[],"pauses":[],"splits":[],"miles":[],"route_status":"none","route":[]}),
                ..Default::default()
            },
        };
        let names: Vec<_> = session.exercises.iter().map(|e| &e["exercise"]).collect();
        let row = json!({"key":web_key(scope,&id),"date":date,"activity":subtype,"kind":kind,"start":start,
            "duration":duration,"sources":sources,"possible_duplicate":extra.is_some_and(|w|w.possible_duplicate),
            "distance":distance,"energy":scaled(&w["active_energy_mkcal"]),
            "avg":hr["mean_bpm"],"peak":hr["peak_bpm"],"has_hr":!hr_sources.is_empty(),
            "hr_sources":hr_sources,"hr_samples":hr["sample_count"],
            "gain":extra.and_then(|w|w.elevation_gain_meters.as_ref().map(|m|m.value)),
            "has_route":streams.has_route && kind=="cardio","effort":w["effort"],"effort_method":w["effort_method"],
            "strain":strain,"split":session.split,"working_sets":logged.then_some(session.working_sets),
            "volume":logged.then_some(session.volume),"exercises":names,"pace":pace,"speed":pace.map(|s|3600./s)});
        entries.push(Entry {
            workout: extra.cloned(),
            start,
            date,
            row,
            session,
            streams,
        });
    }
    entries.reverse();
    let planned = conn
        .prepare(
            "SELECT date FROM training_day_plan_overrides WHERE kind='cardio' AND is_deleted=0",
        )?
        .query_map([], |r| r.get::<_, String>(0))?
        .filter_map(|s| s.ok()?.parse().ok())
        .collect();
    Ok(Projection {
        revision,
        data_version: 0,
        today,
        first,
        through: today,
        max_hr,
        goal: crate::workout_effort::preference(conn, "sleep_goal_minutes")?
            .filter(|n| (360..=600).contains(n))
            .unwrap_or(480),
        input: HealthSummaryInput::default(),
        entries,
        loads,
        planned,
        series: BTreeMap::new(),
        days: BTreeMap::new(),
        canonical: Some(History {
            overview,
            days,
            zone: tz,
            transition,
            #[cfg(test)]
            inputs,
        }),
        next_sleep: None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn transition_uses_civil_midnight() -> Result<()> {
        let zone = chrono_tz::America::Chicago;
        for (day, hours) in [("2026-03-08", 23), ("2026-11-01", 25)] {
            let date = day.parse::<NaiveDate>()?;
            assert_eq!(
                midnight(date.succ_opt().unwrap(), zone)? - midnight(date, zone)?,
                hours * 3_600_000
            );
        }
        Ok(())
    }
}

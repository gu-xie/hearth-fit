//! Closed web projection. Never serialize a phone session, report or recording.
//! Only an explicit Trends read returns daily local clock minutes, never stages.
use super::*;
use serde_json::{json, Value};

fn interval(s: &Session) -> Value {
    json!({
        "start_ms": s.start_ms, "end_ms": s.end_ms, "asleep_ms": s.asleep_duration_ms,
        "start_zone_offset_sec": s.start_offset_supplied.then_some(s.start_zone_offset_sec),
        "end_zone_offset_sec": s.end_offset_supplied.then_some(s.end_zone_offset_sec),
    })
}

fn night(s: &Session, r: &Report) -> Value {
    let stages: Vec<_> = r
        .timeline
        .iter()
        .map(|x| {
            json!({
                "start_ms": x.start_ms, "end_ms": x.end_ms, "stage": x.stage
            })
        })
        .collect();
    let others: Vec<_> = r
        .other_recordings
        .iter()
        .map(|x| {
            json!({
                "source": x.source, "asleep_ms": x.asleep_ms, "selection_reason": x.selection_reason
            })
        })
        .collect();
    let mut comparisons = BTreeMap::new();
    for key in [
        "asleep_ms",
        "awake_ms",
        "rem_ms",
        "deep_ms",
        "core_ms",
        "unspecified_ms",
        "awakenings",
        "continuity_percent",
        "efficiency_percent",
    ] {
        if let Some(c) = r.comparisons.get(key) {
            comparisons.insert(
                key,
                json!({"count":c.count,"mean":c.mean,"p25":c.p25,"p75":c.p75}),
            );
        }
    }
    let mut value = interval(s);
    value["stages"] = json!(stages);
    value["source"] = json!(r.source);
    value["other_recordings"] = json!(others);
    value["headline"] = json!(r.headline);
    value["partial"] = json!(r.partial);
    value["awakenings"] = json!(r.awakenings.as_ref().map(Vec::len));
    value["continuity_percent"] = json!(r.continuity_percent);
    value["in_bed_ms"] = json!(s.in_bed_duration_ms);
    value["comparisons"] = json!(comparisons);
    value["different_source_majority"] = json!(r.different_source_majority);
    value
}

pub fn dashboard_sleep(
    db: &Database,
    date: NaiveDate,
    offset: i32,
    goal: f64,
    now: i64,
    trends: bool,
) -> Result<(i64, BTreeMap<&'static str, Value>)> {
    let from = if trends {
        date - Duration::days(89)
    } else {
        date
    };
    let sleep = crate::health_read_set_store::build_sleep(db, from, date, offset, goal, false)?;
    let mut fields = BTreeMap::from([("sleep_goal_minutes", json!(goal * 60.))]);
    let mut rows = vec![];
    for day in sleep.days {
        let main = day
            .main_sleep
            .as_ref()
            .filter(|s| s.end_ms <= now)
            .and_then(|s| Some((s, s.report.as_ref()?)));
        let naps = day
            .naps
            .iter()
            .filter(|s| s.end_ms <= now && s.asleep_duration_ms > 0);
        if trends {
            let mut row = json!({"nap_ms": naps.map(|s| s.asleep_duration_ms).sum::<i64>()});
            if let Some((s, r)) = main {
                row["onset"] = json!(local_ms(s.start_ms, s.start_zone_offset_sec) / MIN);
                row["wake"] = json!(local_ms(s.end_ms, s.end_zone_offset_sec) / MIN);
                row["zone_changed"] = json!(r.zone_changed);
                row["source"] = json!(r.source);
                row["headline"] = json!(r.headline);
            }
            rows.push(row);
        } else {
            let other: Vec<_> = naps
                .map(|s| {
                    let mut row = interval(s);
                    row["split_gap_ms"] = json!(s.report.as_ref().and_then(|r| r.split_gap_ms));
                    row
                })
                .collect();
            fields.insert("sleep_date", json!(day.date));
            fields.insert("sleep_naps", json!(other));
            fields.insert(
                "sleep_night",
                main.map_or(Value::Null, |(s, r)| night(s, r)),
            );
        }
    }
    if trends {
        fields.insert("sleep_trends", json!(rows));
    }
    Ok((sleep.vault_revision, fields))
}

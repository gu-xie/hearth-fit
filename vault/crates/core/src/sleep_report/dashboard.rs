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
    Ok((
        sleep.vault_revision,
        fields(sleep.days.into_iter(), goal, now, trends),
    ))
}

fn fields(
    days: impl Iterator<Item = Day>,
    goal: f64,
    now: i64,
    trends: bool,
) -> BTreeMap<&'static str, Value> {
    let mut fields = BTreeMap::from([("sleep_goal_minutes", json!(goal * 60.))]);
    let mut rows = vec![];
    for day in days {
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
    fields
}

// The main session and stages are v1 inputs. Raw recordings can add
// device detail and daytime naps but cannot replace the published night.
#[cfg(any(test, feature = "analytics-v2"))]
pub(crate) fn canonical_sleep(
    db: &Database,
    data: &BTreeMap<NaiveDate, Value>,
    zone: chrono_tz::Tz,
    through: NaiveDate,
    goal: f64,
    now: i64,
    trends: bool,
) -> Result<BTreeMap<&'static str, Value>> {
    use crate::canonical_triage::reconciled_nights;
    use crate::dedupe_bridge::{report_state, SleepState};
    use anyhow::Context;
    use chrono::{DateTime, Offset};
    let local = |ms| {
        DateTime::from_timestamp_millis(ms)
            .context("invalid sleep instant")
            .map(|t| t.with_timezone(&zone))
    };
    let offset = |ms| local(ms).map(|t| t.offset().fix().local_minus_utc());
    let session = |date, start, end, asleep, stages| -> Result<Session> {
        Ok(Session {
            date,
            start_ms: start,
            end_ms: end,
            asleep_duration_ms: asleep,
            stages,
            start_offset_supplied: true,
            end_offset_supplied: true,
            start_zone_offset_sec: offset(start)?,
            end_zone_offset_sec: offset(end)?,
            in_bed_duration_ms: None,
            efficiency: None,
            stage_totals_ms: None,
            tz_name: None,
            report: None,
            sources: vec![],
        })
    };
    let from = through - Duration::days(if trends { 89 } else { 0 });
    let first = from - Duration::days(30);
    let mut days = Vec::new();
    for date in first.iter_days().take_while(|d| *d <= through) {
        let sleep = data
            .get(&date)
            .map(|v| &v["sleep"])
            .filter(|v| !v.is_null());
        let main_sleep = if let Some(s) = sleep {
            Some(session(
                date,
                s["start_ms"].as_i64().context("sleep start")?,
                s["end_ms"].as_i64().context("sleep end")?,
                s["asleep_ms"].as_i64().context("sleep duration")?,
                serde_json::from_value(s["stages"].clone())?,
            )?)
        } else {
            None
        };
        days.push(Day {
            date,
            main_sleep,
            naps: vec![],
            headline: String::new(),
        });
    }
    let (state, _) = report_state::<SleepState>(db)?;
    let sessions = state.sleep_sessions.into_iter().collect();
    let winners = reconciled_nights(&sessions, &state.policy);
    for n in &winners {
        if n.end_ms > now || n.end_ms <= n.start_ms || n.asleep_duration_ms <= 0 {
            continue;
        }
        let date = local(n.end_ms)?.date_naive();
        if !(first..=through).contains(&date) {
            continue;
        }
        let day = &mut days[(date - first).num_days() as usize];
        if let Some(main) = &mut day.main_sleep {
            if (main.start_ms, main.end_ms) == (n.start_ms, n.end_ms) {
                main.in_bed_duration_ms = n.in_bed_duration_ms;
            }
            if n.start_ms < main.end_ms && n.end_ms > main.start_ms {
                continue;
            }
        }
        day.naps.push(session(
            date,
            n.start_ms,
            n.end_ms,
            n.asleep_duration_ms,
            stored_stages(n),
        )?);
    }
    enrich(db, &sessions, &winners, &mut days, goal, 0, false)?;
    for i in 0..days.len() {
        let (past, tail) = days.split_at_mut(i);
        let day = &mut tail[0];
        for s in day.main_sleep.iter_mut().chain(&mut day.naps) {
            s.start_zone_offset_sec = offset(s.start_ms)?;
            s.end_zone_offset_sec = offset(s.end_ms)?;
            s.start_offset_supplied = true;
            s.end_offset_supplied = true;
        }
        if let Some(s) = &mut day.main_sleep {
            let android = data[&day.date]["sleep"]["ecosystem"] == "health_connect";
            let source = s
                .report
                .as_ref()
                .map(|r| r.source.clone())
                .unwrap_or_else(|| friendly(if android { "android" } else { "ios" }, ""));
            let mut report = describe(s, &s.stages, source, android, Some(goal));
            if let Some(metadata) = s.report.take() {
                report.other_recordings = metadata.other_recordings;
                report.different_source_majority = metadata.different_source_majority;
            }
            if !trends && i >= 30 {
                report.comparisons = comparisons(&past[i - 30..]);
            }
            s.report = Some(report);
        }
    }
    Ok(fields(days.into_iter().skip(30), goal, now, trends))
}

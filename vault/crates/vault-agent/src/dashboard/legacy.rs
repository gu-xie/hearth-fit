//! Original dashboard projection for the 0.2.4 contention hotfix.
use anyhow::{ensure, Result};
use chrono::{Duration, NaiveDate, Utc};
use pulsebridge_core::{
    canonical_triage::{
        build_canonical_feed, build_canonical_trends, CanonicalTrendDay,
        CanonicalTrendMetricBaseline,
    },
    db::Database,
    health_summary::DEFAULT_SLEEP_GOAL_HOURS,
};
use serde_json::{json, Value};
use std::collections::BTreeMap;

// Map each (device, method) to a response-local series number. Never expose
// source record keys, reviews, routes or the full feed. Preserve canonical display labels.
pub(super) fn summary(
    db: &Database,
    today: NaiveDate,
    offset: i32,
    night: Option<&str>,
) -> Result<Value> {
    // A phone-only preference cannot be inferred by the vault. Use the synced
    // goal when available and the canonical client default otherwise.
    let minutes: Option<String> = db.conn().query_row(
        "SELECT (SELECT value_json FROM training_preferences
          WHERE pref_key = 'sleep_goal_minutes' ORDER BY revision DESC LIMIT 1)",
        [],
        |row| row.get(0),
    )?;
    let goal = minutes
        .and_then(|m| m.parse::<f64>().ok())
        .filter(|m| (360.0..=600.0).contains(m))
        .map_or(DEFAULT_SLEEP_GOAL_HOURS, |m| m / 60.0);
    let feed = build_canonical_feed(db, today, offset, goal)?;
    let trends = build_canonical_trends(db, today - Duration::days(89), today, offset, goal)?;
    ensure!(feed.vault_revision == trends.vault_revision);
    let mut series = BTreeMap::new();
    let mut index = |device: &str, method: &str| {
        let next = series.len();
        *series
            .entry((device.to_owned(), method.to_owned()))
            .or_insert(next)
    };
    // Attribute the latest completed readings to their actual sources even
    // before today's first sync. Share one feed per distinct fallback date.
    let mut summaries = BTreeMap::from([(today, feed.health_summary)]);
    let mut latest = |matches: fn(&CanonicalTrendDay) -> bool| -> Result<NaiveDate> {
        let date = trends
            .days
            .iter()
            .rev()
            .find(|d| matches(d))
            .map_or(today, |d| d.date);
        if let std::collections::btree_map::Entry::Vacant(slot) = summaries.entry(date) {
            slot.insert(build_canonical_feed(db, date, offset, goal)?.health_summary);
        }
        Ok(date)
    };
    let resting_date = latest(|d| d.resting_bpm.is_some())?;
    let readiness_date = latest(|d| d.readiness.is_some())?;
    let hrv_date = latest(|d| !d.hrv.is_empty())?;
    let now = Utc::now().timestamp_millis();
    let today_complete = summaries[&today]
        .sleep
        .last_night
        .as_ref()
        .is_some_and(|s| s.end_ms <= now);
    let sleep_date = match night {
        None | Some("trends") => None,
        Some("latest") => trends
            .days
            .iter()
            .rev()
            .find(|d| d.sleep_minutes.is_some() && (d.date != today || today_complete))
            .map(|d| d.date),
        Some(raw) => {
            let date = NaiveDate::parse_from_str(raw, "%Y-%m-%d")?;
            ensure!((today - Duration::days(89)..=today).contains(&date));
            Some(date)
        }
    };
    let selected = summaries[&hrv_date]
        .hrv
        .selected
        .as_ref()
        .map(|h| index(&h.device_id, &h.method));
    let days: Vec<_> = trends.days.iter().map(|d| {
        let hrv: Vec<_> = d.hrv.iter().map(|h| json!({
            "series":index(&h.device_id,&h.method), "method":h.method, "source":h.source_label, "value":h.value_ms
        })).collect();
        let sleep = if d.date != today || today_complete { d.sleep_minutes } else { None };
        json!({"date":d.date, "readiness":d.readiness,"sleep":sleep,"strain":d.strain,
               "hrv":hrv,"resting":d.resting_bpm,"steps":d.steps})
    }).collect();
    let b = trends.baselines;
    let hrv: Vec<_> = b.hrv.iter().map(|h| json!({
        "series":index(&h.device_id,&h.method),"median":h.median_ms,"days_needed":h.days_needed
    })).collect();
    let steps: Vec<_> = trends
        .days
        .iter()
        .filter(|d| d.date >= b.from && d.date <= b.through)
        .filter_map(|d| d.steps.map(|n| n as f64))
        .collect();
    let workouts: Vec<_> = feed
        .canonical_workouts
        .iter()
        .map(|w| {
            let mut sources = vec![w.primary_source_label.as_str()];
            for metric in [
                &w.distance_meters,
                &w.active_energy_kcal,
                &w.avg_hr_bpm,
                &w.max_hr_bpm,
                &w.elevation_gain_meters,
            ]
            .into_iter()
            .flatten()
            {
                if !sources.contains(&metric.source_label.as_str()) {
                    sources.push(&metric.source_label);
                }
            }
            json!({"activity":w.subtype,"start":w.start_ms,"duration":w.duration_ms,
            "sources":sources,"possible_duplicate":w.possible_duplicate,
            "distance":w.distance_meters.as_ref().map(|x|x.value),
            "energy":w.active_energy_kcal.as_ref().map(|x|x.value),
            "avg":w.avg_hr_bpm.as_ref().map(|x|x.value),
            "peak":w.max_hr_bpm.as_ref().map(|x|x.value),
            "gain":w.elevation_gain_meters.as_ref().map(|x|x.value)})
        })
        .collect();
    let health = &summaries[&today];
    let labels = &summaries[&readiness_date].readiness.sources;
    let readiness: std::collections::BTreeSet<_> =
        [&labels.hrv, &labels.rhr].into_iter().flatten().collect();
    let mut report = json!({"vault_revision":feed.vault_revision,"days":days,"workouts":workouts,
        "selected":selected, "sources":{"readiness":readiness,"resting":summaries[&resting_date].resting_hr.sources,
        "strain":health.strain.sources,"steps":health.daily_activity.sources},
        "baselines":{"readiness":b.readiness,"strain":b.strain,"resting":b.resting_bpm,
                     "hrv":hrv,"steps":CanonicalTrendMetricBaseline::from_samples(&steps)}});
    if let Some(selection) = night {
        let (revision, sleep) = pulsebridge_core::sleep_report::dashboard_sleep(
            db,
            sleep_date.unwrap_or(today),
            offset,
            goal,
            now,
            selection == "trends",
        )?;
        ensure!(revision == feed.vault_revision);
        for (key, value) in sleep {
            report[key] = value;
        }
    }
    Ok(report)
}

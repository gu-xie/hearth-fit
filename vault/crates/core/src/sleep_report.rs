//! Display-only sleep calculations. The existing summary owns classification,
//! canonical duration, readiness and the 28-day baseline.
use crate::{
    canonical_triage::{map_sleep_stage_kind, reconciled_nights},
    db::Database,
    health_read_set_store::{
        CanonicalSleepDayDetail as Day, CanonicalSleepSessionDetail as Session,
    },
    health_summary::{
        compute_median, compute_sleep_component_score, SleepStageKind as Stage,
        SleepStageSegmentInput as Segment,
    },
};
use anyhow::Result;
use chrono::{Duration, NaiveDate};
use hearth_dedupe::{DedupeEngine, Ecosystem, RecordKey};
use rusqlite::{OptionalExtension, Statement};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

mod vitals;
use vitals::Vitals;

const MIN: i64 = 60_000;
const DAY: i64 = 1440 * MIN;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Recording {
    pub source: String,
    pub selection_reason: String,
    pub asleep_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Report {
    pub source: String,
    pub other_recordings: Vec<Recording>,
    pub window_ms: i64,
    pub zone_changed: bool,
    pub estimated: bool,
    pub detailed: bool,
    pub partial: bool,
    pub timeline: Vec<Segment>,
    pub totals_ms: BTreeMap<String, i64>,
    pub asleep_percent: BTreeMap<String, f64>,
    pub awakenings: Option<Vec<Segment>>,
    pub continuity_percent: Option<f64>,
    pub efficiency_percent: Option<f64>,
    pub efficiency_reason: Option<String>,
    pub goal_percent: Option<i32>,
    pub headline: Option<String>,
    pub split_gap_ms: Option<i64>,
    pub comparisons: BTreeMap<String, Comparison>,
    pub different_source_majority: bool,
    pub vitals: Option<Vitals>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Comparison {
    pub count: usize,
    pub mean: Option<f64>,
    pub p25: Option<f64>,
    pub p75: Option<f64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Schedule {
    pub count: usize,
    pub onset_variation_minutes: Option<f64>,
    pub wake_variation_minutes: Option<f64>,
}

fn name(stage: Stage) -> &'static str {
    match stage {
        Stage::Awake => "awake",
        Stage::Rem => "rem",
        Stage::Core => "core",
        Stage::Deep => "deep",
        Stage::Unspecified => "unspecified",
        Stage::Unknown => "unknown",
    }
}

fn asleep(stage: Stage) -> bool {
    !matches!(stage, Stage::Awake | Stage::Unknown)
}

// Sweep the original order, before the legacy summary sorts tied starts by end.
pub fn partition(start: i64, end: i64, stages: &[Segment]) -> Vec<Segment> {
    let mut edges = BTreeMap::<i64, Vec<_>>::new();
    edges.entry(start).or_default();
    edges.entry(end).or_default();
    for (index, s) in stages.iter().enumerate() {
        let (a, b) = (s.start_ms.max(start), s.end_ms.min(end));
        if b <= a || s.stage == Stage::Unknown {
            continue;
        }
        let rank = (s.stage == Stage::Unspecified, s.start_ms, index);
        edges.entry(a).or_default().push((true, rank));
        edges.entry(b).or_default().push((false, rank));
    }
    let mut active = BTreeSet::<(bool, i64, usize)>::new();
    let mut result: Vec<Segment> = Vec::new();
    let mut prev = start;
    for (t, changes) in edges {
        if t > prev {
            let stage = active.first().map_or(Stage::Unknown, |r| stages[r.2].stage);
            match result.last_mut() {
                Some(last) if last.stage == stage => last.end_ms = t,
                _ => result.push(Segment {
                    start_ms: prev,
                    end_ms: t,
                    stage,
                }),
            }
        }
        for (add, key) in changes {
            if add {
                active.insert(key);
            } else {
                active.remove(&key);
            }
        }
        prev = t;
    }
    result
}

fn local_ms(t: i64, offset: i32) -> i64 {
    (t.rem_euclid(DAY) + i64::from(offset) * 1000).rem_euclid(DAY)
}

fn headline(
    a: i64,
    goal: f64,
    estimated: bool,
    detailed: bool,
    pauses: &[Segment],
    offset: i32,
) -> String {
    if estimated {
        let minutes = (a as f64 / MIN as f64).round() as i64;
        return format!("Estimated sleep: {}h {}m", minutes / 60, minutes % 60);
    }
    let close = a as f64 >= 0.9 * goal;
    if !detailed {
        return if a as f64 >= goal {
            "Sleep goal met"
        } else if close {
            "Close to your sleep goal"
        } else {
            "Short sleep"
        }
        .into();
    }
    let base = if close { "Solid sleep" } else { "Short sleep" };
    let longest = pauses
        .iter()
        .filter(|p| p.end_ms - p.start_ms >= 30 * MIN)
        .min_by_key(|p| (p.start_ms - p.end_ms, p.start_ms));
    let clause = match longest {
        Some(p) => match local_ms(p.start_ms, offset) / (60 * MIN) {
            0..=3 => " with a long night pause",
            4..=11 => " with a long morning pause",
            _ => " with a long pause",
        },
        None if pauses.len() >= 3 => " with several awakenings",
        _ => "",
    };
    format!("{base}{clause}")
}

fn describe(
    s: &Session,
    stages: &[Segment],
    source: String,
    android: bool,
    goal: Option<f64>,
) -> Report {
    let window_ms = s.end_ms - s.start_ms;
    let timeline = partition(s.start_ms, s.end_ms, stages);
    let mut totals_ms = BTreeMap::<String, i64>::new();
    let mut displayed = 0;
    let mut pauses = vec![];
    let last_sleep = timeline.iter().rposition(|x| asleep(x.stage));
    for (i, seg) in timeline.iter().enumerate() {
        let len = seg.end_ms - seg.start_ms;
        *totals_ms.entry(name(seg.stage).into()).or_default() += len;
        if asleep(seg.stage) {
            displayed += len;
        }
        if seg.stage == Stage::Awake && displayed > 0 && last_sleep.is_some_and(|j| i < j) {
            pauses.push(seg.clone());
        }
    }
    let detailed = ["rem", "deep", "core"]
        .iter()
        .any(|k| totals_ms.contains_key(*k));
    let awake = totals_ms.get("awake").copied().unwrap_or_default();
    let estimated = android
        && !stages
            .iter()
            .any(|x| asleep(x.stage) && x.end_ms > x.start_ms);
    let a = s.asleep_duration_ms;
    let asleep_percent = totals_ms
        .iter()
        .filter(|(k, _)| !matches!(k.as_str(), "unknown" | "awake"))
        .map(|(k, v)| (k.clone(), 100.0 * *v as f64 / displayed as f64))
        .collect();
    let efficiency_reason = match s.in_bed_duration_ms {
        None => Some("Time in bed not recorded".into()),
        Some(x) if x < a => Some("Time in bed inconsistent".into()),
        _ => None,
    };
    Report {
        source,
        other_recordings: vec![],
        window_ms,
        zone_changed: s.start_offset_supplied
            && s.end_offset_supplied
            && s.start_zone_offset_sec != s.end_zone_offset_sec,
        estimated,
        detailed,
        partial: (displayed - a).abs() > MIN,
        timeline,
        totals_ms,
        asleep_percent,
        continuity_percent: ((displayed + awake) as f64 >= 0.9 * window_ms as f64)
            .then_some(100.0 * a as f64 / (a as f64 + awake as f64)),
        efficiency_percent: s
            .in_bed_duration_ms
            .filter(|&b| b >= a)
            .map(|b| 100.0 * a as f64 / b as f64),
        efficiency_reason,
        goal_percent: goal
            .and_then(|g| compute_sleep_component_score(a as f64 / 3_600_000., g))
            .map(|v| v.round() as i32),
        headline: goal.map(|g| {
            headline(
                a,
                g * 3_600_000.,
                estimated,
                detailed,
                &pauses,
                s.end_zone_offset_sec,
            )
        }),
        awakenings: (detailed || awake > 0).then_some(pauses),
        split_gap_ms: None,
        comparisons: BTreeMap::new(),
        different_source_majority: false,
        vitals: None,
    }
}

fn compare(mut values: Vec<f64>) -> Comparison {
    values.sort_by(f64::total_cmp);
    let count = values.len();
    let percentile = |p: f64| {
        (count >= 7).then(|| {
            let i = (count - 1) as f64 * p;
            let low = values[i.floor() as usize];
            low + (values[i.ceil() as usize] - low) * i.fract()
        })
    };
    Comparison {
        count,
        mean: (count >= 7).then(|| values.iter().sum::<f64>() / count as f64),
        p25: percentile(0.25),
        p75: percentile(0.75),
    }
}

fn variation(times: Vec<i64>) -> Option<f64> {
    if times.len() < 7 {
        return None;
    }
    let distance = |x: i64, y: i64| {
        let d = (x - y).abs();
        d.min(DAY - d)
    };
    let middle = *times
        .iter()
        .min_by_key(|&&t| (times.iter().map(|&x| distance(x, t)).sum::<i64>(), t))?;
    compute_median(
        &times
            .iter()
            .map(|&t| distance(t, middle) as f64 / MIN as f64)
            .collect::<Vec<_>>(),
    )
}

pub(crate) fn schedule(days: &[Day]) -> Schedule {
    let valid: Vec<_> = days
        .iter()
        .filter_map(|d| d.main_sleep.as_ref())
        .filter(|s| s.report.as_ref().is_some_and(|r| !r.zone_changed))
        .collect();
    Schedule {
        count: valid.len(),
        onset_variation_minutes: variation(
            valid
                .iter()
                .map(|s| local_ms(s.start_ms, s.start_zone_offset_sec))
                .collect(),
        ),
        wake_variation_minutes: variation(
            valid
                .iter()
                .map(|s| local_ms(s.end_ms, s.end_zone_offset_sec))
                .collect(),
        ),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
struct Device {
    platform: String,
    id: String,
}

fn friendly(platform: &str, kind: &str) -> String {
    match (platform, kind) {
        ("ios", "watch" | "wearable" | "watch_or_wearable") => "Apple Watch",
        ("ios", "phone") => "iPhone",
        ("ios", _) => "Apple Health",
        (_, "watch" | "wearable" | "watch_or_wearable" | "fitness_band") => "Android wearable",
        _ => "Health Connect",
    }
    .into()
}

fn platform(key: &RecordKey) -> &'static str {
    match key.ecosystem {
        Ecosystem::AppleHealth => "ios",
        Ecosystem::HealthConnect => "android",
        Ecosystem::HearthFit => "hearth_fit",
    }
}

fn comparisons(history: &[Day]) -> BTreeMap<String, Comparison> {
    let mut values = BTreeMap::<String, Vec<f64>>::new();
    for key in [
        "asleep_ms",
        "awake_ms",
        "awakenings",
        "continuity_percent",
        "efficiency_percent",
        "rem_ms",
        "deep_ms",
        "core_ms",
        "unspecified_ms",
    ] {
        values.insert(key.into(), vec![]);
    }
    for s in history.iter().filter_map(|d| d.main_sleep.as_ref()) {
        let Some(r) = &s.report else { continue };
        let mut push = |key: &str, value: Option<f64>| {
            if let Some(v) = value {
                values.entry(key.into()).or_default().push(v);
            }
        };
        push("asleep_ms", Some(s.asleep_duration_ms as f64));
        push("awakenings", r.awakenings.as_ref().map(|a| a.len() as f64));
        push("continuity_percent", r.continuity_percent);
        push("efficiency_percent", r.efficiency_percent);
        if r.detailed {
            for (key, v) in &r.totals_ms {
                if key != "unknown" {
                    push(&format!("{key}_ms"), Some(*v as f64));
                }
            }
        }
    }
    values.into_iter().map(|(k, v)| (k, compare(v))).collect()
}

struct Metadata {
    device: Device,
    kind: String,
    start: Option<i32>,
    end: Option<i32>,
    zone: Option<String>,
}

fn metadata_query(db: &Database) -> rusqlite::Result<Statement<'_>> {
    db.conn().prepare(
        "SELECT device_id, device_kind, start_zone_offset_sec, end_zone_offset_sec,
        start_offset_supplied, end_offset_supplied, tz_name FROM raw_sleep_sessions
        WHERE ecosystem=?1 AND origin_record_id=?2 AND is_deleted=0",
    )
}

fn metadata(query: &mut Statement<'_>, key: &RecordKey) -> rusqlite::Result<Option<Metadata>> {
    let ecosystem = platform(key);
    query
        .query_row([ecosystem, &key.origin_record_id], |r| {
            let start = r.get::<_, i32>(2)?;
            let end = r.get::<_, i32>(3)?;
            Ok(Metadata {
                device: Device {
                    platform: ecosystem.into(),
                    id: r.get(0)?,
                },
                kind: r.get(1)?,
                start: r
                    .get::<_, Option<bool>>(4)?
                    .unwrap_or(start != 0)
                    .then_some(start),
                end: r
                    .get::<_, Option<bool>>(5)?
                    .unwrap_or(end != 0)
                    .then_some(end),
                zone: r
                    .get::<_, Option<String>>(6)?
                    .filter(|v| !v.trim().is_empty()),
            })
        })
        .optional()
}

fn stored_stages(winner: &hearth_dedupe::CanonicalSleepEntry) -> Vec<Segment> {
    winner
        .stages
        .iter()
        .map(|seg| Segment {
            start_ms: seg.start_ms,
            end_ms: seg.end_ms,
            stage: map_sleep_stage_kind(seg.stage),
        })
        .collect()
}

/// Closed projection for the relay. Do not fetch the private report or vitals.
pub struct DashboardNight {
    pub start_zone_offset_sec: Option<i32>,
    pub end_zone_offset_sec: Option<i32>,
    pub stages: Vec<Segment>,
}

pub fn dashboard_night(db: &Database, start: i64, end: i64) -> Result<Option<DashboardNight>> {
    let engine = crate::dedupe_bridge::load_dedupe_engine(db)?;
    let Some(winner) = reconciled_nights(&engine)
        .into_iter()
        .find(|w| (w.start_ms, w.end_ms) == (start, end))
    else {
        return Ok(None);
    };
    let Some(meta) = metadata(&mut metadata_query(db)?, &winner.winner_key)? else {
        return Ok(None);
    };
    Ok(Some(DashboardNight {
        start_zone_offset_sec: meta.start,
        end_zone_offset_sec: meta.end,
        stages: partition(start, end, &stored_stages(&winner)),
    }))
}

pub(crate) fn enrich(
    db: &Database,
    engine: &DedupeEngine<hearth_dedupe::MemoryStore>,
    days: &mut [Day],
    goal: f64,
    fallback: i32,
) -> Result<()> {
    let winners: BTreeMap<_, _> = reconciled_nights(engine)
        .into_iter()
        .map(|w| ((w.start_ms, w.end_ms), w))
        .collect();
    let mut query = metadata_query(db)?;
    let mut devices = BTreeMap::new();
    for day in days.iter_mut() {
        let mut main = None;
        for (is_main, s) in day
            .main_sleep
            .iter_mut()
            .map(|s| (true, s))
            .chain(day.naps.iter_mut().map(|s| (false, s)))
        {
            let Some(w) = winners.get(&(s.start_ms, s.end_ms)) else {
                continue;
            };
            let ecosystem = platform(&w.winner_key);
            let Some(metadata) = metadata(&mut query, &w.winner_key)? else {
                continue;
            };
            let device = metadata.device;
            s.start_offset_supplied = metadata.start.is_some();
            s.end_offset_supplied = metadata.end.is_some();
            s.start_zone_offset_sec = metadata.start.unwrap_or(fallback);
            s.end_zone_offset_sec = metadata.end.unwrap_or(fallback);
            s.tz_name = metadata.zone;
            // Legacy Health Connect uploads used the window as in-bed time.
            if ecosystem == "android" && s.in_bed_duration_ms == Some(s.end_ms - s.start_ms) {
                s.in_bed_duration_ms = None;
            }
            let mut report = describe(
                s,
                &stored_stages(w),
                friendly(ecosystem, &metadata.kind),
                ecosystem == "android",
                is_main.then_some(goal),
            );
            s.efficiency = report.efficiency_percent.map(|p| p / 100.);
            s.sources = vec![report.source.clone()];
            for key in &w.suppressed_source_keys {
                if let Some(other) = engine.state_snapshot().sleep_sessions.get(key) {
                    let kind =
                        crate::dedupe_bridge::device_kind_as_str(other.attribution.device_kind);
                    // Describe the already selected winner. No new ranking or source override.
                    let reason = if !w.stages.is_empty() && !other.has_stages() {
                        "Recorded sleep stages"
                    } else if w.asleep_duration_ms > other.asleep_duration_ms {
                        "More recorded time asleep"
                    } else {
                        "Recording priority tie-break"
                    };
                    report.other_recordings.push(Recording {
                        source: friendly(platform(key), kind),
                        selection_reason: reason.into(),
                        asleep_ms: other.asleep_duration_ms,
                    });
                }
            }
            if is_main {
                devices.insert(day.date, device.clone());
                main = Some((device, s.start_ms, s.end_ms));
            } else if let Some((ref primary, a, b)) = main {
                let gap = (a - s.end_ms).max(s.start_ms - b);
                if primary == &device && (0..=120 * MIN).contains(&gap) {
                    report.split_gap_ms = Some(gap);
                }
            }
            s.report = Some(report);
        }
        day.headline = day
            .main_sleep
            .as_ref()
            .and_then(|s| s.report.as_ref()?.headline.clone())
            .unwrap_or_else(|| "No overnight sleep recorded".into());
    }
    for i in 30..days.len() {
        let (history, tail) = days.split_at_mut(i);
        let day = &mut tail[0];
        if let Some(r) = day.main_sleep.as_mut().and_then(|s| s.report.as_mut()) {
            r.comparisons = comparisons(&history[i - 30..]);
            let prior: Vec<_> = devices
                .range(day.date - Duration::days(30)..day.date)
                .map(|(_, v)| v)
                .collect();
            r.different_source_majority =
                prior.iter().filter(|&&v| v != &devices[&day.date]).count() * 2 > prior.len();
        }
    }
    vitals::attach(db, days, &devices)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn headline_thresholds_earliest_tie_and_several_pauses() {
        let pause = |minute: i64, len: i64| Segment {
            start_ms: minute * MIN,
            end_ms: (minute + len) * MIN,
            stage: Stage::Awake,
        };
        let title = |minutes, detailed, pauses: &[Segment]| {
            headline(minutes * MIN, 480. * MIN as f64, false, detailed, pauses, 0)
        };
        assert_eq!(title(432, false, &[]), "Close to your sleep goal");
        assert_eq!(title(431, false, &[]), "Short sleep");
        assert_eq!(title(480, false, &[]), "Sleep goal met");
        assert_eq!(
            title(432, true, &[pause(239, 30), pause(300, 30)]),
            "Solid sleep with a long night pause"
        );
        assert_eq!(
            title(431, true, &[pause(1, 1), pause(9, 1), pause(20, 1)]),
            "Short sleep with several awakenings"
        );
        assert_eq!(
            title(480, true, &[pause(720, 30)]),
            "Solid sleep with a long pause"
        );
    }
}

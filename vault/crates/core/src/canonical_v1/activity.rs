//! Split source intervals once, then elect a single device for each metric
//! and elapsed hour. Repeated wall hours have distinct UTC bucket keys.
use super::{local, Dirty, Writer};
use anyhow::{Context, Result};
use chrono::{DateTime, Days, NaiveDate};
use chrono_tz::Tz;
use hearth_dedupe::{allocate_integer_largest_remainder, DevicePriorityPolicy};
use rusqlite::params;
use std::collections::{BTreeMap, BTreeSet};

const HOUR: i64 = 3_600_000;

#[derive(Default)]
pub(super) struct Activity {
    pub steps: Option<i64>,
    pub distance: Option<f64>,
    pub energy: Option<f64>,
}

#[derive(Ord, PartialOrd, Eq, PartialEq, Clone, Copy)]
enum Metric {
    Steps,
    Distance,
    Energy,
}

struct Part {
    start: i64,
    end: i64,
    span: i64,
    id: String,
    value: f64,
}

// Each segment uses the finest live sample on this device. The active set
// makes this O(n log n) even for a coarse total covering many short records.
fn device_total(parts: &[Part]) -> (i64, f64) {
    let mut events = Vec::with_capacity(parts.len() * 2);
    for (i, p) in parts.iter().enumerate() {
        events.push((p.start, true, i));
        events.push((p.end, false, i));
    }
    events.sort_unstable();
    let mut active = BTreeSet::<(i64, &str, usize)>::new();
    let (mut covered, mut total, mut prev) = (0, 0., 0);
    for (at, enter, i) in events {
        if let Some(&(_, _, j)) = active.first() {
            let p = &parts[j];
            covered += at - prev;
            total += p.value * (at - prev) as f64 / (p.end - p.start) as f64;
        }
        let p = &parts[i];
        let key = (p.span, p.id.as_str(), i);
        if enter {
            active.insert(key);
        } else {
            active.remove(&key);
        }
        prev = at;
    }
    (covered, total)
}

fn split(start: i64, end: i64, zone: Tz) -> Result<Vec<(NaiveDate, i64, i64)>> {
    let mut out = Vec::new();
    let mut t = start;
    while t < end {
        let date = local(zone, t)?.date_naive();
        let mut stop = end.min((t.div_euclid(HOUR) + 1) * HOUR);
        // Midnight may fall inside a UTC hour or itself be skipped.
        if local(zone, stop - 1)?.date_naive() != date {
            let mut lo = t;
            while stop - lo > 1 {
                let mid = lo + (stop - lo) / 2;
                if local(zone, mid)?.date_naive() == date {
                    lo = mid;
                } else {
                    stop = mid;
                }
            }
        }
        out.push((date, t, stop));
        t = stop;
    }
    Ok(out)
}

type Buckets = BTreeMap<(NaiveDate, i64, Metric), BTreeMap<(String, String), Vec<Part>>>;

pub(super) fn read(
    w: &Writer<'_>,
    dirty: &Dirty,
    policy: &DevicePriorityPolicy,
) -> Result<BTreeMap<NaiveDate, Activity>> {
    let mut buckets = Buckets::new();
    let mut result = BTreeMap::<NaiveDate, Activity>::new();
    let (first, last) = match (dirty.dates.first(), dirty.dates.last()) {
        (Some(a), Some(b)) if !dirty.all => (Some(*a - Days::new(1)), Some(*b + Days::new(2))),
        _ if dirty.all => (None, None),
        _ => return Ok(result),
    };
    let mut stmt = w.conn.prepare(
        "SELECT ecosystem,device_id,origin_record_id,metric_type,start_time,end_time,coalesce(int_value,real_value),unit
         FROM raw_activity_samples WHERE is_deleted=0
         AND julianday(start_time) >= coalesce(julianday(?1)-1,-1e9)
         AND julianday(start_time) < coalesce(julianday(?2),1e9)
         AND julianday(end_time) > coalesce(julianday(?1),-1e9)
         UNION ALL
         SELECT ecosystem,device_id,origin_record_id,metric_type,start_time,end_time,coalesce(int_value,real_value),unit
         FROM raw_activity_samples INDEXED BY canonical_v1_activity_long
         WHERE is_deleted=0 AND julianday(end_time)-julianday(start_time)>1
         AND julianday(start_time) < julianday(?1)-1 AND julianday(end_time)>julianday(?1)"
    )?;
    let mut rows = stmt.query(params![first, last])?;
    while let Some(row) = rows.next()? {
        let metric = match row.get::<_, String>(3)?.as_str() {
            "steps" => Metric::Steps,
            "distance"
            | "distance_meters"
            | "distance_walk_run_m"
            | "distance_cycling_m"
            | "distance_swimming_m" => Metric::Distance,
            "active_energy_burned" | "active_calories_kcal" => Metric::Energy,
            _ => continue,
        };
        let Some(mut value) = row.get::<_, Option<f64>>(6)? else {
            continue;
        };
        let unit = row
            .get::<_, Option<String>>(7)?
            .unwrap_or_default()
            .to_ascii_lowercase();
        value *= match (metric, unit.as_str()) {
            (Metric::Distance, "km") => 1000.,
            (Metric::Distance, "mi") => 1609.344,
            (Metric::Energy, "kj") => 1. / 4.184,
            (Metric::Energy, "j") => 1. / 4184.,
            (Metric::Steps, "count" | "steps")
            | (Metric::Distance, "m" | "meters")
            | (Metric::Energy, "kcal")
            | (_, "") => 1.,
            _ => continue,
        };
        if !value.is_finite() || value < 0. {
            continue;
        }
        let parse = |s: &str| DateTime::parse_from_rfc3339(s).map(|t| t.timestamp_millis());
        let (Ok(start), Ok(end)) = (
            parse(&row.get::<_, String>(4)?),
            parse(&row.get::<_, String>(5)?),
        ) else {
            continue;
        };
        if start >= end {
            continue;
        }
        let key = (row.get::<_, String>(0)?, row.get::<_, String>(1)?);
        let id: String = row.get(2)?;
        let pieces = split(start, end, w.zone)?;
        let weights: Vec<_> = pieces.iter().map(|(_, a, b)| b - a).collect();
        let steps = (metric == Metric::Steps)
            .then(|| allocate_integer_largest_remainder(value.round() as i64, &weights));
        for (i, (date, a, b)) in pieces.into_iter().enumerate() {
            if !dirty.all && !dirty.dates.contains(&date) {
                continue;
            }
            let part = steps.as_ref().map_or_else(
                || value * (b - a) as f64 / (end - start) as f64,
                |s| s[i] as f64,
            );
            buckets
                .entry((date, a.div_euclid(HOUR), metric))
                .or_default()
                .entry(key.clone())
                .or_default()
                .push(Part {
                    start: a,
                    end: b,
                    span: end - start,
                    id: id.clone(),
                    value: part,
                });
        }
    }
    for ((day, hour, metric), devices) in buckets {
        let primary = policy.primary_watch_at(hour * HOUR);
        let winner = devices
            .iter()
            .map(|(key, parts)| {
                let (coverage, value) = device_total(parts);
                (coverage, value, Some(key.1.as_str()) == primary, key)
            })
            .max_by(|a, b| {
                a.0.cmp(&b.0)
                    .then_with(|| a.1.total_cmp(&b.1))
                    .then(a.2.cmp(&b.2))
                    .then(b.3.cmp(a.3))
            });
        let Some((_, v, _, _)) = winner else { continue };
        let activity = result.entry(day).or_default();
        match metric {
            Metric::Steps => {
                activity.steps = Some(
                    activity
                        .steps
                        .unwrap_or_default()
                        .checked_add(v.round() as i64)
                        .context("canonical steps overflow")?,
                )
            }
            Metric::Distance => *activity.distance.get_or_insert(0.) += v,
            Metric::Energy => *activity.energy.get_or_insert(0.) += v,
        }
    }
    Ok(result)
}

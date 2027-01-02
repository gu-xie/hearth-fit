//! Use canonical HR across sources for v1, and preserve the old relay format.
//! Coordinates are neither read for analytics pages nor cached in the index.
use super::effort::zone;
use anyhow::Result;
use chrono::DateTime;
use hearth_dedupe::{CanonicalWorkout, Ecosystem, RecordKey, WorkoutSubtype::*};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};

const MILE: f64 = 1609.344;
const TRIM: f64 = 200.0;
const HR_LIMIT: usize = 600;
const GPS_LIMIT: usize = 2000;

#[derive(Default)]
pub(super) struct Streams {
    pub has_route: bool,
    pub has_hr: bool,
    pub avg: Option<f64>,
    pub peak: Option<f64>,
    pub zones: [f64; 5],
    pub efforts: Vec<Value>,
    pub detail: Value,
}

fn platform(key: &RecordKey) -> &'static str {
    match key.ecosystem {
        Ecosystem::AppleHealth => "ios",
        Ecosystem::HealthConnect => "android",
        Ecosystem::HearthFit => "hearth_fit",
    }
}

fn offset(iso: &str, origin: i64) -> Option<f64> {
    let timestamp = DateTime::parse_from_rfc3339(iso).ok()?.timestamp_millis();
    Some((timestamp - origin) as f64 / 1000.)
}

fn time(p: &Value, origin: i64, shift: f64) -> Option<f64> {
    p["offset_sec"]
        .as_f64()
        .map(|t| t + shift)
        .or_else(|| offset(p["t"].as_str()?, origin))
}

fn items(raw: &str) -> Vec<Value> {
    serde_json::from_str(raw).unwrap_or_default()
}

pub(super) fn load(
    conn: &Connection,
    w: &CanonicalWorkout,
    max_hr: u16,
    detail: bool,
    canonical: bool,
) -> Result<Streams> {
    let outdoor = matches!(
        w.subtype,
        RunningOutdoor | CyclingOutdoor | Walking | Hiking | SwimmingOutdoor
    );
    let ride = matches!(w.subtype, CyclingIndoor | CyclingOutdoor);
    let mut status = if outdoor { "none" } else { "indoor" };
    let mut route = Vec::new();
    let mut hr = Vec::new();
    let mut heart = canonical.then(crate::canonical_v1::Heart::default);
    let mut pauses = Vec::new();
    let mut intervals = Vec::new();
    let span = w.duration_ms as f64 / 1000.;
    let source = w
        .source_keys
        .iter()
        .find(|k| k.ecosystem != Ecosystem::HearthFit);
    let mut streams = Streams::default();
    let mut query = conn.prepare_cached(
        "SELECT w.start_time,w.is_indoor,w.route_status,w.device_id,
          CASE WHEN ?3 THEN s.hr_samples_json END,
          CASE WHEN ?4 THEN s.splits_json END,
          CASE WHEN ?5 THEN s.pause_intervals_json END,
          CASE WHEN ?6 AND w.is_indoor=0 AND w.route_status='complete'
                    AND s.route_revision=w.route_revision THEN s.gps_points_json END
         FROM raw_workouts w LEFT JOIN workout_streams s ON s.workout_id=w.id
         WHERE w.is_deleted=0 AND w.ecosystem=?1 AND w.origin_record_id=?2",
    )?;
    // Even a merged workout can have different primary, HR, route and split sources.
    let mut fallback = None;
    // This gate must survive either ordering of a secondary GPS source
    // and the primary record, including a stale or deleted primary.
    let mut primary_route_policy = Some("hidden");
    for k in w
        .source_keys
        .iter()
        .filter(|k| k.ecosystem != Ecosystem::HearthFit)
    {
        let gps = outdoor
            && w.gps_route_points
                .as_ref()
                .is_some_and(|a| &a.source_key == k && a.value > 0);
        let row = query
            .query_row(
                params![
                    platform(k),
                    k.origin_record_id,
                    canonical
                        || w.hr_series_count
                            .as_ref()
                            .is_some_and(|a| &a.source_key == k),
                    w.has_splits.as_ref().is_some_and(|a| &a.source_key == k),
                    detail
                        && w.has_pause_intervals
                            .as_ref()
                            .is_some_and(|a| &a.source_key == k),
                    detail && gps
                ],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, bool>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, Option<String>>(4)?,
                        r.get::<_, Option<String>>(5)?,
                        r.get::<_, Option<String>>(6)?,
                        r.get::<_, Option<String>>(7)?,
                    ))
                },
            )
            .optional()?;
        let Some((start, indoor, consent, device, samples, splits, paused, trace)) = row else {
            continue;
        };
        let Some(shift) = offset(&start, w.start_ms) else {
            continue;
        };
        if k == &w.primary_key {
            primary_route_policy = match (indoor, consent.as_str()) {
                (true, _) => Some("indoor"),
                (false, "pending_foreground_consent") => Some("hidden"),
                _ => None,
            };
        }
        if k == &w.primary_key
            || Some(k) == source && w.primary_key.ecosystem == Ecosystem::HearthFit
        {
            fallback = Some((k, device));
        }
        if let Some(raw) = samples {
            if let Some(heart) = &mut heart {
                if let Ok(start) = DateTime::parse_from_rfc3339(&start) {
                    heart.stream(w, k, start.timestamp_millis(), &raw);
                }
            } else {
                hr = items(&raw)
                    .iter()
                    .filter_map(|p| Some((time(p, w.start_ms, shift)?, p["bpm"].as_f64()?)))
                    .collect();
            }
        }
        if let Some(raw) = splits {
            let mut start = shift;
            for p in items(&raw) {
                let (Some(distance), Some(seconds)) =
                    (p["distance_m"].as_f64(), p["duration_sec"].as_f64())
                else {
                    break;
                };
                if distance <= 0. || seconds <= 0. || start >= span {
                    break;
                }
                intervals.push(Interval {
                    start,
                    end: start + seconds,
                    distance,
                    avg: p["avg_hr_bpm"]
                        .as_f64()
                        .filter(|b| (20.0..=260.0).contains(b)),
                });
                start += seconds;
            }
        }
        if let Some(raw) = paused {
            pauses = items(&raw)
                .iter()
                .filter_map(|p| {
                    let edge = |i: usize, name: &str| {
                        p[i].as_f64()
                            .or_else(|| p[name].as_f64())
                            .map(|t| t + shift)
                            .or_else(|| offset(p[name].as_str()?, w.start_ms))
                    };
                    let start = edge(0, "start")?.max(0.);
                    let end = edge(1, "end")?.min(span);
                    (end > start).then(|| json!({"start":start,"end":end}))
                })
                .take(1000)
                .collect();
        }
        if gps && !indoor && consent == "complete" {
            streams.has_route = true;
            if let Some(raw) = trace {
                (status, route) = trimmed_route(
                    &raw,
                    w.start_ms,
                    shift,
                    span,
                    w.distance_meters.as_ref().map(|m| m.value),
                );
            }
        }
    }
    if let Some(reason) = primary_route_policy.filter(|_| outdoor) {
        status = reason;
        route.clear();
        streams.has_route = false;
    }
    // Current phones also sync independent, timestamped observations. Never
    // join on time alone or use samples linked to a different workout.
    if let Some((key, device)) = fallback {
        if !canonical && hr.is_empty() {
            let mut q = conn.prepare_cached(
                "SELECT sample_time,bpm FROM raw_hr_samples
                 WHERE is_deleted=0 AND ecosystem=?1 AND (workout_origin_id=?2 OR
                   (workout_origin_id IS NULL AND device_id=?3))
                 AND sample_time >= strftime('%Y-%m-%dT%H:%M:%S',?4/1000,'unixepoch')
                 AND sample_time < strftime('%Y-%m-%dT%H:%M:%S',?5/1000+1,'unixepoch')",
            )?;
            for row in q.query_map(
                params![
                    platform(key),
                    key.origin_record_id,
                    device,
                    w.start_ms,
                    w.end_ms
                ],
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, f64>(1)?)),
            )? {
                let (iso, bpm) = row?;
                if let Some(t) = offset(&iso, w.start_ms) {
                    hr.push((t, bpm));
                }
            }
        }
        if intervals.is_empty()
            && matches!(
                w.subtype,
                RunningIndoor
                    | RunningOutdoor
                    | Walking
                    | Hiking
                    | CyclingIndoor
                    | CyclingOutdoor
                    | SwimmingIndoor
                    | SwimmingOutdoor
            )
        {
            let metric = match w.subtype {
                CyclingIndoor | CyclingOutdoor => "distance_cycling_m",
                SwimmingIndoor | SwimmingOutdoor => "distance_swimming_m",
                _ => "distance_walk_run_m",
            };
            let mut q = conn.prepare_cached(
                "SELECT start_time,end_time,coalesce(real_value,int_value) FROM raw_activity_samples
                 WHERE is_deleted=0 AND ecosystem=?1 AND device_id=?2 AND metric_type IN ('distance',?3)
                 AND start_time >= strftime('%Y-%m-%dT%H:%M:%S',?4/1000,'unixepoch','-1 day')
                 AND start_time < strftime('%Y-%m-%dT%H:%M:%S',?5/1000+1,'unixepoch')
                 AND julianday(end_time)>julianday(?4/1000,'unixepoch')
                 AND coalesce(real_value,int_value)>0 ORDER BY start_time,end_time"
            )?;
            for row in q.query_map(
                params![platform(key), device, metric, w.start_ms, w.end_ms],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, f64>(2)?,
                    ))
                },
            )? {
                let (a, b, distance) = row?;
                if let (Some(start), Some(end)) = (offset(&a, w.start_ms), offset(&b, w.start_ms)) {
                    intervals.push(Interval {
                        start,
                        end,
                        distance,
                        avg: None,
                    });
                }
            }
        }
    }
    if let Some(mut heart) = heart {
        heart.collect(conn, w)?;
        let (summary, zones) = heart.summary(w, max_hr);
        streams.zones = zones;
        streams.avg = summary["mean_bpm"].as_f64();
        streams.peak = summary["peak_bpm"].as_f64();
        if detail {
            hr = heart.series(w.start_ms);
        }
    } else {
        hr.retain(|&(t, b)| (0.0..=span).contains(&t) && (20.0..=260.0).contains(&b));
        hr.sort_by(|a, b| a.0.total_cmp(&b.0));
        // CardioWorkoutDetail weights each HR observation by coverage (max
        // five minutes), and only extrapolates the last positive interval.
        // An isolated reading is still charted, but earns no zone time.
        let mut last_step = 0.;
        let mut weighted = 0.;
        let mut sum = 0.;
        for (i, &(t, bpm)) in hr.iter().enumerate() {
            let seconds = if let Some(&(next, _)) = hr.get(i + 1) {
                let step = (next - t).min(300.);
                if step > 0. {
                    last_step = step;
                }
                step
            } else {
                (span - t).min(last_step)
            };
            streams.zones[usize::from(zone(bpm, max_hr) - 1)] += seconds;
            streams.peak = Some(streams.peak.unwrap_or_default().max(bpm));
            weighted += seconds * bpm;
            sum += bpm;
        }
        let seconds: f64 = streams.zones.iter().sum();
        streams.avg = if seconds > 0. {
            Some(weighted / seconds)
        } else if !hr.is_empty() {
            Some(sum / hr.len() as f64)
        } else {
            w.avg_hr_bpm.as_ref().map(|m| m.value)
        };
        streams.peak = streams
            .peak
            .or_else(|| w.max_hr_bpm.as_ref().map(|m| m.value));
    }
    streams.has_hr = streams.avg.is_some() || streams.peak.is_some();
    let track = Track::build(intervals, span);
    let targets: &[f64] = match w.subtype {
        RunningIndoor | RunningOutdoor => &[1000., MILE, 5000., 10000., 21097.5],
        CyclingIndoor | CyclingOutdoor => &[10000., 20000., 40000.],
        _ => &[],
    };
    streams.efforts = targets
        .iter()
        .filter_map(|&d| track.best(d).map(|t| json!({"distance":d,"duration":t})))
        .collect();
    if detail {
        let units = if ride { 5. } else { 1. };
        streams.detail = json!({
            "max_hr":max_hr,"zones":streams.zones,"efforts":streams.efforts,
            "hr":chart(&hr,span,max_hr),"pauses":pauses,
            "splits":track.splits(1000.*units,&hr),"miles":track.splits(MILE*units,&hr),
            "route_status":status,"route":route,
        });
    }
    Ok(streams)
}

fn chart(hr: &[(f64, f64)], span: f64, max_hr: u16) -> Vec<Value> {
    let point = |t: f64, b: f64| json!({"offset":t,"bpm":b,"zone":zone(b,max_hr)});
    if hr.len() <= HR_LIMIT {
        return hr.iter().map(|&(t, b)| point(t, b)).collect();
    }
    let mut bins = [(0., 0., 0.); HR_LIMIT];
    for &(t, b) in hr {
        let i = ((t / span.max(1.) * HR_LIMIT as f64) as usize).min(HR_LIMIT - 1);
        bins[i].0 += t;
        bins[i].1 += b;
        bins[i].2 += 1.;
    }
    bins.into_iter()
        .filter(|bin| bin.2 > 0.)
        .map(|(t, b, n)| point(t / n, b / n))
        .collect()
}

struct Interval {
    start: f64,
    end: f64,
    distance: f64,
    avg: Option<f64>,
}

struct Track {
    // Cumulative distance and moving seconds, plus wall clock split ends.
    knots: Vec<(f64, f64, f64)>,
    averages: Vec<Option<f64>>,
}

impl Track {
    fn build(mut intervals: Vec<Interval>, span: f64) -> Self {
        intervals.sort_by(|a, b| a.start.total_cmp(&b.start).then(a.end.total_cmp(&b.end)));
        let mut knots = Vec::new();
        let mut averages = Vec::new();
        let (mut meters, mut moving, mut cursor) = (0., 0., 0.);
        for i in intervals {
            let start = i.start.max(cursor);
            let end = i.end.min(span);
            if end <= start || !i.distance.is_finite() || i.distance <= 0. {
                continue;
            }
            if knots.is_empty() {
                knots.push((0., 0., start));
            }
            meters += i.distance * ((end - start) / (i.end - i.start));
            moving += end - start;
            cursor = end;
            knots.push((meters, moving, end));
            averages.push(i.avg);
        }
        Self { knots, averages }
    }

    // Piecewise constant speed within each measured interval. Never infer
    // splits from just a workout's total distance or from the private route.
    fn at(&self, meters: f64) -> (f64, f64, usize) {
        if meters <= 0. {
            return (0., self.knots[0].2, 0);
        }
        let i = self
            .knots
            .partition_point(|p| p.0 < meters)
            .min(self.knots.len() - 1);
        let (d, t, wall) = self.knots[i];
        let (prev, prev_t, _) = self.knots[i - 1];
        let tail = (d - meters) / (d - prev) * (t - prev_t);
        (t - tail, wall - tail, i)
    }

    // A minimum occurs when either endpoint touches an interval boundary.
    fn best(&self, distance: f64) -> Option<f64> {
        let total = self.knots.last()?.0;
        if total < distance {
            return None;
        }
        self.knots
            .iter()
            .flat_map(|p| [p.0, p.0 - distance])
            .filter(|&a| a >= 0. && a + distance <= total)
            .map(|a| self.at(a + distance).0 - self.at(a).0)
            .filter(|&t| t > 0.)
            .min_by(f64::total_cmp)
    }

    fn splits(&self, length: f64, hr: &[(f64, f64)]) -> Vec<Value> {
        let mut result = Vec::new();
        let Some(&(total, _, _)) = self.knots.last() else {
            return result;
        };
        let (mut t, mut start, mut previous) = self.at(0.);
        let mut cursor = hr.partition_point(|p| p.0 < start);
        let mut d = 0.;
        while total - d >= 10. && result.len() < 1000 {
            let next = (d + length).min(total);
            let (moving, end, i) = self.at(next);
            let begin = cursor;
            let mut sum = 0.;
            while cursor < hr.len() && hr[cursor].0 <= end {
                sum += hr[cursor].1;
                cursor += 1;
            }
            let avg = if cursor > begin {
                Some(sum / (cursor - begin) as f64)
            } else if i == previous + 1 && self.knots[previous].0 == d && self.knots[i].0 == next {
                self.averages[previous]
            } else {
                None
            };
            result.push(
                json!({"start":start,"end":end,"duration":moving-t,"distance":next-d,"avg":avg}),
            );
            (t, start, previous, d) = (moving, end, i, next);
        }
        result
    }
}

#[derive(Clone, Copy)]
struct Point {
    t: f64,
    lat: f64,
    lon: f64,
}

impl Point {
    fn distance(self, other: Self) -> f64 {
        let half = |deg: f64| (deg.to_radians() / 2.).sin().powi(2);
        let a = half(self.lat - other.lat)
            + self.lat.to_radians().cos()
                * other.lat.to_radians().cos()
                * half(self.lon - other.lon);
        12_742_000. * a.clamp(0., 1.).sqrt().asin()
    }
}

fn trimmed_route(
    raw: &str,
    origin: i64,
    shift: f64,
    span: f64,
    reported: Option<f64>,
) -> (&'static str, Vec<Value>) {
    // Fail closed on invalid points. Dropping a malformed endpoint before
    // determining the privacy centers could expose a later visit to it.
    let Some(mut points) =
        items(raw)
            .iter()
            .map(|p| {
                let lat = p["lat"].as_f64()?;
                let lon = p["lon"].as_f64()?;
                let t = time(p, origin, shift)?;
                ((-90.0..=90.0).contains(&lat) && (-180.0..=180.0).contains(&lon))
                    .then_some(Point { t, lat, lon })
            })
            .collect::<Option<Vec<_>>>()
    else {
        return ("hidden", vec![]);
    };
    points.sort_by(|a, b| a.t.total_cmp(&b.t));
    let Some(&first) = points.first() else {
        return ("hidden", vec![]);
    };
    let last = points[points.len() - 1];
    let total: f64 = points.windows(2).map(|p| p[0].distance(p[1])).sum();
    if total <= 2. * TRIM || reported.is_some_and(|d| d <= 2. * TRIM) {
        return ("short", vec![]);
    }
    let mut visible = Vec::new();
    let mut distance = 0.;
    let mut gap = false;
    for pair in points.windows(2) {
        let (prev, p) = (pair[0], pair[1]);
        let step = prev.distance(p);
        distance += step;
        gap |= p.t - prev.t > 30. || step > 200.;
        if !(0.0..=span).contains(&p.t)
            || distance <= TRIM
            || total - distance <= TRIM
            || p.distance(first) <= TRIM
            || p.distance(last) <= TRIM
        {
            gap = true;
            continue;
        }
        visible.push((p, distance, gap && !visible.is_empty()));
        gap = false;
    }
    if visible.len() < 2 {
        return ("hidden", vec![]);
    }
    // Carry breaks across decimation so a hidden section never looks like
    // an observed stretch. Preserve the first and last visible points.
    let n = visible.len().min(GPS_LIMIT);
    let mut previous = 0;
    let route = (0..n)
        .map(|i| {
            let idx = i * (visible.len() - 1) / (n - 1);
            let (p, d, _) = visible[idx];
            let gap = visible[previous..=idx].iter().any(|x| x.2);
            previous = idx + 1;
            json!({"offset":p.t,"lat":p.lat,"lon":p.lon,"distance":(d*100.).round()/100.,"gap":gap})
        })
        .collect();
    ("complete", route)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::{Database, MasterKey};
    use crate::dedupe_bridge::{load_dedupe_engine, sync_vault_to_dedupe_engine};

    #[test]
    fn detail_only_streams_use_the_selected_source_and_live_consent() -> Result<()> {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([12; 32]))?;
        db.conn().execute_batch(
            "INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,
                canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,
                route_status,ingested_at) VALUES('test','ios','private-origin','private-device',
                'running','running','private-title','2026-12-30T07:00:00Z','2026-12-30T07:30:00Z',
                1800,1750,'complete','2026-12-30T07:30:00Z');
             INSERT INTO workout_streams(workout_id,hr_samples_json,gps_points_json,splits_json,
                pause_intervals_json,updated_at) VALUES('test',
                '[{\"offset_sec\":0,\"bpm\":119},{\"offset_sec\":60,\"bpm\":140},{\"offset_sec\":500,\"bpm\":180}]',
                '[{\"offset_sec\":0,\"lat\":0,\"lon\":0},{\"offset_sec\":60,\"lat\":0,\"lon\":0.003},
                  {\"offset_sec\":120,\"lat\":0,\"lon\":0.005},{\"offset_sec\":180,\"lat\":0,\"lon\":0.008}]',
                '[{\"distance_m\":1000,\"duration_sec\":300},{\"distance_m\":1000,\"duration_sec\":260}]',
                '[[90,140]]','2026-12-30T07:30:00Z');"
        )?;
        sync_vault_to_dedupe_engine(&mut db)?;
        let engine = load_dedupe_engine(&db)?;
        let w = &engine.canonical_workouts()[0];
        let index = load(db.conn(), w, 200, false, false)?;
        assert!(index.has_route && index.has_hr && index.detail.is_null());
        assert_eq!(
            index.avg,
            Some((119. * 60. + 140. * 300. + 180. * 300.) / 660.)
        );
        assert_eq!(index.peak, Some(180.));
        assert_eq!(index.zones, [60., 0., 300., 0., 300.]);
        assert_eq!(index.efforts[0], json!({"distance":1000.,"duration":260.}));
        let detail = load(db.conn(), w, 200, true, false)?.detail;
        assert_eq!(detail["route_status"], "complete");
        assert_eq!(detail["route"].as_array().unwrap().len(), 2);
        assert_eq!(detail["pauses"][0], json!({"start":90.,"end":140.}));
        assert_eq!(detail["splits"][0]["avg"], 129.5);
        assert_eq!(detail["miles"][0]["distance"], MILE);
        assert_eq!(detail["hr"][2]["zone"], 5);
        assert!(!detail.to_string().contains("private-"));

        db.conn().execute(
            "UPDATE raw_workouts SET route_status='pending_foreground_consent'",
            [],
        )?;
        let hidden = load(db.conn(), w, 200, true, false)?;
        assert!(!hidden.has_route);
        assert_eq!(hidden.detail["route"], json!([]));
        assert_eq!(hidden.detail["route_status"], "hidden");
        db.conn().execute(
            "UPDATE raw_workouts SET route_status='complete',is_indoor=1",
            [],
        )?;
        let indoor = load(db.conn(), w, 200, true, false)?;
        assert!(!indoor.has_route);
        assert_eq!(indoor.detail["route_status"], "indoor");
        assert_eq!(indoor.detail["route"], json!([]));

        // Exercise independent HealthKit-style observations. A different
        // workout, different device, and an out-of-window sample must stay out.
        db.conn().execute_batch(
            "DELETE FROM workout_streams;
             INSERT INTO raw_hr_samples(id,ecosystem,origin_record_id,device_id,workout_origin_id,
                sample_time,bpm,ingested_at) VALUES
                ('1','ios','a','private-device',NULL,'2026-12-30T07:01:00.000Z',150,'test'),
                ('2','ios','b','private-device','other','2026-12-30T07:03:00Z',123,'test'),
                ('3','ios','c','other',NULL,'2026-12-30T07:04:00Z',111,'test'),
                ('4','ios','d','private-device',NULL,'2026-12-30T07:30:00.250Z',90,'test');
             INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,
                metric_type,start_time,end_time,real_value,ingested_at) VALUES
                ('1','ios','a','private-device','watch','distance','2026-12-30T07:00:00Z',
                '2026-12-30T07:06:00Z',1000,'test');",
        )?;
        let fallback = load(db.conn(), w, 200, true, false)?;
        assert_eq!(
            fallback.detail["hr"],
            json!([{"offset":60.,"bpm":150.,"zone":3}])
        );
        assert_eq!(fallback.zones, [0.; 5]);
        assert_eq!(fallback.detail["splits"][0]["duration"], 360.);
        Ok(())
    }

    #[test]
    fn privacy_circles_cover_return_visits_before_downsampling() {
        let points: Vec<_> = (0..5000)
            .map(|i| {
                let lon = match i {
                    2000 => 0.0001,
                    2800 => 0.0499,
                    _ => f64::from(i) * 0.00001,
                };
                json!({"offset_sec":i,"lat":0.,"lon":lon,"alt_m":123,"note":"private"})
            })
            .collect();
        let raw = json!(points).to_string();
        let (status, visible) = trimmed_route(&raw, 0, 0., 5000., None);
        assert_eq!(status, "complete");
        assert_eq!(visible.len(), GPS_LIMIT);
        assert!(visible.iter().all(|p| {
            let lon = p["lon"].as_f64().unwrap();
            lon > 0.00179 && lon < 0.0482 && p.as_object().unwrap().len() == 5
        }));
        assert!(visible.iter().filter(|p| p["gap"] == true).count() >= 2);
        assert_eq!(
            trimmed_route(&raw, 0, 0., 5000., Some(400.)),
            ("short", vec![])
        );
        assert_eq!(
            trimmed_route("[{}]", 0, 0., 5000., None),
            ("hidden", vec![])
        );
        let hr: Vec<_> = (0..1200).map(|s| (f64::from(s), 150.)).collect();
        assert_eq!(chart(&hr, 1200., 190).len(), HR_LIMIT);
    }

    #[test]
    fn clipped_intervals_do_not_double_count_overlap_or_bridge_a_pause() {
        let intervals = [(-50., 50., 1000.), (45., 145., 1000.), (200., 250., 1000.)].map(
            |(start, end, distance)| Interval {
                start,
                end,
                distance,
                avg: None,
            },
        );
        let track = Track::build(intervals.into(), 250.);
        let rows = track.splits(1000., &[]);
        assert_eq!(
            rows[0],
            json!({"start":0.,"end":100.,"duration":100.,"distance":1000.,"avg":null})
        );
        assert_eq!(rows[1]["end"], 227.5);
        assert_eq!(rows[1]["duration"], 72.5);
        assert_eq!(track.best(1000.), Some(50.));
        assert_eq!(track.best(5000.), None);
    }
}

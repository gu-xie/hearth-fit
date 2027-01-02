//! Private phone feed only. Read bounded windows once, keeping every device
//! and HRV method separate until source selection.
use super::*;
use chrono::DateTime;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HeartPoint {
    pub start_ms: i64,
    pub mean: f64,
    pub break_before: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Vital {
    pub source: String,
    pub fallback: bool,
    pub value: f64,
    pub kind: String,
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub minimum: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub maximum: Option<f64>,
    #[serde(skip_serializing_if = "Vec::is_empty", default)]
    pub series: Vec<HeartPoint>,
}

#[derive(Default, Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Vitals {
    pub readings: BTreeMap<String, Vital>,
    pub missing: BTreeMap<String, String>,
}

struct Sample {
    device: Device,
    kind: String,
    metric: String,
    start: i64,
    end: Option<i64>,
    value: f64,
    paired: bool,
}

fn read(
    db: &Database,
    windows: &[(i64, i64, NaiveDate)],
    mut accept: impl FnMut(Sample, usize),
) -> Result<()> {
    let (Some(first), Some(last)) = (windows.first(), windows.last()) else {
        return Ok(());
    };
    let (start, end) = (first.0, last.1);
    let candidate = |time| windows.partition_point(|w| w.1 <= time);
    // Widen the indexed text comparison for non-UTC RFC3339 offsets. The
    // exact half-open check below always uses absolute milliseconds.
    let date = |t| DateTime::from_timestamp_millis(t).map(|x| x.date_naive().to_string());
    let mut stmt = db.conn().prepare(
        "SELECT ecosystem,device_id,device_kind,sample_time,bpm FROM raw_hr_samples
         WHERE is_deleted=0 AND sample_time>=?1 AND sample_time<?2",
    )?;
    let mut rows = stmt.query([date(start - DAY), date(end + 2 * DAY)])?;
    while let Some(row) = rows.next()? {
        if let Ok(t) = DateTime::parse_from_rfc3339(row.get_ref(3)?.as_str()?) {
            // Skip daytime points before decoding or allocating source strings.
            let time = t.timestamp_millis();
            let i = candidate(time);
            if !windows.get(i).is_some_and(|w| w.0 <= time) {
                continue;
            }
            accept(
                Sample {
                    device: Device {
                        platform: row.get(0)?,
                        id: row.get(1)?,
                    },
                    kind: row.get(2)?,
                    metric: "heart_rate".into(),
                    start: time,
                    end: None,
                    value: row.get(4)?,
                    paired: false,
                },
                i,
            );
        }
    }
    let mut stmt=db.conn().prepare(
        "WITH candidates AS (
           SELECT * FROM raw_vital_samples WHERE is_deleted=0
             AND recorded_at_ms>=?1 AND recorded_at_ms<?2
           UNION ALL
           SELECT * FROM raw_vital_samples WHERE is_deleted=0
             AND metric_type='skin_temperature' AND recorded_at_ms<?1 AND end_at_ms>=?1
         )
         SELECT ecosystem,device_id,device_kind,lower(method),recorded_at_ms,NULL,value_ms,0
         FROM raw_hrv_samples WHERE is_deleted=0 AND recorded_at_ms>=?1 AND recorded_at_ms<?2
         UNION ALL
         SELECT v.ecosystem,v.device_id,v.device_kind,v.metric_type,v.recorded_at_ms,v.end_at_ms,v.value,
            EXISTS(SELECT 1 FROM raw_vital_samples b
              WHERE b.ecosystem=v.ecosystem AND b.device_id=v.device_id AND b.is_deleted=0
              AND b.metric_type='skin_temperature' AND b.value_kind='nightly_value'
              AND b.origin_record_id=substr(v.origin_record_id,1,instr(v.origin_record_id,':delta:')-1)||':baseline'
              AND instr(v.origin_record_id,':delta:')>1
              AND b.recorded_at_ms<=v.recorded_at_ms AND v.recorded_at_ms<=b.end_at_ms)
         FROM candidates v WHERE v.metric_type IN ('oxygen_saturation','respiratory_rate')
          OR (v.metric_type='skin_temperature'
              AND ((v.ecosystem='ios' AND v.value_kind='nightly_value')
                OR (v.ecosystem='android' AND v.value_kind='delta')))")?;
    let mut rows = stmt.query([start, end])?;
    while let Some(row) = rows.next()? {
        let time = row.get(4)?;
        accept(
            Sample {
                device: Device {
                    platform: row.get(0)?,
                    id: row.get(1)?,
                },
                kind: row.get(2)?,
                metric: row.get(3)?,
                start: time,
                end: row.get(5)?,
                value: row.get(6)?,
                paired: row.get(7)?,
            },
            candidate(time),
        );
    }
    Ok(())
}

fn series(start: i64, samples: &[Sample]) -> Vec<HeartPoint> {
    let mut bins = BTreeMap::<i64, (f64, usize, bool)>::new();
    let mut previous = None;
    for s in samples {
        let bucket = start + (s.start - start) / (5 * MIN) * (5 * MIN);
        let entry = bins.entry(bucket).or_default();
        entry.0 += s.value;
        entry.1 += 1;
        entry.2 |= previous.is_some_and(|p| s.start - p > 15 * MIN);
        previous = Some(s.start);
    }
    bins.into_iter()
        .map(|(start_ms, (sum, count, break_before))| HeartPoint {
            start_ms,
            mean: sum / count as f64,
            break_before,
        })
        .collect()
}

type Groups = BTreeMap<String, BTreeMap<Device, Vec<Sample>>>;

pub(super) fn attach(
    db: &Database,
    days: &mut [Day],
    devices: &BTreeMap<NaiveDate, Device>,
) -> Result<()> {
    let windows: Vec<_> = days
        .iter()
        .filter_map(|d| d.main_sleep.as_ref())
        .map(|s| (s.start_ms, s.end_ms, s.date))
        .collect();
    let mut nights = BTreeMap::<NaiveDate, Groups>::new();
    read(db, &windows, |s, i| {
        let night = if let Some(end) = s
            .end
            .filter(|&e| e > s.start && s.metric == "skin_temperature")
        {
            windows[i..]
                .iter()
                .take_while(|w| w.0 <= end)
                .filter_map(|&(a, b, d)| {
                    let overlap = end.min(b) - s.start.max(a);
                    ((a <= end && end < b) || overlap > (end - s.start) / 2).then_some((overlap, d))
                })
                .max_by_key(|&(overlap, d)| (overlap, std::cmp::Reverse(d)))
                .map(|(_, d)| d)
        } else {
            windows.get(i).filter(|w| w.0 <= s.start).map(|w| w.2)
        };
        if let Some(d) = night {
            nights
                .entry(d)
                .or_default()
                .entry(s.metric.clone())
                .or_default()
                .entry(s.device.clone())
                .or_default()
                .push(s);
        }
    })?;
    let mut wrist = BTreeMap::<Device, BTreeMap<NaiveDate, f64>>::new();
    for day in days {
        let Some(session) = &mut day.main_sleep else {
            continue;
        };
        let Some(report) = &mut session.report else {
            continue;
        };
        let primary = &devices[&day.date];
        let mut vitals = Vitals::default();
        for (metric, by_device) in nights.remove(&day.date).unwrap_or_default() {
            if metric == "skin_temperature" {
                for (device, samples) in &by_device {
                    if device.platform == "ios" {
                        let mean =
                            samples.iter().map(|s| s.value).sum::<f64>() / samples.len() as f64;
                        wrist
                            .entry(device.clone())
                            .or_default()
                            .insert(day.date, mean);
                    }
                }
            }
            let Some((device, mut samples)) = by_device
                .into_iter()
                .max_by_key(|(device, v)| (device == primary, v.len()))
            else {
                continue;
            };
            samples.sort_by_key(|s| s.start);
            let values: Vec<_> = samples.iter().map(|s| s.value).collect();
            let mut reading = Vital {
                source: if &device == primary {
                    report.source.clone()
                } else {
                    friendly(&device.platform, &samples[0].kind)
                },
                fallback: &device != primary,
                value: values.iter().sum::<f64>() / values.len() as f64,
                kind: metric.clone(),
                minimum: None,
                maximum: None,
                series: vec![],
            };
            match metric.as_str() {
                "heart_rate" => {
                    reading.minimum = values.iter().copied().reduce(f64::min);
                    reading.maximum = values.iter().copied().reduce(f64::max);
                    reading.series = series(session.start_ms, &samples);
                }
                "sdnn" | "rmssd" => reading.value = compute_median(&values).unwrap(),
                "skin_temperature" if device.platform == "ios" => {
                    let prior: Vec<_> = wrist[&device]
                        .range(day.date - Duration::days(28)..day.date)
                        .map(|(_, v)| *v)
                        .collect();
                    if prior.len() < 7 {
                        vitals
                            .missing
                            .insert(metric, "Fewer than 7 wrist temperature nights".into());
                        continue;
                    }
                    reading.value -= compute_median(&prior).unwrap();
                    reading.kind = "wrist_change_28d".into();
                }
                "skin_temperature" => {
                    reading.kind = if samples.iter().all(|s| s.paired) {
                        "skin_change_from_baseline"
                    } else {
                        "recorded_skin_change"
                    }
                    .into();
                }
                "oxygen_saturation" | "respiratory_rate" => {}
                _ => continue,
            }
            vitals.readings.insert(metric, reading);
        }
        for key in [
            "heart_rate",
            "sdnn",
            "rmssd",
            "respiratory_rate",
            "oxygen_saturation",
            "skin_temperature",
        ] {
            if !vitals.readings.contains_key(key) {
                vitals
                    .missing
                    .entry(key.into())
                    .or_insert_with(|| "No recorded samples during sleep".into());
            }
        }
        report.vitals = Some(vitals);
    }
    Ok(())
}

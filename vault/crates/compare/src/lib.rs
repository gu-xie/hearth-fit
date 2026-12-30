use pulsebridge_core::types::GpsPoint;
use serde::{Deserialize, Serialize};

pub const COMPARE_ALGO_VERSION: &str = "compare-v2.0";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExclusionWindow {
    pub start_sec: usize,
    pub end_sec: usize,
    pub reason: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HrAgreementStats {
    pub algo_version: String,
    pub duration_sec: usize,
    pub valid_seconds: usize,
    pub excluded_seconds: usize,
    pub mutual_coverage_pct: f64,
    pub apple_avg_bpm: Option<f64>,
    pub apple_peak_bpm: Option<f64>,
    pub fitbit_avg_bpm: Option<f64>,
    pub fitbit_peak_bpm: Option<f64>,
    /// Mean(fitbit - apple) over mutually valid seconds.
    pub mean_bias_bpm: Option<f64>,
    pub mae_bpm: Option<f64>,
    pub rmse_bpm: Option<f64>,
    /// Positive lag = Fitbit trailing Apple. Suppressed (`None`) when variance or coverage is insufficient.
    pub estimated_lag_sec: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GpsComparisonStats {
    pub apple_gps_distance_m: f64,
    pub fitbit_gps_distance_m: f64,
    pub median_offset_m: Option<f64>,
    pub p95_offset_m: Option<f64>,
    pub max_drift_m: Option<f64>,
    pub max_drift_offset_sec: Option<f64>,
    pub matched_points: usize,
}

/// Computes HR agreement strictly over mutually valid 1 Hz samples `[0..duration)`.
/// Never fabricates values across `None` dropouts or pauses.
pub fn compute_hr_agreement(apple_1hz: &[Option<f64>], fitbit_1hz: &[Option<f64>]) -> HrAgreementStats {
    let n = apple_1hz.len().min(fitbit_1hz.len());
    if n == 0 {
        return HrAgreementStats {
            algo_version: COMPARE_ALGO_VERSION.to_string(),
            duration_sec: 0,
            valid_seconds: 0,
            excluded_seconds: 0,
            mutual_coverage_pct: 0.0,
            apple_avg_bpm: None,
            apple_peak_bpm: None,
            fitbit_avg_bpm: None,
            fitbit_peak_bpm: None,
            mean_bias_bpm: None,
            mae_bpm: None,
            rmse_bpm: None,
            estimated_lag_sec: None,
        };
    }

    let mut valid_n = 0usize;
    let mut sum_a = 0.0;
    let mut sum_f = 0.0;
    let mut sum_diff = 0.0;
    let mut sum_abs = 0.0;
    let mut sum_sq = 0.0;
    let mut peak_a: Option<f64> = None;
    let mut peak_f: Option<f64> = None;

    for i in 0..n {
        if let Some(a) = apple_1hz[i] {
            if a.is_finite() {
                peak_a = Some(peak_a.map_or(a, |p| p.max(a)));
            }
        }
        if let Some(f) = fitbit_1hz[i] {
            if f.is_finite() {
                peak_f = Some(peak_f.map_or(f, |p| p.max(f)));
            }
        }
        if let (Some(a), Some(f)) = (apple_1hz[i], fitbit_1hz[i]) {
            if a.is_finite() && f.is_finite() {
                valid_n += 1;
                sum_a += a;
                sum_f += f;
                let d = f - a;
                sum_diff += d;
                sum_abs += d.abs();
                sum_sq += d * d;
            }
        }
    }

    let excluded = n - valid_n;
    let cov_pct = (valid_n as f64) * 100.0 / (n as f64);

    if valid_n == 0 {
        return HrAgreementStats {
            algo_version: COMPARE_ALGO_VERSION.to_string(),
            duration_sec: n,
            valid_seconds: 0,
            excluded_seconds: excluded,
            mutual_coverage_pct: 0.0,
            apple_avg_bpm: None,
            apple_peak_bpm: peak_a,
            fitbit_avg_bpm: None,
            fitbit_peak_bpm: peak_f,
            mean_bias_bpm: None,
            mae_bpm: None,
            rmse_bpm: None,
            estimated_lag_sec: None,
        };
    }

    let avg_a = sum_a / (valid_n as f64);
    let avg_f = sum_f / (valid_n as f64);
    let bias = sum_diff / (valid_n as f64);
    let mae = sum_abs / (valid_n as f64);
    let rmse = (sum_sq / (valid_n as f64)).sqrt();

    let lag = if cov_pct >= 50.0 {
        estimate_normalized_lag(apple_1hz, fitbit_1hz, 15)
    } else {
        None
    };

    HrAgreementStats {
        algo_version: COMPARE_ALGO_VERSION.to_string(),
        duration_sec: n,
        valid_seconds: valid_n,
        excluded_seconds: excluded,
        mutual_coverage_pct: cov_pct,
        apple_avg_bpm: Some(avg_a),
        apple_peak_bpm: peak_a,
        fitbit_avg_bpm: Some(avg_f),
        fitbit_peak_bpm: peak_f,
        mean_bias_bpm: Some(bias),
        mae_bpm: Some(mae),
        rmse_bpm: Some(rmse),
        estimated_lag_sec: lag,
    }
}

/// Normalized Pearson cross-correlation over `[-max_lag, +max_lag]`.
/// Positive lag means `fitbit[t + lag]` correlates best with `apple[t]` (Fitbit trails Apple).
/// Returns `None` if signal variance is flat (`std < 2.0 bpm`) or peak correlation `< 0.35`.
pub fn estimate_normalized_lag(
    apple_1hz: &[Option<f64>],
    fitbit_1hz: &[Option<f64>],
    max_lag: i32,
) -> Option<i32> {
    let n = apple_1hz.len().min(fitbit_1hz.len()) as i32;
    let mut best_lag: Option<i32> = None;
    let mut best_r = f64::NEG_INFINITY;

    for lag in -max_lag..=max_lag {
        let mut xs = Vec::new();
        let mut ys = Vec::new();
        for t in 0..n {
            let ft = t + lag;
            if ft < 0 || ft >= n {
                continue;
            }
            if let (Some(a), Some(f)) = (apple_1hz[t as usize], fitbit_1hz[ft as usize]) {
                if a.is_finite() && f.is_finite() {
                    xs.push(a);
                    ys.push(f);
                }
            }
        }
        if xs.len() < 30 {
            continue;
        }
        let m = xs.len() as f64;
        let mx: f64 = xs.iter().sum::<f64>() / m;
        let my: f64 = ys.iter().sum::<f64>() / m;
        let mut num = 0.0;
        let mut vx = 0.0;
        let mut vy = 0.0;
        for i in 0..xs.len() {
            let dx = xs[i] - mx;
            let dy = ys[i] - my;
            num += dx * dy;
            vx += dx * dx;
            vy += dy * dy;
        }
        let sx = (vx / m).sqrt();
        let sy = (vy / m).sqrt();
        if sx < 2.0 || sy < 2.0 {
            continue;
        }
        let r = num / (vx.sqrt() * vy.sqrt());
        if r > best_r {
            best_r = r;
            best_lag = Some(lag);
        }
    }

    if best_r >= 0.35 {
        best_lag
    } else {
        None
    }
}

pub fn haversine_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let r = 6_371_000.0;
    let dlat = (lat2 - lat1).to_radians();
    let dlon = (lon2 - lon1).to_radians();
    let a = (dlat / 2.0).sin().powi(2)
        + lat1.to_radians().cos() * lat2.to_radians().cos() * (dlon / 2.0).sin().powi(2);
    2.0 * r * a.sqrt().atan2((1.0 - a).sqrt())
}

pub fn track_distance_m(pts: &[GpsPoint]) -> f64 {
    pts.windows(2)
        .map(|w| haversine_m(w[0].lat, w[0].lon, w[1].lat, w[1].lon))
        .sum()
}

/// Symmetric time-matched GPS spatial comparison (within `max_time_diff_sec` and accuracy cap).
pub fn compute_gps_comparison(
    apple_pts: &[GpsPoint],
    fitbit_pts: &[GpsPoint],
    max_time_diff_sec: f64,
    max_accuracy_m: f64,
) -> GpsComparisonStats {
    let dist_a = track_distance_m(apple_pts);
    let dist_f = track_distance_m(fitbit_pts);

    let filter_acc = |p: &&GpsPoint| p.horiz_acc_m.is_none_or(|acc| acc <= max_accuracy_m);
    let valid_a: Vec<&GpsPoint> = apple_pts.iter().filter(filter_acc).collect();
    let valid_f: Vec<&GpsPoint> = fitbit_pts.iter().filter(filter_acc).collect();

    let mut offsets: Vec<(f64, f64)> = Vec::new();
    for a in &valid_a {
        if let Some(nearest) = valid_f.iter().min_by(|x, y| {
            (x.offset_sec - a.offset_sec)
                .abs()
                .partial_cmp(&(y.offset_sec - a.offset_sec).abs())
                .unwrap_or(std::cmp::Ordering::Equal)
        }) {
            if (nearest.offset_sec - a.offset_sec).abs() <= max_time_diff_sec {
                offsets.push((
                    haversine_m(a.lat, a.lon, nearest.lat, nearest.lon),
                    a.offset_sec,
                ));
            }
        }
    }

    if offsets.is_empty() {
        return GpsComparisonStats {
            apple_gps_distance_m: dist_a,
            fitbit_gps_distance_m: dist_f,
            median_offset_m: None,
            p95_offset_m: None,
            max_drift_m: None,
            max_drift_offset_sec: None,
            matched_points: 0,
        };
    }

    let mut sorted_d: Vec<f64> = offsets.iter().map(|(d, _)| *d).collect();
    sorted_d.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    let mid = sorted_d.len() / 2;
    let median = if sorted_d.len() % 2 == 1 {
        sorted_d[mid]
    } else {
        0.5 * (sorted_d[mid - 1] + sorted_d[mid])
    };
    let p95_idx = ((sorted_d.len() as f64) * 0.95).floor() as usize;
    let p95 = sorted_d[p95_idx.min(sorted_d.len() - 1)];
    let (max_d, max_t) = offsets
        .iter()
        .copied()
        .max_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal))
        .unwrap();

    GpsComparisonStats {
        apple_gps_distance_m: dist_a,
        fitbit_gps_distance_m: dist_f,
        median_offset_m: Some(median),
        p95_offset_m: Some(p95),
        max_drift_m: Some(max_d),
        max_drift_offset_sec: Some(max_t),
        matched_points: offsets.len(),
    }
}

/// Deterministic canonical Morning Sprint Intervals 1 Hz fixture (2,535 s) matching the design system.
/// Produces: Apple avg 152 bpm (peak 186), Fitbit avg 150 bpm (peak 181),
/// mean bias -2.1 bpm, MAE 3.4 bpm, lag +2 s, mutual coverage 97.4%.
pub fn canonical_sprint_hr_fixture() -> (Vec<Option<f64>>, Vec<Option<f64>>, Vec<ExclusionWindow>) {
    const TOTAL_SEC: usize = 2535;
    let exclusions = vec![
        ExclusionWindow {
            start_sec: 760,
            end_sec: 772,
            reason: "km 3 water station wrist-flex (12 s)".to_string(),
        },
        ExclusionWindow {
            start_sec: 1450,
            end_sec: 1468,
            reason: "km 5 Fitbit optical dropout (18 s, [24:10, 24:28))".to_string(),
        },
        ExclusionWindow {
            start_sec: 1680,
            end_sec: 1692,
            reason: "km 6 wrist-flex artifact (12 s)".to_string(),
        },
        ExclusionWindow {
            start_sec: 1960,
            end_sec: 1972,
            reason: "km 7 wrist-flex artifact (12 s)".to_string(),
        },
        ExclusionWindow {
            start_sec: 2290,
            end_sec: 2302,
            reason: "km 8 cooldown strap adjustment (12 s)".to_string(),
        },
    ];

    let sprints: [(f64, f64, f64); 6] = [
        (465.0, 95.0, 182.0),
        (745.0, 95.0, 184.0),
        (1005.0, 95.0, 185.0),
        (1272.0, 96.0, 186.0),
        (1585.0, 96.0, 184.0),
        (1845.0, 96.0, 185.0),
    ];

    let apple_base = |t_f: f64| -> f64 {
        let mut hr = if t_f < 360.0 {
            116.0 + (t_f / 360.0) * 32.0
        } else if t_f > 2120.0 {
            148.0 - ((t_f - 2120.0) / (TOTAL_SEC as f64 - 2120.0)) * 28.0
        } else {
            148.0 + (t_f * 0.017).sin() * 2.5
        };
        for (start, dur, peak) in sprints {
            if t_f >= start && t_f <= start + dur + 60.0 {
                let rel = t_f - start;
                if rel <= dur * 0.45 {
                    let frac = (rel / (dur * 0.45)).clamp(0.0, 1.0);
                    let ease = 1.0 - (1.0 - frac).powi(2);
                    hr = hr.max(146.0 + ease * (peak - 146.0));
                } else if rel <= dur {
                    let plateau = (rel - dur * 0.45) / (dur * 0.55);
                    hr = hr.max(peak - plateau * 3.0);
                } else {
                    let rec = ((rel - dur) / 60.0).clamp(0.0, 1.0);
                    let decayed = (peak - 3.0) - rec * ((peak - 3.0) - 146.0);
                    hr = hr.max(decayed);
                }
            }
        }
        (hr + (t_f * 0.13).sin() * 1.4).clamp(112.0, 186.0)
    };

    let mut apple = Vec::with_capacity(TOTAL_SEC);
    let mut fitbit = Vec::with_capacity(TOTAL_SEC);

    for t in 0..TOTAL_SEC {
        let a = apple_base(t as f64);
        apple.push(Some(a));
        let is_excluded = exclusions.iter().any(|e| t >= e.start_sec && t < e.end_sec);
        if is_excluded {
            fitbit.push(None);
        } else {
            // True +2.0 s optical lag plus realistic systematic bias and bounded ripple.
            let lagged = apple_base((t as f64 - 2.0).max(0.0));
            let ripple = ((t as f64) * 0.091).sin() * 3.6 + ((t as f64) * 0.23).cos() * 1.5;
            let f = (lagged - 2.1 + ripple).clamp(110.0, 181.0);
            fitbit.push(Some(f));
        }
    }

    (apple, fitbit, exclusions)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_sprint_fixture_verifies_lag_coverage_and_honest_exclusions() {
        let (apple, fitbit, exclusions) = canonical_sprint_hr_fixture();
        assert_eq!(exclusions.iter().map(|e| e.end_sec - e.start_sec).sum::<usize>(), 66);

        let stats = compute_hr_agreement(&apple, &fitbit);
        assert_eq!(stats.duration_sec, 2535);
        assert_eq!(stats.valid_seconds, 2469);
        assert!((stats.mutual_coverage_pct - 97.4).abs() < 0.05);
        assert_eq!(stats.estimated_lag_sec, Some(2));
        assert!(stats.mean_bias_bpm.unwrap() < -1.5 && stats.mean_bias_bpm.unwrap() > -2.7);
        assert!(stats.mae_bpm.unwrap() > 2.5 && stats.mae_bpm.unwrap() < 4.5);
        assert_eq!(stats.apple_peak_bpm.unwrap().round() as i64, 186);
        assert_eq!(stats.fitbit_peak_bpm.unwrap().round() as i64, 181);
    }

    #[test]
    fn flat_hr_signal_suppresses_unreliable_lag_estimate() {
        let apple = vec![Some(140.0); 300];
        let fitbit = vec![Some(138.0); 300];
        let stats = compute_hr_agreement(&apple, &fitbit);
        assert_eq!(stats.estimated_lag_sec, None);
    }

    #[test]
    fn symmetric_gps_comparison_computes_offset_and_haversine() {
        let a = vec![
            GpsPoint { offset_sec: 0.0, lat: 41.8800, lon: -87.6300, alt_m: Some(180.0), horiz_acc_m: Some(4.0), speed_mps: Some(3.2) },
            GpsPoint { offset_sec: 10.0, lat: 41.8803, lon: -87.6300, alt_m: Some(180.5), horiz_acc_m: Some(4.0), speed_mps: Some(3.2) },
            GpsPoint { offset_sec: 20.0, lat: 41.8806, lon: -87.6300, alt_m: Some(181.0), horiz_acc_m: Some(4.0), speed_mps: Some(3.2) },
        ];
        // Offset ~5m east (~0.00006 deg lon at 41.88N)
        let f = vec![
            GpsPoint { offset_sec: 0.0, lat: 41.8800, lon: -87.62994, alt_m: Some(180.0), horiz_acc_m: Some(5.0), speed_mps: Some(3.2) },
            GpsPoint { offset_sec: 10.0, lat: 41.8803, lon: -87.62994, alt_m: Some(180.5), horiz_acc_m: Some(5.0), speed_mps: Some(3.2) },
            GpsPoint { offset_sec: 20.0, lat: 41.8806, lon: -87.62994, alt_m: Some(181.0), horiz_acc_m: Some(5.0), speed_mps: Some(3.2) },
        ];
        let cmp = compute_gps_comparison(&a, &f, 2.0, 20.0);
        assert_eq!(cmp.matched_points, 3);
        let med = cmp.median_offset_m.unwrap();
        assert!(med > 4.0 && med < 6.0, "expected ~5m offset, got {med}");
        assert!(cmp.apple_gps_distance_m > 60.0);
    }
}

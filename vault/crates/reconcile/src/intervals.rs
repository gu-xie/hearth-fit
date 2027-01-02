use pulsebridge_core::types::{DeviceTier, Ecosystem, ExportDecision, MetricType};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

/// Raw passive observation represented in epoch seconds `[start_sec, end_sec)`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PassiveObservation {
    pub origin_id: String,
    pub ecosystem: Ecosystem,
    pub device_id: String,
    pub device_tier: DeviceTier,
    pub metric_type: MetricType,
    pub start_sec: i64,
    pub end_sec: i64,
    pub int_value: Option<i64>,
    pub real_value: Option<f64>,
}

/// Active primary-watch policy boundary effective from `effective_from_sec`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PolicyWindow {
    pub version: i64,
    pub primary_watch_id: String,
    pub effective_from_sec: i64,
}

/// Workout-covered exclusion window per ecosystem (prevents passive vs workout double-counting).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkoutCoverageWindow {
    pub workout_id: String,
    pub ecosystem: Ecosystem,
    pub start_sec: i64,
    pub end_sec: i64,
    pub suppresses_passive_export_to_opposite: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ReconciledInterval {
    pub metric_type: MetricType,
    pub start_sec: i64,
    pub end_sec: i64,
    pub policy_version: i64,
    pub winning_ecosystem: Ecosystem,
    pub winning_device_id: String,
    pub int_value: Option<i64>,
    pub real_value: Option<f64>,
    pub is_estimated: bool,
    pub coverage_ios: bool,
    pub coverage_android: bool,
    pub export_ios: ExportDecision,
    pub export_android: ExportDecision,
}

/// Largest-remainder deterministic integer allocation across sub-intervals of `[obs.start_sec, obs.end_sec)`.
/// Preserves exact integer sum (`sum(allocated) == total`).
pub fn allocate_integer_largest_remainder(total: i64, weights: &[i64]) -> Vec<i64> {
    if weights.is_empty() || total == 0 {
        return vec![0; weights.len()];
    }
    let total_weight: i64 = weights.iter().sum();
    if total_weight <= 0 {
        return vec![0; weights.len()];
    }
    let mut floors = Vec::with_capacity(weights.len());
    let mut remainders = Vec::with_capacity(weights.len());
    let mut sum_floors: i64 = 0;

    for (idx, &w) in weights.iter().enumerate() {
        let exact = (total as f64) * (w as f64) / (total_weight as f64);
        let fl = exact.floor() as i64;
        floors.push(fl);
        remainders.push((idx, exact - (fl as f64)));
        sum_floors += fl;
    }

    let mut left = total - sum_floors;
    remainders.sort_by(|a, b| {
        b.1.partial_cmp(&a.1)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then_with(|| a.0.cmp(&b.0))
    });
    for (idx, _) in remainders {
        if left <= 0 {
            break;
        }
        floors[idx] += 1;
        left -= 1;
    }
    floors
}

fn active_policy_at(policies: &[PolicyWindow], ts: i64) -> (i64, String) {
    let mut best: Option<&PolicyWindow> = None;
    for p in policies {
        if p.effective_from_sec <= ts {
            match best {
                Some(cur) if cur.effective_from_sec > p.effective_from_sec => {}
                Some(cur) if cur.effective_from_sec == p.effective_from_sec && cur.version > p.version => {}
                _ => best = Some(p),
            }
        }
    }
    match best {
        Some(p) => (p.version, p.primary_watch_id.clone()),
        None => (1, "apple_watch_ultra_3".to_string()),
    }
}

/// Boundary-partitioned passive reconciliation with independent destination coverage,
/// unified workout-exclusion materialization (C2 & C3), and non-additive intensive semantics
/// for heart rate (H5: never divides or sums BPM across boundaries).
pub fn reconcile_passive_intervals(
    metric_type: MetricType,
    observations: &[PassiveObservation],
    policies: &[PolicyWindow],
    workout_windows: &[WorkoutCoverageWindow],
) -> Vec<ReconciledInterval> {
    let is_intensive = matches!(metric_type, MetricType::HeartRateBpm);
    let normalized: Vec<PassiveObservation> = observations
        .iter()
        .filter(|o| {
            o.metric_type == metric_type
                && if is_intensive {
                    o.end_sec >= o.start_sec
                } else {
                    o.end_sec > o.start_sec
                }
        })
        .cloned()
        .map(|mut o| {
            // Instantaneous HR point samples (end == start) map to a 1-second observation window.
            if is_intensive && o.end_sec == o.start_sec {
                o.end_sec = o.start_sec + 1;
            }
            o
        })
        .collect();
    let filtered: Vec<&PassiveObservation> = normalized.iter().collect();
    if filtered.is_empty() {
        return Vec::new();
    }

    // 1. Collect all exact sample, policy, and workout boundaries.
    let mut cuts = BTreeSet::new();
    let min_t = filtered.iter().map(|o| o.start_sec).min().unwrap_or(0);
    let max_t = filtered.iter().map(|o| o.end_sec).max().unwrap_or(0);

    for o in &filtered {
        cuts.insert(o.start_sec);
        cuts.insert(o.end_sec);
    }
    for p in policies {
        if p.effective_from_sec > min_t && p.effective_from_sec < max_t {
            cuts.insert(p.effective_from_sec);
        }
    }
    for w in workout_windows {
        if w.start_sec > min_t && w.start_sec < max_t {
            cuts.insert(w.start_sec);
        }
        if w.end_sec > min_t && w.end_sec < max_t {
            cuts.insert(w.end_sec);
        }
    }

    let boundaries: Vec<i64> = cuts.into_iter().collect();
    if boundaries.len() < 2 {
        return Vec::new();
    }

    // 2. Pre-allocate each observation across its spanned elementary segments with exact sum preservation.
    type SegmentContribution = (usize, Option<i64>, Option<f64>, bool);
    let seg_count = boundaries.len() - 1;
    let mut seg_contribs: Vec<Vec<SegmentContribution>> = vec![Vec::new(); seg_count];

    for (obs_idx, obs) in filtered.iter().enumerate() {
        // Both endpoints are cuts. Visit only this observation's segments,
        // even when a real correction requires reconciling a long history.
        let first = boundaries.partition_point(|&cut| cut < obs.start_sec);
        let last = boundaries.partition_point(|&cut| cut < obs.end_sec);
        let weights: Vec<_> = boundaries[first..=last]
            .windows(2)
            .map(|w| w[1] - w[0])
            .collect();
        let is_split = weights.len() > 1;
        let total_w: i64 = weights.iter().sum();

        let int_allocs = if is_intensive {
            None
        } else {
            obs.int_value
                .map(|tot| allocate_integer_largest_remainder(tot, &weights))
        };
        for (k, seg_idx) in (first..last).enumerate() {
            // Normalize intensive BPM into a single real_value representation so mixed int/real
            // observations never corrupt averages with a shared denominator.
            let (iv, rv) = if is_intensive {
                let bpm = obs.real_value.or_else(|| obs.int_value.map(|v| v as f64));
                (None, bpm)
            } else {
                (
                    int_allocs.as_ref().map(|v| v[k]),
                    obs.real_value
                        .map(|tot| tot * (weights[k] as f64) / (total_w as f64)),
                )
            };
            seg_contribs[seg_idx].push((obs_idx, iv, rv, is_split && !is_intensive));
        }
    }

    // 3. Resolve winner + independent destination coverage + export decisions per elementary interval.
    let mut out = Vec::new();
    for s in 0..seg_count {
        let a = boundaries[s];
        let b = boundaries[s + 1];
        if seg_contribs[s].is_empty() {
            continue;
        }

        // Aggregate contributions per (ecosystem, device_id, device_tier) within this elementary segment.
        #[derive(Clone)]
        struct DeviceAgg {
            ecosystem: Ecosystem,
            device_id: String,
            tier: DeviceTier,
            int_sum: Option<i64>,
            real_sum: Option<f64>,
            sample_count: usize,
            is_estimated: bool,
        }
        let mut by_device: Vec<DeviceAgg> = Vec::new();
        for &(obs_idx, iv, rv, est) in &seg_contribs[s] {
            let obs = filtered[obs_idx];
            if let Some(existing) = by_device
                .iter_mut()
                .find(|d| d.ecosystem == obs.ecosystem && d.device_id == obs.device_id)
            {
                if let Some(v) = iv {
                    existing.int_sum = Some(existing.int_sum.unwrap_or(0) + v);
                }
                if let Some(v) = rv {
                    existing.real_sum = Some(existing.real_sum.unwrap_or(0.0) + v);
                    existing.sample_count += 1;
                }
                existing.is_estimated |= est;
            } else {
                by_device.push(DeviceAgg {
                    ecosystem: obs.ecosystem,
                    device_id: obs.device_id.clone(),
                    tier: obs.device_tier,
                    int_sum: iv,
                    real_sum: rv,
                    sample_count: usize::from(rv.is_some()),
                    is_estimated: est,
                });
            }
        }
        // For intensive metrics (BPM), average normalized floating-point BPM across overlapping samples.
        if is_intensive {
            for d in &mut by_device {
                d.int_sum = None;
                if d.sample_count > 1 {
                    if let Some(v) = d.real_sum {
                        d.real_sum = Some(v / (d.sample_count as f64));
                    }
                }
            }
        }

        // Drop zero-only noise if another active device recorded activity.
        let non_zero: Vec<&DeviceAgg> = by_device
            .iter()
            .filter(|d| d.int_sum.unwrap_or(0) > 0 || d.real_sum.unwrap_or(0.0) > 0.0)
            .collect();
        if non_zero.is_empty() {
            continue;
        }

        let (policy_version, primary_watch) = active_policy_at(policies, a);

        // Watch-first selection; primary watch breaks ties among watches.
        let watches: Vec<&DeviceAgg> = non_zero
            .iter()
            .copied()
            .filter(|d| d.tier == DeviceTier::Watch)
            .collect();
        let winner = if !watches.is_empty() {
            watches
                .iter()
                .copied()
                .find(|d| d.device_id == primary_watch)
                .unwrap_or_else(|| {
                    let mut sorted = watches.clone();
                    sorted.sort_by(|x, y| x.device_id.cmp(&y.device_id));
                    sorted[0]
                })
        } else {
            let mut sorted = non_zero.clone();
            sorted.sort_by(|x, y| x.device_id.cmp(&y.device_id));
            sorted[0]
        };

        // Destination-native coverage is computed independently of winner!
        let coverage_ios = non_zero.iter().any(|d| d.ecosystem == Ecosystem::Ios);
        let coverage_android = non_zero.iter().any(|d| d.ecosystem == Ecosystem::Android);

        // Check workout-associated suppression (unified materialization).
        let suppressed_by_workout_ios = workout_windows.iter().any(|w| {
            w.start_sec < b
                && w.end_sec > a
                && (w.ecosystem == Ecosystem::Ios
                    || (w.ecosystem == Ecosystem::Android && w.suppresses_passive_export_to_opposite))
        });
        let suppressed_by_workout_android = workout_windows.iter().any(|w| {
            w.start_sec < b
                && w.end_sec > a
                && (w.ecosystem == Ecosystem::Android
                    || (w.ecosystem == Ecosystem::Ios && w.suppresses_passive_export_to_opposite))
        });

        let export_ios = match winner.ecosystem {
            Ecosystem::Ios => ExportDecision::None,
            Ecosystem::Android => {
                if suppressed_by_workout_ios {
                    ExportDecision::SuppressedWorkout
                } else if coverage_ios {
                    ExportDecision::SuppressedNative
                } else {
                    ExportDecision::GapFill
                }
            }
        };

        let export_android = match winner.ecosystem {
            Ecosystem::Android => ExportDecision::None,
            Ecosystem::Ios => {
                if suppressed_by_workout_android {
                    ExportDecision::SuppressedWorkout
                } else if coverage_android {
                    ExportDecision::SuppressedNative
                } else {
                    ExportDecision::GapFill
                }
            }
        };

        out.push(ReconciledInterval {
            metric_type,
            start_sec: a,
            end_sec: b,
            policy_version,
            winning_ecosystem: winner.ecosystem,
            winning_device_id: winner.device_id.clone(),
            int_value: winner.int_sum,
            real_value: winner.real_sum,
            is_estimated: winner.is_estimated,
            coverage_ios,
            coverage_android,
            export_ios,
            export_android,
        });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ten_minute_interval_preserves_exact_integer_steps_and_suppresses_dual_wear_export() {
        let policies = vec![PolicyWindow {
            version: 2,
            primary_watch_id: "apple_watch_ultra_3".to_string(),
            effective_from_sec: 0,
        }];
        let obs = vec![
            // Apple Watch records 1,001 steps across [0, 600) (10 min)
            PassiveObservation {
                origin_id: "hk-1".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_sec: 0,
                end_sec: 600,
                int_value: Some(1001),
                real_value: None,
            },
            // Fitbit Air worn only during [300, 600) recording 480 steps
            PassiveObservation {
                origin_id: "hc-1".to_string(),
                ecosystem: Ecosystem::Android,
                device_id: "fitbit_air".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_sec: 300,
                end_sec: 600,
                int_value: Some(480),
                real_value: None,
            },
        ];

        let res = reconcile_passive_intervals(MetricType::Steps, &obs, &policies, &[]);
        assert_eq!(res.len(), 2);
        // Exact sum preserved: 501 + 500 == 1001
        let sum: i64 = res.iter().filter_map(|r| r.int_value).sum();
        assert_eq!(sum, 1001);
        // First half uncovered on Android -> GapFill
        assert_eq!(res[0].export_android, ExportDecision::GapFill);
        // Second half has native Fitbit coverage -> SuppressedNative (no double counting!)
        assert_eq!(res[1].export_android, ExportDecision::SuppressedNative);
    }

    #[test]
    fn phone_steps_after_watch_removal_are_preserved() {
        let policies = vec![PolicyWindow {
            version: 2,
            primary_watch_id: "apple_watch_ultra_3".to_string(),
            effective_from_sec: 0,
        }];
        let obs = vec![
            PassiveObservation {
                origin_id: "hk-w".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_sec: 0,
                end_sec: 60,
                int_value: Some(10),
                real_value: None,
            },
            PassiveObservation {
                origin_id: "hk-p".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "iphone_duo".to_string(),
                device_tier: DeviceTier::Phone,
                metric_type: MetricType::Steps,
                start_sec: 60,
                end_sec: 300,
                int_value: Some(300),
                real_value: None,
            },
        ];
        let res = reconcile_passive_intervals(MetricType::Steps, &obs, &policies, &[]);
        assert_eq!(res.len(), 2);
        assert_eq!(res[0].winning_device_id, "apple_watch_ultra_3");
        assert_eq!(res[1].winning_device_id, "iphone_duo");
        assert_eq!(res[1].int_value, Some(300));
    }

    #[test]
    fn heart_rate_is_never_divided_across_splits_or_summed_on_overlap() {
        let policies = vec![PolicyWindow {
            version: 2,
            primary_watch_id: "apple_watch_ultra_3".to_string(),
            effective_from_sec: 0,
        }];
        let obs = vec![
            // 120 bpm spanning [0, 600) split by Fitbit [300, 600) -> MUST stay 120 bpm, NOT 60 bpm!
            PassiveObservation {
                origin_id: "hk-hr-1".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::HeartRateBpm,
                start_sec: 0,
                end_sec: 600,
                int_value: None,
                real_value: Some(120.0),
            },
            // Overlapping same-device 130 bpm across [0, 300) -> MUST average to 125 bpm, NOT 250 bpm!
            PassiveObservation {
                origin_id: "hk-hr-2".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::HeartRateBpm,
                start_sec: 0,
                end_sec: 300,
                int_value: None,
                real_value: Some(130.0),
            },
            // Instantaneous point sample at t=700 (end == start) -> MUST be preserved!
            PassiveObservation {
                origin_id: "hk-hr-pt".to_string(),
                ecosystem: Ecosystem::Ios,
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::HeartRateBpm,
                start_sec: 700,
                end_sec: 700,
                int_value: None,
                real_value: Some(142.0),
            },
        ];
        let res = reconcile_passive_intervals(MetricType::HeartRateBpm, &obs, &policies, &[]);
        assert_eq!(res.len(), 3);
        assert_eq!(res[0].real_value, Some(125.0)); // averaged, not summed
        assert_eq!(res[1].real_value, Some(120.0)); // unscaled across split
        assert_eq!(res[2].real_value, Some(142.0)); // instantaneous sample preserved
    }
}

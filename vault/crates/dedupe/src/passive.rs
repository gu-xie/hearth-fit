use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};

use crate::types::{
    DeviceKind, DevicePriorityPolicy, Ecosystem, PassiveIntervalSample, PassiveMetricKind,
    PassiveSampleValue, ReconciledPassiveInterval, SourceAttribution, TimestampMs,
    INSTANTANEOUS_HR_WINDOW_MS,
};

/// Deterministically allocates an integer total across proportional segment weights
/// using the largest-remainder method (ties broken by lowest segment index),
/// conserving the exact integer sum.
pub fn allocate_integer_largest_remainder(total: i64, weights: &[i64]) -> Vec<i64> {
    if weights.is_empty() {
        return Vec::new();
    }
    if total == 0 {
        return vec![0; weights.len()];
    }

    let clamped_weights: Vec<i128> = weights.iter().map(|&w| i128::from(w.max(0))).collect();
    let total_weight: i128 = clamped_weights.iter().sum();
    if total_weight <= 0 {
        return vec![0; weights.len()];
    }

    let total_i128 = i128::from(total);
    let mut allocations = Vec::with_capacity(weights.len());
    let mut remainders = Vec::with_capacity(weights.len());
    let mut sum_base: i128 = 0;

    for (idx, &w_i) in clamped_weights.iter().enumerate() {
        let exact_num = total_i128 * w_i;
        let base_i = exact_num.div_euclid(total_weight);
        let rem_i = exact_num.rem_euclid(total_weight);
        allocations.push(base_i);
        remainders.push((idx, rem_i));
        sum_base += base_i;
    }

    let mut remainder_units = total_i128 - sum_base;
    remainders.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));

    for (idx, _) in remainders {
        if remainder_units <= 0 {
            break;
        }
        allocations[idx] += 1;
        remainder_units -= 1;
    }

    allocations.into_iter().map(|v| v as i64).collect()
}

struct NormalizedSample<'a> {
    sample: &'a PassiveIntervalSample,
    start_ms: TimestampMs,
    end_ms: TimestampMs,
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
struct DeviceBucketKey<'a> {
    device_id: Option<&'a str>,
    ecosystem: Ecosystem,
    device_kind: DeviceKind,
    originating_app: Option<&'a str>,
}

struct DeviceSegmentAgg {
    attribution: SourceAttribution,
    int_sum: i64,
    real_sum: f64,
    sample_count: usize,
    is_estimated: bool,
}

struct SegmentContribution<'a> {
    attribution: &'a SourceAttribution,
    int_value: Option<i64>,
    real_value: Option<f64>,
    is_estimated: bool,
}

fn normalized_device_id(opt: Option<&str>) -> Option<&str> {
    opt.map(str::trim).filter(|s| !s.is_empty())
}

fn is_active_primary_watch(attribution: &SourceAttribution, primary_watch: Option<&str>) -> bool {
    if !attribution.device_kind.is_watch_or_wearable() {
        return false;
    }
    match (
        normalized_device_id(attribution.device_id.as_deref()),
        normalized_device_id(primary_watch),
    ) {
        (Some(dev), Some(primary)) => dev == primary,
        _ => false,
    }
}

fn compare_device_priority(
    a: &SourceAttribution,
    b: &SourceAttribution,
    primary_watch: Option<&str>,
) -> Ordering {
    let a_watch = a.device_kind.is_watch_or_wearable();
    let b_watch = b.device_kind.is_watch_or_wearable();
    let a_primary = is_active_primary_watch(a, primary_watch);
    let b_primary = is_active_primary_watch(b, primary_watch);

    b_watch
        .cmp(&a_watch)
        .then_with(|| b_primary.cmp(&a_primary))
        .then_with(|| {
            let key_a = (
                a.device_id.as_deref().unwrap_or(""),
                a.ecosystem,
                a.originating_app.as_deref().unwrap_or(""),
                a.device_kind,
            );
            let key_b = (
                b.device_id.as_deref().unwrap_or(""),
                b.ecosystem,
                b.originating_app.as_deref().unwrap_or(""),
                b.device_kind,
            );
            key_a.cmp(&key_b)
        })
}

/// Reconciles passive interval samples using watch-first priority and policy-version
/// boundary splitting.
///
/// - Extensive integer metrics (`Steps`) conserve exact integer totals across splits.
/// - Extensive float metrics (`ActiveEnergyKcal`, `Distance*`) prorate linearly by duration.
/// - Intensive metrics (`HeartRateBpm`) expand `start == end` to 1s windows, never divide
///   across splits, and average overlapping same-device samples.
/// - Zero-only sources are dropped per segment.
pub fn reconcile_passive_intervals(
    samples: &[PassiveIntervalSample],
    policy: &DevicePriorityPolicy,
) -> Vec<ReconciledPassiveInterval> {
    let mut by_metric: BTreeMap<PassiveMetricKind, Vec<NormalizedSample<'_>>> = BTreeMap::new();

    for sample in samples {
        if !sample.value.is_positive() {
            continue;
        }
        let start_ms = sample.start_ms;
        let end_ms = if sample.metric.is_intensive() && sample.start_ms == sample.end_ms {
            sample.start_ms.saturating_add(INSTANTANEOUS_HR_WINDOW_MS)
        } else {
            sample.end_ms
        };
        if end_ms <= start_ms {
            continue;
        }
        by_metric
            .entry(sample.metric)
            .or_default()
            .push(NormalizedSample {
                sample,
                start_ms,
                end_ms,
            });
    }

    let mut out = Vec::new();

    for (metric, mut metric_samples) in by_metric {
        // Sort deterministically so floating-point accumulation is permutation-invariant.
        metric_samples.sort_by(|a, b| {
            a.start_ms
                .cmp(&b.start_ms)
                .then_with(|| a.end_ms.cmp(&b.end_ms))
                .then_with(|| a.sample.key.cmp(&b.sample.key))
        });

        let Some(min_start) = metric_samples.iter().map(|s| s.start_ms).min() else {
            continue;
        };
        let Some(max_end) = metric_samples.iter().map(|s| s.end_ms).max() else {
            continue;
        };

        let mut cuts = BTreeSet::new();
        for s in &metric_samples {
            cuts.insert(s.start_ms);
            cuts.insert(s.end_ms);
        }
        for version in &policy.versions {
            if version.effective_from_ms > min_start && version.effective_from_ms < max_end {
                cuts.insert(version.effective_from_ms);
            }
        }

        let boundaries: Vec<TimestampMs> = cuts.into_iter().collect();
        if boundaries.len() < 2 {
            continue;
        }

        let seg_count = boundaries.len() - 1;
        let mut seg_contribs: Vec<Vec<SegmentContribution<'_>>> =
            (0..seg_count).map(|_| Vec::new()).collect();

        let is_intensive = metric.is_intensive();
        let is_integer = metric.is_integer_metric();

        for norm in &metric_samples {
            let Ok(start_idx) = boundaries.binary_search(&norm.start_ms) else {
                continue;
            };
            let Ok(end_idx) = boundaries.binary_search(&norm.end_ms) else {
                continue;
            };
            if end_idx <= start_idx {
                continue;
            }

            let covered_count = end_idx - start_idx;
            let is_split = covered_count > 1;

            if is_intensive {
                let bpm = norm.sample.value.as_f64();
                for seg in &mut seg_contribs[start_idx..end_idx] {
                    seg.push(SegmentContribution {
                        attribution: &norm.sample.attribution,
                        int_value: None,
                        real_value: Some(bpm),
                        is_estimated: false,
                    });
                }
            } else if is_integer {
                let total_int = match norm.sample.value {
                    PassiveSampleValue::Integer(v) => v,
                    PassiveSampleValue::Float(v) => v.round() as i64,
                };
                if total_int <= 0 {
                    continue;
                }
                let weights: Vec<i64> = (start_idx..end_idx)
                    .map(|idx| boundaries[idx + 1] - boundaries[idx])
                    .collect();
                let allocs = allocate_integer_largest_remainder(total_int, &weights);
                for (offset, alloc) in allocs.into_iter().enumerate() {
                    if alloc <= 0 {
                        continue;
                    }
                    seg_contribs[start_idx + offset].push(SegmentContribution {
                        attribution: &norm.sample.attribution,
                        int_value: Some(alloc),
                        real_value: None,
                        is_estimated: is_split,
                    });
                }
            } else {
                let sample_dur = (norm.end_ms - norm.start_ms) as f64;
                if sample_dur <= 0.0 {
                    continue;
                }
                let total_real = norm.sample.value.as_f64();
                for seg_idx in start_idx..end_idx {
                    let seg_dur = (boundaries[seg_idx + 1] - boundaries[seg_idx]) as f64;
                    let prorated = total_real * (seg_dur / sample_dur);
                    if !prorated.is_finite() || prorated <= 0.0 {
                        continue;
                    }
                    seg_contribs[seg_idx].push(SegmentContribution {
                        attribution: &norm.sample.attribution,
                        int_value: None,
                        real_value: Some(prorated),
                        is_estimated: is_split,
                    });
                }
            }
        }

        for (seg_idx, contribs) in seg_contribs.into_iter().enumerate() {
            if contribs.is_empty() {
                continue;
            }
            let seg_start = boundaries[seg_idx];
            let seg_end = boundaries[seg_idx + 1];

            let mut by_device: BTreeMap<DeviceBucketKey<'_>, DeviceSegmentAgg> = BTreeMap::new();
            for contrib in contribs {
                let bucket_key = DeviceBucketKey {
                    device_id: contrib.attribution.device_id.as_deref(),
                    ecosystem: contrib.attribution.ecosystem,
                    device_kind: contrib.attribution.device_kind,
                    originating_app: contrib.attribution.originating_app.as_deref(),
                };
                let entry = by_device
                    .entry(bucket_key)
                    .or_insert_with(|| DeviceSegmentAgg {
                        attribution: contrib.attribution.clone(),
                        int_sum: 0,
                        real_sum: 0.0,
                        sample_count: 0,
                        is_estimated: false,
                    });

                if let Some(iv) = contrib.int_value {
                    entry.int_sum = entry.int_sum.saturating_add(iv);
                }
                if let Some(rv) = contrib.real_value {
                    entry.real_sum += rv;
                    entry.sample_count += 1;
                }
                entry.is_estimated |= contrib.is_estimated;
            }

            let candidates: Vec<(Option<i64>, Option<f64>, bool, SourceAttribution)> = by_device
                .into_values()
                .filter_map(|agg| {
                    if is_integer {
                        if agg.int_sum > 0 {
                            Some((Some(agg.int_sum), None, agg.is_estimated, agg.attribution))
                        } else {
                            None
                        }
                    } else {
                        let val = if is_intensive && agg.sample_count > 1 {
                            agg.real_sum / (agg.sample_count as f64)
                        } else {
                            agg.real_sum
                        };
                        if val.is_finite() && val > 0.0 {
                            Some((None, Some(val), agg.is_estimated, agg.attribution))
                        } else {
                            None
                        }
                    }
                })
                .collect();

            if candidates.is_empty() {
                continue;
            }

            let active_policy = policy.active_version_at(seg_start);
            let policy_version = active_policy.map(|v| v.version);
            let primary_watch = active_policy.and_then(|v| v.primary_watch_device_id.as_deref());

            let winner = candidates
                .into_iter()
                .min_by(|a, b| compare_device_priority(&a.3, &b.3, primary_watch));

            if let Some((int_value, real_value, is_estimated, source_attribution)) = winner {
                out.push(ReconciledPassiveInterval {
                    metric,
                    start_ms: seg_start,
                    end_ms: seg_end,
                    int_value,
                    real_value,
                    is_estimated,
                    source_attribution,
                    policy_version,
                });
            }
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::RecordKey;

    fn attr(
        ecosystem: Ecosystem,
        app: Option<&str>,
        device_id: Option<&str>,
        device_kind: DeviceKind,
    ) -> SourceAttribution {
        SourceAttribution::new(
            ecosystem,
            app.map(str::to_string),
            device_id.map(str::to_string),
            device_kind,
        )
    }

    fn step_sample(
        id: &str,
        ecosystem: Ecosystem,
        device_id: &str,
        device_kind: DeviceKind,
        start_ms: i64,
        end_ms: i64,
        steps: i64,
    ) -> PassiveIntervalSample {
        PassiveIntervalSample {
            key: RecordKey::new(ecosystem, id),
            metric: PassiveMetricKind::Steps,
            start_ms,
            end_ms,
            value: PassiveSampleValue::Integer(steps),
            attribution: attr(ecosystem, None, Some(device_id), device_kind),
        }
    }

    fn hr_sample(
        id: &str,
        ecosystem: Ecosystem,
        device_id: &str,
        device_kind: DeviceKind,
        start_ms: i64,
        end_ms: i64,
        bpm: f64,
    ) -> PassiveIntervalSample {
        PassiveIntervalSample {
            key: RecordKey::new(ecosystem, id),
            metric: PassiveMetricKind::HeartRateBpm,
            start_ms,
            end_ms,
            value: PassiveSampleValue::Float(bpm),
            attribution: attr(ecosystem, None, Some(device_id), device_kind),
        }
    }

    #[test]
    fn largest_remainder_conserves_exact_integer_sum() {
        assert_eq!(
            allocate_integer_largest_remainder(1001, &[300, 300]),
            vec![501, 500]
        );
        assert_eq!(
            allocate_integer_largest_remainder(10, &[1, 1, 1]),
            vec![4, 3, 3]
        );
        assert_eq!(allocate_integer_largest_remainder(0, &[10, 20]), vec![0, 0]);
        assert_eq!(
            allocate_integer_largest_remainder(100, &[]),
            Vec::<i64>::new()
        );
        assert_eq!(allocate_integer_largest_remainder(100, &[0, 0]), vec![0, 0]);
        assert_eq!(
            allocate_integer_largest_remainder(1, &[0, 1, 1]),
            vec![0, 1, 0]
        );

        // Large values that would lose precision in f64
        let large_total: i64 = 9_007_199_254_740_993; // 2^53 + 1
        let alloc = allocate_integer_largest_remainder(large_total, &[1, 2, 3]);
        assert_eq!(alloc.iter().sum::<i64>(), large_total);

        // Negative total sign handling preserves exact sum
        let neg_alloc = allocate_integer_largest_remainder(-1001, &[300, 300]);
        assert_eq!(neg_alloc.iter().sum::<i64>(), -1001);
    }

    #[test]
    fn thousand_one_step_split_conserves_exact_sum_and_picks_primary_watch() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));

        let samples = vec![
            step_sample(
                "ah-1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                600_000,
                1001,
            ),
            step_sample(
                "hc-1",
                Ecosystem::HealthConnect,
                "wearable-beta",
                DeviceKind::WatchOrWearable,
                300_000,
                600_000,
                480,
            ),
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 2);
        assert_eq!(res[0].start_ms, 0);
        assert_eq!(res[0].end_ms, 300_000);
        assert_eq!(res[0].int_value, Some(501));
        assert_eq!(res[0].real_value, None);
        assert!(res[0].is_estimated);
        assert_eq!(
            res[0].source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );
        assert_eq!(res[0].policy_version, Some(1));

        assert_eq!(res[1].start_ms, 300_000);
        assert_eq!(res[1].end_ms, 600_000);
        assert_eq!(res[1].int_value, Some(500));
        assert!(res[1].is_estimated);
        assert_eq!(
            res[1].source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );

        let total_steps: i64 = res.iter().filter_map(|r| r.int_value).sum();
        assert_eq!(total_steps, 1001);
    }

    #[test]
    fn phone_steps_after_watch_removal_are_preserved() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));

        let samples = vec![
            step_sample(
                "ah-watch",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                60_000,
                120,
            ),
            step_sample(
                "ah-phone-overlap",
                Ecosystem::AppleHealth,
                "phone-ios",
                DeviceKind::Phone,
                0,
                60_000,
                110,
            ),
            step_sample(
                "ah-phone-after",
                Ecosystem::AppleHealth,
                "phone-ios",
                DeviceKind::Phone,
                60_000,
                300_000,
                340,
            ),
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 2);
        assert_eq!(
            res[0].source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );
        assert_eq!(res[0].int_value, Some(120));
        assert!(!res[0].is_estimated);

        assert_eq!(
            res[1].source_attribution.device_id.as_deref(),
            Some("phone-ios")
        );
        assert_eq!(res[1].int_value, Some(340));
        assert!(!res[1].is_estimated);
    }

    #[test]
    fn heart_rate_never_divided_averages_same_device_and_expands_point_sample() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));

        let samples = vec![
            hr_sample(
                "hr-1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                600_000,
                120.0,
            ),
            hr_sample(
                "hr-2",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                300_000,
                130.0,
            ),
            hr_sample(
                "hr-beta",
                Ecosystem::HealthConnect,
                "wearable-beta",
                DeviceKind::WatchOrWearable,
                300_000,
                600_000,
                115.0,
            ),
            hr_sample(
                "hr-pt",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                700_000,
                700_000,
                142.0,
            ),
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 3);

        // [0, 300_000): same-device average (120 + 130) / 2 = 125
        assert_eq!(res[0].start_ms, 0);
        assert_eq!(res[0].end_ms, 300_000);
        assert_eq!(res[0].int_value, None);
        assert_eq!(res[0].real_value, Some(125.0));
        assert!(!res[0].is_estimated);

        // [300_000, 600_000): unscaled 120 bpm across split (not 60 bpm)
        assert_eq!(res[1].start_ms, 300_000);
        assert_eq!(res[1].end_ms, 600_000);
        assert_eq!(res[1].real_value, Some(120.0));
        assert!(!res[1].is_estimated);

        // [700_000, 701_000): 1-second instantaneous HR expansion
        assert_eq!(res[2].start_ms, 700_000);
        assert_eq!(res[2].end_ms, 700_000 + INSTANTANEOUS_HR_WINDOW_MS);
        assert_eq!(res[2].real_value, Some(142.0));
        assert!(!res[2].is_estimated);
    }

    #[test]
    fn policy_version_boundary_splits_interval_and_switches_primary_watch() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));
        policy.append_version(300_000, Some("wearable-beta".to_string()));

        let samples = vec![
            step_sample(
                "ah-1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                600_000,
                600,
            ),
            step_sample(
                "hc-1",
                Ecosystem::HealthConnect,
                "wearable-beta",
                DeviceKind::WatchOrWearable,
                0,
                600_000,
                800,
            ),
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 2);

        assert_eq!(res[0].start_ms, 0);
        assert_eq!(res[0].end_ms, 300_000);
        assert_eq!(
            res[0].source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );
        assert_eq!(res[0].int_value, Some(300));
        assert_eq!(res[0].policy_version, Some(1));
        assert!(res[0].is_estimated);

        assert_eq!(res[1].start_ms, 300_000);
        assert_eq!(res[1].end_ms, 600_000);
        assert_eq!(
            res[1].source_attribution.device_id.as_deref(),
            Some("wearable-beta")
        );
        assert_eq!(res[1].int_value, Some(400));
        assert_eq!(res[1].policy_version, Some(2));
        assert!(res[1].is_estimated);
    }

    #[test]
    fn float_extensive_metrics_prorate_and_ignore_non_positive_samples() {
        let policy = DevicePriorityPolicy::new();
        let samples = vec![
            PassiveIntervalSample {
                key: RecordKey::new(Ecosystem::AppleHealth, "cal-1"),
                metric: PassiveMetricKind::ActiveEnergyKcal,
                start_ms: 0,
                end_ms: 400_000,
                value: PassiveSampleValue::Float(100.0),
                attribution: attr(
                    Ecosystem::AppleHealth,
                    None,
                    Some("watch-alpha"),
                    DeviceKind::WatchOrWearable,
                ),
            },
            PassiveIntervalSample {
                key: RecordKey::new(Ecosystem::HealthConnect, "cal-2"),
                metric: PassiveMetricKind::ActiveEnergyKcal,
                start_ms: 100_000,
                end_ms: 400_000,
                value: PassiveSampleValue::Float(90.0),
                attribution: attr(
                    Ecosystem::HealthConnect,
                    None,
                    Some("phone-android"),
                    DeviceKind::Phone,
                ),
            },
            PassiveIntervalSample {
                key: RecordKey::new(Ecosystem::AppleHealth, "cal-zero"),
                metric: PassiveMetricKind::ActiveEnergyKcal,
                start_ms: 0,
                end_ms: 100_000,
                value: PassiveSampleValue::Float(0.0),
                attribution: attr(
                    Ecosystem::AppleHealth,
                    None,
                    Some("watch-zero"),
                    DeviceKind::WatchOrWearable,
                ),
            },
            PassiveIntervalSample {
                key: RecordKey::new(Ecosystem::AppleHealth, "cal-nan"),
                metric: PassiveMetricKind::ActiveEnergyKcal,
                start_ms: 0,
                end_ms: 100_000,
                value: PassiveSampleValue::Float(f64::NAN),
                attribution: attr(
                    Ecosystem::AppleHealth,
                    None,
                    Some("watch-nan"),
                    DeviceKind::WatchOrWearable,
                ),
            },
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 2);
        assert_eq!(res[0].start_ms, 0);
        assert_eq!(res[0].end_ms, 100_000);
        assert_eq!(res[0].real_value, Some(25.0));
        assert!(res[0].is_estimated);
        assert_eq!(res[0].policy_version, None);

        assert_eq!(res[1].start_ms, 100_000);
        assert_eq!(res[1].end_ms, 400_000);
        assert_eq!(res[1].real_value, Some(75.0));
        assert!(res[1].is_estimated);
    }

    #[test]
    fn passive_reconciliation_is_permutation_invariant() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));
        policy.append_version(200_000, Some("wearable-beta".to_string()));

        let base = vec![
            step_sample(
                "s1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                400_000,
                777,
            ),
            step_sample(
                "s2",
                Ecosystem::HealthConnect,
                "wearable-beta",
                DeviceKind::WatchOrWearable,
                100_000,
                500_000,
                555,
            ),
            hr_sample(
                "h1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                300_000,
                118.5,
            ),
            hr_sample(
                "h2",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                100_000,
                300_000,
                124.5,
            ),
        ];

        let expected = reconcile_passive_intervals(&base, &policy);
        let mut reversed = base.clone();
        reversed.reverse();
        assert_eq!(reconcile_passive_intervals(&reversed, &policy), expected);

        let rotated = vec![
            base[2].clone(),
            base[0].clone(),
            base[3].clone(),
            base[1].clone(),
        ];
        assert_eq!(reconcile_passive_intervals(&rotated, &policy), expected);
    }

    #[test]
    fn same_device_steps_sum_and_zero_tail_yields_to_phone() {
        let policy = DevicePriorityPolicy::new();
        let samples = vec![
            // 1 step across [0, 200_000) split at 100_000 -> [1, 0]
            step_sample(
                "w-1",
                Ecosystem::AppleHealth,
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                0,
                200_000,
                1,
            ),
            // Phone records 25 steps on [100_000, 200_000) where watch allocated 0
            step_sample(
                "p-1",
                Ecosystem::AppleHealth,
                "phone-ios",
                DeviceKind::Phone,
                100_000,
                200_000,
                25,
            ),
            // Same phone also has a second sample on [100_000, 200_000) -> sums to 40
            step_sample(
                "p-2",
                Ecosystem::AppleHealth,
                "phone-ios",
                DeviceKind::Phone,
                100_000,
                200_000,
                15,
            ),
        ];

        let res = reconcile_passive_intervals(&samples, &policy);
        assert_eq!(res.len(), 2);
        assert_eq!(
            res[0].source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );
        assert_eq!(res[0].int_value, Some(1));
        assert!(res[0].is_estimated);

        assert_eq!(
            res[1].source_attribution.device_id.as_deref(),
            Some("phone-ios")
        );
        assert_eq!(res[1].int_value, Some(40));
        assert!(!res[1].is_estimated);
    }
}

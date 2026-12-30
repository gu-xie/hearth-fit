use crate::mapping::{effective_subtype, subtype_compatibility};
use crate::types::{
    ComponentAnalysis, FailedCliqueGroup, FailingPairDetail, OverlapStats, PairVerdict, RecordKey,
    SourceWorkoutRecord, SubtypeCompatibility, TriageReason, AUTO_DURATION_RATIO_PERCENT,
    AUTO_OVERLAP_PERCENT, AUTO_WINDOW_MS, TRIAGE_OVERLAP_PERCENT,
};
use std::collections::{BTreeSet, VecDeque};

/// Computes exact overlap duration, overlap ratios, duration ratio, and boundary deltas.
pub fn compute_overlap(a: &SourceWorkoutRecord, b: &SourceWorkoutRecord) -> OverlapStats {
    let overlap_ms = a
        .end_ms
        .min(b.end_ms)
        .saturating_sub(a.start_ms.max(b.start_ms))
        .max(0);
    let duration_a_ms = a.end_ms.saturating_sub(a.start_ms).max(0);
    let duration_b_ms = b.end_ms.saturating_sub(b.start_ms).max(0);

    let ratio_a = if duration_a_ms > 0 {
        overlap_ms as f64 / duration_a_ms as f64
    } else {
        0.0
    };
    let ratio_b = if duration_b_ms > 0 {
        overlap_ms as f64 / duration_b_ms as f64
    } else {
        0.0
    };

    let min_dur = duration_a_ms.min(duration_b_ms);
    let max_dur = duration_a_ms.max(duration_b_ms);
    let duration_ratio = if max_dur > 0 {
        min_dur as f64 / max_dur as f64
    } else {
        0.0
    };

    let start_diff_ms = a.start_ms.abs_diff(b.start_ms).min(i64::MAX as u64) as i64;
    let end_diff_ms = a.end_ms.abs_diff(b.end_ms).min(i64::MAX as u64) as i64;

    OverlapStats {
        overlap_ms,
        duration_a_ms,
        duration_b_ms,
        ratio_a,
        ratio_b,
        duration_ratio,
        start_diff_ms,
        end_diff_ms,
    }
}

fn collect_auto_failure_reasons(
    a: &SourceWorkoutRecord,
    b: &SourceWorkoutRecord,
    stats: OverlapStats,
    compat: SubtypeCompatibility,
) -> Vec<TriageReason> {
    let mut reasons = Vec::new();

    if stats.start_diff_ms > AUTO_WINDOW_MS {
        reasons.push(TriageReason::StartDiffExceeded);
    }
    if stats.end_diff_ms > AUTO_WINDOW_MS {
        reasons.push(TriageReason::EndDiffExceeded);
    }

    let overlap = stats.overlap_ms.max(0) as u128;
    let dur_a = stats.duration_a_ms.max(0) as u128;
    let dur_b = stats.duration_b_ms.max(0) as u128;
    let min_dur = dur_a.min(dur_b);
    let max_dur = dur_a.max(dur_b);

    if dur_a == 0
        || dur_b == 0
        || overlap * 100 < AUTO_OVERLAP_PERCENT * dur_a
        || overlap * 100 < AUTO_OVERLAP_PERCENT * dur_b
    {
        reasons.push(TriageReason::OverlapBelowAutoThreshold);
    }

    if max_dur == 0 || min_dur * 100 < AUTO_DURATION_RATIO_PERCENT * max_dur {
        reasons.push(TriageReason::DurationRatioBelowThreshold);
    }

    if compat == SubtypeCompatibility::ReviewOnly {
        reasons.push(TriageReason::SubtypeReviewOnly);
    }

    if a.attribution.source_signature() == b.attribution.source_signature() {
        reasons.push(TriageReason::SameSource);
    }

    reasons
}

/// Evaluates whether two source workout records auto-match, require triage review, or have no relation.
pub fn evaluate_pair(
    a: &SourceWorkoutRecord,
    b: &SourceWorkoutRecord,
    keep_separate: &BTreeSet<(RecordKey, RecordKey)>,
) -> PairVerdict {
    if a.key == b.key {
        return PairVerdict::NoRelation;
    }

    let compat = subtype_compatibility(effective_subtype(a), effective_subtype(b));
    if compat == SubtypeCompatibility::Incompatible {
        return PairVerdict::NoRelation;
    }

    let stats = compute_overlap(a, b);
    if stats.overlap_ms <= 0 || stats.duration_a_ms <= 0 || stats.duration_b_ms <= 0 {
        return PairVerdict::NoRelation;
    }

    let overlap = stats.overlap_ms as u128;
    let dur_a = stats.duration_a_ms as u128;
    let dur_b = stats.duration_b_ms as u128;

    if overlap * 100 < TRIAGE_OVERLAP_PERCENT * dur_a
        && overlap * 100 < TRIAGE_OVERLAP_PERCENT * dur_b
    {
        return PairVerdict::NoRelation;
    }

    if keep_separate.contains(&RecordKey::normalized_pair(a.key.clone(), b.key.clone())) {
        return PairVerdict::NoRelation;
    }

    let reasons = collect_auto_failure_reasons(a, b, stats, compat);
    if reasons.is_empty() {
        PairVerdict::AutoMatch(stats)
    } else {
        PairVerdict::NeedsReview { stats, reasons }
    }
}

/// Builds the auto-match graph across records and partitions connected components
/// into singletons, complete auto-match cliques, and failed cliques (no partial auto-merges).
pub fn partition_auto_components(
    records: &[&SourceWorkoutRecord],
    keep_separate: &BTreeSet<(RecordKey, RecordKey)>,
) -> ComponentAnalysis {
    let mut sorted: Vec<&SourceWorkoutRecord> = records.to_vec();
    sorted.sort_by(|a, b| a.key.cmp(&b.key));
    sorted.dedup_by(|a, b| a.key == b.key);

    let n = sorted.len();
    if n == 0 {
        return ComponentAnalysis::default();
    }

    let mut adj: Vec<Vec<usize>> = vec![Vec::new(); n];
    let mut verdicts: Vec<Vec<Option<PairVerdict>>> = vec![vec![None; n]; n];

    for i in 0..n {
        for j in (i + 1)..n {
            let verdict = evaluate_pair(sorted[i], sorted[j], keep_separate);
            if matches!(verdict, PairVerdict::AutoMatch(_)) {
                adj[i].push(j);
                adj[j].push(i);
            }
            verdicts[i][j] = Some(verdict);
        }
    }

    let mut visited = vec![false; n];
    let mut analysis = ComponentAnalysis::default();

    for start in 0..n {
        if visited[start] {
            continue;
        }

        let mut component = Vec::new();
        let mut queue = VecDeque::new();
        visited[start] = true;
        queue.push_back(start);

        while let Some(u) = queue.pop_front() {
            component.push(u);
            for &v in &adj[u] {
                if !visited[v] {
                    visited[v] = true;
                    queue.push_back(v);
                }
            }
        }

        component.sort_unstable();

        if component.len() == 1 {
            analysis.singletons.push(sorted[component[0]].key.clone());
            continue;
        }

        let mut failing_pairs = Vec::new();
        for pos_i in 0..component.len() {
            for pos_j in (pos_i + 1)..component.len() {
                let i = component[pos_i];
                let j = component[pos_j];
                match verdicts[i][j].as_ref() {
                    Some(PairVerdict::AutoMatch(_)) => {}
                    Some(PairVerdict::NeedsReview { stats, reasons }) => {
                        let mut detail_reasons = reasons.clone();
                        if !detail_reasons.contains(&TriageReason::FailedClique) {
                            detail_reasons.push(TriageReason::FailedClique);
                        }
                        failing_pairs.push(FailingPairDetail {
                            key_a: sorted[i].key.clone(),
                            key_b: sorted[j].key.clone(),
                            overlap: *stats,
                            reasons: detail_reasons,
                        });
                    }
                    Some(PairVerdict::NoRelation) | None => {
                        let overlap = compute_overlap(sorted[i], sorted[j]);
                        let compat = subtype_compatibility(
                            effective_subtype(sorted[i]),
                            effective_subtype(sorted[j]),
                        );
                        let mut detail_reasons =
                            collect_auto_failure_reasons(sorted[i], sorted[j], overlap, compat);
                        detail_reasons.push(TriageReason::FailedClique);
                        failing_pairs.push(FailingPairDetail {
                            key_a: sorted[i].key.clone(),
                            key_b: sorted[j].key.clone(),
                            overlap,
                            reasons: detail_reasons,
                        });
                    }
                }
            }
        }

        let members: Vec<RecordKey> = component
            .iter()
            .map(|&idx| sorted[idx].key.clone())
            .collect();

        if failing_pairs.is_empty() {
            analysis.auto_cliques.push(members);
        } else {
            analysis.failed_cliques.push(FailedCliqueGroup {
                members,
                failing_pairs,
            });
        }
    }

    analysis
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::{
        parse_rfc3339_to_ms, DeviceKind, Ecosystem, HearthFitSessionMeta, SourceAttribution,
        WorkoutMetrics, WorkoutSubtype,
    };

    const MIN: i64 = 60 * 1_000;
    const BASE_MS: i64 = 1_780_000_000_000;

    fn make_workout(
        ecosystem: Ecosystem,
        id: &str,
        app: Option<&str>,
        device: Option<&str>,
        subtype: WorkoutSubtype,
        start_ms: i64,
        end_ms: i64,
    ) -> SourceWorkoutRecord {
        SourceWorkoutRecord {
            key: RecordKey::new(ecosystem, id),
            revision: 1,
            title: None,
            subtype,
            start_ms,
            end_ms,
            tz_offset_minutes: None,
            attribution: SourceAttribution::new(
                ecosystem,
                app.map(str::to_string),
                device.map(str::to_string),
                DeviceKind::WatchOrWearable,
            ),
            metrics: WorkoutMetrics::default(),
            hearth_fit: None,
            healthkit_uuid: None,
            contains_new_user_edit: false,
        }
    }

    fn permute<T: Clone>(items: &[T]) -> Vec<Vec<T>> {
        if items.len() <= 1 {
            return vec![items.to_vec()];
        }
        let mut out = Vec::new();
        for i in 0..items.len() {
            let mut rest = items.to_vec();
            let elem = rest.remove(i);
            for mut p in permute(&rest) {
                p.insert(0, elem.clone());
                out.push(p);
            }
        }
        out
    }

    #[test]
    fn compute_overlap_handles_partial_disjoint_and_zero_duration() {
        let a = make_workout(
            Ecosystem::AppleHealth,
            "a",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 60 * MIN,
        );
        let b = make_workout(
            Ecosystem::HealthConnect,
            "b",
            Some("FitApp"),
            Some("watch-2"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 10 * MIN,
            BASE_MS + 70 * MIN,
        );

        let stats = compute_overlap(&a, &b);
        assert_eq!(stats.overlap_ms, 50 * MIN);
        assert_eq!(stats.duration_a_ms, 60 * MIN);
        assert_eq!(stats.duration_b_ms, 60 * MIN);
        assert_eq!(stats.start_diff_ms, 10 * MIN);
        assert_eq!(stats.end_diff_ms, 10 * MIN);
        assert!((stats.ratio_a - (50.0 / 60.0)).abs() < 1e-12);
        assert!((stats.ratio_b - (50.0 / 60.0)).abs() < 1e-12);
        assert!((stats.duration_ratio - 1.0).abs() < 1e-12);

        let disjoint = make_workout(
            Ecosystem::HealthConnect,
            "c",
            Some("FitApp"),
            Some("watch-2"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 60 * MIN,
            BASE_MS + 90 * MIN,
        );
        assert_eq!(compute_overlap(&a, &disjoint).overlap_ms, 0);

        let zero_dur = make_workout(
            Ecosystem::HealthConnect,
            "z",
            Some("FitApp"),
            Some("watch-2"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 10 * MIN,
            BASE_MS + 10 * MIN,
        );
        let zero_stats = compute_overlap(&a, &zero_dur);
        assert_eq!(zero_stats.overlap_ms, 0);
        assert_eq!(zero_stats.ratio_b, 0.0);
        assert_eq!(zero_stats.duration_ratio, 0.0);
    }

    #[test]
    fn boundary_fifteen_minutes_inclusive_vs_fifteen_minutes_one_second() {
        let ks = BTreeSet::new();
        // 60-minute workout vs 60-minute workout shifted by exactly 15:00 (900_000 ms).
        // Overlap = 45m / 60m = 75% >= 65%, duration ratio = 100% >= 60%.
        let a = make_workout(
            Ecosystem::AppleHealth,
            "run-a",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 60 * MIN,
        );
        let b_exact = make_workout(
            Ecosystem::HealthConnect,
            "run-b",
            Some("PhoneApp"),
            Some("phone-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + AUTO_WINDOW_MS,
            BASE_MS + 60 * MIN + AUTO_WINDOW_MS,
        );
        assert!(matches!(
            evaluate_pair(&a, &b_exact, &ks),
            PairVerdict::AutoMatch(_)
        ));

        // Shifted by 15:00.001 (900_001 ms) -> NeedsReview with start & end diff exceeded.
        let b_plus_1ms = make_workout(
            Ecosystem::HealthConnect,
            "run-b-1ms",
            Some("PhoneApp"),
            Some("phone-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + AUTO_WINDOW_MS + 1,
            BASE_MS + 60 * MIN + AUTO_WINDOW_MS + 1,
        );
        match evaluate_pair(&a, &b_plus_1ms, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(
                    reasons,
                    vec![
                        TriageReason::StartDiffExceeded,
                        TriageReason::EndDiffExceeded
                    ]
                );
            }
            other => panic!("expected NeedsReview, got {other:?}"),
        }

        // Shifted by 15:01 (901_000 ms) at start only -> StartDiffExceeded only.
        let b_start_only = make_workout(
            Ecosystem::HealthConnect,
            "run-b-1s",
            Some("PhoneApp"),
            Some("phone-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + AUTO_WINDOW_MS + 1_000,
            BASE_MS + 60 * MIN,
        );
        match evaluate_pair(&a, &b_start_only, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(reasons, vec![TriageReason::StartDiffExceeded]);
            }
            other => panic!("expected NeedsReview, got {other:?}"),
        }
    }

    #[test]
    fn exact_integer_threshold_boundaries_without_float_rounding_error() {
        let ks = BTreeSet::new();
        // Exact 65% overlap (377 / 580 = 0.65, where f64 division can suffer rounding drift)
        // and exact 65% duration ratio (> 60%).
        let dur_ms = 580_000; // 580s (< 15m so boundary diffs are well within 15m)
        let overlap_exact = 377_000; // 377 / 580 == 65 / 100 exactly
        let a = make_workout(
            Ecosystem::AppleHealth,
            "a",
            Some("AppA"),
            Some("dev-a"),
            WorkoutSubtype::CyclingOutdoor,
            BASE_MS,
            BASE_MS + dur_ms,
        );
        let b_exact = make_workout(
            Ecosystem::HealthConnect,
            "b-exact",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS,
            BASE_MS + overlap_exact,
        );
        assert!(matches!(
            evaluate_pair(&a, &b_exact, &ks),
            PairVerdict::AutoMatch(_)
        ));

        // 1 ms less than 65% -> OverlapBelowAutoThreshold (still >= 50%, so NeedsReview).
        let b_under_65 = make_workout(
            Ecosystem::HealthConnect,
            "b-under",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS,
            BASE_MS + overlap_exact - 1,
        );
        match evaluate_pair(&a, &b_under_65, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(reasons, vec![TriageReason::OverlapBelowAutoThreshold]);
            }
            other => panic!("expected NeedsReview, got {other:?}"),
        }

        // Exact 60% duration ratio vs 1 ms under 60% (overlap on both >= 65% is impossible when
        // dur_b < 65% dur_a, so test duration ratio failure alongside overlap failure).
        let c_exact_60 = make_workout(
            Ecosystem::HealthConnect,
            "c-60",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS,
            BASE_MS + 348_000, // 348 / 580 == 60 / 100 exactly
        );
        match evaluate_pair(&a, &c_exact_60, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(reasons, vec![TriageReason::OverlapBelowAutoThreshold]);
            }
            other => panic!("expected NeedsReview, got {other:?}"),
        }

        let c_under_60 = make_workout(
            Ecosystem::HealthConnect,
            "c-under-60",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS,
            BASE_MS + 347_999,
        );
        match evaluate_pair(&a, &c_under_60, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(
                    reasons,
                    vec![
                        TriageReason::OverlapBelowAutoThreshold,
                        TriageReason::DurationRatioBelowThreshold,
                    ]
                );
            }
            other => panic!("expected NeedsReview, got {other:?}"),
        }

        // Triage 50% boundary on both records: 49.999% overlap on equal-length workouts -> NoRelation.
        let d_50_exact = make_workout(
            Ecosystem::HealthConnect,
            "d-50",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingOutdoor,
            BASE_MS + 290_000,
            BASE_MS + 290_000 + dur_ms,
        );
        assert!(matches!(
            evaluate_pair(&a, &d_50_exact, &ks),
            PairVerdict::NeedsReview { .. }
        ));

        let d_under_50 = make_workout(
            Ecosystem::HealthConnect,
            "d-under-50",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::CyclingOutdoor,
            BASE_MS + 290_001,
            BASE_MS + 290_001 + dur_ms,
        );
        assert_eq!(evaluate_pair(&a, &d_under_50, &ks), PairVerdict::NoRelation);
    }

    #[test]
    fn containment_cooldown_is_held_for_review_not_auto_matched() {
        let ks = BTreeSet::new();
        // 52-minute outdoor run vs 14-minute cooldown walk overlapping the tail.
        let run = make_workout(
            Ecosystem::AppleHealth,
            "run-52m",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 52 * MIN,
        );
        let walk = make_workout(
            Ecosystem::HealthConnect,
            "walk-14m",
            Some("PhoneApp"),
            Some("phone-1"),
            WorkoutSubtype::Walking,
            BASE_MS + 38 * MIN,
            BASE_MS + 52 * MIN,
        );

        match evaluate_pair(&run, &walk, &ks) {
            PairVerdict::NeedsReview { stats, reasons } => {
                assert_eq!(stats.overlap_ms, 14 * MIN);
                assert!((stats.ratio_b - 1.0).abs() < 1e-12);
                assert!(stats.ratio_a < 0.30);
                assert_eq!(
                    reasons,
                    vec![
                        TriageReason::StartDiffExceeded,
                        TriageReason::OverlapBelowAutoThreshold,
                        TriageReason::DurationRatioBelowThreshold,
                        TriageReason::SubtypeReviewOnly,
                    ]
                );
            }
            other => panic!("expected NeedsReview for containment cooldown, got {other:?}"),
        }
    }

    #[test]
    fn same_source_routes_to_review_while_distinct_device_or_app_auto_matches() {
        let ks = BTreeSet::new();
        let a = make_workout(
            Ecosystem::AppleHealth,
            "ah-1",
            Some("WatchApp"),
            Some("Watch-Alpha"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 40 * MIN,
        );
        // Same ecosystem, app, device (different casing/whitespace) -> SameSource review.
        let b_same = make_workout(
            Ecosystem::AppleHealth,
            "ah-2",
            Some("  watchapp "),
            Some("watch-alpha"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + MIN,
            BASE_MS + 41 * MIN,
        );
        match evaluate_pair(&a, &b_same, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(reasons, vec![TriageReason::SameSource]);
            }
            other => panic!("expected SameSource NeedsReview, got {other:?}"),
        }

        // Same ecosystem, different device -> AutoMatch.
        let c_diff_device = make_workout(
            Ecosystem::AppleHealth,
            "ah-3",
            Some("WatchApp"),
            Some("watch-beta"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + MIN,
            BASE_MS + 41 * MIN,
        );
        assert!(matches!(
            evaluate_pair(&a, &c_diff_device, &ks),
            PairVerdict::AutoMatch(_)
        ));
    }

    #[test]
    fn other_subtype_never_matches_and_core_training_rules_hold() {
        let ks = BTreeSet::new();
        let other_a = make_workout(
            Ecosystem::AppleHealth,
            "o-1",
            Some("AppA"),
            Some("dev-a"),
            WorkoutSubtype::Other,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        let other_b = make_workout(
            Ecosystem::HealthConnect,
            "o-2",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::Other,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        assert_eq!(
            evaluate_pair(&other_a, &other_b, &ks),
            PairVerdict::NoRelation
        );

        // Local Hearth Fit session with is_core_only=true has effective subtype CoreTraining:
        // vs Watch TraditionalStrength -> NeedsReview (SubtypeReviewOnly).
        let mut hf_core = make_workout(
            Ecosystem::HearthFit,
            "hf-1",
            Some("Hearth Fit"),
            None,
            WorkoutSubtype::TraditionalStrength,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        hf_core.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "s-core".into(),
            completed_sets: Vec::new(),
            is_core_only: true,
        });
        let watch_strength = make_workout(
            Ecosystem::AppleHealth,
            "ah-str",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::TraditionalStrength,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        match evaluate_pair(&hf_core, &watch_strength, &ks) {
            PairVerdict::NeedsReview { reasons, .. } => {
                assert_eq!(reasons, vec![TriageReason::SubtypeReviewOnly]);
            }
            other => panic!("expected SubtypeReviewOnly for core-only vs strength, got {other:?}"),
        }

        // CoreTraining vs CoreTraining -> AutoMatch.
        let watch_core = make_workout(
            Ecosystem::AppleHealth,
            "ah-core",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::CoreTraining,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        assert!(matches!(
            evaluate_pair(&hf_core, &watch_core, &ks),
            PairVerdict::AutoMatch(_)
        ));
    }

    #[test]
    fn keep_separate_and_self_pair_return_no_relation() {
        let a = make_workout(
            Ecosystem::AppleHealth,
            "a",
            Some("AppA"),
            Some("dev-a"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );
        let b = make_workout(
            Ecosystem::HealthConnect,
            "b",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 30 * MIN,
        );

        let empty = BTreeSet::new();
        assert_eq!(evaluate_pair(&a, &a, &empty), PairVerdict::NoRelation);
        assert!(matches!(
            evaluate_pair(&a, &b, &empty),
            PairVerdict::AutoMatch(_)
        ));

        let mut ks = BTreeSet::new();
        ks.insert(RecordKey::normalized_pair(b.key.clone(), a.key.clone()));
        assert_eq!(evaluate_pair(&a, &b, &ks), PairVerdict::NoRelation);
        assert_eq!(evaluate_pair(&b, &a, &ks), PairVerdict::NoRelation);
    }

    #[test]
    fn utc_timestamps_from_different_timezones_auto_match() {
        let ks = BTreeSet::new();
        let start_utc = parse_rfc3339_to_ms("2026-06-15T14:00:00Z").unwrap();
        let end_utc = parse_rfc3339_to_ms("2026-06-15T14:45:00Z").unwrap();
        let start_offset = parse_rfc3339_to_ms("2026-06-15T10:00:00-04:00").unwrap();
        let end_offset = parse_rfc3339_to_ms("2026-06-15T10:45:00-04:00").unwrap();

        let mut a = make_workout(
            Ecosystem::AppleHealth,
            "tz-a",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::RunningOutdoor,
            start_utc,
            end_utc,
        );
        a.tz_offset_minutes = Some(0);

        let mut b = make_workout(
            Ecosystem::HealthConnect,
            "tz-b",
            Some("PhoneApp"),
            Some("phone-1"),
            WorkoutSubtype::RunningOutdoor,
            start_offset,
            end_offset,
        );
        b.tz_offset_minutes = Some(-240);

        assert!(matches!(
            evaluate_pair(&a, &b, &ks),
            PairVerdict::AutoMatch(_)
        ));
    }

    #[test]
    fn chaining_three_source_non_clique_does_not_partially_auto_merge() {
        let ks = BTreeSet::new();
        // A = 0..60m, B = 10..70m, C = 20..80m.
        // (A, B) auto-matches (10m diff, 50/60 overlap), (B, C) auto-matches (10m diff),
        // (A, C) fails 15m window (20m diff).
        let a = make_workout(
            Ecosystem::AppleHealth,
            "a",
            Some("AppA"),
            Some("dev-a"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 60 * MIN,
        );
        let b = make_workout(
            Ecosystem::HealthConnect,
            "b",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 10 * MIN,
            BASE_MS + 70 * MIN,
        );
        let c = make_workout(
            Ecosystem::HearthFit,
            "c",
            Some("AppC"),
            Some("dev-c"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 20 * MIN,
            BASE_MS + 80 * MIN,
        );

        let refs = [&a, &b, &c];
        let baseline = partition_auto_components(&refs, &ks);
        assert!(baseline.singletons.is_empty());
        assert!(baseline.auto_cliques.is_empty());
        assert_eq!(baseline.failed_cliques.len(), 1);

        let group = &baseline.failed_cliques[0];
        assert_eq!(
            group.members,
            vec![a.key.clone(), b.key.clone(), c.key.clone()]
        );
        assert_eq!(group.failing_pairs.len(), 1);
        assert_eq!(group.failing_pairs[0].key_a, a.key);
        assert_eq!(group.failing_pairs[0].key_b, c.key);
        assert_eq!(
            group.failing_pairs[0].reasons,
            vec![
                TriageReason::StartDiffExceeded,
                TriageReason::EndDiffExceeded,
                TriageReason::FailedClique,
            ]
        );

        // Order independence across all 6 permutations.
        for perm in permute(&refs) {
            assert_eq!(partition_auto_components(&perm, &ks), baseline);
        }
    }

    #[test]
    fn four_source_clique_auto_matches_in_all_24_permutations() {
        let ks = BTreeSet::new();
        let w1 = make_workout(
            Ecosystem::AppleHealth,
            "s1",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::TraditionalStrength,
            BASE_MS,
            BASE_MS + 45 * MIN,
        );
        let w2 = make_workout(
            Ecosystem::AppleHealth,
            "s2",
            Some("CompanionApp"),
            Some("strap-1"),
            WorkoutSubtype::FunctionalStrength,
            BASE_MS + 2 * MIN,
            BASE_MS + 46 * MIN,
        );
        let w3 = make_workout(
            Ecosystem::HealthConnect,
            "s3",
            Some("AndroidApp"),
            Some("watch-2"),
            WorkoutSubtype::TraditionalStrength,
            BASE_MS + 3 * MIN,
            BASE_MS + 47 * MIN,
        );
        let w4 = make_workout(
            Ecosystem::HearthFit,
            "s4",
            Some("Hearth Fit"),
            Some("phone-1"),
            WorkoutSubtype::TraditionalStrength,
            BASE_MS + MIN,
            BASE_MS + 45 * MIN,
        );
        let solo = make_workout(
            Ecosystem::AppleHealth,
            "solo",
            Some("WatchApp"),
            Some("watch-1"),
            WorkoutSubtype::Yoga,
            BASE_MS + 180 * MIN,
            BASE_MS + 225 * MIN,
        );

        let clique_refs = [&w1, &w2, &w3, &w4];
        let baseline = partition_auto_components(&[&w1, &w2, &w3, &w4, &solo], &ks);
        assert_eq!(baseline.singletons, vec![solo.key.clone()]);
        assert_eq!(baseline.auto_cliques.len(), 1);
        assert_eq!(baseline.auto_cliques[0].len(), 4);
        assert!(baseline.failed_cliques.is_empty());

        for mut perm in permute(&clique_refs) {
            perm.push(&solo);
            assert_eq!(partition_auto_components(&perm, &ks), baseline);
        }
    }

    #[test]
    fn five_source_all_pairs_component_auto_merges_into_single_clique() {
        let ks = BTreeSet::new();
        let records: Vec<SourceWorkoutRecord> = (1..=5)
            .map(|idx| {
                make_workout(
                    Ecosystem::AppleHealth,
                    &format!("src-{idx}"),
                    Some(&format!("App{idx}")),
                    Some(&format!("dev-{idx}")),
                    WorkoutSubtype::RunningOutdoor,
                    BASE_MS + i64::from(idx) * MIN,
                    BASE_MS + (45 + i64::from(idx)) * MIN,
                )
            })
            .collect();
        let refs: Vec<&SourceWorkoutRecord> = records.iter().collect();

        let analysis = partition_auto_components(&refs, &ks);
        assert!(analysis.singletons.is_empty());
        assert_eq!(analysis.auto_cliques.len(), 1);
        assert_eq!(analysis.auto_cliques[0].len(), 5);
        assert!(analysis.failed_cliques.is_empty());

        let expected_keys: Vec<RecordKey> = records.iter().map(|r| r.key.clone()).collect();
        assert_eq!(analysis.auto_cliques[0], expected_keys);
    }

    #[test]
    fn five_source_peloton_dual_store_watch_iphone_pixel_auto_merges() {
        let ks = BTreeSet::new();

        let mut peloton_ah = make_workout(
            Ecosystem::AppleHealth,
            "ah-peloton-ride",
            Some("Peloton"),
            Some("Peloton Bike+"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS,
            BASE_MS + 45 * MIN,
        );
        peloton_ah.attribution.device_kind = DeviceKind::ConnectedEquipment;

        let mut peloton_hc = make_workout(
            Ecosystem::HealthConnect,
            "hc-peloton-ride",
            Some("Peloton"),
            Some("Peloton Bike+"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS + 10_000,
            BASE_MS + 45 * MIN + 10_000,
        );
        peloton_hc.attribution.device_kind = DeviceKind::ConnectedEquipment;

        let watch_ultra = make_workout(
            Ecosystem::AppleHealth,
            "ah-watch-ultra-3",
            Some("Apple Workout"),
            Some("Apple Watch Ultra 3"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS + MIN,
            BASE_MS + 46 * MIN,
        );

        let mut iphone = make_workout(
            Ecosystem::AppleHealth,
            "ah-iphone",
            Some("Fitness"),
            Some("iPhone"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS + 2 * MIN,
            BASE_MS + 46 * MIN,
        );
        iphone.attribution.device_kind = DeviceKind::Phone;

        let mut pixel = make_workout(
            Ecosystem::HealthConnect,
            "hc-pixel",
            Some("Google Fit"),
            Some("Pixel"),
            WorkoutSubtype::CyclingIndoor,
            BASE_MS + 90_000,
            BASE_MS + 45 * MIN + 90_000,
        );
        pixel.attribution.device_kind = DeviceKind::Phone;

        let refs = [&peloton_ah, &peloton_hc, &watch_ultra, &iphone, &pixel];
        let distinct_signatures: BTreeSet<_> = refs
            .iter()
            .map(|r| r.attribution.source_signature())
            .collect();
        assert_eq!(distinct_signatures.len(), 5);

        let analysis = partition_auto_components(&refs, &ks);
        assert!(analysis.singletons.is_empty());
        assert_eq!(analysis.auto_cliques.len(), 1);
        assert_eq!(analysis.auto_cliques[0].len(), 5);
        assert!(analysis.failed_cliques.is_empty());

        let reversed = [&pixel, &iphone, &watch_ultra, &peloton_hc, &peloton_ah];
        assert_eq!(partition_auto_components(&reversed, &ks), analysis);
    }

    #[test]
    fn seven_source_all_pairs_clique_auto_merges_and_single_failing_pair_blocks_all() {
        let ks = BTreeSet::new();
        let ecosystems = [
            Ecosystem::AppleHealth,
            Ecosystem::AppleHealth,
            Ecosystem::AppleHealth,
            Ecosystem::HealthConnect,
            Ecosystem::HealthConnect,
            Ecosystem::HealthConnect,
            Ecosystem::HearthFit,
        ];

        // Part 1: 7 distinct sources all pairwise matching -> 1 auto-clique of 7.
        let matching_records: Vec<SourceWorkoutRecord> = (0..7)
            .map(|idx| {
                make_workout(
                    ecosystems[idx],
                    &format!("src-{}", idx + 1),
                    Some(&format!("App{}", idx + 1)),
                    Some(&format!("dev-{}", idx + 1)),
                    WorkoutSubtype::RunningOutdoor,
                    BASE_MS + (idx as i64) * MIN,
                    BASE_MS + (60 + idx as i64) * MIN,
                )
            })
            .collect();
        let matching_refs: Vec<&SourceWorkoutRecord> = matching_records.iter().collect();

        let auto_analysis = partition_auto_components(&matching_refs, &ks);
        assert!(auto_analysis.singletons.is_empty());
        assert_eq!(auto_analysis.auto_cliques.len(), 1);
        assert_eq!(auto_analysis.auto_cliques[0].len(), 7);
        assert!(auto_analysis.failed_cliques.is_empty());

        // Part 2a: 7-source connected component where exactly 1 pair exceeds the 15m window
        // (0m vs 16m -> 16m diff > 15m), while every other pair auto-matches -> entire component
        // goes to failed_cliques with 0 partial auto-merges.
        let offsets_min = [0_i64, 6, 7, 8, 9, 10, 16];
        let window_records: Vec<SourceWorkoutRecord> = (0..7)
            .map(|idx| {
                make_workout(
                    Ecosystem::AppleHealth,
                    &format!("win-{}", idx + 1),
                    Some(&format!("App{}", idx + 1)),
                    Some(&format!("dev-{}", idx + 1)),
                    WorkoutSubtype::RunningOutdoor,
                    BASE_MS + offsets_min[idx] * MIN,
                    BASE_MS + (60 + offsets_min[idx]) * MIN,
                )
            })
            .collect();
        let window_refs: Vec<&SourceWorkoutRecord> = window_records.iter().collect();

        let window_failed = partition_auto_components(&window_refs, &ks);
        assert!(window_failed.singletons.is_empty());
        assert!(window_failed.auto_cliques.is_empty());
        assert_eq!(window_failed.failed_cliques.len(), 1);
        assert_eq!(window_failed.failed_cliques[0].members.len(), 7);
        assert_eq!(window_failed.failed_cliques[0].failing_pairs.len(), 1);
        assert_eq!(
            window_failed.failed_cliques[0].failing_pairs[0].key_a,
            window_records[0].key
        );
        assert_eq!(
            window_failed.failed_cliques[0].failing_pairs[0].key_b,
            window_records[6].key
        );
        assert_eq!(
            window_failed.failed_cliques[0].failing_pairs[0].reasons,
            vec![
                TriageReason::StartDiffExceeded,
                TriageReason::EndDiffExceeded,
                TriageReason::FailedClique,
            ]
        );

        // Part 2b: 7-source component where 1 pair is blocked by keep_separate -> entire 7-source
        // component goes to failed_cliques with 0 partial auto-merges.
        let mut ks_blocked = BTreeSet::new();
        ks_blocked.insert(RecordKey::normalized_pair(
            matching_records[0].key.clone(),
            matching_records[6].key.clone(),
        ));
        let ks_failed = partition_auto_components(&matching_refs, &ks_blocked);
        assert!(ks_failed.singletons.is_empty());
        assert!(ks_failed.auto_cliques.is_empty());
        assert_eq!(ks_failed.failed_cliques.len(), 1);
        assert_eq!(ks_failed.failed_cliques[0].members.len(), 7);
        assert_eq!(ks_failed.failed_cliques[0].failing_pairs.len(), 1);
        assert_eq!(
            ks_failed.failed_cliques[0].failing_pairs[0].key_a,
            matching_records[0].key
        );
        assert_eq!(
            ks_failed.failed_cliques[0].failing_pairs[0].key_b,
            matching_records[6].key
        );
        assert_eq!(
            ks_failed.failed_cliques[0].failing_pairs[0].reasons,
            vec![TriageReason::FailedClique]
        );
    }

    #[test]
    fn keep_separate_breaks_three_way_clique_into_failed_clique() {
        let a = make_workout(
            Ecosystem::AppleHealth,
            "a",
            Some("AppA"),
            Some("dev-a"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS,
            BASE_MS + 45 * MIN,
        );
        let b = make_workout(
            Ecosystem::HealthConnect,
            "b",
            Some("AppB"),
            Some("dev-b"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + MIN,
            BASE_MS + 46 * MIN,
        );
        let c = make_workout(
            Ecosystem::HearthFit,
            "c",
            Some("AppC"),
            Some("dev-c"),
            WorkoutSubtype::RunningOutdoor,
            BASE_MS + 2 * MIN,
            BASE_MS + 47 * MIN,
        );

        let mut ks = BTreeSet::new();
        ks.insert(RecordKey::normalized_pair(a.key.clone(), c.key.clone()));

        let analysis = partition_auto_components(&[&c, &a, &b], &ks);
        assert!(analysis.auto_cliques.is_empty());
        assert!(analysis.singletons.is_empty());
        assert_eq!(analysis.failed_cliques.len(), 1);
        assert_eq!(analysis.failed_cliques[0].failing_pairs.len(), 1);
        assert_eq!(analysis.failed_cliques[0].failing_pairs[0].key_a, a.key);
        assert_eq!(analysis.failed_cliques[0].failing_pairs[0].key_b, c.key);
        assert_eq!(
            analysis.failed_cliques[0].failing_pairs[0].reasons,
            vec![TriageReason::FailedClique]
        );
    }
}

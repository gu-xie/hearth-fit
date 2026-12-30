use crate::mapping::{are_subtypes_auto_pair_compatible, are_subtypes_review_candidate};
use pulsebridge_core::types::{CanonicalSubtype, Ecosystem, PairStatus};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkoutCandidate {
    pub id: String,
    pub ecosystem: Ecosystem,
    pub subtype: CanonicalSubtype,
    pub start_sec: i64,
    pub end_sec: i64,
    pub active_duration_sec: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PairingDecision {
    pub ios_workout_id: String,
    pub android_workout_id: String,
    pub status: PairStatus,
    pub overlap_ios_ratio: f64,
    pub overlap_android_ratio: f64,
    pub reason: String,
}

/// Computes bidirectional overlap ratios against BOTH intervals.
pub fn bidirectional_overlap(a: &WorkoutCandidate, b: &WorkoutCandidate) -> (f64, f64, i64) {
    let overlap_sec = (a.end_sec.min(b.end_sec) - a.start_sec.max(b.start_sec)).max(0);
    let dur_a = (a.end_sec - a.start_sec).max(1);
    let dur_b = (b.end_sec - b.start_sec).max(1);
    (
        (overlap_sec as f64) / (dur_a as f64),
        (overlap_sec as f64) / (dur_b as f64),
        overlap_sec,
    )
}

/// Evaluates dual-workout pairing with containment guard & reciprocal best-match uniqueness.
/// - Auto-match requires:
///   1. Compatible subtypes (`Other` never auto-pairs)
///   2. Bidirectional overlap >= 0.65 on BOTH intervals (prevents 14m cooldown merging into 52m run!)
///   3. Duration ratio >= 0.60 and start/end proximity within 600s
///   4. Unique reciprocal best match (and not blocked by `manual_unpairs`)
/// - Containment / ambiguous overlaps (>= 0.50 on shorter interval, < 0.65 on longer) are emitted as `NeedsReview`.
pub fn evaluate_workout_pairing(
    ios_workouts: &[WorkoutCandidate],
    android_workouts: &[WorkoutCandidate],
    manual_unpairs: &HashSet<(String, String)>,
) -> Vec<PairingDecision> {
    #[derive(Clone)]
    struct Edge {
        ios_id: String,
        and_id: String,
        ra: f64,
        rb: f64,
        score: f64,
        auto_eligible: bool,
        reason: String,
    }

    let mut edges = Vec::new();
    for a in ios_workouts {
        for b in android_workouts {
            if manual_unpairs.contains(&(a.id.clone(), b.id.clone())) {
                continue;
            }
            let (ra, rb, overlap_sec) = bidirectional_overlap(a, b);
            if overlap_sec <= 0 {
                continue;
            }
            let max_r = ra.max(rb);
            let min_r = ra.min(rb);
            if max_r < 0.50 {
                continue;
            }

            let dur_a = (a.end_sec - a.start_sec).max(1) as f64;
            let dur_b = (b.end_sec - b.start_sec).max(1) as f64;
            let dur_ratio = dur_a.min(dur_b) / dur_a.max(dur_b);
            let start_delta = (a.start_sec - b.start_sec).abs();
            let end_delta = (a.end_sec - b.end_sec).abs();

            let auto_compat = are_subtypes_auto_pair_compatible(a.subtype, b.subtype);
            let review_compat = are_subtypes_review_candidate(a.subtype, b.subtype);
            if !review_compat {
                continue;
            }

            let auto_eligible = auto_compat
                && min_r >= 0.65
                && dur_ratio >= 0.60
                && start_delta <= 600
                && end_delta <= 600;

            let reason = if auto_eligible {
                format!(
                    "Reciprocal dual-recording match ({:.1}% / {:.1}% bidirectional overlap).",
                    ra * 100.0,
                    rb * 100.0
                )
            } else {
                format!(
                    "Containment or subtype ambiguity ({:.1}% of iOS, {:.1}% of Android). Review before pairing.",
                    ra * 100.0,
                    rb * 100.0
                )
            };

            edges.push(Edge {
                ios_id: a.id.clone(),
                and_id: b.id.clone(),
                ra,
                rb,
                score: (ra + rb) * 0.5,
                auto_eligible,
                reason,
            });
        }
    }

    // Determine best auto-eligible partner per iOS and per Android workout.
    let mut best_for_ios: HashMap<String, (String, f64, usize)> = HashMap::new();
    let mut best_for_and: HashMap<String, (String, f64, usize)> = HashMap::new();
    let mut ios_auto_count: HashMap<String, usize> = HashMap::new();
    let mut and_auto_count: HashMap<String, usize> = HashMap::new();

    for (idx, e) in edges.iter().enumerate() {
        if !e.auto_eligible {
            continue;
        }
        *ios_auto_count.entry(e.ios_id.clone()).or_insert(0) += 1;
        *and_auto_count.entry(e.and_id.clone()).or_insert(0) += 1;

        best_for_ios
            .entry(e.ios_id.clone())
            .and_modify(|cur| {
                if e.score > cur.1 {
                    *cur = (e.and_id.clone(), e.score, idx);
                }
            })
            .or_insert((e.and_id.clone(), e.score, idx));

        best_for_and
            .entry(e.and_id.clone())
            .and_modify(|cur| {
                if e.score > cur.1 {
                    *cur = (e.ios_id.clone(), e.score, idx);
                }
            })
            .or_insert((e.ios_id.clone(), e.score, idx));
    }

    let mut matched_ios = HashSet::new();
    let mut matched_and = HashSet::new();
    let mut decisions = Vec::new();

    // First emit strictly unique reciprocal best matches.
    for e in &edges {
        if !e.auto_eligible {
            continue;
        }
        let is_unique = ios_auto_count.get(&e.ios_id).copied().unwrap_or(0) == 1
            && and_auto_count.get(&e.and_id).copied().unwrap_or(0) == 1;
        let is_reciprocal = best_for_ios
            .get(&e.ios_id)
            .is_some_and(|(aid, _, _)| aid == &e.and_id)
            && best_for_and
                .get(&e.and_id)
                .is_some_and(|(iid, _, _)| iid == &e.ios_id);

        if is_unique && is_reciprocal {
            matched_ios.insert(e.ios_id.clone());
            matched_and.insert(e.and_id.clone());
            decisions.push(PairingDecision {
                ios_workout_id: e.ios_id.clone(),
                android_workout_id: e.and_id.clone(),
                status: PairStatus::AutoMatched,
                overlap_ios_ratio: e.ra,
                overlap_android_ratio: e.rb,
                reason: e.reason.clone(),
            });
        }
    }

    // Remaining overlapping edges where neither workout is already auto-matched -> NeedsReview.
    for e in &edges {
        if matched_ios.contains(&e.ios_id) || matched_and.contains(&e.and_id) {
            continue;
        }
        decisions.push(PairingDecision {
            ios_workout_id: e.ios_id.clone(),
            android_workout_id: e.and_id.clone(),
            status: PairStatus::NeedsReview,
            overlap_ios_ratio: e.ra,
            overlap_android_ratio: e.rb,
            reason: e.reason.clone(),
        });
    }

    decisions
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn containment_cooldown_is_held_for_review_not_auto_paired() {
        let ios = vec![WorkoutCandidate {
            id: "w_ios_run".to_string(),
            ecosystem: Ecosystem::Ios,
            subtype: CanonicalSubtype::Running,
            start_sec: 1000,
            end_sec: 1000 + 52 * 60,
            active_duration_sec: 52 * 60,
        }];
        let and = vec![WorkoutCandidate {
            id: "w_and_walk".to_string(),
            ecosystem: Ecosystem::Android,
            subtype: CanonicalSubtype::Walking,
            start_sec: 1000 + 38 * 60,
            end_sec: 1000 + 52 * 60,
            active_duration_sec: 14 * 60,
        }];

        let res = evaluate_workout_pairing(&ios, &and, &HashSet::new());
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].status, PairStatus::NeedsReview);
        assert!(res[0].overlap_android_ratio > 0.99);
        assert!(res[0].overlap_ios_ratio < 0.30);
    }

    #[test]
    fn dual_recorded_sprint_auto_pairs_and_respects_manual_unpair() {
        let ios = vec![WorkoutCandidate {
            id: "w_ios_sprint".to_string(),
            ecosystem: Ecosystem::Ios,
            subtype: CanonicalSubtype::Running,
            start_sec: 0,
            end_sec: 2535,
            active_duration_sec: 2535,
        }];
        let and = vec![WorkoutCandidate {
            id: "w_and_sprint".to_string(),
            ecosystem: Ecosystem::Android,
            subtype: CanonicalSubtype::Running,
            start_sec: 12,
            end_sec: 2540,
            active_duration_sec: 2528,
        }];

        let res = evaluate_workout_pairing(&ios, &and, &HashSet::new());
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].status, PairStatus::AutoMatched);

        let mut unpairs = HashSet::new();
        unpairs.insert(("w_ios_sprint".to_string(), "w_and_sprint".to_string()));
        let res2 = evaluate_workout_pairing(&ios, &and, &unpairs);
        assert!(res2.is_empty());
    }
}

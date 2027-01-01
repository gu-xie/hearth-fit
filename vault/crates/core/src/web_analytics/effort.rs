//! Mirrors WorkoutAutoRating.swift, TodayScorecardConfig and WeekActivity.swift.
//! Keep rating inputs private to the projection, particularly reps in reserve.
use hearth_dedupe::{CanonicalWorkout, WorkoutSubtype};

pub(super) fn max_hr(custom: Option<i64>, age: Option<i64>) -> u16 {
    if let Some(bpm @ 100..=240) = custom {
        bpm as u16
    } else {
        220 - age.filter(|a| (10..=110).contains(a)).unwrap_or(30) as u16
    }
}

pub(super) fn zone(bpm: f64, max_hr: u16) -> u8 {
    let bpm = bpm.round();
    1 + [0.60, 0.70, 0.80, 0.90]
        .iter()
        .filter(|&&fraction| bpm >= (fraction * f64::from(max_hr)).round())
        .count() as u8
}

pub(super) fn kind(subtype: WorkoutSubtype) -> &'static str {
    use WorkoutSubtype::*;
    match subtype {
        TraditionalStrength | FunctionalStrength | CoreTraining => "strength",
        Yoga | Pilates | Flexibility | Other => "other",
        _ => "cardio",
    }
}

fn met(subtype: WorkoutSubtype) -> f64 {
    use WorkoutSubtype::*;
    match subtype {
        RunningIndoor | RunningOutdoor => 9.8,
        SwimmingIndoor | SwimmingOutdoor => 8.0,
        CyclingIndoor | CyclingOutdoor | Rowing => 7.5,
        MixedCardio | CrossTraining | Hiit | Dance => 7.0,
        Hiking | StairClimbing | Elliptical => 6.5,
        TraditionalStrength | FunctionalStrength => 5.0,
        CoreTraining => 4.0,
        Walking => 3.5,
        Yoga | Pilates | Flexibility | Other => 2.8,
    }
}

#[derive(Debug, Clone)]
pub(super) struct Set {
    pub reps: i64,
    pub load: f64,
    pub warmup: bool,
    pub rir: Option<i64>,
}

fn session_rating(sets: &[Set]) -> u8 {
    if sets.is_empty() {
        return 1;
    }
    let working = sets.iter().filter(|s| !s.warmup);
    let count = working.clone().count();
    let (sum, n) = working
        .filter_map(|s| s.rir)
        .fold((0.0, 0), |(sum, n), rir| (sum + 10.0 - rir as f64, n + 1));
    let raw = if n > 0 {
        let adjustment = match count {
            0..=3 => -1.0,
            4..=15 => 0.0,
            _ => 1.0,
        };
        sum / f64::from(n) + adjustment
    } else {
        // A session containing only warmups still has an effort estimate.
        let evaluated = sets.iter().filter(|s| count == 0 || !s.warmup);
        let reps: f64 = evaluated.clone().map(|s| s.reps as f64).sum();
        let weighted = evaluated.clone().filter(|s| s.load > 0.0).count();
        3.0 + evaluated.count() as f64 * 0.3 + reps / 120.0 + weighted as f64 * 0.25
    };
    raw.round().clamp(1.0, 10.0) as u8
}

// Inclusive lower bounds for efforts 2 through 10.
const TRIMP: [f64; 9] = [15., 35., 60., 90., 125., 160., 200., 250., 310.];
const MET_MINUTES: [f64; 9] = [60., 120., 180., 250., 330., 420., 520., 640., 780.];

fn score(value: f64, thresholds: &[f64; 9]) -> u8 {
    1 + thresholds.partition_point(|&min| value >= min) as u8
}

/// Pass sets only for a native training session. Imported strength without
/// logged sets uses the same HR and MET rules as other imported workouts.
pub(super) fn rate(
    w: &CanonicalWorkout,
    active_ms: i64,
    review: Option<u8>,
    zones_sec: [f64; 5],
    max_hr: u16,
    sets: Option<&[Set]>,
) -> (u8, &'static str) {
    if let Some(edited @ 1..=10) = review {
        return (edited, "review");
    }
    if let Some(sets) = sets {
        return (session_rating(sets), "auto_sets");
    }
    let trimp = zones_sec
        .iter()
        .enumerate()
        .filter(|(_, seconds)| seconds.is_finite() && **seconds > 0.0)
        .map(|(index, seconds)| seconds / 60.0 * (index + 1) as f64)
        .sum::<f64>();
    if trimp > 0.0 {
        return (score(trimp, &TRIMP), "auto_hr");
    }

    let minutes = active_ms.max(0) as f64 / 60_000.0;
    if let Some(avg) = w
        .avg_hr_bpm
        .as_ref()
        .map(|v| v.value)
        .filter(|avg| (30.0..=260.0).contains(avg) && minutes > 0.0)
    {
        let average = f64::from(zone(avg, max_hr));
        let effective = w
            .max_hr_bpm
            .as_ref()
            .map(|v| v.value)
            .filter(|peak| (avg..=260.0).contains(peak))
            .map_or(average, |peak| {
                average * 0.8 + f64::from(zone(peak, max_hr)) * 0.2
            });
        return (score(minutes * effective, &TRIMP), "auto_hr");
    }
    (score(minutes * met(w.subtype), &MET_MINUTES), "auto_no_hr")
}

pub(super) fn target(recovery: Option<f64>, baseline: Option<f64>) -> f64 {
    match recovery.map(|value| value.round() as i32) {
        Some(80..=100) => 85.0,
        Some(65..=79) => 70.0,
        Some(40..=64) => 50.0,
        Some(_) => 30.0,
        None => baseline
            .filter(|v| v.is_finite() && *v > 0.0)
            .unwrap_or(60.0),
    }
}

#[derive(Default)]
pub(super) struct Day {
    pub strength: f64,
    pub cardio: f64,
    minutes: i64,
    lifting: bool,
    aerobic: bool,
    non_walk: bool,
}

impl Day {
    pub(super) fn add(&mut self, kind: &str, walk: bool, active_ms: i64, strain: f64) {
        self.minutes += (active_ms as f64 / 60_000.0).round() as i64;
        // WeekActivity groups *all* non-strength imports under cardio.
        if kind == "strength" {
            self.strength += strain;
            self.lifting = true;
        } else {
            self.cardio += strain;
            self.aerobic = true;
            self.non_walk |= !walk;
        }
    }

    pub(super) fn classify(
        &self,
        steps: Option<i64>,
        active_minutes: Option<i64>,
        has_sleep_or_recovery: bool,
        planned: bool,
    ) -> &'static str {
        if self.lifting && self.aerobic {
            return "mixed";
        }
        if self.aerobic && !self.non_walk {
            return "light";
        }
        if !self.lifting
            && !self.aerobic
            && steps.is_none()
            && active_minutes.is_none()
            && !has_sleep_or_recovery
        {
            return if planned { "planned" } else { "missing" };
        }
        let cardio = self.cardio + steps.unwrap_or(0).max(0) as f64 / 1000.0;
        let dominant = (self.strength + cardio) * 0.60;
        if dominant > 0.0 && self.strength >= dominant {
            "strength"
        } else if dominant > 0.0 && cardio >= dominant && (self.aerobic || cardio >= 3.0) {
            "cardio"
        } else if self.strength > 0.0 && cardio > 0.0 && self.strength.max(cardio) < dominant {
            "mixed"
        } else if self.lifting {
            "strength"
        } else if self.aerobic {
            "cardio"
        } else if self.minutes.max(active_minutes.unwrap_or(0)) >= 20 {
            "light"
        } else {
            "rest"
        }
    }
}

pub(super) fn suggest(
    history: &[&str],
    recovery: Option<f64>,
    next_split: &'static str,
) -> Option<&'static str> {
    if recovery.is_some_and(|r| r.round() < 40.0) {
        return Some("rest");
    }
    let days = &history[history.len().saturating_sub(14)..];
    let recorded = |day: &str| !matches!(day, "missing" | "planned" | "ahead");
    if days.iter().filter(|day| recorded(day)).count() < 3 {
        return None;
    }
    // Only adjacent recorded days qualify. The last equal-frequency transition
    // wins, so a missing segment can never create a rest day or a transition.
    let last = *days.last()?;
    let transitions = days
        .windows(2)
        .filter(|pair| pair[0] == last && recorded(last) && recorded(pair[1]))
        .map(|pair| pair[1]);
    let prediction = transitions
        .clone()
        .max_by_key(|next| transitions.clone().filter(|day| day == next).count());
    Some(match prediction {
        Some("rest") => "rest",
        Some("cardio" | "light") => "cardio",
        _ => next_split,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use hearth_dedupe::{
        resolve_group_view, CanonicalWorkoutId, DeviceKind, DevicePriorityPolicy, Ecosystem,
        RecordKey, SourceAttribution, SourceWorkoutRecord, WorkoutMetrics, WorkoutSubtype::*,
    };

    fn synthetic_run() -> CanonicalWorkout {
        let source = SourceWorkoutRecord {
            key: RecordKey::new(Ecosystem::AppleHealth, "test-run"),
            revision: 1,
            title: None,
            subtype: RunningOutdoor,
            start_ms: 0,
            end_ms: 3_000_000,
            tz_offset_minutes: Some(0),
            attribution: SourceAttribution::new(
                Ecosystem::AppleHealth,
                None,
                None,
                DeviceKind::WatchOrWearable,
            ),
            metrics: WorkoutMetrics {
                avg_hr_bpm: Some(153.0),
                max_hr_bpm: Some(181.0),
                ..Default::default()
            },
            hearth_fit: None,
            healthkit_uuid: None,
            contains_new_user_edit: false,
        };
        resolve_group_view(
            CanonicalWorkoutId("test".into()),
            &[&source],
            None,
            false,
            false,
            &DevicePriorityPolicy::new(),
            vec![],
        )
    }

    #[test]
    fn phone_run_review_zones_summary_and_met_precedence() {
        // WorkoutAutoRatingTests' 50 min run: 180 TRIMP from the series,
        // 210 from the summary, 490 MET-minutes without HR.
        let mut run = synthetic_run();
        let zones = [0., 300., 900., 1500., 300.];
        let empty = [0.; 5];
        let ms = run.duration_ms;
        assert_eq!(rate(&run, ms, Some(3), zones, 190, None), (3, "review"));
        assert_eq!(rate(&run, ms, None, zones, 190, None), (7, "auto_hr"));
        assert_eq!(rate(&run, ms, None, empty, 190, None), (8, "auto_hr"));
        run.avg_hr_bpm = None;
        assert_eq!(rate(&run, ms, None, empty, 190, None), (7, "auto_no_hr"));
        run.subtype = Walking;
        assert_eq!(
            rate(&run, 1_800_000, None, empty, 190, None),
            (2, "auto_no_hr")
        );
        assert_eq!(kind(CoreTraining), "strength");
        assert_eq!(kind(Yoga), "other");
        assert_eq!(kind(Hiking), "cardio");
    }

    #[test]
    fn rounded_zone_boundaries_and_inclusive_effort_thresholds() {
        assert_eq!(max_hr(Some(201), Some(43)), 201);
        assert_eq!(max_hr(Some(99), Some(43)), 177);
        assert_eq!(max_hr(None, Some(111)), 190);
        assert_eq!(zone(114.49, 191), 1);
        assert_eq!(zone(114.5, 191), 2);
        assert_eq!(zone(171.5, 191), 5);
        for table in [&TRIMP, &MET_MINUTES] {
            for (idx, threshold) in table.iter().enumerate() {
                assert_eq!(score(threshold - 0.01, table), idx as u8 + 1);
                assert_eq!(score(*threshold, table), idx as u8 + 2);
            }
        }
    }

    #[test]
    fn native_session_uses_working_rir_or_reps_with_load() {
        let mut session = synthetic_run();
        session.subtype = TraditionalStrength;
        let working = Set {
            reps: 8,
            load: 60.0,
            warmup: false,
            rir: Some(2),
        };
        let mut sets = vec![working.clone(); 4];
        sets.push(Set {
            warmup: true,
            rir: Some(9),
            ..working.clone()
        });
        assert_eq!(
            rate(&session, 1_800_000, None, [0.; 5], 190, Some(&sets)),
            (8, "auto_sets")
        );
        assert_eq!(
            rate(&session, 1_800_000, Some(6), [0.; 5], 190, Some(&sets)),
            (6, "review")
        );
        assert_eq!(session_rating(&sets[..3]), 7);
        assert_eq!(session_rating(&vec![working; 16]), 9);
        for set in &mut sets {
            set.rir = None;
        }
        assert_eq!(session_rating(&sets), 5);
        assert_eq!(session_rating(&sets[4..]), 4);
        assert_eq!(session_rating(&[]), 1);
    }

    #[test]
    fn phone_week_fixture_and_dominant_share_boundaries() {
        let mut lift = Day::default();
        lift.add("strength", false, 3_000_000, 6.0);
        assert_eq!(lift.classify(Some(4000), None, false, false), "strength");
        assert_eq!(lift.classify(Some(6000), None, false, false), "mixed");
        assert_eq!(lift.classify(Some(9000), None, false, false), "cardio");
        lift.add("cardio", true, 300_000, 0.5);
        assert_eq!(lift.classify(None, None, false, false), "mixed");
        let mut walk = Day::default();
        walk.add("cardio", true, 1_680_000, 11.2);
        assert_eq!(walk.classify(Some(10000), None, false, false), "light");
        walk.add("cardio", false, 3_000_000, 70.);
        assert_eq!(walk.classify(None, None, false, false), "cardio");
        let day = Day::default();
        assert_eq!(day.classify(None, None, false, false), "missing");
        assert_eq!(day.classify(None, None, false, true), "planned");
        assert_eq!(day.classify(None, None, true, false), "rest");
        assert_eq!(day.classify(Some(0), None, false, false), "rest");
        assert_eq!(day.classify(Some(2999), Some(19), false, false), "rest");
        assert_eq!(day.classify(Some(2999), Some(20), false, false), "light");
        assert_eq!(day.classify(Some(3000), None, false, false), "cardio");
    }

    #[test]
    fn tomorrow_recovery_floor_adjacent_matches_and_recent_tie_break() {
        let history = [
            "strength", "cardio", "rest", "strength", "cardio", "rest", "strength",
        ];
        assert_eq!(suggest(&history, Some(40.), "legs"), Some("cardio"));
        assert_eq!(suggest(&history, Some(39.), "legs"), Some("rest"));
        assert_eq!(suggest(&history[..6], Some(82.), "legs"), Some("legs"));
        let tied = ["strength", "rest", "strength", "light", "strength"];
        assert_eq!(suggest(&tied, None, "legs"), Some("cardio"));
        let gap = ["strength", "missing", "rest", "strength"];
        assert_eq!(suggest(&gap, None, "legs"), Some("legs"));
        let mut days = history.to_vec();
        days.extend(["missing"; 14]);
        assert_eq!(suggest(&days, None, "legs"), None);
        assert_eq!(target(None, None), 60.);
        assert_eq!(target(None, Some(55.)), 55.);
        for (recovery, expected) in [(39., 30.), (40., 50.), (65., 70.), (80., 85.)] {
            assert_eq!(target(Some(recovery), None), expected);
        }
    }
}

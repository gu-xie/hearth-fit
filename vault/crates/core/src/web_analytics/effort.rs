pub(super) use crate::workout_effort::{rate, zone, Set};
use hearth_dedupe::WorkoutSubtype;

pub(super) fn kind(subtype: WorkoutSubtype) -> &'static str {
    use WorkoutSubtype::*;
    match subtype {
        TraditionalStrength | FunctionalStrength | CoreTraining => "strength",
        Yoga | Pilates | Flexibility | Other => "other",
        _ => "cardio",
    }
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

/// Only a measured pace above 2 m/s makes a hike cardio. An explicit walk
/// stays a walk regardless of speed, and a slow run is still a run.
fn walking(activity: WorkoutSubtype, duration_ms: i64, distance_m: Option<f64>) -> bool {
    const WALKING_MAX_MPS: f64 = 2.0;
    match activity {
        WorkoutSubtype::Walking => true,
        WorkoutSubtype::Hiking => !distance_m.is_some_and(|m| {
            duration_ms > 0 && m.is_finite() && m * 1000.0 > WALKING_MAX_MPS * duration_ms as f64
        }),
        _ => false,
    }
}

#[derive(Default)]
pub(super) struct Day {
    pub strength: f64,
    pub cardio: f64,
    lifting: bool,
    aerobic: bool,
    walked: bool,
    other: bool,
}

impl Day {
    pub(super) fn add(
        &mut self,
        kind: &str,
        activity: WorkoutSubtype,
        duration_ms: i64,
        distance_m: Option<f64>,
        strain: f64,
    ) {
        // The load buckets still include every workout, independent of day type.
        if kind == "strength" {
            self.strength += strain;
            self.lifting = true;
        } else {
            self.cardio += strain;
            if walking(activity, duration_ms, distance_m) {
                self.walked = true;
            } else if kind == "cardio" {
                self.aerobic = true;
            } else {
                self.other = true;
            }
        }
    }

    pub(super) fn classify(&self, has_readings: bool, planned: bool) -> &'static str {
        match (self.lifting, self.aerobic) {
            (true, true) => "mixed",
            (true, false) => "strength",
            (false, true) => "cardio",
            _ if self.other => "light",
            _ if self.walked || has_readings => "rest",
            _ if planned => "planned",
            _ => "missing",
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
    use hearth_dedupe::WorkoutSubtype::*;

    #[test]
    fn workout_identity_is_independent_of_load() {
        assert_eq!(kind(CoreTraining), "strength");
        assert_eq!(kind(Yoga), "other");
        assert_eq!(kind(Hiking), "cardio");

        let mut day = Day::default();
        assert_eq!(day.classify(false, false), "missing");
        assert_eq!(day.classify(false, true), "planned");
        assert_eq!(day.classify(true, true), "rest");
        day.add(kind(Walking), Walking, 1000, Some(10.), 11.2);
        day.add(kind(Hiking), Hiking, 0, Some(5000.), 0.);
        assert_eq!(day.classify(false, false), "rest");
        day.add(kind(TraditionalStrength), TraditionalStrength, 0, None, 0.);
        assert_eq!(day.classify(false, false), "strength");
        assert_eq!(day.cardio, 11.2);
        day.add(kind(Rowing), Rowing, 1000, None, 0.);
        assert_eq!(day.classify(false, false), "mixed");

        for activity in [Yoga, Pilates, Flexibility, Other] {
            let mut day = Day::default();
            day.add(kind(activity), activity, 1800000, None, 25.);
            assert_eq!(day.classify(true, false), "light");
        }
        for activity in [
            CyclingOutdoor,
            Rowing,
            Elliptical,
            SwimmingIndoor,
            Hiit,
            StairClimbing,
        ] {
            let mut day = Day::default();
            day.add(kind(activity), activity, 1800000, None, 25.);
            assert_eq!(day.classify(true, false), "cardio");
        }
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

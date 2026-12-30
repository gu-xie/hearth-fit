use pulsebridge_core::types::{CanonicalSubtype, Ecosystem};

/// Directional normalization: platform enum + indoor flag -> canonical subtype.
pub fn normalize_activity(
    ecosystem: Ecosystem,
    raw_type: &str,
    is_indoor: bool,
) -> CanonicalSubtype {
    let lower = raw_type.trim().to_ascii_lowercase();
    match ecosystem {
        Ecosystem::Ios => match lower.as_str() {
            "running" if is_indoor => CanonicalSubtype::RunningTreadmill,
            "running" => CanonicalSubtype::Running,
            "walking" => CanonicalSubtype::Walking,
            "hiking" => CanonicalSubtype::Hiking,
            "cycling" if is_indoor => CanonicalSubtype::CyclingStationary,
            "cycling" => CanonicalSubtype::Cycling,
            "swimming" if is_indoor => CanonicalSubtype::SwimmingPool,
            "swimming" => CanonicalSubtype::SwimmingOpenWater,
            "traditionalstrengthtraining" | "traditional_strength_training" => {
                CanonicalSubtype::TraditionalStrengthTraining
            }
            "functionalstrengthtraining" | "functional_strength_training" => {
                CanonicalSubtype::FunctionalStrengthTraining
            }
            "coretraining" | "core_training" => CanonicalSubtype::CoreTraining,
            "highintensityintervaltraining" | "hiit" | "crosstraining" => CanonicalSubtype::Hiit,
            "rowing" => CanonicalSubtype::Rowing,
            "yoga" => CanonicalSubtype::Yoga,
            "pilates" => CanonicalSubtype::Pilates,
            "flexibility" => CanonicalSubtype::Flexibility,
            "elliptical" => CanonicalSubtype::Elliptical,
            "stairclimbing" | "stair_climbing" => CanonicalSubtype::StairClimbing,
            _ => CanonicalSubtype::Other,
        },
        Ecosystem::Android => match lower.as_str() {
            "exercise_type_running_treadmill" | "running_treadmill" => {
                CanonicalSubtype::RunningTreadmill
            }
            "exercise_type_running" | "running" if is_indoor => CanonicalSubtype::RunningTreadmill,
            "exercise_type_running" | "running" => CanonicalSubtype::Running,
            "exercise_type_walking" | "walking" => CanonicalSubtype::Walking,
            "exercise_type_hiking" | "hiking" => CanonicalSubtype::Hiking,
            "exercise_type_biking_stationary" | "cycling_stationary" => {
                CanonicalSubtype::CyclingStationary
            }
            "exercise_type_biking" | "cycling" if is_indoor => CanonicalSubtype::CyclingStationary,
            "exercise_type_biking" | "cycling" => CanonicalSubtype::Cycling,
            "exercise_type_swimming_pool" | "swimming_pool" => CanonicalSubtype::SwimmingPool,
            "exercise_type_swimming_open_water" | "swimming_open_water" => {
                CanonicalSubtype::SwimmingOpenWater
            }
            "exercise_type_weightlifting" | "exercise_type_strength_training" | "weightlifting" => {
                CanonicalSubtype::TraditionalStrengthTraining
            }
            "exercise_type_calisthenics" | "functional_strength_training" => {
                CanonicalSubtype::FunctionalStrengthTraining
            }
            "exercise_type_core_training" | "core_training" => CanonicalSubtype::CoreTraining,
            "exercise_type_high_intensity_interval_training" | "exercise_type_boot_camp" | "hiit" => {
                CanonicalSubtype::Hiit
            }
            "exercise_type_rowing" | "exercise_type_rowing_machine" | "rowing" => {
                CanonicalSubtype::Rowing
            }
            "exercise_type_yoga" | "yoga" => CanonicalSubtype::Yoga,
            "exercise_type_pilates" | "pilates" => CanonicalSubtype::Pilates,
            "exercise_type_stretching" | "flexibility" => CanonicalSubtype::Flexibility,
            "exercise_type_elliptical" | "elliptical" => CanonicalSubtype::Elliptical,
            "exercise_type_stair_climbing" | "exercise_type_stair_climbing_machine" => {
                CanonicalSubtype::StairClimbing
            }
            _ => CanonicalSubtype::Other,
        },
    }
}

/// Directional export selection for HealthKit (preserving Hearth Fit's 3 strength subtypes).
pub fn export_for_healthkit(subtype: CanonicalSubtype) -> (&'static str, bool) {
    match subtype {
        CanonicalSubtype::Running => ("running", false),
        CanonicalSubtype::RunningTreadmill => ("running", true),
        CanonicalSubtype::Walking => ("walking", false),
        CanonicalSubtype::Hiking => ("hiking", false),
        CanonicalSubtype::Cycling => ("cycling", false),
        CanonicalSubtype::CyclingStationary => ("cycling", true),
        CanonicalSubtype::SwimmingPool => ("swimming", true),
        CanonicalSubtype::SwimmingOpenWater => ("swimming", false),
        CanonicalSubtype::TraditionalStrengthTraining => ("traditionalStrengthTraining", true),
        CanonicalSubtype::FunctionalStrengthTraining => ("functionalStrengthTraining", true),
        CanonicalSubtype::CoreTraining => ("coreTraining", true),
        CanonicalSubtype::Hiit => ("highIntensityIntervalTraining", true),
        CanonicalSubtype::Rowing => ("rowing", true),
        CanonicalSubtype::Yoga => ("yoga", true),
        CanonicalSubtype::Pilates => ("pilates", true),
        CanonicalSubtype::Flexibility => ("flexibility", true),
        CanonicalSubtype::Elliptical => ("elliptical", true),
        CanonicalSubtype::StairClimbing => ("stairClimbing", true),
        CanonicalSubtype::Other => ("other", false),
    }
}

/// Directional export selection for Android Health Connect.
pub fn export_for_health_connect(subtype: CanonicalSubtype) -> &'static str {
    match subtype {
        CanonicalSubtype::Running => "EXERCISE_TYPE_RUNNING",
        CanonicalSubtype::RunningTreadmill => "EXERCISE_TYPE_RUNNING_TREADMILL",
        CanonicalSubtype::Walking => "EXERCISE_TYPE_WALKING",
        CanonicalSubtype::Hiking => "EXERCISE_TYPE_HIKING",
        CanonicalSubtype::Cycling => "EXERCISE_TYPE_BIKING",
        CanonicalSubtype::CyclingStationary => "EXERCISE_TYPE_BIKING_STATIONARY",
        CanonicalSubtype::SwimmingPool => "EXERCISE_TYPE_SWIMMING_POOL",
        CanonicalSubtype::SwimmingOpenWater => "EXERCISE_TYPE_SWIMMING_OPEN_WATER",
        CanonicalSubtype::TraditionalStrengthTraining => "EXERCISE_TYPE_WEIGHTLIFTING",
        CanonicalSubtype::FunctionalStrengthTraining => "EXERCISE_TYPE_CALISTHENICS",
        CanonicalSubtype::CoreTraining => "EXERCISE_TYPE_STRENGTH_TRAINING",
        CanonicalSubtype::Hiit => "EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING",
        CanonicalSubtype::Rowing => "EXERCISE_TYPE_ROWING_MACHINE",
        CanonicalSubtype::Yoga => "EXERCISE_TYPE_YOGA",
        CanonicalSubtype::Pilates => "EXERCISE_TYPE_PILATES",
        CanonicalSubtype::Flexibility => "EXERCISE_TYPE_STRETCHING",
        CanonicalSubtype::Elliptical => "EXERCISE_TYPE_ELLIPTICAL",
        CanonicalSubtype::StairClimbing => "EXERCISE_TYPE_STAIR_CLIMBING",
        CanonicalSubtype::Other => "EXERCISE_TYPE_OTHER_WORKOUT",
    }
}

/// Strict pairing compatibility matrix. Fallback `Other` never auto-pairs.
pub fn are_subtypes_auto_pair_compatible(a: CanonicalSubtype, b: CanonicalSubtype) -> bool {
    use CanonicalSubtype::*;
    if a == Other || b == Other {
        return false;
    }
    if a == b {
        return true;
    }
    matches!(
        (a, b),
        (Running, RunningTreadmill)
            | (RunningTreadmill, Running)
            | (Cycling, CyclingStationary)
            | (CyclingStationary, Cycling)
            | (SwimmingPool, SwimmingOpenWater)
            | (SwimmingOpenWater, SwimmingPool)
            | (TraditionalStrengthTraining, FunctionalStrengthTraining)
            | (FunctionalStrengthTraining, TraditionalStrengthTraining)
            | (Walking, Hiking)
            | (Hiking, Walking)
    )
}

/// Looser candidate discovery compatibility for flagging ambiguous overlaps in Triage Inbox
/// (e.g., walking cooldown overlapping tail of a running workout).
pub fn are_subtypes_review_candidate(a: CanonicalSubtype, b: CanonicalSubtype) -> bool {
    use CanonicalSubtype::*;
    if are_subtypes_auto_pair_compatible(a, b) {
        return true;
    }
    matches!(
        (a, b),
        (Running, Walking)
            | (Walking, Running)
            | (Running, Hiking)
            | (Hiking, Running)
            | (TraditionalStrengthTraining, CoreTraining)
            | (CoreTraining, TraditionalStrengthTraining)
            | (FunctionalStrengthTraining, CoreTraining)
            | (CoreTraining, FunctionalStrengthTraining)
            | (Yoga, Pilates)
            | (Pilates, Yoga)
            | (Yoga, Flexibility)
            | (Flexibility, Yoga)
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_hearth_fit_strength_subtypes() {
        let s1 = normalize_activity(Ecosystem::Android, "EXERCISE_TYPE_WEIGHTLIFTING", true);
        assert_eq!(s1, CanonicalSubtype::TraditionalStrengthTraining);
        assert_eq!(export_for_healthkit(s1), ("traditionalStrengthTraining", true));

        let s2 = normalize_activity(Ecosystem::Ios, "coreTraining", true);
        assert_eq!(s2, CanonicalSubtype::CoreTraining);
        assert_eq!(export_for_healthkit(s2), ("coreTraining", true));
    }

    #[test]
    fn never_auto_pairs_other_or_run_walk() {
        assert!(!are_subtypes_auto_pair_compatible(
            CanonicalSubtype::Other,
            CanonicalSubtype::Other
        ));
        assert!(!are_subtypes_auto_pair_compatible(
            CanonicalSubtype::Running,
            CanonicalSubtype::Walking
        ));
        assert!(are_subtypes_review_candidate(
            CanonicalSubtype::Running,
            CanonicalSubtype::Walking
        ));
    }
}

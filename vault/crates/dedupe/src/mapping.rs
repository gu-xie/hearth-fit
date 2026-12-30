use crate::types::{SourceWorkoutRecord, SubtypeCompatibility, WorkoutSubtype};

fn canonical_token(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.trim().chars() {
        if ch.is_ascii_alphanumeric() {
            out.push(ch.to_ascii_lowercase());
        }
    }
    out
}

/// Normalizes an Apple Health / HealthKit workout activity identifier into a `WorkoutSubtype`.
pub fn normalize_apple_health_subtype(raw: &str) -> WorkoutSubtype {
    let token = canonical_token(raw);
    let stripped = token
        .strip_prefix("hkworkoutactivitytype")
        .or_else(|| token.strip_prefix("workoutactivitytype"))
        .unwrap_or(&token);

    match stripped {
        "runningindoor" | "indoorrunning" | "runningtreadmill" | "treadmillrunning"
        | "treadmill" | "indoorrun" | "runindoor" | "treadmillrun" => WorkoutSubtype::RunningIndoor,
        "running" | "runningoutdoor" | "outdoorrunning" | "outdoorrun" | "runoutdoor"
        | "trailrunning" | "run" => WorkoutSubtype::RunningOutdoor,
        "cyclingindoor" | "indoorcycling" | "stationarycycling" | "cyclingstationary"
        | "bikingstationary" | "stationarybiking" | "indoorbiking" | "bikingindoor"
        | "spinning" | "spin" | "indoorbike" | "stationarybike" => WorkoutSubtype::CyclingIndoor,
        "cycling" | "cyclingoutdoor" | "outdoorcycling" | "biking" | "bikingoutdoor"
        | "outdoorbiking" | "roadcycling" | "mountainbiking" | "bike" => {
            WorkoutSubtype::CyclingOutdoor
        }
        "swimmingindoor" | "indoorswimming" | "swimmingpool" | "poolswimming" | "poolswim"
        | "indoorswim" | "swimpool" | "swimindoor" => WorkoutSubtype::SwimmingIndoor,
        "swimming" | "swimmingoutdoor" | "outdoorswimming" | "swimmingopenwater"
        | "openwaterswimming" | "openwaterswim" | "outdoorswim" | "swim" => {
            WorkoutSubtype::SwimmingOutdoor
        }
        "walking" | "walkingoutdoor" | "outdoorwalking" | "walkingindoor" | "indoorwalking"
        | "walk" => WorkoutSubtype::Walking,
        "hiking" | "hike" => WorkoutSubtype::Hiking,
        "traditionalstrengthtraining"
        | "traditionalstrength"
        | "strengthtraining"
        | "weightlifting"
        | "weighttraining" => WorkoutSubtype::TraditionalStrength,
        "functionalstrengthtraining" | "functionalstrength" | "calisthenics" => {
            WorkoutSubtype::FunctionalStrength
        }
        "coretraining" | "core" => WorkoutSubtype::CoreTraining,
        "yoga" => WorkoutSubtype::Yoga,
        "pilates" => WorkoutSubtype::Pilates,
        "flexibility" | "stretching" => WorkoutSubtype::Flexibility,
        "rowing" | "rowingmachine" | "indoorrowing" | "outdoorrowing" => WorkoutSubtype::Rowing,
        "elliptical" => WorkoutSubtype::Elliptical,
        "stairclimbing" | "stairclimbingmachine" | "stairs" | "stairstepper" | "steptraining" => {
            WorkoutSubtype::StairClimbing
        }
        "highintensityintervaltraining" | "hiit" | "bootcamp" | "intervaltraining" => {
            WorkoutSubtype::Hiit
        }
        "mixedcardio" | "mixedmetaboliccardiotraining" => WorkoutSubtype::MixedCardio,
        "crosstraining" => WorkoutSubtype::CrossTraining,
        "dance" | "dancing" | "cardiodance" | "socialdance" | "danceinspiredtraining" => {
            WorkoutSubtype::Dance
        }
        _ => WorkoutSubtype::Other,
    }
}

/// Normalizes an Android Health Connect exercise type identifier into a `WorkoutSubtype`.
pub fn normalize_health_connect_subtype(raw: &str) -> WorkoutSubtype {
    let token = canonical_token(raw);
    let stripped = token.strip_prefix("exercisetype").unwrap_or(&token);

    match stripped {
        "runningtreadmill" | "treadmillrunning" | "runningindoor" | "indoorrunning"
        | "treadmill" => WorkoutSubtype::RunningIndoor,
        "running" | "runningoutdoor" | "outdoorrunning" | "trailrunning" | "run" => {
            WorkoutSubtype::RunningOutdoor
        }
        "bikingstationary" | "stationarybiking" | "cyclingstationary" | "stationarycycling"
        | "cyclingindoor" | "indoorcycling" | "bikingindoor" | "indoorbiking" | "spinning" => {
            WorkoutSubtype::CyclingIndoor
        }
        "biking" | "bikingoutdoor" | "outdoorbiking" | "cycling" | "cyclingoutdoor"
        | "outdoorcycling" | "bike" => WorkoutSubtype::CyclingOutdoor,
        "swimmingpool" | "poolswimming" | "swimmingindoor" | "indoorswimming" => {
            WorkoutSubtype::SwimmingIndoor
        }
        "swimmingopenwater" | "openwaterswimming" | "swimmingoutdoor" | "outdoorswimming"
        | "swimming" => WorkoutSubtype::SwimmingOutdoor,
        "walking" | "walk" => WorkoutSubtype::Walking,
        "hiking" | "hike" => WorkoutSubtype::Hiking,
        "weightlifting"
        | "strengthtraining"
        | "traditionalstrengthtraining"
        | "traditionalstrength"
        | "weighttraining" => WorkoutSubtype::TraditionalStrength,
        "calisthenics" | "functionalstrengthtraining" | "functionalstrength" => {
            WorkoutSubtype::FunctionalStrength
        }
        "coretraining" | "core" => WorkoutSubtype::CoreTraining,
        "yoga" => WorkoutSubtype::Yoga,
        "pilates" => WorkoutSubtype::Pilates,
        "stretching" | "flexibility" => WorkoutSubtype::Flexibility,
        "rowingmachine" | "rowing" | "indoorrowing" | "outdoorrowing" => WorkoutSubtype::Rowing,
        "elliptical" => WorkoutSubtype::Elliptical,
        "stairclimbing" | "stairclimbingmachine" | "stairs" | "stairstepper" => {
            WorkoutSubtype::StairClimbing
        }
        "highintensityintervaltraining" | "bootcamp" | "hiit" | "intervaltraining" => {
            WorkoutSubtype::Hiit
        }
        "mixedcardio" => WorkoutSubtype::MixedCardio,
        "crosstraining" => WorkoutSubtype::CrossTraining,
        "dancing" | "dance" | "cardiodance" | "socialdance" => WorkoutSubtype::Dance,
        _ => WorkoutSubtype::Other,
    }
}

/// Returns the effective subtype of a source record for matching purposes
/// (e.g., a local Hearth Fit session marked `is_core_only` maps to `CoreTraining`).
pub fn effective_subtype(record: &SourceWorkoutRecord) -> WorkoutSubtype {
    if record.hearth_fit.as_ref().is_some_and(|hf| hf.is_core_only) {
        WorkoutSubtype::CoreTraining
    } else {
        record.subtype
    }
}

/// Evaluates subtype compatibility (`AutoCompatible`, `ReviewOnly`, or `Incompatible`).
pub fn subtype_compatibility(a: WorkoutSubtype, b: WorkoutSubtype) -> SubtypeCompatibility {
    use WorkoutSubtype::*;

    if a == Other || b == Other {
        return SubtypeCompatibility::Incompatible;
    }

    if a == b {
        return SubtypeCompatibility::AutoCompatible;
    }

    if matches!(
        (a, b),
        (RunningOutdoor, RunningIndoor)
            | (RunningIndoor, RunningOutdoor)
            | (CyclingOutdoor, CyclingIndoor)
            | (CyclingIndoor, CyclingOutdoor)
            | (SwimmingOutdoor, SwimmingIndoor)
            | (SwimmingIndoor, SwimmingOutdoor)
            | (TraditionalStrength, FunctionalStrength)
            | (FunctionalStrength, TraditionalStrength)
            | (Walking, Hiking)
            | (Hiking, Walking)
    ) {
        return SubtypeCompatibility::AutoCompatible;
    }

    if matches!(
        (a, b),
        (RunningOutdoor | RunningIndoor, Walking | Hiking)
            | (Walking | Hiking, RunningOutdoor | RunningIndoor)
            | (TraditionalStrength | FunctionalStrength, CoreTraining)
            | (CoreTraining, TraditionalStrength | FunctionalStrength)
            | (Yoga, Pilates)
            | (Pilates, Yoga)
            | (Yoga, Flexibility)
            | (Flexibility, Yoga)
    ) {
        return SubtypeCompatibility::ReviewOnly;
    }

    SubtypeCompatibility::Incompatible
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::{
        DeviceKind, Ecosystem, HearthFitSessionMeta, RecordKey, SourceAttribution, WorkoutMetrics,
    };

    const ALL_SUBTYPES: [WorkoutSubtype; 22] = [
        WorkoutSubtype::RunningOutdoor,
        WorkoutSubtype::RunningIndoor,
        WorkoutSubtype::CyclingOutdoor,
        WorkoutSubtype::CyclingIndoor,
        WorkoutSubtype::SwimmingOutdoor,
        WorkoutSubtype::SwimmingIndoor,
        WorkoutSubtype::Walking,
        WorkoutSubtype::Hiking,
        WorkoutSubtype::TraditionalStrength,
        WorkoutSubtype::FunctionalStrength,
        WorkoutSubtype::CoreTraining,
        WorkoutSubtype::Yoga,
        WorkoutSubtype::Pilates,
        WorkoutSubtype::Flexibility,
        WorkoutSubtype::Rowing,
        WorkoutSubtype::Elliptical,
        WorkoutSubtype::StairClimbing,
        WorkoutSubtype::Hiit,
        WorkoutSubtype::MixedCardio,
        WorkoutSubtype::CrossTraining,
        WorkoutSubtype::Dance,
        WorkoutSubtype::Other,
    ];

    fn make_record(subtype: WorkoutSubtype, is_core_only: Option<bool>) -> SourceWorkoutRecord {
        SourceWorkoutRecord {
            key: RecordKey::new(Ecosystem::HearthFit, "rec-1"),
            revision: 1,
            title: None,
            subtype,
            start_ms: 1_000_000,
            end_ms: 2_800_000,
            tz_offset_minutes: None,
            attribution: SourceAttribution::new(
                Ecosystem::HearthFit,
                Some("Hearth Fit".into()),
                None,
                DeviceKind::Phone,
            ),
            metrics: WorkoutMetrics::default(),
            hearth_fit: is_core_only.map(|core| HearthFitSessionMeta {
                session_id: "sess-1".into(),
                completed_sets: Vec::new(),
                is_core_only: core,
            }),
            healthkit_uuid: None,
            contains_new_user_edit: false,
        }
    }

    #[test]
    fn apple_health_normalizes_all_subtypes_and_formats() {
        let cases = [
            ("running", WorkoutSubtype::RunningOutdoor),
            (
                "HKWorkoutActivityTypeRunning",
                WorkoutSubtype::RunningOutdoor,
            ),
            ("running_outdoor", WorkoutSubtype::RunningOutdoor),
            ("running_indoor", WorkoutSubtype::RunningIndoor),
            ("treadmill", WorkoutSubtype::RunningIndoor),
            ("Indoor Running", WorkoutSubtype::RunningIndoor),
            ("cycling", WorkoutSubtype::CyclingOutdoor),
            (
                "HKWorkoutActivityTypeCycling",
                WorkoutSubtype::CyclingOutdoor,
            ),
            ("cycling_indoor", WorkoutSubtype::CyclingIndoor),
            ("stationary_cycling", WorkoutSubtype::CyclingIndoor),
            ("indoor-cycling", WorkoutSubtype::CyclingIndoor),
            ("swimming", WorkoutSubtype::SwimmingOutdoor),
            ("swimming_open_water", WorkoutSubtype::SwimmingOutdoor),
            ("swimming_pool", WorkoutSubtype::SwimmingIndoor),
            ("swimming_indoor", WorkoutSubtype::SwimmingIndoor),
            ("HKWorkoutActivityTypeWalking", WorkoutSubtype::Walking),
            ("hiking", WorkoutSubtype::Hiking),
            (
                "HKWorkoutActivityTypeTraditionalStrengthTraining",
                WorkoutSubtype::TraditionalStrength,
            ),
            (
                "traditional_strength_training",
                WorkoutSubtype::TraditionalStrength,
            ),
            (
                "HKWorkoutActivityTypeFunctionalStrengthTraining",
                WorkoutSubtype::FunctionalStrength,
            ),
            (
                "functional-strength-training",
                WorkoutSubtype::FunctionalStrength,
            ),
            (
                "HKWorkoutActivityTypeCoreTraining",
                WorkoutSubtype::CoreTraining,
            ),
            ("core training", WorkoutSubtype::CoreTraining),
            ("HKWorkoutActivityTypeYoga", WorkoutSubtype::Yoga),
            ("pilates", WorkoutSubtype::Pilates),
            ("flexibility", WorkoutSubtype::Flexibility),
            ("rowing", WorkoutSubtype::Rowing),
            ("elliptical", WorkoutSubtype::Elliptical),
            (
                "HKWorkoutActivityTypeStairClimbing",
                WorkoutSubtype::StairClimbing,
            ),
            (
                "HKWorkoutActivityTypeHighIntensityIntervalTraining",
                WorkoutSubtype::Hiit,
            ),
            ("hiit", WorkoutSubtype::Hiit),
            (
                "HKWorkoutActivityTypeMixedCardio",
                WorkoutSubtype::MixedCardio,
            ),
            (
                "HKWorkoutActivityTypeCrossTraining",
                WorkoutSubtype::CrossTraining,
            ),
            ("HKWorkoutActivityTypeCardioDance", WorkoutSubtype::Dance),
            ("dance", WorkoutSubtype::Dance),
            ("HKWorkoutActivityTypeOther", WorkoutSubtype::Other),
            ("unknown_activity", WorkoutSubtype::Other),
            ("", WorkoutSubtype::Other),
        ];

        for (raw, expected) in cases {
            assert_eq!(
                normalize_apple_health_subtype(raw),
                expected,
                "apple health raw={raw:?}"
            );
        }
    }

    #[test]
    fn health_connect_normalizes_all_subtypes_and_formats() {
        let cases = [
            ("EXERCISE_TYPE_RUNNING", WorkoutSubtype::RunningOutdoor),
            ("running", WorkoutSubtype::RunningOutdoor),
            (
                "EXERCISE_TYPE_RUNNING_TREADMILL",
                WorkoutSubtype::RunningIndoor,
            ),
            ("running_treadmill", WorkoutSubtype::RunningIndoor),
            ("EXERCISE_TYPE_BIKING", WorkoutSubtype::CyclingOutdoor),
            ("cycling", WorkoutSubtype::CyclingOutdoor),
            (
                "EXERCISE_TYPE_BIKING_STATIONARY",
                WorkoutSubtype::CyclingIndoor,
            ),
            ("cycling_stationary", WorkoutSubtype::CyclingIndoor),
            (
                "EXERCISE_TYPE_SWIMMING_OPEN_WATER",
                WorkoutSubtype::SwimmingOutdoor,
            ),
            (
                "EXERCISE_TYPE_SWIMMING_POOL",
                WorkoutSubtype::SwimmingIndoor,
            ),
            ("EXERCISE_TYPE_WALKING", WorkoutSubtype::Walking),
            ("EXERCISE_TYPE_HIKING", WorkoutSubtype::Hiking),
            (
                "EXERCISE_TYPE_WEIGHTLIFTING",
                WorkoutSubtype::TraditionalStrength,
            ),
            (
                "EXERCISE_TYPE_STRENGTH_TRAINING",
                WorkoutSubtype::TraditionalStrength,
            ),
            (
                "EXERCISE_TYPE_CALISTHENICS",
                WorkoutSubtype::FunctionalStrength,
            ),
            (
                "FUNCTIONAL_STRENGTH_TRAINING",
                WorkoutSubtype::FunctionalStrength,
            ),
            ("EXERCISE_TYPE_CORE_TRAINING", WorkoutSubtype::CoreTraining),
            ("core-training", WorkoutSubtype::CoreTraining),
            ("EXERCISE_TYPE_YOGA", WorkoutSubtype::Yoga),
            ("EXERCISE_TYPE_PILATES", WorkoutSubtype::Pilates),
            ("EXERCISE_TYPE_STRETCHING", WorkoutSubtype::Flexibility),
            ("EXERCISE_TYPE_ROWING_MACHINE", WorkoutSubtype::Rowing),
            ("EXERCISE_TYPE_ELLIPTICAL", WorkoutSubtype::Elliptical),
            (
                "EXERCISE_TYPE_STAIR_CLIMBING",
                WorkoutSubtype::StairClimbing,
            ),
            (
                "EXERCISE_TYPE_STAIR_CLIMBING_MACHINE",
                WorkoutSubtype::StairClimbing,
            ),
            (
                "EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING",
                WorkoutSubtype::Hiit,
            ),
            ("EXERCISE_TYPE_BOOT_CAMP", WorkoutSubtype::Hiit),
            ("HIGH_INTENSITY_INTERVAL_TRAINING", WorkoutSubtype::Hiit),
            ("EXERCISE_TYPE_MIXED_CARDIO", WorkoutSubtype::MixedCardio),
            (
                "EXERCISE_TYPE_CROSS_TRAINING",
                WorkoutSubtype::CrossTraining,
            ),
            ("EXERCISE_TYPE_DANCING", WorkoutSubtype::Dance),
            ("dance", WorkoutSubtype::Dance),
            ("EXERCISE_TYPE_OTHER_WORKOUT", WorkoutSubtype::Other),
            ("golf", WorkoutSubtype::Other),
            ("   ", WorkoutSubtype::Other),
        ];

        for (raw, expected) in cases {
            assert_eq!(
                normalize_health_connect_subtype(raw),
                expected,
                "health connect raw={raw:?}"
            );
        }
    }

    #[test]
    fn preserves_three_distinct_strength_subtypes() {
        assert_eq!(
            normalize_apple_health_subtype("traditionalStrengthTraining"),
            WorkoutSubtype::TraditionalStrength
        );
        assert_eq!(
            normalize_apple_health_subtype("functionalStrengthTraining"),
            WorkoutSubtype::FunctionalStrength
        );
        assert_eq!(
            normalize_apple_health_subtype("coreTraining"),
            WorkoutSubtype::CoreTraining
        );

        assert_eq!(
            normalize_health_connect_subtype("EXERCISE_TYPE_WEIGHTLIFTING"),
            WorkoutSubtype::TraditionalStrength
        );
        assert_eq!(
            normalize_health_connect_subtype("EXERCISE_TYPE_CALISTHENICS"),
            WorkoutSubtype::FunctionalStrength
        );
        assert_eq!(
            normalize_health_connect_subtype("EXERCISE_TYPE_CORE_TRAINING"),
            WorkoutSubtype::CoreTraining
        );
    }

    #[test]
    fn effective_subtype_promotes_core_only_hearth_fit_sessions() {
        let core_only = make_record(WorkoutSubtype::TraditionalStrength, Some(true));
        assert_eq!(effective_subtype(&core_only), WorkoutSubtype::CoreTraining);

        let mixed_strength = make_record(WorkoutSubtype::TraditionalStrength, Some(false));
        assert_eq!(
            effective_subtype(&mixed_strength),
            WorkoutSubtype::TraditionalStrength
        );

        let non_hearth_fit = make_record(WorkoutSubtype::FunctionalStrength, None);
        assert_eq!(
            effective_subtype(&non_hearth_fit),
            WorkoutSubtype::FunctionalStrength
        );
    }

    #[test]
    fn subtype_compatibility_rules_and_symmetry() {
        // Exhaustive symmetry and Other exclusion check across all 22x22 pairs.
        for &a in &ALL_SUBTYPES {
            for &b in &ALL_SUBTYPES {
                assert_eq!(
                    subtype_compatibility(a, b),
                    subtype_compatibility(b, a),
                    "asymmetry for ({a:?}, {b:?})"
                );
                if a == WorkoutSubtype::Other || b == WorkoutSubtype::Other {
                    assert_eq!(
                        subtype_compatibility(a, b),
                        SubtypeCompatibility::Incompatible,
                        "Other must be incompatible with {a:?}/{b:?}"
                    );
                } else if a == b {
                    assert_eq!(
                        subtype_compatibility(a, b),
                        SubtypeCompatibility::AutoCompatible,
                        "identical non-Other must be AutoCompatible: {a:?}"
                    );
                }
            }
        }

        // Auto-compatible cross-pairs.
        let auto_pairs = [
            (
                WorkoutSubtype::RunningOutdoor,
                WorkoutSubtype::RunningIndoor,
            ),
            (
                WorkoutSubtype::CyclingOutdoor,
                WorkoutSubtype::CyclingIndoor,
            ),
            (
                WorkoutSubtype::SwimmingOutdoor,
                WorkoutSubtype::SwimmingIndoor,
            ),
            (
                WorkoutSubtype::TraditionalStrength,
                WorkoutSubtype::FunctionalStrength,
            ),
            (WorkoutSubtype::Walking, WorkoutSubtype::Hiking),
        ];
        for (a, b) in auto_pairs {
            assert_eq!(
                subtype_compatibility(a, b),
                SubtypeCompatibility::AutoCompatible
            );
            assert_eq!(
                subtype_compatibility(b, a),
                SubtypeCompatibility::AutoCompatible
            );
        }

        // Review-only cross-pairs.
        let review_pairs = [
            (WorkoutSubtype::RunningOutdoor, WorkoutSubtype::Walking),
            (WorkoutSubtype::RunningOutdoor, WorkoutSubtype::Hiking),
            (WorkoutSubtype::RunningIndoor, WorkoutSubtype::Walking),
            (WorkoutSubtype::RunningIndoor, WorkoutSubtype::Hiking),
            (
                WorkoutSubtype::TraditionalStrength,
                WorkoutSubtype::CoreTraining,
            ),
            (
                WorkoutSubtype::FunctionalStrength,
                WorkoutSubtype::CoreTraining,
            ),
            (WorkoutSubtype::Yoga, WorkoutSubtype::Pilates),
            (WorkoutSubtype::Yoga, WorkoutSubtype::Flexibility),
        ];
        for (a, b) in review_pairs {
            assert_eq!(
                subtype_compatibility(a, b),
                SubtypeCompatibility::ReviewOnly,
                "expected ReviewOnly for ({a:?}, {b:?})"
            );
            assert_eq!(
                subtype_compatibility(b, a),
                SubtypeCompatibility::ReviewOnly,
                "expected ReviewOnly for ({b:?}, {a:?})"
            );
        }

        // Sample incompatible cross-pairs.
        let incompatible_pairs = [
            (WorkoutSubtype::Pilates, WorkoutSubtype::Flexibility),
            (
                WorkoutSubtype::RunningOutdoor,
                WorkoutSubtype::CyclingOutdoor,
            ),
            (WorkoutSubtype::Hiit, WorkoutSubtype::CrossTraining),
            (WorkoutSubtype::MixedCardio, WorkoutSubtype::CrossTraining),
            (WorkoutSubtype::CoreTraining, WorkoutSubtype::Walking),
            (WorkoutSubtype::Dance, WorkoutSubtype::Hiit),
            (WorkoutSubtype::Rowing, WorkoutSubtype::Elliptical),
        ];
        for (a, b) in incompatible_pairs {
            assert_eq!(
                subtype_compatibility(a, b),
                SubtypeCompatibility::Incompatible,
                "expected Incompatible for ({a:?}, {b:?})"
            );
        }
    }
}

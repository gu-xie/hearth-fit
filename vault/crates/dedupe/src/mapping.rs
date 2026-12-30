use crate::types::{SourceWorkoutRecord, SubtypeCompatibility, WorkoutSubtype};

/// Normalizes an Apple Health / HealthKit workout activity identifier into a `WorkoutSubtype`.
pub fn normalize_apple_health_subtype(_raw: &str) -> WorkoutSubtype {
    todo!("implement Apple Health subtype normalization")
}

/// Normalizes an Android Health Connect exercise type identifier into a `WorkoutSubtype`.
pub fn normalize_health_connect_subtype(_raw: &str) -> WorkoutSubtype {
    todo!("implement Health Connect subtype normalization")
}

/// Returns the effective subtype of a source record for matching purposes
/// (e.g., a local Hearth Fit session marked `is_core_only` maps to `CoreTraining`).
pub fn effective_subtype(_record: &SourceWorkoutRecord) -> WorkoutSubtype {
    todo!("implement effective subtype resolution")
}

/// Evaluates subtype compatibility (`AutoCompatible`, `ReviewOnly`, or `Incompatible`).
pub fn subtype_compatibility(_a: WorkoutSubtype, _b: WorkoutSubtype) -> SubtypeCompatibility {
    todo!("implement subtype compatibility table")
}

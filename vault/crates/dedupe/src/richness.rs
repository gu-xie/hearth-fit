use crate::types::{
    CanonicalWorkout, CanonicalWorkoutId, DevicePriorityPolicy, RecordKey, RichnessBreakdown,
    SourceWorkoutRecord, WorkoutReview,
};
use std::cmp::Ordering;

/// Computes the fixed richness score breakdown for a source workout record.
pub fn score_record(_record: &SourceWorkoutRecord) -> RichnessBreakdown {
    todo!("implement fixed richness scoring")
}

/// Strict total-order comparator for choosing primary and gap-fill priority within a group.
/// Returns `Ordering::Less` when `a` outranks `b` so sorting ascending places the primary first.
pub fn compare_member_priority(
    _a: &SourceWorkoutRecord,
    _b: &SourceWorkoutRecord,
    _manual_primary: Option<&RecordKey>,
    _policy_primary_watch: Option<&str>,
) -> Ordering {
    todo!("implement member priority tie-breaker comparator")
}

/// Resolves a group of source records into a single `CanonicalWorkout` view with
/// primary selection, attributed field-level gap fill, and attached sets/reviews.
pub fn resolve_group_view(
    _id: CanonicalWorkoutId,
    _members: &[&SourceWorkoutRecord],
    _manual_primary: Option<&RecordKey>,
    _is_manual_group: bool,
    _possible_duplicate: bool,
    _policy: &DevicePriorityPolicy,
    _reviews: Vec<WorkoutReview>,
) -> CanonicalWorkout {
    todo!("implement canonical workout group resolution")
}

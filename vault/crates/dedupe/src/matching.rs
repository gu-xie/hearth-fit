use crate::types::{ComponentAnalysis, OverlapStats, PairVerdict, RecordKey, SourceWorkoutRecord};
use std::collections::BTreeSet;

/// Computes exact overlap duration, overlap ratios, duration ratio, and boundary deltas.
pub fn compute_overlap(_a: &SourceWorkoutRecord, _b: &SourceWorkoutRecord) -> OverlapStats {
    todo!("implement overlap statistics")
}

/// Evaluates whether two source workout records auto-match, require triage review, or have no relation.
pub fn evaluate_pair(
    _a: &SourceWorkoutRecord,
    _b: &SourceWorkoutRecord,
    _keep_separate: &BTreeSet<(RecordKey, RecordKey)>,
) -> PairVerdict {
    todo!("implement pairwise matching and triage evaluation")
}

/// Builds the auto-match graph across records and partitions connected components
/// into singletons, complete auto-match cliques, and failed cliques (no partial auto-merges).
pub fn partition_auto_components(
    _records: &[&SourceWorkoutRecord],
    _keep_separate: &BTreeSet<(RecordKey, RecordKey)>,
) -> ComponentAnalysis {
    todo!("implement auto-match connected component and clique check")
}

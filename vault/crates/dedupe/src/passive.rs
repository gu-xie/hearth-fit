use crate::types::{
    DevicePriorityPolicy, PassiveIntervalSample, ReconciledPassiveInterval,
};

/// Deterministically allocates an integer total across proportional segment weights
/// using the largest-remainder method (ties broken by lowest segment index),
/// conserving the exact integer sum.
pub fn allocate_integer_largest_remainder(_total: i64, _weights: &[i64]) -> Vec<i64> {
    todo!("implement exact integer largest-remainder allocation")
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
    _samples: &[PassiveIntervalSample],
    _policy: &DevicePriorityPolicy,
) -> Vec<ReconciledPassiveInterval> {
    todo!("implement watch-first passive interval reconciliation")
}

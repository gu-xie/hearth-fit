use crate::types::{CanonicalSleepEntry, DevicePriorityPolicy, SleepSession};

/// Reconciles sleep sessions across sources:
/// - Strictly overlapping sessions (`max(start) < min(end)`) produce one canonical entry
///   selected by: sleep stages over no stages > longer recorded sleep > device tie-breakers.
/// - Overlapping sessions are never summed together.
/// - Non-overlapping sessions (e.g., an afternoon nap) remain separate entries.
pub fn reconcile_sleep_sessions(
    _sessions: &[SleepSession],
    _policy: &DevicePriorityPolicy,
) -> Vec<CanonicalSleepEntry> {
    todo!("implement sleep overlap selection")
}

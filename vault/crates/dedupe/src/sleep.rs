use std::cmp::Ordering;
use std::collections::BTreeSet;

use crate::types::{
    CanonicalSleepEntry, DevicePriorityPolicy, RecordKey, SleepSession, SourceAttribution,
};

fn normalized_device_id(opt: Option<&str>) -> Option<&str> {
    opt.map(str::trim).filter(|s| !s.is_empty())
}

fn is_active_primary_watch(attribution: &SourceAttribution, primary_watch: Option<&str>) -> bool {
    if !attribution.device_kind.is_watch_or_wearable() {
        return false;
    }
    match (
        normalized_device_id(attribution.device_id.as_deref()),
        normalized_device_id(primary_watch),
    ) {
        (Some(dev), Some(primary)) => dev == primary,
        _ => false,
    }
}

/// Returns `Ordering::Less` when `a` outranks `b` within a sleep overlap cluster.
fn compare_sleep_priority(
    a: &SleepSession,
    b: &SleepSession,
    primary_watch: Option<&str>,
) -> Ordering {
    let a_watch = a.attribution.device_kind.is_watch_or_wearable();
    let b_watch = b.attribution.device_kind.is_watch_or_wearable();
    let a_primary = is_active_primary_watch(&a.attribution, primary_watch);
    let b_primary = is_active_primary_watch(&b.attribution, primary_watch);

    b.has_stages()
        .cmp(&a.has_stages())
        .then_with(|| b.effective_sleep_ms().cmp(&a.effective_sleep_ms()))
        .then_with(|| b_watch.cmp(&a_watch))
        .then_with(|| b_primary.cmp(&a_primary))
        .then_with(|| a.start_ms.cmp(&b.start_ms))
        .then_with(|| a.key.stable_key().cmp(&b.key.stable_key()))
}

/// Reconciles sleep sessions across sources:
/// - Strictly overlapping sessions (`max(start) < min(end)`) produce one canonical entry
///   selected by: sleep stages over no stages > longer recorded sleep > device tie-breakers.
/// - Overlapping sessions are never summed together.
/// - Non-overlapping sessions (e.g., an afternoon nap) remain separate entries.
pub fn reconcile_sleep_sessions(
    sessions: &[SleepSession],
    policy: &DevicePriorityPolicy,
) -> Vec<CanonicalSleepEntry> {
    let mut valid: Vec<&SleepSession> = sessions.iter().filter(|s| s.end_ms > s.start_ms).collect();

    if valid.is_empty() {
        return Vec::new();
    }

    valid.sort_by(|a, b| {
        a.start_ms
            .cmp(&b.start_ms)
            .then_with(|| a.end_ms.cmp(&b.end_ms))
            .then_with(|| a.key.stable_key().cmp(&b.key.stable_key()))
    });

    // Sweep-line connected components under strict interval overlap:
    // two intervals strictly overlap iff max(start) < min(end).
    // Touching endpoints (a.end_ms == b.start_ms) do NOT overlap.
    let mut clusters: Vec<Vec<&SleepSession>> = Vec::new();
    let mut current_cluster: Vec<&SleepSession> = Vec::new();
    let mut cluster_max_end = i64::MIN;

    for session in valid {
        if current_cluster.is_empty() {
            cluster_max_end = session.end_ms;
            current_cluster.push(session);
        } else if session.start_ms < cluster_max_end {
            cluster_max_end = cluster_max_end.max(session.end_ms);
            current_cluster.push(session);
        } else {
            clusters.push(current_cluster);
            current_cluster = vec![session];
            cluster_max_end = session.end_ms;
        }
    }
    if !current_cluster.is_empty() {
        clusters.push(current_cluster);
    }

    let mut entries = Vec::with_capacity(clusters.len());
    for cluster in clusters {
        let Some(cluster_min_start) = cluster.iter().map(|s| s.start_ms).min() else {
            continue;
        };
        let primary_watch = policy.primary_watch_at(cluster_min_start);

        let Some(&winner) = cluster
            .iter()
            .min_by(|a, b| compare_sleep_priority(a, b, primary_watch))
        else {
            continue;
        };

        let suppressed_source_keys: Vec<RecordKey> = cluster
            .iter()
            .filter(|s| s.key != winner.key)
            .map(|s| s.key.clone())
            .collect::<BTreeSet<_>>()
            .into_iter()
            .collect();

        entries.push(CanonicalSleepEntry {
            winner_key: winner.key.clone(),
            winner_source_label: winner.attribution.display_label(),
            start_ms: winner.start_ms,
            end_ms: winner.end_ms,
            asleep_duration_ms: winner.effective_sleep_ms(),
            in_bed_duration_ms: winner.in_bed_duration_ms,
            stages: winner.stages.clone(),
            suppressed_source_keys,
        });
    }

    entries.sort_by(|a, b| {
        a.start_ms
            .cmp(&b.start_ms)
            .then_with(|| a.end_ms.cmp(&b.end_ms))
            .then_with(|| a.winner_key.cmp(&b.winner_key))
    });

    entries
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::{DeviceKind, Ecosystem, SleepStageKind, SleepStageSegment};

    const HOUR_MS: i64 = 3_600_000;
    const MIN_MS: i64 = 60_000;

    fn session(
        ecosystem: Ecosystem,
        id: &str,
        device_id: &str,
        device_kind: DeviceKind,
        window: (i64, i64),
        asleep_duration_ms: i64,
        has_stages: bool,
    ) -> SleepSession {
        let (start_ms, end_ms) = window;
        let stages = if has_stages {
            vec![SleepStageSegment {
                start_ms,
                end_ms,
                stage: SleepStageKind::Core,
            }]
        } else {
            Vec::new()
        };
        SleepSession {
            key: RecordKey::new(ecosystem, id),
            start_ms,
            end_ms,
            asleep_duration_ms,
            in_bed_duration_ms: Some(end_ms - start_ms),
            stages,
            attribution: SourceAttribution::new(
                ecosystem,
                None,
                Some(device_id.to_string()),
                device_kind,
            ),
        }
    }

    #[test]
    fn stages_beat_longer_duration_and_never_sum_overlapping_sleep() {
        let policy = DevicePriorityPolicy::new();
        let staged = session(
            Ecosystem::AppleHealth,
            "sleep-staged",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS + 30 * MIN_MS,
            true,
        );
        let longer_unstaged = session(
            Ecosystem::HealthConnect,
            "sleep-unstaged",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (0, 8 * HOUR_MS),
            7 * HOUR_MS + 45 * MIN_MS,
            false,
        );

        let entries = reconcile_sleep_sessions(&[longer_unstaged.clone(), staged.clone()], &policy);
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].winner_key, staged.key);
        assert_eq!(entries[0].winner_source_label, "watch-alpha");
        assert_eq!(entries[0].asleep_duration_ms, 6 * HOUR_MS + 30 * MIN_MS);
        assert_eq!(entries[0].suppressed_source_keys, vec![longer_unstaged.key]);
    }

    #[test]
    fn tie_breaker_order_duration_watch_policy_start_key() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("wearable-beta".to_string()));

        // 1. Duration beats watch/policy when stages tie
        let s_short_watch = session(
            Ecosystem::AppleHealth,
            "a",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let s_long_phone = session(
            Ecosystem::HealthConnect,
            "b",
            "phone-android",
            DeviceKind::Phone,
            (0, 7 * HOUR_MS),
            7 * HOUR_MS,
            true,
        );
        let res = reconcile_sleep_sessions(&[s_short_watch, s_long_phone.clone()], &policy);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].winner_key, s_long_phone.key);

        // 2. Watch beats phone when stages and duration tie
        let s_watch = session(
            Ecosystem::AppleHealth,
            "z-watch",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (10 * MIN_MS, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let s_phone = session(
            Ecosystem::AppleHealth,
            "a-phone",
            "phone-ios",
            DeviceKind::Phone,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let res = reconcile_sleep_sessions(&[s_phone, s_watch.clone()], &policy);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].winner_key, s_watch.key);

        // 3. Policy primary watch beats secondary watch when stages, duration, watch tier tie
        let s_primary = session(
            Ecosystem::HealthConnect,
            "z-primary",
            " wearable-beta ",
            DeviceKind::WatchOrWearable,
            (5 * MIN_MS, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let s_secondary = session(
            Ecosystem::AppleHealth,
            "a-secondary",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let res = reconcile_sleep_sessions(&[s_secondary, s_primary.clone()], &policy);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].winner_key, s_primary.key);

        // 4. Earlier start beats later start when stages, duration, watch, policy tie
        let empty_policy = DevicePriorityPolicy::new();
        let s_early = session(
            Ecosystem::HealthConnect,
            "z-early",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let s_late = session(
            Ecosystem::AppleHealth,
            "a-late",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (5 * MIN_MS, 7 * HOUR_MS + 5 * MIN_MS),
            6 * HOUR_MS,
            true,
        );
        let res = reconcile_sleep_sessions(&[s_late, s_early.clone()], &empty_policy);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].winner_key, s_early.key);

        // 5. Lexicographically smallest stable_key breaks final tie
        let s_key_a = session(
            Ecosystem::AppleHealth,
            "rec-1",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let s_key_b = session(
            Ecosystem::HealthConnect,
            "rec-1",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (0, 7 * HOUR_MS),
            6 * HOUR_MS,
            true,
        );
        let res = reconcile_sleep_sessions(&[s_key_b, s_key_a.clone()], &empty_policy);
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].winner_key, s_key_a.key);
    }

    #[test]
    fn afternoon_nap_and_touching_endpoints_stay_separate() {
        let policy = DevicePriorityPolicy::new();
        let night_watch = session(
            Ecosystem::AppleHealth,
            "night-watch",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (0, 8 * HOUR_MS),
            7 * HOUR_MS + 30 * MIN_MS,
            true,
        );
        let night_ring = session(
            Ecosystem::HealthConnect,
            "night-ring",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (15 * MIN_MS, 7 * HOUR_MS + 45 * MIN_MS),
            7 * HOUR_MS,
            false,
        );
        // Touching endpoint at 8 * HOUR_MS does NOT overlap night_watch
        let touching = session(
            Ecosystem::AppleHealth,
            "touching-rest",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (8 * HOUR_MS, 8 * HOUR_MS + 30 * MIN_MS),
            30 * MIN_MS,
            false,
        );
        let nap = session(
            Ecosystem::AppleHealth,
            "afternoon-nap",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (15 * HOUR_MS, 15 * HOUR_MS + 45 * MIN_MS),
            40 * MIN_MS,
            true,
        );
        // Invalid zero-duration session must be ignored
        let invalid = session(
            Ecosystem::AppleHealth,
            "invalid",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (10 * HOUR_MS, 10 * HOUR_MS),
            0,
            false,
        );

        let entries = reconcile_sleep_sessions(
            &[
                nap.clone(),
                touching.clone(),
                night_ring.clone(),
                invalid,
                night_watch.clone(),
            ],
            &policy,
        );
        assert_eq!(entries.len(), 3);
        assert_eq!(entries[0].winner_key, night_watch.key);
        assert_eq!(entries[0].suppressed_source_keys, vec![night_ring.key]);
        assert_eq!(entries[1].winner_key, touching.key);
        assert!(entries[1].suppressed_source_keys.is_empty());
        assert_eq!(entries[2].winner_key, nap.key);
        assert!(entries[2].suppressed_source_keys.is_empty());
    }

    #[test]
    fn policy_uses_cluster_min_start_and_handles_zero_asleep_fallback() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));
        policy.append_version(HOUR_MS, Some("wearable-beta".to_string()));

        // Cluster starts at 0 -> policy v1 ("watch-alpha") applies even though beta starts after HOUR_MS
        let alpha = session(
            Ecosystem::AppleHealth,
            "alpha",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
            (0, 6 * HOUR_MS),
            0, // falls back to end_ms - start_ms = 6h
            true,
        );
        let beta = session(
            Ecosystem::HealthConnect,
            "beta",
            "wearable-beta",
            DeviceKind::WatchOrWearable,
            (2 * HOUR_MS, 8 * HOUR_MS),
            0, // falls back to 6h
            true,
        );

        let entries = reconcile_sleep_sessions(&[beta.clone(), alpha.clone()], &policy);
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].winner_key, alpha.key);
        assert_eq!(entries[0].asleep_duration_ms, 6 * HOUR_MS);
        assert_eq!(entries[0].suppressed_source_keys, vec![beta.key]);
    }

    #[test]
    fn sleep_reconciliation_is_permutation_invariant() {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(0, Some("watch-alpha".to_string()));

        let base = vec![
            session(
                Ecosystem::AppleHealth,
                "s1",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                (0, 7 * HOUR_MS),
                6 * HOUR_MS + 30 * MIN_MS,
                true,
            ),
            session(
                Ecosystem::HealthConnect,
                "s2",
                "wearable-beta",
                DeviceKind::WatchOrWearable,
                (30 * MIN_MS, 7 * HOUR_MS + 15 * MIN_MS),
                6 * HOUR_MS + 30 * MIN_MS,
                true,
            ),
            session(
                Ecosystem::AppleHealth,
                "s3",
                "phone-ios",
                DeviceKind::Phone,
                (6 * HOUR_MS, 8 * HOUR_MS),
                2 * HOUR_MS,
                false,
            ),
            session(
                Ecosystem::AppleHealth,
                "nap",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
                (14 * HOUR_MS, 14 * HOUR_MS + 45 * MIN_MS),
                45 * MIN_MS,
                true,
            ),
        ];

        let expected = reconcile_sleep_sessions(&base, &policy);
        assert_eq!(expected.len(), 2);
        assert_eq!(expected[0].suppressed_source_keys.len(), 2);

        let mut reversed = base.clone();
        reversed.reverse();
        assert_eq!(reconcile_sleep_sessions(&reversed, &policy), expected);

        let rotated = vec![
            base[2].clone(),
            base[3].clone(),
            base[0].clone(),
            base[1].clone(),
        ];
        assert_eq!(reconcile_sleep_sessions(&rotated, &policy), expected);
    }
}

use hearth_dedupe::{
    allocate_integer_largest_remainder, parse_rfc3339_to_ms, reconcile_passive_intervals,
    reconcile_sleep_sessions, DedupeEngine, DeviceKind, DevicePriorityPolicy, Ecosystem,
    IngestOutcome, MemoryStore, PassiveIntervalSample, PassiveMetricKind, PassiveSampleValue,
    RecordKey, SleepSession, SleepStageKind, SleepStageSegment, SourceAttribution, TimestampMs,
    INSTANTANEOUS_HR_WINDOW_MS,
};

fn ts(rfc3339: &str) -> TimestampMs {
    parse_rfc3339_to_ms(rfc3339).expect("valid synthetic RFC3339 timestamp")
}

fn watch_alpha_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::AppleHealth,
        Some("Watch Sleep".to_string()),
        Some("watch-alpha".to_string()),
        DeviceKind::WatchOrWearable,
    )
}

fn wearable_beta_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::HealthConnect,
        Some("Tracker Companion".to_string()),
        Some("wearable-beta".to_string()),
        DeviceKind::WatchOrWearable,
    )
}

fn phone_ios_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::AppleHealth,
        Some("Phone Health".to_string()),
        Some("phone-ios".to_string()),
        DeviceKind::Phone,
    )
}

fn sleep_session(
    origin_id: &str,
    start: &str,
    end: &str,
    asleep_minutes: i64,
    with_stages: bool,
    attribution: SourceAttribution,
) -> SleepSession {
    let start_ms = ts(start);
    let end_ms = ts(end);
    let mid_ms = start_ms + (end_ms - start_ms) / 2;
    let stages = if with_stages {
        vec![
            SleepStageSegment {
                start_ms,
                end_ms: mid_ms,
                stage: SleepStageKind::Core,
            },
            SleepStageSegment {
                start_ms: mid_ms,
                end_ms,
                stage: SleepStageKind::Deep,
            },
        ]
    } else {
        Vec::new()
    };

    SleepSession {
        key: RecordKey::new(attribution.ecosystem, origin_id),
        start_ms,
        end_ms,
        asleep_duration_ms: asleep_minutes * 60 * 1_000,
        in_bed_duration_ms: Some(end_ms - start_ms),
        stages,
        attribution,
    }
}

fn passive_steps(
    origin_id: &str,
    start: &str,
    end: &str,
    steps: i64,
    attribution: SourceAttribution,
) -> PassiveIntervalSample {
    PassiveIntervalSample {
        key: RecordKey::new(attribution.ecosystem, origin_id),
        metric: PassiveMetricKind::Steps,
        start_ms: ts(start),
        end_ms: ts(end),
        value: PassiveSampleValue::Integer(steps),
        attribution,
    }
}

fn passive_hr(
    origin_id: &str,
    start: &str,
    end: &str,
    bpm: f64,
    attribution: SourceAttribution,
) -> PassiveIntervalSample {
    PassiveIntervalSample {
        key: RecordKey::new(attribution.ecosystem, origin_id),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: ts(start),
        end_ms: ts(end),
        value: PassiveSampleValue::Float(bpm),
        attribution,
    }
}

#[test]
fn criterion_29_overlapping_sleep_produces_one_entry_and_preserves_nap() {
    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine initializes");

    // Overnight sleep recorded by watch (with stages, 7h30m) and wearable tracker (no stages, 7h45m)
    let watch_night = sleep_session(
        "ah-sleep-night-1",
        "2026-06-15T23:00:00Z",
        "2026-06-16T06:45:00Z",
        450,
        true,
        watch_alpha_attr(),
    );
    let wearable_night = sleep_session(
        "hc-sleep-night-1",
        "2026-06-15T23:10:00Z",
        "2026-06-16T07:00:00Z",
        465,
        false,
        wearable_beta_attr(),
    );
    // Separate afternoon nap
    let afternoon_nap = sleep_session(
        "ah-sleep-nap-1",
        "2026-06-16T13:30:00Z",
        "2026-06-16T14:15:00Z",
        42,
        false,
        watch_alpha_attr(),
    );

    engine.upsert_sleep_session(watch_night.clone()).unwrap();
    engine.upsert_sleep_session(wearable_night.clone()).unwrap();
    engine.upsert_sleep_session(afternoon_nap.clone()).unwrap();

    let reconciled = engine.reconcile_sleep();
    assert_eq!(reconciled.len(), 2, "overnight merged + separate nap");

    // Overnight: watch with stages beats wearable without stages (never summed)
    let overnight = &reconciled[0];
    assert_eq!(overnight.winner_key, watch_night.key);
    assert_eq!(overnight.asleep_duration_ms, 450 * 60 * 1_000);
    assert_eq!(overnight.suppressed_source_keys, vec![wearable_night.key]);
    assert!(!overnight.stages.is_empty());

    // Afternoon nap remains a distinct second entry
    let nap = &reconciled[1];
    assert_eq!(nap.winner_key, afternoon_nap.key);
    assert_eq!(nap.asleep_duration_ms, 42 * 60 * 1_000);
    assert!(nap.suppressed_source_keys.is_empty());
}

#[test]
fn criterion_29_sleep_tie_breakers_stages_duration_watch_policy() {
    // Tie-breaker 1: Stages beat no stages even when no-stages session is longer
    {
        let staged = sleep_session(
            "hc-staged",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:00:00Z",
            390,
            true,
            wearable_beta_attr(),
        );
        let unstaged_longer = sleep_session(
            "ah-unstaged",
            "2026-06-15T23:00:00Z",
            "2026-06-16T07:00:00Z",
            470,
            false,
            watch_alpha_attr(),
        );
        let out = reconcile_sleep_sessions(
            &[unstaged_longer, staged.clone()],
            &DevicePriorityPolicy::new(),
        );
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].winner_key, staged.key);
    }

    // Tie-breaker 2: Both have stages -> longer recorded sleep duration wins
    {
        let shorter_watch = sleep_session(
            "ah-short",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:00:00Z",
            400,
            true,
            watch_alpha_attr(),
        );
        let longer_phone = sleep_session(
            "ah-long-phone",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:45:00Z",
            440,
            true,
            phone_ios_attr(),
        );
        let out = reconcile_sleep_sessions(
            &[shorter_watch, longer_phone.clone()],
            &DevicePriorityPolicy::new(),
        );
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].winner_key, longer_phone.key);
        assert_eq!(out[0].asleep_duration_ms, 440 * 60 * 1_000);
    }

    // Tie-breaker 3: Same stages + equal duration -> watch/wearable beats phone
    {
        let watch = sleep_session(
            "ah-watch-eq",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:30:00Z",
            420,
            true,
            watch_alpha_attr(),
        );
        let phone = sleep_session(
            "ah-phone-eq",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:30:00Z",
            420,
            true,
            phone_ios_attr(),
        );
        let out = reconcile_sleep_sessions(&[phone, watch.clone()], &DevicePriorityPolicy::new());
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].winner_key, watch.key);
    }

    // Tie-breaker 4: Same stages + equal duration + both watches -> active policy primary watch wins
    {
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(
            ts("2026-06-01T00:00:00Z"),
            Some("wearable-beta".to_string()),
        );

        let watch = sleep_session(
            "ah-watch-policy",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:30:00Z",
            420,
            true,
            watch_alpha_attr(),
        );
        let wearable = sleep_session(
            "hc-wearable-policy",
            "2026-06-15T23:00:00Z",
            "2026-06-16T06:30:00Z",
            420,
            true,
            wearable_beta_attr(),
        );
        let out = reconcile_sleep_sessions(&[watch.clone(), wearable.clone()], &policy);
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].winner_key, wearable.key);
        assert_eq!(out[0].suppressed_source_keys, vec![watch.key]);
    }
}

#[test]
fn touching_boundary_sleep_sessions_remain_separate() {
    let first = sleep_session(
        "ah-sleep-part-1",
        "2026-06-15T23:00:00Z",
        "2026-06-16T07:00:00Z",
        460,
        true,
        watch_alpha_attr(),
    );
    let second = sleep_session(
        "hc-sleep-part-2",
        "2026-06-16T07:00:00Z",
        "2026-06-16T08:30:00Z",
        85,
        true,
        wearable_beta_attr(),
    );

    let out = reconcile_sleep_sessions(
        &[second.clone(), first.clone()],
        &DevicePriorityPolicy::new(),
    );
    assert_eq!(out.len(), 2, "touching endpoints must not overlap");
    assert_eq!(out[0].winner_key, first.key);
    assert_eq!(out[1].winner_key, second.key);
    assert!(out[0].suppressed_source_keys.is_empty());
    assert!(out[1].suppressed_source_keys.is_empty());
}

#[test]
fn passive_steps_1001_split_conserves_exact_integer_sum() {
    assert_eq!(
        allocate_integer_largest_remainder(1_001, &[300_000, 300_000]),
        vec![501, 500]
    );

    let mut policy = DevicePriorityPolicy::new();
    policy.append_version(ts("2026-06-15T00:00:00Z"), Some("watch-alpha".to_string()));

    // Watch records 1,001 steps over 10:00-10:10; secondary wearable overlaps 10:05-10:10
    let watch_sample = passive_steps(
        "ah-steps-watch-1",
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:10:00Z",
        1_001,
        watch_alpha_attr(),
    );
    let wearable_sample = passive_steps(
        "hc-steps-wearable-1",
        "2026-06-15T10:05:00Z",
        "2026-06-15T10:10:00Z",
        480,
        wearable_beta_attr(),
    );

    let intervals = reconcile_passive_intervals(&[watch_sample, wearable_sample], &policy);
    assert_eq!(intervals.len(), 2);
    assert_eq!(intervals[0].start_ms, ts("2026-06-15T10:00:00Z"));
    assert_eq!(intervals[0].end_ms, ts("2026-06-15T10:05:00Z"));
    assert_eq!(intervals[0].int_value, Some(501));
    assert_eq!(intervals[0].real_value, None);
    assert!(intervals[0].is_estimated);
    assert_eq!(
        intervals[0].source_attribution.device_id.as_deref(),
        Some("watch-alpha")
    );

    assert_eq!(intervals[1].start_ms, ts("2026-06-15T10:05:00Z"));
    assert_eq!(intervals[1].end_ms, ts("2026-06-15T10:10:00Z"));
    assert_eq!(intervals[1].int_value, Some(500));
    assert_eq!(intervals[1].real_value, None);
    assert!(intervals[1].is_estimated);
    assert_eq!(
        intervals[1].source_attribution.device_id.as_deref(),
        Some("watch-alpha")
    );

    let total_steps: i64 = intervals.iter().filter_map(|i| i.int_value).sum();
    assert_eq!(total_steps, 1_001);
}

#[test]
fn passive_phone_steps_preserved_after_watch_removal() {
    let watch_sample = passive_steps(
        "ah-steps-watch-2",
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:10:00Z",
        600,
        watch_alpha_attr(),
    );
    let phone_sample = passive_steps(
        "ah-steps-phone-2",
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:20:00Z",
        1_000,
        phone_ios_attr(),
    );

    let intervals =
        reconcile_passive_intervals(&[watch_sample, phone_sample], &DevicePriorityPolicy::new());
    assert_eq!(intervals.len(), 2);

    // Watch wins 10:00-10:10
    assert_eq!(intervals[0].start_ms, ts("2026-06-15T10:00:00Z"));
    assert_eq!(intervals[0].end_ms, ts("2026-06-15T10:10:00Z"));
    assert_eq!(intervals[0].int_value, Some(600));
    assert_eq!(
        intervals[0].source_attribution.device_id.as_deref(),
        Some("watch-alpha")
    );

    // Phone steps preserved for 10:10-10:20 after watch stops reporting
    assert_eq!(intervals[1].start_ms, ts("2026-06-15T10:10:00Z"));
    assert_eq!(intervals[1].end_ms, ts("2026-06-15T10:20:00Z"));
    assert_eq!(intervals[1].int_value, Some(500));
    assert_eq!(
        intervals[1].source_attribution.device_id.as_deref(),
        Some("phone-ios")
    );
}

#[test]
fn passive_heart_rate_never_divided_averages_same_device_and_expands_instantaneous() {
    // 1. HR never divided across boundary splits
    {
        let watch_hr = passive_hr(
            "ah-hr-split-watch",
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:10:00Z",
            142.0,
            watch_alpha_attr(),
        );
        let phone_hr = passive_hr(
            "ah-hr-split-phone",
            "2026-06-15T10:05:00Z",
            "2026-06-15T10:10:00Z",
            136.0,
            phone_ios_attr(),
        );
        let intervals =
            reconcile_passive_intervals(&[watch_hr, phone_hr], &DevicePriorityPolicy::new());
        assert_eq!(intervals.len(), 2);
        for seg in &intervals {
            assert_eq!(seg.int_value, None);
            assert_eq!(seg.real_value, Some(142.0));
            assert_eq!(
                seg.source_attribution.device_id.as_deref(),
                Some("watch-alpha")
            );
        }
    }

    // 2. Same-device overlapping HR samples are averaged (120 + 130 -> 125)
    {
        let hr_a = passive_hr(
            "ah-hr-avg-1",
            "2026-06-15T11:00:00Z",
            "2026-06-15T11:05:00Z",
            120.0,
            watch_alpha_attr(),
        );
        let hr_b = passive_hr(
            "ah-hr-avg-2",
            "2026-06-15T11:00:00Z",
            "2026-06-15T11:05:00Z",
            130.0,
            watch_alpha_attr(),
        );
        let intervals = reconcile_passive_intervals(&[hr_a, hr_b], &DevicePriorityPolicy::new());
        assert_eq!(intervals.len(), 1);
        assert_eq!(intervals[0].int_value, None);
        let bpm = intervals[0].real_value.expect("averaged BPM present");
        assert!((bpm - 125.0).abs() < 1e-9, "expected 125.0 bpm, got {bpm}");
    }

    // 3. Instantaneous HR (start == end) is expanded to 1 second (1_000 ms)
    {
        let point_ts = "2026-06-15T12:00:00Z";
        let instant = passive_hr(
            "ah-hr-point-1",
            point_ts,
            point_ts,
            68.0,
            watch_alpha_attr(),
        );
        let intervals = reconcile_passive_intervals(&[instant], &DevicePriorityPolicy::new());
        assert_eq!(intervals.len(), 1);
        assert_eq!(intervals[0].start_ms, ts(point_ts));
        assert_eq!(
            intervals[0].end_ms,
            ts(point_ts) + INSTANTANEOUS_HR_WINDOW_MS
        );
        assert_eq!(intervals[0].real_value, Some(68.0));
    }
}

#[test]
fn passive_policy_version_change_splits_interval_and_preserves_history() {
    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine initializes");

    let v1 = engine
        .set_primary_watch(ts("2026-06-15T09:00:00Z"), Some("watch-alpha".to_string()))
        .unwrap();
    let v2 = engine
        .set_primary_watch(
            ts("2026-06-15T10:05:00Z"),
            Some("wearable-beta".to_string()),
        )
        .unwrap();
    assert_eq!(v1, 1);
    assert_eq!(v2, 2);

    engine
        .upsert_passive_sample(passive_steps(
            "ah-steps-policy-1",
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:10:00Z",
            800,
            watch_alpha_attr(),
        ))
        .unwrap();
    engine
        .upsert_passive_sample(passive_steps(
            "hc-steps-policy-1",
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:10:00Z",
            1_000,
            wearable_beta_attr(),
        ))
        .unwrap();

    let intervals = engine.reconcile_passive();
    assert_eq!(intervals.len(), 2);

    // 10:00-10:05 uses historical policy v1 -> watch-alpha wins (400 steps)
    assert_eq!(intervals[0].start_ms, ts("2026-06-15T10:00:00Z"));
    assert_eq!(intervals[0].end_ms, ts("2026-06-15T10:05:00Z"));
    assert_eq!(intervals[0].policy_version, Some(1));
    assert_eq!(intervals[0].int_value, Some(400));
    assert_eq!(
        intervals[0].source_attribution.device_id.as_deref(),
        Some("watch-alpha")
    );

    // 10:05-10:10 uses new policy v2 -> wearable-beta wins (500 steps)
    assert_eq!(intervals[1].start_ms, ts("2026-06-15T10:05:00Z"));
    assert_eq!(intervals[1].end_ms, ts("2026-06-15T10:10:00Z"));
    assert_eq!(intervals[1].policy_version, Some(2));
    assert_eq!(intervals[1].int_value, Some(500));
    assert_eq!(
        intervals[1].source_attribution.device_id.as_deref(),
        Some("wearable-beta")
    );
}

#[test]
fn passive_hr_prefix_deletion_removes_children_preserves_siblings_and_blocks_delayed_arrivals() {
    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine initializes");

    // Ingest parent hr-1, children hr-1:0 and hr-1:1, sibling hr-10, and cross-ecosystem hr-1:0
    let samples = [
        passive_hr(
            "hr-1",
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:01:00Z",
            110.0,
            watch_alpha_attr(),
        ),
        passive_hr(
            "hr-1:0",
            "2026-06-15T10:01:00Z",
            "2026-06-15T10:02:00Z",
            112.0,
            watch_alpha_attr(),
        ),
        passive_hr(
            "hr-1:1",
            "2026-06-15T10:02:00Z",
            "2026-06-15T10:03:00Z",
            114.0,
            watch_alpha_attr(),
        ),
        passive_hr(
            "hr-10",
            "2026-06-15T10:03:00Z",
            "2026-06-15T10:04:00Z",
            116.0,
            watch_alpha_attr(),
        ),
        passive_hr(
            "hr-1:0",
            "2026-06-15T10:04:00Z",
            "2026-06-15T10:05:00Z",
            118.0,
            wearable_beta_attr(),
        ),
    ];

    for sample in samples {
        assert_eq!(
            engine.upsert_passive_sample(sample).unwrap(),
            IngestOutcome::Inserted
        );
    }

    // Delete hr-1 in Apple Health: removes hr-1, hr-1:0, hr-1:1 (3 samples), NOT hr-10 or Health Connect hr-1:0
    let removed = engine
        .delete_passive_by_prefix(Ecosystem::AppleHealth, "hr-1", ts("2026-06-15T10:30:00Z"))
        .unwrap();
    assert_eq!(removed, 3);

    let remaining = engine.reconcile_passive();
    assert_eq!(remaining.len(), 2);
    assert_eq!(remaining[0].start_ms, ts("2026-06-15T10:03:00Z"));
    assert_eq!(remaining[0].real_value, Some(116.0));
    assert_eq!(remaining[1].start_ms, ts("2026-06-15T10:04:00Z"));
    assert_eq!(remaining[1].real_value, Some(118.0));

    // Delayed child arrival hr-1:2 in Apple Health is blocked by the prefix tombstone
    let delayed_child = passive_hr(
        "hr-1:2",
        "2026-06-15T10:05:00Z",
        "2026-06-15T10:06:00Z",
        120.0,
        watch_alpha_attr(),
    );
    assert_eq!(
        engine.upsert_passive_sample(delayed_child).unwrap(),
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );
    assert_eq!(engine.reconcile_passive().len(), 2);

    // Non-matching sibling child hr-10:0 is still accepted
    let sibling_child = passive_hr(
        "hr-10:0",
        "2026-06-15T10:06:00Z",
        "2026-06-15T10:07:00Z",
        122.0,
        watch_alpha_attr(),
    );
    assert_eq!(
        engine.upsert_passive_sample(sibling_child).unwrap(),
        IngestOutcome::Inserted
    );
    assert_eq!(engine.reconcile_passive().len(), 3);
}

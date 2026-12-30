//! Deterministic Simulation Testing (DST) harness for `hearth-dedupe`.
//!
//! Usage:
//!   cargo run --release --manifest-path vault/crates/dedupe/Cargo.toml --example dst -- --seeds 2000

#[cfg(feature = "sqlite")]
use hearth_dedupe::SqliteStore;
use hearth_dedupe::{
    effective_subtype, evaluate_pair, reconcile_passive_intervals, reconcile_sleep_sessions,
    subtype_compatibility, AttributedValue, CanonicalWorkout, DedupeEngine, DedupeError,
    DedupeStore, DeleteOutcome, DeviceKind, Ecosystem, HearthFitSessionMeta, IngestOutcome,
    LateDataPatch, LoggedSet, MemoryStore, OrphanedReviewStatus, PairVerdict,
    PassiveIntervalSample, PassiveMetricKind, PassiveSampleValue, RecordKey, RichnessBreakdown,
    SleepSession, SleepStageKind, SleepStageSegment, SourceAttribution, SourceWorkoutRecord,
    SubtypeCompatibility, SyncBatch, TriageAction, WorkoutMetrics, WorkoutReview, WorkoutSubtype,
    AUTO_DURATION_RATIO_PERCENT, AUTO_OVERLAP_PERCENT, AUTO_WINDOW_MS,
};
use std::collections::{BTreeMap, BTreeSet};
use std::env;
use std::time::Instant;

const BASE_EPOCH_MS: i64 = 1_780_000_000_000;
const MINUTE_MS: i64 = 60_000;

/// Deterministic SplitMix64 PRNG.
#[derive(Debug, Clone)]
struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    fn new(seed: u64) -> Self {
        Self {
            state: seed ^ 0x9E37_79B9_7F4A_7C15,
        }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn range_usize(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            0
        } else {
            (self.next_u64() as usize) % upper
        }
    }

    fn range_i64(&mut self, low: i64, high_inclusive: i64) -> i64 {
        let span = (high_inclusive - low + 1) as u64;
        low + (self.next_u64() % span) as i64
    }

    fn chance(&mut self, num: u64, den: u64) -> bool {
        (self.next_u64() % den) < num
    }

    fn shuffle<T>(&mut self, slice: &mut [T]) {
        for i in (1..slice.len()).rev() {
            let j = self.range_usize(i + 1);
            slice.swap(i, j);
        }
    }
}

#[derive(Debug, PartialEq)]
struct NormalizedView {
    source_keys: Vec<RecordKey>,
    primary_key: RecordKey,
    primary_source_label: String,
    subtype: WorkoutSubtype,
    start_ms: i64,
    end_ms: i64,
    duration_ms: i64,
    richness: RichnessBreakdown,
    distance_meters: Option<AttributedValue<f64>>,
    active_energy_kcal: Option<AttributedValue<f64>>,
    avg_hr_bpm: Option<AttributedValue<f64>>,
    max_hr_bpm: Option<AttributedValue<f64>>,
    hr_series_count: Option<AttributedValue<u32>>,
    gps_route_points: Option<AttributedValue<u32>>,
    elevation_gain_meters: Option<AttributedValue<f64>>,
    has_splits: Option<AttributedValue<bool>>,
    has_pause_intervals: Option<AttributedValue<bool>>,
    attached_sets: Vec<LoggedSet>,
}

fn normalize_canonical(workouts: &[CanonicalWorkout]) -> Vec<NormalizedView> {
    let mut out: Vec<NormalizedView> = workouts
        .iter()
        .map(|w| NormalizedView {
            source_keys: w.source_keys.clone(),
            primary_key: w.primary_key.clone(),
            primary_source_label: w.primary_source_label.clone(),
            subtype: w.subtype,
            start_ms: w.start_ms,
            end_ms: w.end_ms,
            duration_ms: w.duration_ms,
            richness: w.richness_breakdown,
            distance_meters: w.distance_meters.clone(),
            active_energy_kcal: w.active_energy_kcal.clone(),
            avg_hr_bpm: w.avg_hr_bpm.clone(),
            max_hr_bpm: w.max_hr_bpm.clone(),
            hr_series_count: w.hr_series_count.clone(),
            gps_route_points: w.gps_route_points.clone(),
            elevation_gain_meters: w.elevation_gain_meters.clone(),
            has_splits: w.has_splits.clone(),
            has_pause_intervals: w.has_pause_intervals.clone(),
            attached_sets: w.attached_sets.clone(),
        })
        .collect();
    out.sort_by(|a, b| a.source_keys.cmp(&b.source_keys));
    out
}

fn random_metrics(rng: &mut SplitMix64, seed: u64, idx: usize) -> WorkoutMetrics {
    let has_hr_series = rng.chance(1, 2);
    let has_hr_summary = rng.chance(2, 3);
    let gps_completed = rng.chance(1, 2);
    let gps_consent = rng.chance(2, 3);
    let gps_points = if gps_completed && rng.chance(4, 5) {
        (50 + rng.range_usize(300)) as u32
    } else {
        0
    };
    let has_dist = rng.chance(2, 3);
    let has_active_energy = rng.chance(2, 3);
    let has_total_energy = rng.chance(1, 2);
    let has_elev = rng.chance(1, 3);

    WorkoutMetrics {
        hr_series_count: if has_hr_series {
            (60 + rng.range_usize(400)) as u32
        } else {
            0
        },
        avg_hr_bpm: if has_hr_series || has_hr_summary {
            Some(115.0 + rng.range_i64(0, 55) as f64)
        } else {
            None
        },
        max_hr_bpm: if has_hr_series || has_hr_summary {
            Some(155.0 + rng.range_i64(0, 35) as f64)
        } else {
            None
        },
        gps_route_completed: gps_completed,
        gps_route_consent: gps_consent,
        gps_route_points: gps_points,
        gps_route_revision: u64::from(gps_completed && gps_points > 0),
        gps_route_hash: if gps_completed && gps_points > 0 {
            Some(format!("gps-{seed}-{idx}-v1"))
        } else {
            None
        },
        distance_meters: if has_dist {
            Some(1_500.0 + rng.range_i64(0, 15_000) as f64)
        } else {
            None
        },
        active_energy_kcal: if has_active_energy {
            Some(120.0 + rng.range_i64(0, 600) as f64)
        } else {
            None
        },
        total_energy_kcal: if has_total_energy {
            Some(180.0 + rng.range_i64(0, 700) as f64)
        } else {
            None
        },
        has_splits: rng.chance(1, 3),
        has_elevation: has_elev,
        elevation_gain_meters: if has_elev {
            Some(20.0 + rng.range_i64(0, 400) as f64)
        } else {
            None
        },
        has_pause_intervals: rng.chance(1, 3),
    }
}

fn attr(
    ecosystem: Ecosystem,
    app: &str,
    device_id: &str,
    device_kind: DeviceKind,
) -> SourceAttribution {
    SourceAttribution::new(
        ecosystem,
        Some(app.to_string()),
        Some(device_id.to_string()),
        device_kind,
    )
}

fn synthetic_source_slots() -> [(Ecosystem, &'static str, &'static str, DeviceKind); 6] {
    [
        (
            Ecosystem::AppleHealth,
            "Watch Alpha App",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
        ),
        (
            Ecosystem::HealthConnect,
            "Watch Beta App",
            "watch-beta",
            DeviceKind::WatchOrWearable,
        ),
        (
            Ecosystem::AppleHealth,
            "Trainer Hub",
            "trainer-01",
            DeviceKind::ConnectedEquipment,
        ),
        (
            Ecosystem::HealthConnect,
            "Trainer Hub",
            "trainer-01",
            DeviceKind::ConnectedEquipment,
        ),
        (
            Ecosystem::AppleHealth,
            "Phone Fitness",
            "phone-ios",
            DeviceKind::Phone,
        ),
        (
            Ecosystem::HearthFit,
            "Hearth Fit",
            "phone-alpha",
            DeviceKind::Phone,
        ),
    ]
}

fn pick_workout_subtype(rng: &mut SplitMix64) -> WorkoutSubtype {
    const SUBTYPES: [WorkoutSubtype; 8] = [
        WorkoutSubtype::RunningOutdoor,
        WorkoutSubtype::RunningIndoor,
        WorkoutSubtype::CyclingOutdoor,
        WorkoutSubtype::CyclingIndoor,
        WorkoutSubtype::TraditionalStrength,
        WorkoutSubtype::FunctionalStrength,
        WorkoutSubtype::Walking,
        WorkoutSubtype::Rowing,
    ];
    SUBTYPES[rng.range_usize(SUBTYPES.len())]
}

/// Checks hard safety invariants 1, 2, 3, 5 (tombstone presence), and 6 (passive & sleep).
fn assert_core_invariants<S: DedupeStore>(
    engine: &DedupeEngine<S>,
    seed: u64,
    phase: &str,
    forbidden_auto_pairs: &[(RecordKey, RecordKey)],
) {
    let snap = engine.state_snapshot();
    let canonicals = engine.canonical_workouts();

    // Invariant 1: Every live source workout belongs to exactly 1 canonical workout
    // (auto-merged canonical groups may span arbitrary multi-source cliques of any size >= 1).
    let mut seen_keys: BTreeSet<RecordKey> = BTreeSet::new();
    for cw in canonicals {
        assert!(
            !cw.source_keys.is_empty(),
            "seed {seed} ({phase}): empty canonical workout {:?}",
            cw.id
        );
        assert!(
            cw.source_keys.contains(&cw.primary_key),
            "seed {seed} ({phase}): primary {:?} not in source_keys {:?}",
            cw.primary_key,
            cw.source_keys
        );
        for key in &cw.source_keys {
            assert!(
                snap.source_records.contains_key(key),
                "seed {seed} ({phase}): canonical {:?} references missing/deleted source {:?}",
                cw.id,
                key
            );
            assert!(
                !snap.tombstones.contains_key(key),
                "seed {seed} ({phase}): tombstoned record {:?} resurrected in canonical {:?}",
                key,
                cw.id
            );
            assert!(
                seen_keys.insert(key.clone()),
                "seed {seed} ({phase}): source record {:?} appears in >1 canonical workout",
                key
            );
        }

        // No keep_separate pair may appear together in any canonical workout.
        for i in 0..cw.source_keys.len() {
            for j in (i + 1)..cw.source_keys.len() {
                let norm = RecordKey::normalized_pair(
                    cw.source_keys[i].clone(),
                    cw.source_keys[j].clone(),
                );
                assert!(
                    !snap.keep_separate_pairs.contains(&norm),
                    "seed {seed} ({phase}): keep_separate pair {:?} merged in {:?}",
                    norm,
                    cw.id
                );
            }
        }

        // Invariant 2: Every auto-merged group (>= 2 members) is a valid all-pairs clique.
        if !cw.is_manual_group && cw.source_keys.len() >= 2 {
            for i in 0..cw.source_keys.len() {
                for j in (i + 1)..cw.source_keys.len() {
                    let rec_a = &snap.source_records[&cw.source_keys[i]];
                    let rec_b = &snap.source_records[&cw.source_keys[j]];
                    let verdict = evaluate_pair(rec_a, rec_b, &snap.keep_separate_pairs);
                    match verdict {
                        PairVerdict::AutoMatch(stats) => {
                            assert!(
                                stats.start_diff_ms <= AUTO_WINDOW_MS
                                    && stats.end_diff_ms <= AUTO_WINDOW_MS,
                                "seed {seed} ({phase}): auto-merged pair exceeded 15m window"
                            );
                            let ov = stats.overlap_ms as u128;
                            let da = stats.duration_a_ms as u128;
                            let db = stats.duration_b_ms as u128;
                            let min_d = da.min(db);
                            let max_d = da.max(db);
                            assert!(
                                ov * 100 >= AUTO_OVERLAP_PERCENT * da
                                    && ov * 100 >= AUTO_OVERLAP_PERCENT * db
                                    && min_d * 100 >= AUTO_DURATION_RATIO_PERCENT * max_d,
                                "seed {seed} ({phase}): auto-merged pair violated overlap/duration ratios"
                            );
                            assert_eq!(
                                subtype_compatibility(
                                    effective_subtype(rec_a),
                                    effective_subtype(rec_b)
                                ),
                                SubtypeCompatibility::AutoCompatible,
                                "seed {seed} ({phase}): auto-merged incompatible subtypes"
                            );
                            assert_ne!(
                                rec_a.attribution.source_signature(),
                                rec_b.attribution.source_signature(),
                                "seed {seed} ({phase}): auto-merged same-source records"
                            );
                        }
                        other => panic!(
                            "seed {seed} ({phase}): auto-merged group {:?} contains non-AutoMatch pair ({:?}, {:?}) -> {other:?}",
                            cw.id, rec_a.key, rec_b.key
                        ),
                    }
                }
            }
        }

        // Invariant 3: No false merges (containment, Other, same-source, non-clique chains).
        if !cw.is_manual_group {
            for (fa, fb) in forbidden_auto_pairs {
                assert!(
                    !(cw.source_keys.contains(fa) && cw.source_keys.contains(fb)),
                    "seed {seed} ({phase}): forbidden pair ({fa:?}, {fb:?}) auto-merged in {:?}",
                    cw.id
                );
            }
        }
    }

    assert_eq!(
        seen_keys.len(),
        snap.source_records.len(),
        "seed {seed} ({phase}): live source records not completely partitioned into canonical workouts"
    );

    // Invariant 5: No tombstoned key exists in live source_records.
    for tomb_key in snap.tombstones.keys() {
        assert!(
            !snap.source_records.contains_key(tomb_key),
            "seed {seed} ({phase}): tombstoned key {tomb_key:?} still in source_records"
        );
    }

    // Invariant 6a: Passive intervals are non-overlapping per metric, positive, and HR is never divided/summed.
    let passive_out = engine.reconcile_passive();
    let mut prev_end_by_metric: BTreeMap<PassiveMetricKind, i64> = BTreeMap::new();
    for slice in &passive_out {
        assert!(
            slice.end_ms > slice.start_ms,
            "seed {seed} ({phase}): invalid passive slice range"
        );
        if let Some(&prev_end) = prev_end_by_metric.get(&slice.metric) {
            assert!(
                prev_end <= slice.start_ms,
                "seed {seed} ({phase}): overlapping reconciled passive slices for {:?}",
                slice.metric
            );
        }
        prev_end_by_metric.insert(slice.metric, slice.end_ms);

        if slice.metric.is_integer_metric() {
            assert!(slice.int_value.is_some_and(|v| v > 0));
            assert!(slice.real_value.is_none());
        } else {
            assert!(slice.real_value.is_some_and(|v| v.is_finite() && v > 0.0));
            assert!(slice.int_value.is_none());
        }
    }

    // Verify intensive HR values are strictly bounded between min and max raw HR BPM.
    let raw_hrs: Vec<f64> = snap
        .passive_samples
        .values()
        .filter(|s| s.metric == PassiveMetricKind::HeartRateBpm && s.value.is_positive())
        .map(|s| s.value.as_f64())
        .collect();
    if !raw_hrs.is_empty() {
        let min_hr = raw_hrs.iter().copied().fold(f64::INFINITY, f64::min);
        let max_hr = raw_hrs.iter().copied().fold(f64::NEG_INFINITY, f64::max);
        for slice in passive_out
            .iter()
            .filter(|s| s.metric == PassiveMetricKind::HeartRateBpm)
        {
            let bpm = slice.real_value.expect("HR real_value");
            assert!(
                bpm + 1e-6 >= min_hr && bpm - 1e-6 <= max_hr,
                "seed {seed} ({phase}): intensive HR {bpm} out of raw bounds [{min_hr}, {max_hr}]"
            );
        }
    }

    // Invariant 6b: Sleep entries never overlap and never sum overlapping sessions.
    let sleep_out = engine.reconcile_sleep();
    for pair in sleep_out.windows(2) {
        assert!(
            pair[0].end_ms <= pair[1].start_ms,
            "seed {seed} ({phase}): overlapping CanonicalSleepEntry outputs"
        );
    }
    let mut accounted_sleep: BTreeSet<RecordKey> = BTreeSet::new();
    for entry in &sleep_out {
        assert!(accounted_sleep.insert(entry.winner_key.clone()));
        for sup in &entry.suppressed_source_keys {
            assert!(accounted_sleep.insert(sup.clone()));
        }
        let winner_raw = &snap.sleep_sessions[&entry.winner_key];
        assert_eq!(entry.asleep_duration_ms, winner_raw.asleep_duration_ms);
    }
    assert_eq!(
        accounted_sleep.len(),
        snap.sleep_sessions
            .values()
            .filter(|s| s.end_ms > s.start_ms)
            .count(),
        "seed {seed} ({phase}): sleep reconciliation dropped or duplicated a session"
    );
}

struct SeedWorkload {
    primary_group: Vec<SourceWorkoutRecord>,
    mirror_record: SourceWorkoutRecord,
    mirror_target: RecordKey,
    distractors: Vec<SourceWorkoutRecord>,
    forbidden_auto_pairs: Vec<(RecordKey, RecordKey)>,
    review_held_key: RecordKey,
    passive_samples: Vec<PassiveIntervalSample>,
    sleep_sessions: Vec<SleepSession>,
    policy_t1: i64,
    policy_t2: i64,
}

fn build_seed_workload(seed: u64, rng: &mut SplitMix64) -> SeedWorkload {
    let day_base = BASE_EPOCH_MS + (seed as i64) * 86_400_000;
    let slots = synthetic_source_slots();
    let group_size = 1 + rng.range_usize(6); // 1..=6 sources (including 5- and 6-source cliques)
    let base_subtype = pick_workout_subtype(rng);
    let group_start = day_base + 7 * 60 * MINUTE_MS;
    let group_dur_min = rng.range_i64(25, 55);
    let group_end = group_start + group_dur_min * MINUTE_MS;

    let mut primary_group = Vec::with_capacity(group_size);
    for (idx, &(eco, app, dev_id, kind)) in slots.iter().take(group_size).enumerate() {
        // Keep jitter within <= 3 minutes so all pairs in the group form a true auto-match clique.
        let jitter_start = rng.range_i64(-2, 2) * MINUTE_MS;
        let jitter_end = rng.range_i64(-2, 2) * MINUTE_MS;
        let start_ms = group_start + jitter_start;
        let end_ms = (group_end + jitter_end).max(start_ms + 20 * MINUTE_MS);

        let mut rec = SourceWorkoutRecord {
            key: RecordKey::new(eco, format!("s{seed}-grp-{idx}")),
            revision: 1,
            title: Some(format!("Group Workout {seed}-{idx}")),
            subtype: base_subtype,
            start_ms,
            end_ms,
            tz_offset_minutes: Some((rng.range_i64(-7, 7) * 60) as i32),
            attribution: SourceAttribution::new(
                eco,
                Some(app.to_string()),
                Some(dev_id.to_string()),
                kind,
            ),
            metrics: random_metrics(rng, seed, idx),
            hearth_fit: None,
            healthkit_uuid: if eco == Ecosystem::AppleHealth {
                Some(format!("HK-S{seed}-{idx}"))
            } else {
                None
            },
            contains_new_user_edit: false,
        };
        if eco == Ecosystem::HearthFit && rng.chance(1, 2) {
            rec.hearth_fit = Some(HearthFitSessionMeta {
                session_id: format!("hf-sess-{seed}"),
                completed_sets: vec![LoggedSet {
                    set_id: format!("set-{seed}-1"),
                    exercise: "Deadlift".to_string(),
                    reps: 5,
                    weight_kg: Some(120.0),
                }],
                is_core_only: false,
            });
        }
        primary_group.push(rec);
    }

    // Mirror of primary_group[0] (must collapse rather than creating a duplicate).
    let mirror_target = primary_group[0].key.clone();
    let mut mirror_record = primary_group[0].clone();
    mirror_record.key = RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-mirror-0"));
    mirror_record.attribution = attr(
        Ecosystem::HealthConnect,
        "Mirror Bridge",
        "mirror-device",
        DeviceKind::Phone,
    );

    let mut distractors = Vec::new();
    let mut forbidden_auto_pairs = Vec::new();

    // Distractor 1: Containment cooldown (52m run + 14m cooldown walk at tail).
    let c_start = day_base + 11 * 60 * MINUTE_MS;
    let c_run = SourceWorkoutRecord {
        key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-cool-run")),
        revision: 1,
        title: Some("Long Run".to_string()),
        subtype: WorkoutSubtype::RunningOutdoor,
        start_ms: c_start,
        end_ms: c_start + 52 * MINUTE_MS,
        tz_offset_minutes: Some(0),
        attribution: attr(
            Ecosystem::AppleHealth,
            "Watch Alpha App",
            "watch-alpha",
            DeviceKind::WatchOrWearable,
        ),
        metrics: random_metrics(rng, seed, 10),
        hearth_fit: None,
        healthkit_uuid: Some(format!("HK-COOL-{seed}")),
        contains_new_user_edit: false,
    };
    let c_walk = SourceWorkoutRecord {
        key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-cool-walk")),
        revision: 1,
        title: Some("Cooldown Walk".to_string()),
        subtype: WorkoutSubtype::Walking,
        start_ms: c_start + 38 * MINUTE_MS,
        end_ms: c_start + 52 * MINUTE_MS,
        tz_offset_minutes: Some(0),
        attribution: attr(
            Ecosystem::HealthConnect,
            "Phone Tracker",
            "phone-beta",
            DeviceKind::Phone,
        ),
        metrics: random_metrics(rng, seed, 11),
        hearth_fit: None,
        healthkit_uuid: None,
        contains_new_user_edit: false,
    };
    let review_held_key = c_run.key.clone();
    forbidden_auto_pairs.push((c_run.key.clone(), c_walk.key.clone()));
    distractors.push(c_run);
    distractors.push(c_walk);

    // Distractor 2: Rotate between Other-Other, Same-Source, and 3-source non-clique chain.
    let d_start = day_base + 15 * 60 * MINUTE_MS;
    match seed % 3 {
        0 => {
            // Two overlapping `Other` records -> never auto-merge.
            let o1 = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-other-1")),
                revision: 1,
                title: Some("Other 1".to_string()),
                subtype: WorkoutSubtype::Other,
                start_ms: d_start,
                end_ms: d_start + 30 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: attr(
                    Ecosystem::AppleHealth,
                    "Watch Alpha App",
                    "watch-alpha",
                    DeviceKind::WatchOrWearable,
                ),
                metrics: WorkoutMetrics::default(),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            let o2 = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-other-2")),
                revision: 1,
                title: Some("Other 2".to_string()),
                subtype: WorkoutSubtype::Other,
                start_ms: d_start + MINUTE_MS,
                end_ms: d_start + 31 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: attr(
                    Ecosystem::HealthConnect,
                    "Watch Beta App",
                    "watch-beta",
                    DeviceKind::WatchOrWearable,
                ),
                metrics: WorkoutMetrics::default(),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            forbidden_auto_pairs.push((o1.key.clone(), o2.key.clone()));
            distractors.push(o1);
            distractors.push(o2);
        }
        1 => {
            // Same-source duplicate -> never auto-merge.
            let same_attr = attr(
                Ecosystem::AppleHealth,
                "Watch Alpha App",
                "watch-alpha",
                DeviceKind::WatchOrWearable,
            );
            let ss1 = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-same-1")),
                revision: 1,
                title: Some("Same 1".to_string()),
                subtype: WorkoutSubtype::CyclingIndoor,
                start_ms: d_start,
                end_ms: d_start + 30 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: same_attr.clone(),
                metrics: random_metrics(rng, seed, 20),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            let ss2 = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-same-2")),
                revision: 1,
                title: Some("Same 2".to_string()),
                subtype: WorkoutSubtype::CyclingIndoor,
                start_ms: d_start + MINUTE_MS,
                end_ms: d_start + 31 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: same_attr,
                metrics: random_metrics(rng, seed, 21),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            forbidden_auto_pairs.push((ss1.key.clone(), ss2.key.clone()));
            distractors.push(ss1);
            distractors.push(ss2);
        }
        _ => {
            // 3-source non-clique chain: A=[0,40], B=[10,50], C=[20,60].
            // A~B (10m diff, 75% overlap) and B~C (10m diff, 75% overlap),
            // but A!~C (20m diff > 15m, 50% overlap < 65%) -> FailedClique, NO partial auto-merge!
            let ch_a = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-chain-a")),
                revision: 1,
                title: Some("Chain A".to_string()),
                subtype: WorkoutSubtype::RunningOutdoor,
                start_ms: d_start,
                end_ms: d_start + 40 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: attr(
                    Ecosystem::AppleHealth,
                    "Watch Alpha App",
                    "watch-alpha",
                    DeviceKind::WatchOrWearable,
                ),
                metrics: random_metrics(rng, seed, 30),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            let ch_b = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-chain-b")),
                revision: 1,
                title: Some("Chain B".to_string()),
                subtype: WorkoutSubtype::RunningOutdoor,
                start_ms: d_start + 10 * MINUTE_MS,
                end_ms: d_start + 50 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: attr(
                    Ecosystem::HealthConnect,
                    "Watch Beta App",
                    "watch-beta",
                    DeviceKind::WatchOrWearable,
                ),
                metrics: random_metrics(rng, seed, 31),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            let ch_c = SourceWorkoutRecord {
                key: RecordKey::new(Ecosystem::HearthFit, format!("s{seed}-chain-c")),
                revision: 1,
                title: Some("Chain C".to_string()),
                subtype: WorkoutSubtype::RunningOutdoor,
                start_ms: d_start + 20 * MINUTE_MS,
                end_ms: d_start + 60 * MINUTE_MS,
                tz_offset_minutes: Some(0),
                attribution: attr(
                    Ecosystem::HearthFit,
                    "Hearth Fit",
                    "phone-alpha",
                    DeviceKind::Phone,
                ),
                metrics: random_metrics(rng, seed, 32),
                hearth_fit: None,
                healthkit_uuid: None,
                contains_new_user_edit: false,
            };
            forbidden_auto_pairs.push((ch_a.key.clone(), ch_b.key.clone()));
            forbidden_auto_pairs.push((ch_b.key.clone(), ch_c.key.clone()));
            forbidden_auto_pairs.push((ch_a.key.clone(), ch_c.key.clone()));
            distractors.push(ch_a);
            distractors.push(ch_b);
            distractors.push(ch_c);
        }
    }

    // Passive samples: 1,001-step style split + phone continuation + overlapping HR + 1s point HR.
    let p_start = day_base + 9 * 60 * MINUTE_MS;
    let watch_a_attr = attr(
        Ecosystem::AppleHealth,
        "Watch Alpha App",
        "watch-alpha",
        DeviceKind::WatchOrWearable,
    );
    let watch_b_attr = attr(
        Ecosystem::HealthConnect,
        "Watch Beta App",
        "watch-beta",
        DeviceKind::WatchOrWearable,
    );
    let phone_attr = attr(
        Ecosystem::AppleHealth,
        "Phone Alpha",
        "phone-alpha",
        DeviceKind::Phone,
    );

    let step_total = 1_001 + rng.range_i64(0, 500);
    let passive_samples = vec![
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-steps-wa")),
            metric: PassiveMetricKind::Steps,
            start_ms: p_start,
            end_ms: p_start + 10 * MINUTE_MS,
            value: PassiveSampleValue::Integer(step_total),
            attribution: watch_a_attr.clone(),
        },
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-steps-wb")),
            metric: PassiveMetricKind::Steps,
            start_ms: p_start + 5 * MINUTE_MS,
            end_ms: p_start + 10 * MINUTE_MS,
            value: PassiveSampleValue::Integer(450),
            attribution: watch_b_attr,
        },
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-steps-phone")),
            metric: PassiveMetricKind::Steps,
            start_ms: p_start,
            end_ms: p_start + 20 * MINUTE_MS,
            value: PassiveSampleValue::Integer(1_200),
            attribution: phone_attr.clone(),
        },
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-hr:0")),
            metric: PassiveMetricKind::HeartRateBpm,
            start_ms: p_start,
            end_ms: p_start + 10 * MINUTE_MS,
            value: PassiveSampleValue::Float(120.0),
            attribution: watch_a_attr.clone(),
        },
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-hr:1")),
            metric: PassiveMetricKind::HeartRateBpm,
            start_ms: p_start + 5 * MINUTE_MS,
            end_ms: p_start + 10 * MINUTE_MS,
            value: PassiveSampleValue::Float(130.0),
            attribution: watch_a_attr.clone(),
        },
        PassiveIntervalSample {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-hr-pt")),
            metric: PassiveMetricKind::HeartRateBpm,
            start_ms: p_start + 12 * MINUTE_MS,
            end_ms: p_start + 12 * MINUTE_MS,
            value: PassiveSampleValue::Float(140.0),
            attribution: watch_a_attr.clone(),
        },
    ];

    // Sleep sessions: 2 overlapping night sessions (staged vs unstaged) + 1 separate afternoon nap.
    let night_start = day_base;
    let sleep_sessions = vec![
        SleepSession {
            key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-sleep-staged")),
            start_ms: night_start,
            end_ms: night_start + 420 * MINUTE_MS,
            asleep_duration_ms: 390 * MINUTE_MS,
            in_bed_duration_ms: Some(420 * MINUTE_MS),
            stages: vec![
                SleepStageSegment {
                    start_ms: night_start,
                    end_ms: night_start + 180 * MINUTE_MS,
                    stage: SleepStageKind::Core,
                },
                SleepStageSegment {
                    start_ms: night_start + 180 * MINUTE_MS,
                    end_ms: night_start + 390 * MINUTE_MS,
                    stage: SleepStageKind::Rem,
                },
            ],
            attribution: watch_a_attr,
        },
        SleepSession {
            key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-sleep-phone")),
            start_ms: night_start + 10 * MINUTE_MS,
            end_ms: night_start + 440 * MINUTE_MS,
            asleep_duration_ms: 430 * MINUTE_MS,
            in_bed_duration_ms: Some(430 * MINUTE_MS),
            stages: Vec::new(),
            attribution: phone_attr.clone(),
        },
        SleepSession {
            key: RecordKey::new(Ecosystem::HealthConnect, format!("s{seed}-sleep-nap")),
            start_ms: day_base + 14 * 60 * MINUTE_MS,
            end_ms: day_base + 14 * 60 * MINUTE_MS + 35 * MINUTE_MS,
            asleep_duration_ms: 30 * MINUTE_MS,
            in_bed_duration_ms: Some(35 * MINUTE_MS),
            stages: Vec::new(),
            attribution: phone_attr,
        },
    ];

    SeedWorkload {
        primary_group,
        mirror_record,
        mirror_target,
        distractors,
        forbidden_auto_pairs,
        review_held_key,
        passive_samples,
        sleep_sessions,
        policy_t1: day_base - 3_600_000,
        policy_t2: p_start + 5 * MINUTE_MS,
    }
}

fn verify_order_independence(
    seed: u64,
    rng: &mut SplitMix64,
    all_records: &[SourceWorkoutRecord],
    policy_t1: i64,
    policy_t2: i64,
    expected: &[NormalizedView],
) {
    for trial in 0..2 {
        let mut perm = all_records.to_vec();
        if trial == 0 {
            perm.reverse();
        } else {
            rng.shuffle(&mut perm);
        }
        let mut fresh = DedupeEngine::new(MemoryStore::new()).expect("fresh engine");
        fresh
            .set_primary_watch(policy_t1, Some("watch-alpha".to_string()))
            .expect("policy 1");
        fresh
            .set_primary_watch(policy_t2, Some("watch-beta".to_string()))
            .expect("policy 2");
        for rec in perm {
            fresh.upsert_record(rec).expect("fresh upsert");
        }
        let actual = normalize_canonical(fresh.canonical_workouts());
        assert_eq!(
            actual, expected,
            "seed {seed}: upload-order invariance failed on permutation trial {trial}"
        );
    }
}

fn run_seed_on_engine<S: DedupeStore>(
    engine: &mut DedupeEngine<S>,
    seed: u64,
    rng: &mut SplitMix64,
    wl: &SeedWorkload,
) {
    // 1. Register mirror & versioned watch policy.
    engine
        .set_primary_watch(wl.policy_t1, Some("watch-alpha".to_string()))
        .expect("set policy v1");
    engine
        .register_mirror(wl.mirror_record.key.clone(), wl.mirror_target.clone())
        .expect("register mirror");

    // 2. Shuffle all active records and ingest via SyncBatch + duplicate replay.
    let mut initial_records = wl.primary_group.clone();
    initial_records.extend(wl.distractors.clone());
    let mut upload_order = initial_records.clone();
    rng.shuffle(&mut upload_order);

    let batch = SyncBatch {
        batch_id: Some(format!("dst-batch-{seed}")),
        ecosystem: None,
        records: upload_order,
        permission_revoked: false,
        explicit_deletions: Vec::new(),
    };
    let rep1 = engine
        .ingest_sync_batch(batch.clone())
        .expect("ingest batch");
    assert!(!rep1.duplicate_batch_ignored);
    let rep2 = engine
        .ingest_sync_batch(batch)
        .expect("replay duplicate batch");
    assert!(rep2.duplicate_batch_ignored);

    // Mirror upload must collapse cleanly without creating a new workout.
    let mirror_out = engine
        .upsert_record(wl.mirror_record.clone())
        .expect("mirror upsert");
    assert_eq!(
        mirror_out,
        IngestOutcome::CollapsedMirror {
            original_key: wl.mirror_target.clone()
        }
    );

    assert_core_invariants(engine, seed, "post-ingest", &wl.forbidden_auto_pairs);

    // 3. Retroactive watch-policy version flip.
    engine
        .set_primary_watch(wl.policy_t2, Some("watch-beta".to_string()))
        .expect("set policy v2");
    assert_core_invariants(engine, seed, "post-policy-flip", &wl.forbidden_auto_pairs);

    // 4. Invariant 4: Order independence check against freshly shuffled engines.
    let normalized_before_manual = normalize_canonical(engine.canonical_workouts());
    verify_order_independence(
        seed,
        rng,
        &initial_records,
        wl.policy_t1,
        wl.policy_t2,
        &normalized_before_manual,
    );

    // 5. Empty and permission-revoked batches must never delete anything.
    let count_before = engine.canonical_workouts().len();
    engine
        .ingest_sync_batch(SyncBatch {
            batch_id: Some(format!("dst-empty-{seed}")),
            ecosystem: Some(Ecosystem::AppleHealth),
            records: Vec::new(),
            permission_revoked: false,
            explicit_deletions: Vec::new(),
        })
        .expect("empty batch");
    engine
        .ingest_sync_batch(SyncBatch {
            batch_id: Some(format!("dst-revoked-{seed}")),
            ecosystem: Some(Ecosystem::HealthConnect),
            records: Vec::new(),
            permission_revoked: true,
            explicit_deletions: Vec::new(),
        })
        .expect("revoked batch");
    assert_eq!(
        engine.canonical_workouts().len(),
        count_before,
        "seed {seed}: empty or permission_revoked batch deleted workouts"
    );

    // 6. Attach review to primary group and late GPS route enrichment (including on review-held workout).
    let primary_cid = engine
        .canonical_workouts()
        .iter()
        .find(|w| w.source_keys.contains(&wl.primary_group[0].key))
        .expect("primary group canonical")
        .id
        .clone();
    engine
        .attach_review(WorkoutReview {
            review_id: format!("dst-rev-{seed}"),
            linked_canonical_id: Some(primary_cid.clone()),
            linked_healthkit_uuid: wl.primary_group[0]
                .effective_healthkit_uuid()
                .map(str::to_string),
            effort: Some(7),
            focus: Some("DST Session".to_string()),
            notes: None,
        })
        .expect("attach review");

    let target_key = wl
        .primary_group
        .last()
        .expect("at least 1 member")
        .key
        .clone();
    let existing_gps_rev = engine
        .source_record(&target_key)
        .expect("target exists")
        .metrics
        .gps_route_revision;
    let new_gps_rev = existing_gps_rev + 1;
    let late_patch = LateDataPatch {
        gps_route_completed: Some(true),
        gps_route_consent: Some(true),
        gps_route_points: Some(240),
        gps_route_revision: Some(new_gps_rev),
        gps_route_hash: Some(format!("late-gps-{seed}")),
        ..LateDataPatch::default()
    };
    let cid_after_late = engine
        .attach_late_data(&target_key, late_patch.clone())
        .expect("late GPS attach");
    assert_eq!(cid_after_late, primary_cid);
    // Idempotent retry succeeds; conflicting same-revision fails.
    assert_eq!(
        engine
            .attach_late_data(&target_key, late_patch)
            .expect("idempotent late attach"),
        primary_cid
    );
    let conflict_patch = LateDataPatch {
        gps_route_completed: Some(true),
        gps_route_consent: Some(true),
        gps_route_points: Some(255),
        gps_route_revision: Some(new_gps_rev),
        gps_route_hash: Some(format!("late-gps-conflict-{seed}")),
        ..LateDataPatch::default()
    };
    assert!(matches!(
        engine.attach_late_data(&target_key, conflict_patch),
        Err(DedupeError::StaleRevision { .. })
    ));

    // Late GPS attach on review-held cooldown run preserves hold (does not bypass triage).
    let held_rev = engine
        .source_record(&wl.review_held_key)
        .expect("held record")
        .metrics
        .gps_route_revision
        + 1;
    engine
        .attach_late_data(
            &wl.review_held_key,
            LateDataPatch {
                gps_route_completed: Some(true),
                gps_route_consent: Some(true),
                gps_route_points: Some(190),
                gps_route_revision: Some(held_rev),
                gps_route_hash: Some(format!("held-gps-{seed}")),
                ..LateDataPatch::default()
            },
        )
        .expect("late attach on held workout");
    assert_core_invariants(engine, seed, "post-late-data", &wl.forbidden_auto_pairs);

    // 7. Manual triage actions (SetManualPrimary, Split, KeepSeparate, Merge, Undo).
    if wl.primary_group.len() >= 2 {
        let alt_member = wl.primary_group[1].key.clone();
        let dec_prim = engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: primary_cid.clone(),
                primary_key: alt_member.clone(),
            })
            .expect("set manual primary");
        assert_eq!(
            engine
                .canonical_workouts()
                .iter()
                .find(|w| w.id == primary_cid)
                .expect("primary group")
                .primary_key,
            alt_member
        );
        assert_core_invariants(
            engine,
            seed,
            "post-manual-primary",
            &wl.forbidden_auto_pairs,
        );

        engine
            .apply_triage_action(TriageAction::Undo {
                decision_id: dec_prim,
            })
            .expect("undo manual primary");

        let dec_split = engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: primary_cid.clone(),
            })
            .expect("split group");
        assert_core_invariants(engine, seed, "post-split", &wl.forbidden_auto_pairs);

        engine
            .apply_triage_action(TriageAction::Undo {
                decision_id: dec_split,
            })
            .expect("undo split");
        assert_core_invariants(engine, seed, "post-undo-split", &wl.forbidden_auto_pairs);
    }

    // Exercise KeepSeparate or Merge + Undo on the containment cooldown pair.
    let cool_keys = vec![wl.distractors[0].key.clone(), wl.distractors[1].key.clone()];
    if seed % 2 == 0 {
        let dec_sep = engine
            .apply_triage_action(TriageAction::KeepSeparate { keys: cool_keys })
            .expect("keep separate cooldown");
        assert_core_invariants(engine, seed, "post-keep-separate", &wl.forbidden_auto_pairs);
        if seed % 4 == 0 {
            engine
                .apply_triage_action(TriageAction::Undo {
                    decision_id: dec_sep,
                })
                .expect("undo keep separate");
        }
    } else {
        let dec_merge = engine
            .apply_triage_action(TriageAction::Merge {
                keys: cool_keys,
                manual_primary: None,
            })
            .expect("manual merge cooldown");
        assert_core_invariants(engine, seed, "post-manual-merge", &wl.forbidden_auto_pairs);
        engine
            .apply_triage_action(TriageAction::Undo {
                decision_id: dec_merge,
            })
            .expect("undo manual merge");
    }

    // 8. Passive & sleep ingestion + HR prefix deletion + step conservation check.
    for sample in &wl.passive_samples {
        engine
            .upsert_passive_sample(sample.clone())
            .expect("upsert passive");
    }
    for sess in &wl.sleep_sessions {
        engine
            .upsert_sleep_session(sess.clone())
            .expect("upsert sleep");
    }
    assert_core_invariants(engine, seed, "post-passive-sleep", &wl.forbidden_auto_pairs);

    // Check exact integer step conservation when watch-alpha wins its entire 10m window
    // (tested directly via reconcile_passive_intervals under single primary watch policy).
    let mut single_watch_policy = engine.state_snapshot().policy.clone();
    single_watch_policy.versions.truncate(1);
    let step_slices = reconcile_passive_intervals(&wl.passive_samples[0..2], &single_watch_policy);
    let expected_steps = wl.passive_samples[0].value.as_f64() as i64;
    let actual_steps: i64 = step_slices.iter().filter_map(|s| s.int_value).sum();
    assert_eq!(
        actual_steps, expected_steps,
        "seed {seed}: integer step conservation violated"
    );

    // Sleep check: 2 overlapping night sessions collapse to 1 + separate afternoon nap = 2 entries.
    let sleep_entries =
        reconcile_sleep_sessions(&wl.sleep_sessions, &engine.state_snapshot().policy);
    assert_eq!(
        sleep_entries.len(),
        2,
        "seed {seed}: expected 2 sleep entries"
    );

    // Prefix delete HR children & ensure late child cannot resurrect.
    let deleted_hr = engine
        .delete_passive_by_prefix(
            Ecosystem::AppleHealth,
            format!("s{seed}-hr"),
            wl.policy_t2 + 60 * MINUTE_MS,
        )
        .expect("delete hr prefix");
    assert_eq!(deleted_hr, 2);
    let late_hr = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, format!("s{seed}-hr:9")),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: wl.policy_t2,
        end_ms: wl.policy_t2 + MINUTE_MS,
        value: PassiveSampleValue::Float(135.0),
        attribution: wl.passive_samples[3].attribution.clone(),
    };
    assert_eq!(
        engine
            .upsert_passive_sample(late_hr)
            .expect("blocked late hr"),
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );

    // 9. Partial and full deletion of primary group + delayed retry & orphaned review check.
    let del_ts = wl.policy_t2 + 2 * 60 * MINUTE_MS;
    for (idx, member) in wl.primary_group.iter().enumerate() {
        let is_last = idx + 1 == wl.primary_group.len();
        let outcome = engine
            .delete_source_record(&member.key, del_ts + idx as i64, 10)
            .expect("delete group member");
        if is_last {
            match outcome {
                DeleteOutcome::CanonicalRemoved {
                    canonical_id,
                    orphaned_review_ids,
                } => {
                    assert_eq!(canonical_id, primary_cid);
                    assert_eq!(orphaned_review_ids, vec![format!("dst-rev-{seed}")]);
                }
                other => panic!("seed {seed}: expected CanonicalRemoved, got {other:?}"),
            }
        } else {
            match outcome {
                DeleteOutcome::GroupRecomputed { canonical_id, .. } => {
                    assert_eq!(canonical_id, primary_cid);
                }
                other => panic!("seed {seed}: expected GroupRecomputed, got {other:?}"),
            }
        }
        assert_core_invariants(engine, seed, "post-delete", &wl.forbidden_auto_pairs);
    }

    // Delayed retry & late GPS attach on deleted primary_group[0] must be blocked by tombstone.
    let mut delayed = wl.primary_group[0].clone();
    delayed.revision = 99;
    assert_eq!(
        engine.upsert_record(delayed).expect("delayed retry"),
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );
    assert_eq!(
        engine
            .attach_late_data(
                &wl.primary_group[0].key,
                LateDataPatch {
                    gps_route_completed: Some(true),
                    gps_route_consent: Some(true),
                    gps_route_points: Some(120),
                    gps_route_revision: Some(99),
                    gps_route_hash: Some(format!("dead-gps-{seed}")),
                    ..LateDataPatch::default()
                },
            )
            .expect_err("late route on tombstoned record must fail"),
        DedupeError::BlockedByTombstone(wl.primary_group[0].key.clone())
    );

    // Orphaned review retained and resolvable.
    assert_eq!(engine.orphaned_reviews().len(), 1);
    assert_eq!(
        engine.orphaned_reviews()[0].status,
        OrphanedReviewStatus::PromptKeepOrDelete
    );
    engine
        .resolve_orphaned_review(&format!("dst-rev-{seed}"), seed % 2 == 0)
        .expect("resolve orphaned review");
    assert_core_invariants(engine, seed, "end-of-seed", &wl.forbidden_auto_pairs);
}

#[cfg(feature = "sqlite")]
fn run_seed_with_sqlite_restart(seed: u64, rng: &mut SplitMix64, wl: &SeedWorkload) {
    let dir = tempfile::tempdir().expect("tempdir for dst sqlite");
    let db_path = dir.path().join(format!("dst_{seed}.sqlite"));

    let (snap_before, canonicals_before, triage_before, passive_before, sleep_before) = {
        let store = SqliteStore::open(&db_path).expect("open sqlite");
        let mut engine = DedupeEngine::new(store).expect("engine init");
        run_seed_on_engine(&mut engine, seed, rng, wl);
        (
            engine.state_snapshot().clone(),
            engine.canonical_workouts().to_vec(),
            engine.triage_items().to_vec(),
            engine.reconcile_passive(),
            engine.reconcile_sleep(),
        )
    };

    // Reopen from disk and verify exact durability (Invariant 7).
    let store = SqliteStore::open(&db_path).expect("reopen sqlite");
    let mut reloaded = DedupeEngine::new(store).expect("reload engine");
    assert_eq!(
        reloaded.state_snapshot(),
        &snap_before,
        "seed {seed}: SQLite restart snapshot mismatch"
    );
    assert_eq!(
        reloaded.canonical_workouts(),
        canonicals_before.as_slice(),
        "seed {seed}: SQLite restart canonical workouts mismatch"
    );
    assert_eq!(
        reloaded.triage_items(),
        triage_before.as_slice(),
        "seed {seed}: SQLite restart triage items mismatch"
    );
    assert_eq!(
        reloaded.reconcile_passive(),
        passive_before,
        "seed {seed}: SQLite restart passive reconciliation mismatch"
    );
    assert_eq!(
        reloaded.reconcile_sleep(),
        sleep_before,
        "seed {seed}: SQLite restart sleep reconciliation mismatch"
    );

    // Post-restart tombstone verification.
    let mut zombie = wl.primary_group[0].clone();
    zombie.revision = 100;
    assert_eq!(
        reloaded.upsert_record(zombie).expect("post-restart retry"),
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );
    assert!(matches!(
        reloaded.attach_late_data(
            &wl.primary_group[0].key,
            LateDataPatch {
                gps_route_completed: Some(true),
                gps_route_consent: Some(true),
                gps_route_points: Some(100),
                gps_route_revision: Some(100),
                gps_route_hash: Some(format!("post-restart-dead-{seed}")),
                ..LateDataPatch::default()
            }
        ),
        Err(DedupeError::BlockedByTombstone(_))
    ));
}

fn parse_args() -> (u64, Option<u64>) {
    let mut seeds: u64 = 2_000;
    let mut single_seed: Option<u64> = None;
    let mut args = env::args().skip(1);
    while let Some(arg) = args.next() {
        if arg == "--seeds" {
            if let Some(val) = args.next() {
                seeds = val.parse().expect("valid integer after --seeds");
            }
        } else if let Some(val) = arg.strip_prefix("--seeds=") {
            seeds = val.parse().expect("valid integer after --seeds=");
        } else if arg == "--seed" {
            if let Some(val) = args.next() {
                single_seed = Some(val.parse().expect("valid integer after --seed"));
            }
        } else if let Some(val) = arg.strip_prefix("--seed=") {
            single_seed = Some(val.parse().expect("valid integer after --seed="));
        }
    }
    (seeds, single_seed)
}

fn main() {
    let (seeds, single_seed) = parse_args();
    let started = Instant::now();
    #[cfg_attr(not(feature = "sqlite"), allow(unused_mut))]
    let mut sqlite_checks: u64 = 0;

    let range: Vec<u64> = if let Some(s) = single_seed {
        vec![s]
    } else {
        (0..seeds).collect()
    };

    for seed in range {
        let mut rng = SplitMix64::new(seed);
        let wl = build_seed_workload(seed, &mut rng);

        #[cfg(feature = "sqlite")]
        if seed % 50 == 0 || single_seed.is_some() {
            run_seed_with_sqlite_restart(seed, &mut rng, &wl);
            sqlite_checks += 1;
            continue;
        }

        let mut engine = DedupeEngine::new(MemoryStore::new()).expect("memory engine init");
        run_seed_on_engine(&mut engine, seed, &mut rng, &wl);
    }

    let elapsed = started.elapsed();
    let count = if single_seed.is_some() { 1 } else { seeds };
    println!(
        "DST passed: {count} seeds ({sqlite_checks} SQLite restart checks) in {:.2}s — all 7 invariants verified.",
        elapsed.as_secs_f64()
    );
}

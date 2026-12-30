use crate::types::{
    AttributedValue, CanonicalWorkout, CanonicalWorkoutId, DevicePriorityPolicy, Ecosystem,
    LoggedSet, RecordKey, RichnessBreakdown, SourceWorkoutRecord, WorkoutReview,
};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};

#[inline]
fn is_valid_pos(opt: Option<f64>) -> bool {
    opt.is_some_and(|v| v.is_finite() && v > 0.0)
}

#[inline]
fn valid_pos(opt: Option<f64>) -> Option<f64> {
    opt.filter(|v| v.is_finite() && *v > 0.0)
}

fn is_policy_primary_watch(
    record: &SourceWorkoutRecord,
    policy_primary_watch: Option<&str>,
) -> bool {
    if !record.attribution.device_kind.is_watch_or_wearable() {
        return false;
    }
    let Some(policy_id) = policy_primary_watch
        .map(str::trim)
        .filter(|s| !s.is_empty())
    else {
        return false;
    };
    let Some(device_id) = record
        .attribution
        .device_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    else {
        return false;
    };
    device_id == policy_id
}

fn gap_fill<T, F>(sorted: &[&SourceWorkoutRecord], extract: F) -> Option<AttributedValue<T>>
where
    F: Fn(&SourceWorkoutRecord) -> Option<T>,
{
    sorted.iter().find_map(|member| {
        extract(member).map(|value| AttributedValue {
            value,
            source_key: member.key.clone(),
            source_label: member.attribution.display_label(),
        })
    })
}

/// Computes the fixed richness score breakdown for a source workout record.
pub fn score_record(record: &SourceWorkoutRecord) -> RichnessBreakdown {
    let hearth_fit_sets_pts = if record.key.ecosystem == Ecosystem::HearthFit
        && record
            .hearth_fit
            .as_ref()
            .is_some_and(|hf| !hf.completed_sets.is_empty())
    {
        5
    } else {
        0
    };

    let hr_series_pts = if record.metrics.hr_series_count > 0 {
        3
    } else {
        0
    };

    let hr_summary_pts = if hr_series_pts == 0
        && (is_valid_pos(record.metrics.avg_hr_bpm) || is_valid_pos(record.metrics.max_hr_bpm))
    {
        1
    } else {
        0
    };

    let gps_route_pts = if record.metrics.gps_route_completed
        && record.metrics.gps_route_consent
        && record.metrics.gps_route_points > 0
    {
        4
    } else {
        0
    };

    let distance_pts = if is_valid_pos(record.metrics.distance_meters) {
        2
    } else {
        0
    };

    let active_energy_pts = if is_valid_pos(record.metrics.active_energy_kcal) {
        1
    } else {
        0
    };

    let extras_pts = if record.metrics.has_splits
        || record.metrics.has_pause_intervals
        || record.metrics.has_elevation
        || is_valid_pos(record.metrics.elevation_gain_meters)
    {
        1
    } else {
        0
    };

    let total = hearth_fit_sets_pts
        + hr_series_pts
        + hr_summary_pts
        + gps_route_pts
        + distance_pts
        + active_energy_pts
        + extras_pts;

    RichnessBreakdown {
        hearth_fit_sets_pts,
        hr_series_pts,
        hr_summary_pts,
        gps_route_pts,
        distance_pts,
        active_energy_pts,
        extras_pts,
        total,
    }
}

/// Strict total-order comparator for choosing primary and gap-fill priority within a group.
/// Returns `Ordering::Less` when `a` outranks `b` so sorting ascending places the primary first.
pub fn compare_member_priority(
    a: &SourceWorkoutRecord,
    b: &SourceWorkoutRecord,
    manual_primary: Option<&RecordKey>,
    policy_primary_watch: Option<&str>,
) -> Ordering {
    let a_manual = manual_primary == Some(&a.key);
    let b_manual = manual_primary == Some(&b.key);
    let manual_ord = b_manual.cmp(&a_manual);
    if manual_ord != Ordering::Equal {
        return manual_ord;
    }

    let score_ord = score_record(b).total.cmp(&score_record(a).total);
    if score_ord != Ordering::Equal {
        return score_ord;
    }

    let a_watch = a.attribution.device_kind.is_watch_or_wearable();
    let b_watch = b.attribution.device_kind.is_watch_or_wearable();
    let watch_ord = b_watch.cmp(&a_watch);
    if watch_ord != Ordering::Equal {
        return watch_ord;
    }

    let a_policy_watch = is_policy_primary_watch(a, policy_primary_watch);
    let b_policy_watch = is_policy_primary_watch(b, policy_primary_watch);
    let policy_ord = b_policy_watch.cmp(&a_policy_watch);
    if policy_ord != Ordering::Equal {
        return policy_ord;
    }

    let start_ord = a.start_ms.cmp(&b.start_ms);
    if start_ord != Ordering::Equal {
        return start_ord;
    }

    a.key.stable_key().cmp(&b.key.stable_key())
}

/// Resolves a group of source records into a single `CanonicalWorkout` view with
/// primary selection, attributed field-level gap fill, and attached sets/reviews.
pub fn resolve_group_view(
    id: CanonicalWorkoutId,
    members: &[&SourceWorkoutRecord],
    manual_primary: Option<&RecordKey>,
    is_manual_group: bool,
    possible_duplicate: bool,
    policy: &DevicePriorityPolicy,
    reviews: Vec<WorkoutReview>,
) -> CanonicalWorkout {
    assert!(
        !members.is_empty(),
        "resolve_group_view requires at least one source record"
    );

    let min_start_ms = members
        .iter()
        .map(|m| m.start_ms)
        .min()
        .expect("members is non-empty");
    let policy_primary_watch = policy.primary_watch_at(min_start_ms);

    let mut sorted: Vec<&SourceWorkoutRecord> = members.to_vec();
    sorted.sort_by(|a, b| compare_member_priority(a, b, manual_primary, policy_primary_watch));

    let primary = sorted[0];
    let richness_breakdown = score_record(primary);

    let source_keys: Vec<RecordKey> = sorted
        .iter()
        .map(|m| m.key.clone())
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect();

    let healthkit_uuids: Vec<String> = sorted
        .iter()
        .filter_map(|m| m.effective_healthkit_uuid().map(str::to_string))
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect();

    let distance_meters = gap_fill(&sorted, |m| valid_pos(m.metrics.distance_meters));
    let active_energy_kcal = gap_fill(&sorted, |m| valid_pos(m.metrics.active_energy_kcal));
    let avg_hr_bpm = gap_fill(&sorted, |m| valid_pos(m.metrics.avg_hr_bpm));
    let max_hr_bpm = gap_fill(&sorted, |m| valid_pos(m.metrics.max_hr_bpm));
    let hr_series_count = gap_fill(&sorted, |m| {
        (m.metrics.hr_series_count > 0).then_some(m.metrics.hr_series_count)
    });
    let gps_route_points = gap_fill(&sorted, |m| {
        (m.metrics.gps_route_completed
            && m.metrics.gps_route_consent
            && m.metrics.gps_route_points > 0)
            .then_some(m.metrics.gps_route_points)
    });
    let elevation_gain_meters = gap_fill(&sorted, |m| valid_pos(m.metrics.elevation_gain_meters));
    let has_splits = gap_fill(&sorted, |m| m.metrics.has_splits.then_some(true));
    let has_pause_intervals = gap_fill(&sorted, |m| m.metrics.has_pause_intervals.then_some(true));

    let mut sets_by_id: BTreeMap<String, LoggedSet> = BTreeMap::new();
    for member in &sorted {
        if member.key.ecosystem == Ecosystem::HearthFit {
            if let Some(hf) = &member.hearth_fit {
                for set in &hf.completed_sets {
                    sets_by_id
                        .entry(set.set_id.clone())
                        .or_insert_with(|| set.clone());
                }
            }
        }
    }
    let attached_sets: Vec<LoggedSet> = sets_by_id.into_values().collect();

    let mut reviews_by_id: BTreeMap<String, WorkoutReview> = BTreeMap::new();
    for review in reviews {
        reviews_by_id
            .entry(review.review_id.clone())
            .or_insert(review);
    }
    let attached_reviews: Vec<WorkoutReview> = reviews_by_id.into_values().collect();

    CanonicalWorkout {
        id,
        primary_key: primary.key.clone(),
        primary_source_label: primary.attribution.display_label(),
        source_keys,
        healthkit_uuids,
        title: primary.title.clone(),
        subtype: primary.subtype,
        start_ms: primary.start_ms,
        end_ms: primary.end_ms,
        duration_ms: primary.duration_ms(),
        is_manual_group,
        manual_primary: manual_primary.cloned(),
        possible_duplicate,
        richness_breakdown,
        distance_meters,
        active_energy_kcal,
        avg_hr_bpm,
        max_hr_bpm,
        hr_series_count,
        gps_route_points,
        elevation_gain_meters,
        has_splits,
        has_pause_intervals,
        attached_sets,
        attached_reviews,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::{
        DeviceKind, HearthFitSessionMeta, SourceAttribution, WorkoutMetrics, WorkoutSubtype,
    };

    const BASE_START_MS: i64 = 1_750_000_000_000;
    const BASE_END_MS: i64 = BASE_START_MS + 3_600_000;

    fn make_record(
        ecosystem: Ecosystem,
        id: &str,
        app: Option<&str>,
        device_id: Option<&str>,
        device_kind: DeviceKind,
        subtype: WorkoutSubtype,
    ) -> SourceWorkoutRecord {
        SourceWorkoutRecord {
            key: RecordKey::new(ecosystem, id),
            revision: 1,
            title: Some(format!("Workout {id}")),
            subtype,
            start_ms: BASE_START_MS,
            end_ms: BASE_END_MS,
            tz_offset_minutes: Some(0),
            attribution: SourceAttribution::new(
                ecosystem,
                app.map(str::to_string),
                device_id.map(str::to_string),
                device_kind,
            ),
            metrics: WorkoutMetrics::default(),
            hearth_fit: None,
            healthkit_uuid: None,
            contains_new_user_edit: false,
        }
    }

    fn make_set(set_id: &str, exercise: &str) -> LoggedSet {
        LoggedSet {
            set_id: set_id.to_string(),
            exercise: exercise.to_string(),
            reps: 8,
            weight_kg: Some(60.0),
        }
    }

    fn make_review(review_id: &str, notes: &str) -> WorkoutReview {
        WorkoutReview {
            review_id: review_id.to_string(),
            linked_canonical_id: Some(CanonicalWorkoutId("canon-1".to_string())),
            linked_healthkit_uuid: None,
            effort: Some(4),
            focus: Some("steady".to_string()),
            notes: Some(notes.to_string()),
        }
    }

    fn permutations<T: Clone>(items: &[T]) -> Vec<Vec<T>> {
        if items.len() <= 1 {
            return vec![items.to_vec()];
        }
        let mut result = Vec::new();
        for i in 0..items.len() {
            let mut rest = items.to_vec();
            let head = rest.remove(i);
            for mut tail in permutations(&rest) {
                let mut perm = Vec::with_capacity(items.len());
                perm.push(head.clone());
                perm.append(&mut tail);
                result.push(perm);
            }
        }
        result
    }

    #[test]
    fn score_empty_and_invalid_numeric_fields_yield_zero() {
        let mut rec = make_record(
            Ecosystem::AppleHealth,
            "invalid-1",
            Some("Tracker"),
            Some("watch-a"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        rec.metrics = WorkoutMetrics {
            hr_series_count: 0,
            avg_hr_bpm: Some(0.0),
            max_hr_bpm: Some(-120.0),
            gps_route_completed: true,
            gps_route_consent: false,
            gps_route_points: 100,
            gps_route_revision: 1,
            gps_route_hash: None,
            distance_meters: Some(f64::NAN),
            active_energy_kcal: Some(f64::INFINITY),
            total_energy_kcal: Some(500.0),
            has_splits: false,
            has_elevation: false,
            elevation_gain_meters: Some(f64::NEG_INFINITY),
            has_pause_intervals: false,
        };
        rec.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "hf-empty".to_string(),
            completed_sets: vec![],
            is_core_only: false,
        });

        let bd = score_record(&rec);
        assert_eq!(bd, RichnessBreakdown::default());
        assert_eq!(bd.total, 0);
    }

    #[test]
    fn score_criterion_18a_strength_hearth_fit_sets_beats_watch_hr_and_energy() {
        let mut hf = make_record(
            Ecosystem::HearthFit,
            "hf-str-1",
            Some("Hearth Fit"),
            Some("phone-1"),
            DeviceKind::Phone,
            WorkoutSubtype::TraditionalStrength,
        );
        hf.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "sess-1".to_string(),
            completed_sets: vec![make_set("s1", "Bench Press")],
            is_core_only: false,
        });

        let mut watch = make_record(
            Ecosystem::AppleHealth,
            "ah-watch-1",
            Some("Workout"),
            Some("watch-1"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::TraditionalStrength,
        );
        watch.metrics.hr_series_count = 120;
        watch.metrics.active_energy_kcal = Some(280.0);

        let hf_score = score_record(&hf);
        let watch_score = score_record(&watch);
        assert_eq!(hf_score.hearth_fit_sets_pts, 5);
        assert_eq!(hf_score.total, 5);
        assert_eq!(watch_score.hr_series_pts, 3);
        assert_eq!(watch_score.active_energy_pts, 1);
        assert_eq!(watch_score.total, 4);

        let view = resolve_group_view(
            CanonicalWorkoutId("canon-18a".to_string()),
            &[&watch, &hf],
            None,
            false,
            false,
            &DevicePriorityPolicy::new(),
            vec![],
        );
        assert_eq!(view.primary_key, hf.key);
        assert_eq!(view.attached_sets.len(), 1);
    }

    #[test]
    fn score_criterion_18b_strength_tie_watch_wins_and_keeps_hearth_fit_sets() {
        let mut hf = make_record(
            Ecosystem::HearthFit,
            "hf-str-2",
            Some("Hearth Fit"),
            Some("phone-1"),
            DeviceKind::Phone,
            WorkoutSubtype::TraditionalStrength,
        );
        hf.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "sess-2".to_string(),
            completed_sets: vec![make_set("s1", "Squat"), make_set("s2", "Deadlift")],
            is_core_only: false,
        });

        let mut watch = make_record(
            Ecosystem::AppleHealth,
            "ah-watch-2",
            Some("Workout"),
            Some("watch-1"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::TraditionalStrength,
        );
        watch.metrics.hr_series_count = 200;
        watch.metrics.active_energy_kcal = Some(310.0);
        watch.metrics.has_pause_intervals = true;

        assert_eq!(score_record(&hf).total, 5);
        assert_eq!(score_record(&watch).total, 5);

        let view = resolve_group_view(
            CanonicalWorkoutId("canon-18b".to_string()),
            &[&hf, &watch],
            None,
            false,
            false,
            &DevicePriorityPolicy::new(),
            vec![],
        );
        assert_eq!(view.primary_key, watch.key);
        assert_eq!(view.richness_breakdown.total, 5);
        assert_eq!(view.attached_sets.len(), 2);
        assert_eq!(view.attached_sets[0].set_id, "s1");
        assert_eq!(view.attached_sets[1].set_id, "s2");
    }

    #[test]
    fn score_criterion_18c_indoor_cardio_equipment_beats_phone() {
        let mut equip = make_record(
            Ecosystem::HealthConnect,
            "equip-ride",
            Some("CycleApp"),
            Some("trainer-1"),
            DeviceKind::ConnectedEquipment,
            WorkoutSubtype::CyclingIndoor,
        );
        equip.metrics.hr_series_count = 180;
        equip.metrics.distance_meters = Some(15_000.0);
        equip.metrics.active_energy_kcal = Some(420.0);

        let mut phone = make_record(
            Ecosystem::HealthConnect,
            "phone-ride",
            Some("PhoneFit"),
            Some("phone-a"),
            DeviceKind::Phone,
            WorkoutSubtype::CyclingIndoor,
        );
        phone.metrics.distance_meters = Some(14_900.0);
        phone.metrics.active_energy_kcal = Some(410.0);

        assert_eq!(score_record(&equip).total, 6);
        assert_eq!(score_record(&phone).total, 3);
        assert_eq!(
            compare_member_priority(&equip, &phone, None, None),
            Ordering::Less
        );
    }

    #[test]
    fn score_criterion_18d_outdoor_cardio_watch_beats_phone() {
        let mut watch = make_record(
            Ecosystem::AppleHealth,
            "watch-run",
            Some("Workout"),
            Some("watch-a"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        watch.metrics.hr_series_count = 360;
        watch.metrics.gps_route_completed = true;
        watch.metrics.gps_route_consent = true;
        watch.metrics.gps_route_points = 180;

        let mut phone = make_record(
            Ecosystem::AppleHealth,
            "phone-run",
            Some("RunTracker"),
            Some("phone-a"),
            DeviceKind::Phone,
            WorkoutSubtype::RunningOutdoor,
        );
        phone.metrics.gps_route_completed = true;
        phone.metrics.gps_route_consent = true;
        phone.metrics.gps_route_points = 150;
        phone.metrics.distance_meters = Some(5_000.0);

        assert_eq!(score_record(&watch).total, 7);
        assert_eq!(score_record(&phone).total, 6);
        assert_eq!(
            compare_member_priority(&watch, &phone, None, None),
            Ordering::Less
        );
    }

    #[test]
    fn score_criterion_18e_hr_exclusion_gps_gates_extras_cap_and_total_energy_exclusion() {
        // HR series suppresses hr_summary_pts even when avg & max are present.
        let mut rec = make_record(
            Ecosystem::AppleHealth,
            "hr-both",
            None,
            None,
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        rec.metrics.hr_series_count = 10;
        rec.metrics.avg_hr_bpm = Some(150.0);
        rec.metrics.max_hr_bpm = Some(180.0);
        let bd = score_record(&rec);
        assert_eq!(bd.hr_series_pts, 3);
        assert_eq!(bd.hr_summary_pts, 0);
        assert_eq!(bd.total, 3);

        // HR summary alone gives 1 pt for avg only, max only, or both.
        rec.metrics.hr_series_count = 0;
        assert_eq!(score_record(&rec).hr_summary_pts, 1);
        rec.metrics.max_hr_bpm = None;
        assert_eq!(score_record(&rec).hr_summary_pts, 1);
        rec.metrics.avg_hr_bpm = None;
        rec.metrics.max_hr_bpm = Some(175.0);
        assert_eq!(score_record(&rec).hr_summary_pts, 1);

        // GPS requires all 3: completed, consent, points > 0.
        let mut gps = make_record(
            Ecosystem::AppleHealth,
            "gps-check",
            None,
            None,
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        gps.metrics.gps_route_completed = false;
        gps.metrics.gps_route_consent = true;
        gps.metrics.gps_route_points = 50;
        assert_eq!(score_record(&gps).gps_route_pts, 0);

        gps.metrics.gps_route_completed = true;
        gps.metrics.gps_route_consent = false;
        assert_eq!(score_record(&gps).gps_route_pts, 0);

        gps.metrics.gps_route_consent = true;
        gps.metrics.gps_route_points = 0;
        assert_eq!(score_record(&gps).gps_route_pts, 0);

        gps.metrics.gps_route_points = 1;
        assert_eq!(score_record(&gps).gps_route_pts, 4);

        // total_energy_kcal alone contributes 0 and never substitutes for active_energy_kcal.
        let mut energy = make_record(
            Ecosystem::HealthConnect,
            "energy-check",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::Walking,
        );
        energy.metrics.total_energy_kcal = Some(600.0);
        assert_eq!(score_record(&energy).active_energy_pts, 0);
        assert_eq!(score_record(&energy).total, 0);

        // Extras cap at 1 even when all 4 flags/fields are set; each alone gives 1.
        let base_extras = make_record(
            Ecosystem::AppleHealth,
            "extras-check",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::Hiking,
        );
        for variant in 0..5 {
            let mut r = base_extras.clone();
            match variant {
                0 => r.metrics.has_splits = true,
                1 => r.metrics.has_pause_intervals = true,
                2 => r.metrics.has_elevation = true,
                3 => r.metrics.elevation_gain_meters = Some(120.5),
                4 => {
                    r.metrics.has_splits = true;
                    r.metrics.has_pause_intervals = true;
                    r.metrics.has_elevation = true;
                    r.metrics.elevation_gain_meters = Some(120.5);
                }
                _ => unreachable!(),
            }
            assert_eq!(score_record(&r).extras_pts, 1);
            assert_eq!(score_record(&r).total, 1);
        }

        // Maximum possible score across all 7 fields is 16 (hr_summary_pts is 0 when hr_series_pts is 3).
        let mut maxed = make_record(
            Ecosystem::HearthFit,
            "max-rec",
            Some("Hearth Fit"),
            Some("watch-1"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::CrossTraining,
        );
        maxed.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "s-max".to_string(),
            completed_sets: vec![make_set("s1", "Row")],
            is_core_only: false,
        });
        maxed.metrics = WorkoutMetrics {
            hr_series_count: 100,
            avg_hr_bpm: Some(140.0),
            max_hr_bpm: Some(170.0),
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 200,
            gps_route_revision: 1,
            gps_route_hash: None,
            distance_meters: Some(3_000.0),
            active_energy_kcal: Some(250.0),
            total_energy_kcal: Some(320.0),
            has_splits: true,
            has_elevation: true,
            elevation_gain_meters: Some(50.0),
            has_pause_intervals: true,
        };
        let max_bd = score_record(&maxed);
        assert_eq!(max_bd.total, 16);
    }

    #[test]
    fn tie_breaker_criterion_19_exact_priority_order() {
        // 1. Manual primary overrides lower richness and non-watch device.
        let mut poor_phone = make_record(
            Ecosystem::HealthConnect,
            "z-poor",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::RunningOutdoor,
        );
        poor_phone.start_ms = BASE_START_MS + 60_000;

        let mut rich_watch = make_record(
            Ecosystem::AppleHealth,
            "a-rich",
            None,
            Some("watch-primary"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        rich_watch.metrics.hr_series_count = 100;
        rich_watch.metrics.gps_route_completed = true;
        rich_watch.metrics.gps_route_consent = true;
        rich_watch.metrics.gps_route_points = 100;

        assert_eq!(
            compare_member_priority(
                &poor_phone,
                &rich_watch,
                Some(&poor_phone.key),
                Some("watch-primary")
            ),
            Ordering::Less
        );

        // 2. Higher richness beats watch/policy/earlier start/smaller key.
        let mut rich_phone = make_record(
            Ecosystem::HealthConnect,
            "z-rich-phone",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::RunningOutdoor,
        );
        rich_phone.metrics.distance_meters = Some(5_000.0);
        rich_phone.metrics.active_energy_kcal = Some(300.0); // 3 pts

        let mut poor_watch = make_record(
            Ecosystem::AppleHealth,
            "a-poor-watch",
            None,
            Some("watch-primary"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        poor_watch.metrics.active_energy_kcal = Some(300.0); // 1 pt
        assert_eq!(
            compare_member_priority(&rich_phone, &poor_watch, None, Some("watch-primary")),
            Ordering::Less
        );

        // 3. Watch beats Phone, ConnectedEquipment, and Unknown at equal richness.
        let watch_tied = make_record(
            Ecosystem::HealthConnect,
            "z-watch",
            None,
            Some("watch-other"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningIndoor,
        );
        let phone_tied = make_record(
            Ecosystem::AppleHealth,
            "a-phone",
            None,
            Some("watch-primary"), // non-watch must not get policy boost
            DeviceKind::Phone,
            WorkoutSubtype::RunningIndoor,
        );
        let equip_tied = make_record(
            Ecosystem::AppleHealth,
            "b-equip",
            None,
            Some("watch-primary"),
            DeviceKind::ConnectedEquipment,
            WorkoutSubtype::RunningIndoor,
        );
        let unknown_tied = make_record(
            Ecosystem::AppleHealth,
            "c-unknown",
            None,
            Some("watch-primary"),
            DeviceKind::Unknown,
            WorkoutSubtype::RunningIndoor,
        );
        for non_watch in [&phone_tied, &equip_tied, &unknown_tied] {
            assert_eq!(
                compare_member_priority(&watch_tied, non_watch, None, Some("watch-primary")),
                Ordering::Less
            );
        }

        // Phone, ConnectedEquipment, and Unknown share the lower tier -> fall through to start_ms / stable_key.
        let mut equip_earlier = equip_tied.clone();
        equip_earlier.start_ms = BASE_START_MS - 1_000;
        assert_eq!(
            compare_member_priority(&equip_earlier, &phone_tied, None, Some("watch-primary")),
            Ordering::Less
        );
        let mut unknown_earlier = unknown_tied.clone();
        unknown_earlier.start_ms = BASE_START_MS - 2_000;
        assert_eq!(
            compare_member_priority(
                &unknown_earlier,
                &equip_earlier,
                None,
                Some("watch-primary")
            ),
            Ordering::Less
        );

        // 4. Policy primary watch beats secondary watch (with trimmed comparison).
        let mut secondary_watch = make_record(
            Ecosystem::AppleHealth,
            "a-sec",
            None,
            Some("watch-secondary"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        secondary_watch.start_ms = BASE_START_MS - 5_000;

        let mut primary_watch = make_record(
            Ecosystem::HealthConnect,
            "z-pri",
            None,
            Some("  watch-primary  "),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        primary_watch.start_ms = BASE_START_MS + 5_000;

        assert_eq!(
            compare_member_priority(
                &primary_watch,
                &secondary_watch,
                None,
                Some("watch-primary")
            ),
            Ordering::Less
        );

        // Whitespace-only policy watch ID does not match whitespace-only device ID.
        let mut blank_watch = primary_watch.clone();
        blank_watch.attribution.device_id = Some("   ".to_string());
        assert_eq!(
            compare_member_priority(&secondary_watch, &blank_watch, None, Some("   ")),
            Ordering::Less
        );

        // 5. Earlier start_ms breaks ties when watch/policy tier is equal.
        assert_eq!(
            compare_member_priority(&secondary_watch, &primary_watch, None, None),
            Ordering::Less
        );

        // 6. Lexicographically smallest stable_key() breaks final ties.
        let mut key_a = make_record(
            Ecosystem::AppleHealth,
            "id-1",
            None,
            Some("watch-a"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        let mut key_b = make_record(
            Ecosystem::AppleHealth,
            "id-2",
            None,
            Some("watch-b"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        key_a.start_ms = BASE_START_MS;
        key_b.start_ms = BASE_START_MS;
        assert_eq!(
            compare_member_priority(&key_a, &key_b, None, None),
            Ordering::Less
        );

        // Cross-ecosystem stable_key ordering: "apple_health:z" < "health_connect:a"
        let ah_z = make_record(
            Ecosystem::AppleHealth,
            "z",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::Walking,
        );
        let hc_a = make_record(
            Ecosystem::HealthConnect,
            "a",
            None,
            None,
            DeviceKind::Phone,
            WorkoutSubtype::Walking,
        );
        assert_eq!(
            compare_member_priority(&ah_z, &hc_a, None, None),
            Ordering::Less
        );
    }

    #[test]
    fn gap_fill_criterion_20_attribution_and_no_summing_or_total_energy_fallback() {
        // Primary: Hearth Fit strength session (score 5: sets only) + invalid/zero distance.
        let mut m1 = make_record(
            Ecosystem::HearthFit,
            "hf-1",
            Some("Hearth Fit"),
            Some("phone-local"),
            DeviceKind::Phone,
            WorkoutSubtype::TraditionalStrength,
        );
        m1.title = Some("Morning Lift".to_string());
        m1.metrics.distance_meters = Some(0.0); // invalid, must gap-fill
        m1.metrics.total_energy_kcal = Some(500.0); // must never substitute for active_energy_kcal
        m1.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "s-1".to_string(),
            completed_sets: vec![make_set("set-b", "Press"), make_set("set-a", "Squat")],
            is_core_only: false,
        });

        // Rank 2: Watch with HR series + active_energy (score 4), unconsented GPS (ignored).
        let mut m2 = make_record(
            Ecosystem::AppleHealth,
            "ah-uuid-2",
            Some("Workout"),
            Some("watch-1"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::TraditionalStrength,
        );
        m2.metrics.hr_series_count = 150;
        m2.metrics.avg_hr_bpm = Some(132.0);
        m2.metrics.active_energy_kcal = Some(340.0);
        m2.metrics.gps_route_completed = true;
        m2.metrics.gps_route_consent = false;
        m2.metrics.gps_route_points = 90;

        // Rank 3: Secondary phone with distance + max_hr + active_energy (score 4 -> loses to watch m2).
        let mut m3 = make_record(
            Ecosystem::HealthConnect,
            "hc-3",
            Some("TrackerApp"),
            Some("phone-2"),
            DeviceKind::Phone,
            WorkoutSubtype::TraditionalStrength,
        );
        m3.metrics.distance_meters = Some(1_250.0);
        m3.metrics.avg_hr_bpm = Some(128.0); // m2 already supplies avg_hr_bpm
        m3.metrics.max_hr_bpm = Some(168.0);
        m3.metrics.active_energy_kcal = Some(390.0); // m2 already supplies active_energy_kcal; must NOT sum!
                                                     // Even if an imported record somehow carries hearth_fit metadata, it must never score or create sets.
        m3.hearth_fit = Some(HearthFitSessionMeta {
            session_id: "ignored-imported".to_string(),
            completed_sets: vec![make_set("set-imported", "ShouldNotAppear")],
            is_core_only: false,
        });
        assert_eq!(score_record(&m3).hearth_fit_sets_pts, 0);
        assert_eq!(score_record(&m3).total, 4);

        // Rank 4: Equipment with distance + elevation + splits + pause intervals (score 3).
        let mut m4 = make_record(
            Ecosystem::HealthConnect,
            "hc-4",
            None,
            Some("rig-4"),
            DeviceKind::ConnectedEquipment,
            WorkoutSubtype::TraditionalStrength,
        );
        m4.metrics.elevation_gain_meters = Some(42.5);
        m4.metrics.has_splits = true;
        m4.metrics.has_pause_intervals = true;
        m4.metrics.distance_meters = Some(2_000.0); // m3 already supplies distance; must NOT sum!
        m4.healthkit_uuid = Some("hk-extra-4".to_string());
        assert_eq!(score_record(&m4).total, 3);

        let reviews = vec![
            make_review("rev-2", "Second"),
            make_review("rev-1", "First"),
            make_review("rev-2", "Duplicate"),
        ];

        let view = resolve_group_view(
            CanonicalWorkoutId("canon-20".to_string()),
            &[&m4, &m3, &m2, &m1],
            None,
            false,
            true,
            &DevicePriorityPolicy::new(),
            reviews,
        );

        assert_eq!(view.primary_key, m1.key);
        assert_eq!(view.primary_source_label, "Hearth Fit (phone-local)");
        assert_eq!(view.title.as_deref(), Some("Morning Lift"));
        assert_eq!(view.duration_ms, 3_600_000);
        assert!(view.possible_duplicate);
        assert!(!view.is_manual_group);
        assert_eq!(view.manual_primary, None);

        // Attributed gap-fill checks (exact source_key & source_label, never summed).
        let dist = view.distance_meters.as_ref().unwrap();
        assert_eq!(dist.value, 1_250.0);
        assert_eq!(dist.source_key, m3.key);
        assert_eq!(dist.source_label, "TrackerApp (phone-2)");

        let energy = view.active_energy_kcal.as_ref().unwrap();
        assert_eq!(energy.value, 340.0);
        assert_eq!(energy.source_key, m2.key);
        assert_eq!(energy.source_label, "Workout (watch-1)");

        let avg_hr = view.avg_hr_bpm.as_ref().unwrap();
        assert_eq!(avg_hr.value, 132.0);
        assert_eq!(avg_hr.source_key, m2.key);

        let max_hr = view.max_hr_bpm.as_ref().unwrap();
        assert_eq!(max_hr.value, 168.0);
        assert_eq!(max_hr.source_key, m3.key);

        let hr_series = view.hr_series_count.as_ref().unwrap();
        assert_eq!(hr_series.value, 150);
        assert_eq!(hr_series.source_key, m2.key);

        // Unconsented GPS on m2 must not fill gps_route_points.
        assert_eq!(view.gps_route_points, None);

        let elev = view.elevation_gain_meters.as_ref().unwrap();
        assert_eq!(elev.value, 42.5);
        assert_eq!(elev.source_key, m4.key);
        assert_eq!(elev.source_label, "rig-4");

        let splits = view.has_splits.as_ref().unwrap();
        assert!(splits.value);
        assert_eq!(splits.source_key, m4.key);

        let pauses = view.has_pause_intervals.as_ref().unwrap();
        assert!(pauses.value);
        assert_eq!(pauses.source_key, m4.key);

        // Only Hearth Fit sets attached, deduplicated and sorted by set_id.
        let set_ids: Vec<&str> = view
            .attached_sets
            .iter()
            .map(|s| s.set_id.as_str())
            .collect();
        assert_eq!(set_ids, vec!["set-a", "set-b"]);

        // Reviews deduplicated and sorted by review_id.
        let rev_ids: Vec<&str> = view
            .attached_reviews
            .iter()
            .map(|r| r.review_id.as_str())
            .collect();
        assert_eq!(rev_ids, vec!["rev-1", "rev-2"]);

        // HealthKit UUIDs collected and sorted.
        assert_eq!(
            view.healthkit_uuids,
            vec!["ah-uuid-2".to_string(), "hk-extra-4".to_string()]
        );

        // source_keys sorted deterministically.
        assert_eq!(view.source_keys.len(), 4);
    }

    #[test]
    fn total_energy_never_fills_active_energy_in_group_view() {
        let mut r1 = make_record(
            Ecosystem::AppleHealth,
            "ah-only-total",
            Some("Workout"),
            Some("watch-1"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::Walking,
        );
        r1.metrics.total_energy_kcal = Some(480.0);

        let mut r2 = make_record(
            Ecosystem::HealthConnect,
            "hc-only-total",
            Some("Fit"),
            Some("phone-1"),
            DeviceKind::Phone,
            WorkoutSubtype::Walking,
        );
        r2.metrics.total_energy_kcal = Some(510.0);

        let view = resolve_group_view(
            CanonicalWorkoutId("canon-no-active".to_string()),
            &[&r1, &r2],
            None,
            false,
            false,
            &DevicePriorityPolicy::new(),
            vec![],
        );
        assert_eq!(view.active_energy_kcal, None);
        assert_eq!(view.richness_breakdown.active_energy_pts, 0);
    }

    #[test]
    fn permutation_invariance_three_and_four_sources() {
        // Policy changes between member start times; min(start_ms) guarantees order independence.
        let mut policy = DevicePriorityPolicy::new();
        policy.append_version(BASE_START_MS - 10_000, Some("watch-alpha".to_string()));
        policy.append_version(BASE_START_MS + 1_000, Some("watch-beta".to_string()));

        let mut w_alpha = make_record(
            Ecosystem::AppleHealth,
            "rec-alpha",
            Some("Workout"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        w_alpha.start_ms = BASE_START_MS + 2_000;
        w_alpha.metrics.hr_series_count = 100;
        w_alpha.metrics.active_energy_kcal = Some(300.0); // 4 pts

        let mut w_beta = make_record(
            Ecosystem::HealthConnect,
            "rec-beta",
            Some("RunWatch"),
            Some("watch-beta"),
            DeviceKind::WatchOrWearable,
            WorkoutSubtype::RunningOutdoor,
        );
        w_beta.start_ms = BASE_START_MS; // min start -> policy picks watch-alpha
        w_beta.metrics.gps_route_completed = true;
        w_beta.metrics.gps_route_consent = true;
        w_beta.metrics.gps_route_points = 250; // 4 pts

        let mut phone = make_record(
            Ecosystem::HealthConnect,
            "rec-phone",
            Some("PhoneRun"),
            Some("phone-1"),
            DeviceKind::Phone,
            WorkoutSubtype::RunningOutdoor,
        );
        phone.start_ms = BASE_START_MS + 500;
        phone.metrics.distance_meters = Some(5_050.0);
        phone.metrics.avg_hr_bpm = Some(152.0);
        phone.metrics.has_splits = true; // 4 pts

        let mut equip = make_record(
            Ecosystem::AppleHealth,
            "rec-equip",
            Some("Pod"),
            Some("pod-1"),
            DeviceKind::ConnectedEquipment,
            WorkoutSubtype::RunningOutdoor,
        );
        equip.start_ms = BASE_START_MS + 1_500;
        equip.metrics.max_hr_bpm = Some(179.0);
        equip.metrics.elevation_gain_meters = Some(88.0); // 2 pts

        // All 6 permutations of 3 sources.
        let three = [&w_alpha, &w_beta, &phone];
        let perms3 = permutations(&three);
        assert_eq!(perms3.len(), 6);
        let baseline3 = resolve_group_view(
            CanonicalWorkoutId("canon-p3".to_string()),
            &perms3[0],
            None,
            false,
            false,
            &policy,
            vec![make_review("r1", "solid")],
        );
        assert_eq!(baseline3.primary_key, w_alpha.key);
        for perm in &perms3[1..] {
            let actual = resolve_group_view(
                CanonicalWorkoutId("canon-p3".to_string()),
                perm,
                None,
                false,
                false,
                &policy,
                vec![make_review("r1", "solid")],
            );
            assert_eq!(actual, baseline3);
        }

        // All 24 permutations of 4 sources.
        let four = [&w_alpha, &w_beta, &phone, &equip];
        let perms4 = permutations(&four);
        assert_eq!(perms4.len(), 24);
        let baseline4 = resolve_group_view(
            CanonicalWorkoutId("canon-p4".to_string()),
            &perms4[0],
            None,
            false,
            false,
            &policy,
            vec![make_review("r2", "b"), make_review("r1", "a")],
        );
        assert_eq!(baseline4.primary_key, w_alpha.key);
        assert_eq!(
            baseline4.gps_route_points.as_ref().map(|g| g.value),
            Some(250)
        );
        assert_eq!(
            baseline4.distance_meters.as_ref().map(|d| d.value),
            Some(5_050.0)
        );
        assert_eq!(
            baseline4.elevation_gain_meters.as_ref().map(|e| e.value),
            Some(88.0)
        );
        for perm in &perms4[1..] {
            let actual = resolve_group_view(
                CanonicalWorkoutId("canon-p4".to_string()),
                perm,
                None,
                false,
                false,
                &policy,
                vec![make_review("r1", "a"), make_review("r2", "b")],
            );
            assert_eq!(actual, baseline4);
        }
    }

    #[test]
    fn comparator_is_strict_total_order() {
        let mut records = Vec::new();
        for (idx, (eco, kind, dev, score_hr, start_delta)) in [
            (
                Ecosystem::AppleHealth,
                DeviceKind::WatchOrWearable,
                Some("watch-1"),
                10,
                0,
            ),
            (
                Ecosystem::HealthConnect,
                DeviceKind::WatchOrWearable,
                Some("watch-2"),
                10,
                0,
            ),
            (
                Ecosystem::AppleHealth,
                DeviceKind::Phone,
                Some("watch-1"),
                10,
                -100,
            ),
            (
                Ecosystem::HealthConnect,
                DeviceKind::ConnectedEquipment,
                None,
                10,
                -100,
            ),
            (Ecosystem::HearthFit, DeviceKind::Unknown, None, 0, -500),
        ]
        .into_iter()
        .enumerate()
        {
            let mut r = make_record(
                eco,
                &format!("ord-{idx}"),
                None,
                dev,
                kind,
                WorkoutSubtype::RunningOutdoor,
            );
            r.metrics.hr_series_count = score_hr;
            r.start_ms = BASE_START_MS + start_delta;
            records.push(r);
        }

        for a in &records {
            assert_eq!(
                compare_member_priority(a, a, None, Some("watch-1")),
                Ordering::Equal
            );
            for b in &records {
                let ab = compare_member_priority(a, b, None, Some("watch-1"));
                let ba = compare_member_priority(b, a, None, Some("watch-1"));
                assert_eq!(ab, ba.reverse());
                for c in &records {
                    let bc = compare_member_priority(b, c, None, Some("watch-1"));
                    let ac = compare_member_priority(a, c, None, Some("watch-1"));
                    if ab == Ordering::Less && bc == Ordering::Less {
                        assert_eq!(ac, Ordering::Less);
                    }
                }
            }
        }
    }

    #[test]
    #[should_panic(expected = "at least one source record")]
    fn resolve_group_view_panics_on_empty_members() {
        let _ = resolve_group_view(
            CanonicalWorkoutId("empty".to_string()),
            &[],
            None,
            false,
            false,
            &DevicePriorityPolicy::new(),
            vec![],
        );
    }
}

use chrono::{Duration, FixedOffset, NaiveDate, NaiveDateTime, NaiveTime, TimeZone, Utc};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const DEFAULT_SLEEP_GOAL_HOURS: f64 = 8.0;
pub const BASELINE_WINDOW_DAYS: i64 = 28;
pub const BASELINE_MIN_DAYS: usize = 7;
pub const HISTORY_WINDOW_DAYS: i64 = 7;
pub const DEFAULT_WORKOUT_EFFORT: f64 = 5.0;
pub const HRV_METHOD_RMSSD: &str = "rmssd";
pub const HRV_METHOD_SDNN: &str = "sdnn";

/// Machine-readable readiness missing-component reason codes serialized in
/// `health_summary.readiness.missing_reasons`.
pub const REASON_SLEEP_MISSING: &str = "sleep_missing";
pub const REASON_SLEEP_BASELINE_INSUFFICIENT: &str = "sleep_baseline_insufficient";
pub const REASON_HRV_MISSING: &str = "hrv_missing";
pub const REASON_HRV_BASELINE_INSUFFICIENT: &str = "hrv_baseline_insufficient";
pub const REASON_RHR_MISSING: &str = "rhr_missing";
pub const REASON_RHR_BASELINE_INSUFFICIENT: &str = "rhr_baseline_insufficient";

/// Hardware tier used for HRV and resting heart rate source selection priority.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HealthDeviceKind {
    WatchOrWearable,
    Phone,
    ConnectedEquipment,
    Unknown,
}

impl HealthDeviceKind {
    pub const fn is_watch_or_wearable(&self) -> bool {
        matches!(self, Self::WatchOrWearable)
    }

    pub fn parse_lossy(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "watch" | "watch_or_wearable" | "wearable" => Self::WatchOrWearable,
            "phone" => Self::Phone,
            "connected_equipment" | "equipment" => Self::ConnectedEquipment,
            _ => Self::Unknown,
        }
    }
}

/// Append-only primary watch policy version used for timestamp-accurate source priority.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WatchPriorityPolicyVersion {
    pub version: u64,
    pub effective_from_ms: i64,
    pub primary_watch_device_id: Option<String>,
}

/// Ordered policy history determining which watch was primary at any given timestamp.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct WatchPriorityPolicy {
    pub versions: Vec<WatchPriorityPolicyVersion>,
}

impl WatchPriorityPolicy {
    pub fn new() -> Self {
        Self {
            versions: Vec::new(),
        }
    }

    pub fn append_version(
        &mut self,
        effective_from_ms: i64,
        primary_watch_device_id: Option<String>,
    ) -> u64 {
        let next_version = self.versions.iter().map(|v| v.version).max().unwrap_or(0) + 1;
        self.versions.push(WatchPriorityPolicyVersion {
            version: next_version,
            effective_from_ms,
            primary_watch_device_id,
        });
        next_version
    }

    pub fn active_primary_watch_at(&self, ts_ms: i64) -> Option<&str> {
        self.versions
            .iter()
            .filter(|v| v.effective_from_ms <= ts_ms)
            .max_by_key(|v| (v.effective_from_ms, v.version))
            .and_then(|v| v.primary_watch_device_id.as_deref())
    }
}

/// Configurable parameters for local health summary computation.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HealthSummaryConfig {
    pub sleep_goal_hours: f64,
}

impl Default for HealthSummaryConfig {
    fn default() -> Self {
        Self {
            sleep_goal_hours: DEFAULT_SLEEP_GOAL_HOURS,
        }
    }
}

impl HealthSummaryConfig {
    pub fn effective_sleep_goal_hours(&self) -> f64 {
        if self.sleep_goal_hours.is_finite() && self.sleep_goal_hours > 0.0 {
            self.sleep_goal_hours
        } else {
            DEFAULT_SLEEP_GOAL_HOURS
        }
    }
}

/// Normalized HRV sample input.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HrvSampleInput {
    pub recorded_date: NaiveDate,
    pub recorded_at_ms: i64,
    pub device_id: String,
    pub device_kind: HealthDeviceKind,
    /// HRV calculation method (e.g., `"rmssd"` or `"sdnn"`). Baselines are strictly separated by `(method, device_id)`.
    pub method: String,
    pub value_ms: f64,
    pub source_label: Option<String>,
}

/// Normalized resting heart rate sample input.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct RestingHrSampleInput {
    pub recorded_date: NaiveDate,
    pub recorded_at_ms: i64,
    pub device_id: String,
    pub device_kind: HealthDeviceKind,
    pub bpm: f64,
    pub source_label: Option<String>,
}

/// Sleep stage category matching canonical sleep segments.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SleepStageKind {
    Awake,
    Rem,
    Core,
    Deep,
    Unspecified,
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SleepStageSegmentInput {
    pub start_ms: i64,
    pub end_ms: i64,
    pub stage: SleepStageKind,
}

/// De-duplicated canonical sleep entry attributed to a calendar wake date.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SleepEntryInput {
    pub sleep_date: NaiveDate,
    pub start_ms: i64,
    pub end_ms: i64,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    pub stages: Vec<SleepStageSegmentInput>,
    pub source_label: String,
}

/// Canonical workout input used for local strain load and activity attribution.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalWorkoutSummaryInput {
    pub canonical_id: String,
    pub date: NaiveDate,
    pub title: Option<String>,
    pub subtype: String,
    pub duration_ms: i64,
    /// Attached user review effort (`1..=10`). Missing or out-of-range values default to `5.0`.
    pub review_effort: Option<u8>,
    pub source_label: String,
}

/// De-duplicated daily activity totals for one calendar day.
/// Missing metrics MUST be `None`, never substituted with zero.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DailyActivityInput {
    pub date: NaiveDate,
    pub steps: Option<i64>,
    pub distance_meters: Option<f64>,
    pub active_energy_kcal: Option<f64>,
    pub sources: Vec<String>,
}

/// Complete input bundle for computing a local health summary on `target_date`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct HealthSummaryInput {
    pub config: HealthSummaryConfig,
    pub policy: WatchPriorityPolicy,
    /// Local timezone offset in minutes east of UTC (e.g., `-360` for UTC-06:00) used to evaluate
    /// local wake-time windows such as the "Last night" sleep qualification window (`03:00..=13:00`).
    #[serde(default)]
    pub tz_offset_minutes: i32,
    pub sleep_entries: Vec<SleepEntryInput>,
    pub hrv_samples: Vec<HrvSampleInput>,
    pub resting_hr_samples: Vec<RestingHrSampleInput>,
    pub canonical_workouts: Vec<CanonicalWorkoutSummaryInput>,
    pub daily_activity: Vec<DailyActivityInput>,
    pub unresolved_triage_ids: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReadinessStatus {
    Ready,
    NotEnoughData,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ReadinessComponents {
    pub sleep_score: Option<f64>,
    pub hrv_score: Option<f64>,
    pub rhr_score: Option<f64>,
}

/// Precomputed HRV readiness component score for one strictly isolated `(device_id, method)` series.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VaultHrvComponentScore {
    pub device_id: String,
    pub method: String,
    pub score: i32,
    pub raw_score: f64,
    pub baseline_days: usize,
    pub baseline_ms: f64,
    pub last_night_ms: f64,
}

/// Precomputed readiness component scores exposed on `HealthSummary` for phone canonical feed consumers.
///
/// Each component independently enforces its own validity and 7-day baseline minimum (in the
/// preceding 28 days). HRV scores are separated strictly by `(device_id, method)` and sorted
/// deterministically by `(device_id, method)`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VaultReadinessComponents {
    pub hrv_scores: Vec<VaultHrvComponentScore>,
    pub resting_score: Option<i32>,
    pub resting_raw_score: Option<f64>,
    pub resting_baseline_days: usize,
    pub resting_source_device_id: Option<String>,
    pub sleep_score: Option<i32>,
    pub sleep_raw_score: Option<f64>,
    #[serde(default)]
    pub sleep_baseline_days: usize,
    pub is_estimate: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ReadinessInputs {
    pub sleep_goal_hours: f64,
    pub last_night_sleep_hours: Option<f64>,
    #[serde(default)]
    pub sleep_baseline_days: usize,
    pub hrv_value_ms: Option<f64>,
    pub hrv_baseline_ms: Option<f64>,
    pub hrv_baseline_days: usize,
    pub hrv_method: Option<String>,
    pub hrv_device_id: Option<String>,
    pub rhr_bpm: Option<f64>,
    pub rhr_baseline_bpm: Option<f64>,
    pub rhr_baseline_days: usize,
    pub rhr_device_id: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReadinessSources {
    pub sleep: Option<String>,
    pub hrv: Option<String>,
    pub rhr: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ReadinessSummary {
    pub score: Option<f64>,
    pub status: ReadinessStatus,
    pub is_estimate: bool,
    pub components: ReadinessComponents,
    pub inputs: ReadinessInputs,
    pub sources: ReadinessSources,
    pub missing_reasons: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SleepStageTotalsMs {
    pub awake_ms: i64,
    pub rem_ms: i64,
    pub core_ms: i64,
    pub deep_ms: i64,
    pub unspecified_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SleepNightSummary {
    pub date: NaiveDate,
    pub start_ms: i64,
    pub end_ms: i64,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    /// `asleep_duration_ms / in_bed_duration_ms`, computed ONLY when both exist and `in_bed_duration_ms > 0`.
    pub efficiency: Option<f64>,
    pub stages: Vec<SleepStageSegmentInput>,
    pub stage_totals_ms: Option<SleepStageTotalsMs>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DailySleepPoint {
    pub date: NaiveDate,
    pub asleep_duration_ms: Option<i64>,
    pub in_bed_duration_ms: Option<i64>,
    pub efficiency: Option<f64>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SleepSummary {
    pub last_night: Option<SleepNightSummary>,
    #[serde(default)]
    pub naps: Vec<SleepNightSummary>,
    #[serde(default)]
    pub sleep_baseline_days: usize,
    pub history_7d: Vec<DailySleepPoint>,
    pub seven_day_average_asleep_ms: Option<i64>,
    pub is_estimate: bool,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DailyScalarPoint {
    pub date: NaiveDate,
    pub value: Option<f64>,
    pub source: Option<String>,
}

/// Baseline and history for one strictly isolated `(method, device_id)` HRV series.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HrvBaselineSeries {
    pub method: String,
    pub device_id: String,
    pub device_kind: HealthDeviceKind,
    pub source_label: String,
    pub latest_value_ms: Option<f64>,
    pub baseline_median_ms: Option<f64>,
    pub baseline_days: usize,
    pub history_7d: Vec<DailyScalarPoint>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SelectedHrvMetric {
    pub method: String,
    pub device_id: String,
    pub device_kind: HealthDeviceKind,
    pub source_label: String,
    pub value_ms: f64,
    pub baseline_median_ms: Option<f64>,
    pub baseline_days: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HrvSummary {
    pub selected: Option<SelectedHrvMetric>,
    /// Separate baselines grouped strictly by `(method, device_id)`.
    pub baselines: Vec<HrvBaselineSeries>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct RestingHrSummary {
    pub latest_bpm: Option<f64>,
    pub baseline_median_bpm: Option<f64>,
    pub baseline_days: usize,
    pub selected_device_id: Option<String>,
    pub selected_source_label: Option<String>,
    pub history_7d: Vec<DailyScalarPoint>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StrainContributorKind {
    Workout,
    DailySteps,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StrainContributor {
    pub kind: StrainContributorKind,
    pub id: Option<String>,
    pub label: String,
    pub load: f64,
    pub active_minutes: Option<f64>,
    pub effort_used: Option<f64>,
    pub used_default_effort: bool,
    pub steps: Option<i64>,
    pub source_label: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StrainInputs {
    pub workout_count: usize,
    pub total_workout_active_minutes: Option<f64>,
    pub daily_steps: Option<i64>,
    pub default_effort_used_count: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StrainSummary {
    pub daily_load: Option<f64>,
    #[serde(default)]
    pub workout_load: Option<f64>,
    #[serde(default)]
    pub missing_reason: Option<String>,
    pub contributors: Vec<StrainContributor>,
    pub seven_day_average: Option<f64>,
    pub history_7d: Vec<DailyScalarPoint>,
    pub is_estimate: bool,
    pub scale: String,
    pub inputs: StrainInputs,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DailyActivitySummary {
    pub date: NaiveDate,
    pub steps: Option<i64>,
    pub distance_meters: Option<f64>,
    pub active_energy_kcal: Option<f64>,
    pub workout_count: usize,
    pub total_workout_duration_ms: i64,
    pub may_include_duplicates: bool,
    pub unresolved_triage_ids: Vec<String>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HealthSummary {
    pub date: NaiveDate,
    pub readiness: ReadinessSummary,
    pub readiness_components: VaultReadinessComponents,
    pub sleep: SleepSummary,
    pub hrv: HrvSummary,
    pub resting_hr: RestingHrSummary,
    pub strain: StrainSummary,
    pub daily_activity: DailyActivitySummary,
}

/// Minimum asleep duration (`3h` = `10_800_000` ms) required for a sleep session to qualify as
/// "Last night" overnight sleep.
pub const LAST_NIGHT_SLEEP_MIN_ASLEEP_MS: i64 = 3 * 3_600_000;
/// Earliest local wake hour (`03:00:00` inclusive) for a qualifying "Last night" sleep session.
pub const LAST_NIGHT_SLEEP_END_LOCAL_MIN_HOUR: u32 = 3;
/// Latest local wake hour (`13:00:00` inclusive) for a qualifying "Last night" sleep session.
pub const LAST_NIGHT_SLEEP_END_LOCAL_MAX_HOUR: u32 = 13;

fn local_datetime_from_timestamp_ms(ts_ms: i64, tz_offset_minutes: i32) -> NaiveDateTime {
    let dt_utc = Utc
        .timestamp_millis_opt(ts_ms)
        .single()
        .unwrap_or_else(|| Utc.timestamp_opt(0, 0).single().unwrap());
    let offset_secs = tz_offset_minutes.saturating_mul(60);
    if let Some(offset) = FixedOffset::east_opt(offset_secs) {
        dt_utc.with_timezone(&offset).naive_local()
    } else {
        dt_utc.naive_utc()
    }
}

/// Converts a UTC timestamp in milliseconds plus a local timezone offset in minutes into a `NaiveDate`.
pub fn date_from_timestamp_ms(ts_ms: i64, tz_offset_minutes: i32) -> NaiveDate {
    local_datetime_from_timestamp_ms(ts_ms, tz_offset_minutes).date()
}

/// Converts a UTC timestamp in milliseconds plus a local timezone offset in minutes into a local `NaiveTime`.
pub fn local_time_from_timestamp_ms(ts_ms: i64, tz_offset_minutes: i32) -> NaiveTime {
    local_datetime_from_timestamp_ms(ts_ms, tz_offset_minutes).time()
}

/// Returns `true` iff `entry` qualifies as a "Last night" overnight sleep session:
/// asleep duration `>= 3h` (`10_800_000` ms) AND `end_ms` falls within `03:00:00..=13:00:00`
/// in the local timezone given by `tz_offset_minutes`.
pub fn qualifies_as_last_night_sleep(entry: &SleepEntryInput, tz_offset_minutes: i32) -> bool {
    qualifies_at_wake(entry.asleep_duration_ms, local_time_from_timestamp_ms(entry.end_ms, tz_offset_minutes))
}

pub(crate) fn qualifies_at_wake(asleep_ms: i64, local_end_time: NaiveTime) -> bool {
    if asleep_ms < LAST_NIGHT_SLEEP_MIN_ASLEEP_MS {
        return false;
    }
    let min_end = NaiveTime::from_hms_opt(LAST_NIGHT_SLEEP_END_LOCAL_MIN_HOUR, 0, 0).unwrap();
    let max_end = NaiveTime::from_hms_opt(LAST_NIGHT_SLEEP_END_LOCAL_MAX_HOUR, 0, 0).unwrap();
    (min_end..=max_end).contains(&local_end_time)
}

/// Normalizes an HRV calculation method identifier without ever conflating distinct methods.
pub fn normalize_hrv_method(raw: &str) -> String {
    raw.trim().to_ascii_lowercase()
}

/// Computes the exact median of finite values, returning `None` for an empty slice.
pub fn compute_median(values: &[f64]) -> Option<f64> {
    let mut sorted: Vec<f64> = values.iter().copied().filter(|v| v.is_finite()).collect();
    if sorted.is_empty() {
        return None;
    }
    sorted.sort_by(f64::total_cmp);
    let mid = sorted.len() / 2;
    if sorted.len() % 2 == 1 {
        Some(sorted[mid])
    } else {
        Some((sorted[mid - 1] + sorted[mid]) / 2.0)
    }
}

fn source_priority_rank(
    policy: &WatchPriorityPolicy,
    recorded_at_ms: i64,
    device_id: &str,
    device_kind: HealthDeviceKind,
) -> u8 {
    if policy.active_primary_watch_at(recorded_at_ms) == Some(device_id) {
        0
    } else if device_kind.is_watch_or_wearable() {
        1
    } else {
        2
    }
}

fn effective_source_label(label: Option<&str>, device_id: &str) -> String {
    label
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| device_id.to_string())
}

fn baseline_window_bounds(target_date: NaiveDate) -> (NaiveDate, NaiveDate) {
    (
        target_date - Duration::days(BASELINE_WINDOW_DAYS),
        target_date - Duration::days(1),
    )
}

fn history_window_dates(target_date: NaiveDate) -> Vec<NaiveDate> {
    (0..HISTORY_WINDOW_DAYS)
        .rev()
        .map(|offset| target_date - Duration::days(offset))
        .collect()
}

/// Computes the complete local §11 Health summary for `target_date`.
pub fn compute_health_summary(target_date: NaiveDate, input: &HealthSummaryInput) -> HealthSummary {
    compute_with_sleep_filter(target_date, input, |entry| {
        qualifies_as_last_night_sleep(entry, input.tz_offset_minutes)
    })
}

/// Canonical v1 qualifies each wake using the IANA offset at that instant.
/// Both paths use exactly the same baseline, recovery and strain computation.
pub(crate) fn compute_with_sleep_filter(
    target_date: NaiveDate,
    input: &HealthSummaryInput,
    qualifies: impl Fn(&SleepEntryInput) -> bool,
) -> HealthSummary {
    let sleep = compute_sleep_summary(target_date, &input.sleep_entries, &qualifies);
    let hrv = compute_hrv_summary(target_date, &daily_hrv(&input.hrv_samples), &input.policy);
    let resting_hr = compute_resting_hr_summary(
        target_date,
        &daily_rhr(&input.resting_hr_samples, &input.policy),
    );
    let readiness = compute_readiness_summary(
        &input.config,
        sleep.last_night.as_ref(),
        sleep.sleep_baseline_days,
        hrv.selected.as_ref(),
        &resting_hr,
    );
    let readiness_components =
        compute_vault_readiness_components(&input.config, &sleep, &hrv, &resting_hr);
    let strain = compute_strain_summary(
        target_date,
        &input.canonical_workouts,
        &input.daily_activity,
    );
    let daily_activity = compute_daily_activity_summary(
        target_date,
        &input.daily_activity,
        &input.canonical_workouts,
        &input.unresolved_triage_ids,
    );

    HealthSummary {
        date: target_date,
        readiness,
        readiness_components,
        sleep,
        hrv,
        resting_hr,
        strain,
        daily_activity,
    }
}

/// A page needs daily readings and rolling baselines, not 90 copies of
/// the feed's overlapping seven-day histories. Compute each input day once.
pub(crate) struct TrendInputs<'a> {
    input: &'a HealthSummaryInput,
    nights: BTreeMap<NaiveDate, SleepNightSummary>,
    hrv: DailyHrv,
    rhr: BTreeMap<NaiveDate, SelectedDailyRhr>,
    workouts: BTreeMap<NaiveDate, Vec<&'a CanonicalWorkoutSummaryInput>>,
    activity: BTreeMap<NaiveDate, &'a DailyActivityInput>,
}

pub(crate) struct TrendReading<'a> {
    pub readiness: ReadinessSummary,
    pub last_night: Option<&'a SleepNightSummary>,
    pub hrv: HrvSummary,
    pub resting_hr: RestingHrSummary,
    pub daily_load: Option<f64>,
    pub activity: Option<&'a DailyActivityInput>,
}

impl<'a> TrendInputs<'a> {
    pub fn new(input: &'a HealthSummaryInput) -> Self {
        let mut workouts = BTreeMap::<_, Vec<_>>::new();
        for w in &input.canonical_workouts {
            workouts.entry(w.date).or_default().push(w);
        }
        Self {
            input,
            nights: sleep_days(&input.sleep_entries, input.tz_offset_minutes)
                .into_iter()
                .filter_map(|(date, (night, _))| Some((date, night?)))
                .collect(),
            hrv: daily_hrv(&input.hrv_samples),
            rhr: daily_rhr(&input.resting_hr_samples, &input.policy),
            workouts,
            activity: input.daily_activity.iter().map(|a| (a.date, a)).collect(),
        }
    }

    pub fn reading(&self, date: NaiveDate) -> TrendReading<'_> {
        let (start, end) = baseline_window_bounds(date);
        let last_night = self.nights.get(&date);
        let hrv = compute_hrv_summary(date, &self.hrv, &self.input.policy);
        let resting_hr = compute_resting_hr_summary(date, &self.rhr);
        let readiness = compute_readiness_summary(
            &self.input.config,
            last_night,
            self.nights.range(start..=end).count(),
            hrv.selected.as_ref(),
            &resting_hr,
        );
        let activity = self.activity.get(&date).copied();
        let workouts = self
            .workouts
            .get(&date)
            .map(Vec::as_slice)
            .unwrap_or_default();
        TrendReading {
            readiness,
            last_night,
            hrv,
            resting_hr,
            daily_load: compute_day_strain(workouts, activity).daily_load,
            activity,
        }
    }
}

fn build_sleep_session_summary(date: NaiveDate, entry: &SleepEntryInput) -> SleepNightSummary {
    let in_bed_duration_ms = entry.in_bed_duration_ms.filter(|&v| v > 0);
    let efficiency = in_bed_duration_ms
        .filter(|&in_bed| in_bed > 0)
        .map(|in_bed| entry.asleep_duration_ms as f64 / in_bed as f64);

    let mut stages: Vec<SleepStageSegmentInput> = entry
        .stages
        .iter()
        .filter(|seg| seg.end_ms > seg.start_ms)
        .cloned()
        .collect();
    stages.sort_by_key(|seg| (seg.start_ms, seg.end_ms));

    let stage_totals_ms = if stages.is_empty() {
        None
    } else {
        let mut totals = SleepStageTotalsMs {
            awake_ms: 0,
            rem_ms: 0,
            core_ms: 0,
            deep_ms: 0,
            unspecified_ms: 0,
        };
        for seg in &stages {
            let dur = (seg.end_ms - seg.start_ms).max(0);
            match seg.stage {
                SleepStageKind::Unknown => {}
                SleepStageKind::Awake => totals.awake_ms = totals.awake_ms.saturating_add(dur),
                SleepStageKind::Rem => totals.rem_ms = totals.rem_ms.saturating_add(dur),
                SleepStageKind::Core => totals.core_ms = totals.core_ms.saturating_add(dur),
                SleepStageKind::Deep => totals.deep_ms = totals.deep_ms.saturating_add(dur),
                SleepStageKind::Unspecified => {
                    totals.unspecified_ms = totals.unspecified_ms.saturating_add(dur)
                }
            }
        }
        Some(totals)
    };

    let source = entry.source_label.trim();
    let sources = if source.is_empty() {
        Vec::new()
    } else {
        vec![source.to_string()]
    };

    SleepNightSummary {
        date,
        start_ms: entry.start_ms,
        end_ms: entry.end_ms,
        asleep_duration_ms: entry.asleep_duration_ms,
        in_bed_duration_ms,
        efficiency,
        stages,
        stage_totals_ms,
        sources,
    }
}

pub(crate) fn sleep_days(
    entries: &[SleepEntryInput],
    offset: i32,
) -> BTreeMap<NaiveDate, (Option<SleepNightSummary>, Vec<SleepNightSummary>)> {
    let mut groups = BTreeMap::<_, Vec<_>>::new();
    for entry in entries {
        groups.entry(entry.sleep_date).or_default().push(entry);
    }
    let qualifies = |entry: &SleepEntryInput| qualifies_as_last_night_sleep(entry, offset);
    groups
        .into_iter()
        .map(|(date, entries)| (date, select_sleep_for_date(date, &entries, &qualifies)))
        .collect()
}

fn select_sleep_for_date(
    date: NaiveDate,
    entries: &[&SleepEntryInput],
    qualifies: &impl Fn(&SleepEntryInput) -> bool,
) -> (Option<SleepNightSummary>, Vec<SleepNightSummary>) {
    let valid: Vec<&SleepEntryInput> = entries
        .iter()
        .copied()
        .filter(|e| e.asleep_duration_ms > 0)
        .collect();
    if valid.is_empty() {
        return (None, Vec::new());
    }

    let (mut qualifying, mut remaining): (Vec<&SleepEntryInput>, Vec<&SleepEntryInput>) = valid
        .into_iter()
        .partition(|e| qualifies(e));

    let main_night = if qualifying.is_empty() {
        None
    } else {
        qualifying.sort_by(|a, b| {
            let a_has_stages = a.stages.iter().any(|seg| seg.end_ms > seg.start_ms);
            let b_has_stages = b.stages.iter().any(|seg| seg.end_ms > seg.start_ms);
            b.asleep_duration_ms
                .cmp(&a.asleep_duration_ms)
                .then_with(|| b_has_stages.cmp(&a_has_stages))
                .then_with(|| a.start_ms.cmp(&b.start_ms))
                .then_with(|| a.source_label.cmp(&b.source_label))
                .then_with(|| a.end_ms.cmp(&b.end_ms))
        });

        let main_entry = qualifying.remove(0);
        remaining.extend(qualifying);
        Some(build_sleep_session_summary(date, main_entry))
    };

    let mut naps: Vec<SleepNightSummary> = remaining
        .into_iter()
        .map(|entry| build_sleep_session_summary(date, entry))
        .collect();
    naps.sort_by(|a, b| {
        a.start_ms
            .cmp(&b.start_ms)
            .then_with(|| a.end_ms.cmp(&b.end_ms))
            .then_with(|| a.sources.cmp(&b.sources))
    });

    (main_night, naps)
}

fn compute_sleep_summary(
    target_date: NaiveDate,
    entries: &[SleepEntryInput],
    qualifies: &impl Fn(&SleepEntryInput) -> bool,
) -> SleepSummary {
    let (baseline_start, baseline_end) = baseline_window_bounds(target_date);
    let mut by_date: BTreeMap<NaiveDate, Vec<&SleepEntryInput>> = BTreeMap::new();
    for entry in entries {
        by_date.entry(entry.sleep_date).or_default().push(entry);
    }

    let sleep_baseline_days = by_date
        .range(baseline_start..=baseline_end)
        .filter(|(_, list)| {
            list.iter()
                .any(|e| qualifies(e))
        })
        .count();

    let (last_night, naps) = by_date
        .get(&target_date)
        .map(|list| select_sleep_for_date(target_date, list, qualifies))
        .unwrap_or((None, Vec::new()));

    let mut history_7d = Vec::with_capacity(HISTORY_WINDOW_DAYS as usize);
    let mut asleep_values: Vec<i64> = Vec::new();
    let mut all_sources: BTreeSet<String> = BTreeSet::new();

    for nap in &naps {
        for src in &nap.sources {
            all_sources.insert(src.clone());
        }
    }

    for date in history_window_dates(target_date) {
        if let Some(night) = by_date
            .get(&date)
            .and_then(|list| select_sleep_for_date(date, list, qualifies).0)
        {
            asleep_values.push(night.asleep_duration_ms);
            for src in &night.sources {
                all_sources.insert(src.clone());
            }
            history_7d.push(DailySleepPoint {
                date,
                asleep_duration_ms: Some(night.asleep_duration_ms),
                in_bed_duration_ms: night.in_bed_duration_ms,
                efficiency: night.efficiency,
                sources: night.sources,
            });
        } else {
            history_7d.push(DailySleepPoint {
                date,
                asleep_duration_ms: None,
                in_bed_duration_ms: None,
                efficiency: None,
                sources: Vec::new(),
            });
        }
    }

    let seven_day_average_asleep_ms = if asleep_values.is_empty() {
        None
    } else {
        let sum: i128 = asleep_values.iter().map(|&v| i128::from(v)).sum();
        Some((sum / asleep_values.len() as i128) as i64)
    };

    SleepSummary {
        last_night,
        naps,
        sleep_baseline_days,
        history_7d,
        seven_day_average_asleep_ms,
        is_estimate: true,
        sources: all_sources.into_iter().collect(),
    }
}

pub(crate) struct DailySeriesSample {
    value: f64,
    latest_ts_ms: i64,
    device_kind: HealthDeviceKind,
    source_label: String,
}

pub(crate) type DailyHrv = BTreeMap<(String, String), BTreeMap<NaiveDate, DailySeriesSample>>;

pub(crate) fn daily_hrv(samples: &[HrvSampleInput]) -> DailyHrv {
    // Group strictly by (normalized method, device) and date before rolling baselines.
    type SeriesKey = (String, String);
    let mut grouped: BTreeMap<SeriesKey, BTreeMap<NaiveDate, Vec<&HrvSampleInput>>> =
        BTreeMap::new();

    for sample in samples {
        if !sample.value_ms.is_finite() || sample.value_ms <= 0.0 {
            continue;
        }
        let method = normalize_hrv_method(&sample.method);
        let device_id = sample.device_id.trim().to_string();
        if method.is_empty() || device_id.is_empty() {
            continue;
        }
        grouped
            .entry((method, device_id))
            .or_default()
            .entry(sample.recorded_date)
            .or_default()
            .push(sample);
    }

    let mut series = DailyHrv::new();
    for ((method, device_id), by_date) in &grouped {
        let mut daily_values: BTreeMap<NaiveDate, DailySeriesSample> = BTreeMap::new();
        for (&date, day_samples) in by_date {
            let vals: Vec<f64> = day_samples.iter().map(|s| s.value_ms).collect();
            let Some(day_median) = compute_median(&vals) else {
                continue;
            };
            let latest = day_samples
                .iter()
                .max_by_key(|s| s.recorded_at_ms)
                .copied()
                .unwrap();
            let source_label = effective_source_label(latest.source_label.as_deref(), device_id);
            daily_values.insert(
                date,
                DailySeriesSample {
                    value: day_median,
                    latest_ts_ms: latest.recorded_at_ms,
                    device_kind: latest.device_kind,
                    source_label,
                },
            );
        }

        series.insert((method.clone(), device_id.clone()), daily_values);
    }
    series
}

pub(crate) fn compute_hrv_summary(
    target_date: NaiveDate,
    series: &DailyHrv,
    policy: &WatchPriorityPolicy,
) -> HrvSummary {
    let (baseline_start, baseline_end) = baseline_window_bounds(target_date);
    let history_dates = history_window_dates(target_date);
    let mut baselines: Vec<HrvBaselineSeries> = Vec::new();
    let mut today_candidates: Vec<(u8, String, String, SelectedHrvMetric)> = Vec::new();
    let mut all_sources: BTreeSet<String> = BTreeSet::new();

    for ((method, device_id), daily_values) in series {
        let Some((_, representative)) =
            daily_values.range(baseline_start..=target_date).next_back()
        else {
            continue;
        };
        let baseline_vals: Vec<f64> = daily_values
            .range(baseline_start..=baseline_end)
            .map(|(_, d)| d.value)
            .collect();
        let baseline_days = baseline_vals.len();
        let baseline_median_ms = if baseline_days >= BASELINE_MIN_DAYS {
            compute_median(&baseline_vals)
        } else {
            None
        };

        let device_kind = representative.device_kind;
        let source_label = representative.source_label.clone();
        all_sources.insert(source_label.clone());

        let latest_value_ms = daily_values.get(&target_date).map(|d| d.value);

        let history_7d = history_dates
            .iter()
            .map(|&d| match daily_values.get(&d) {
                Some(sample) => DailyScalarPoint {
                    date: d,
                    value: Some(sample.value),
                    source: Some(sample.source_label.clone()),
                },
                None => DailyScalarPoint {
                    date: d,
                    value: None,
                    source: None,
                },
            })
            .collect();

        if let Some(today_sample) = daily_values.get(&target_date) {
            let rank = source_priority_rank(
                policy,
                today_sample.latest_ts_ms,
                device_id,
                today_sample.device_kind,
            );
            today_candidates.push((
                rank,
                device_id.clone(),
                method.clone(),
                SelectedHrvMetric {
                    method: method.clone(),
                    device_id: device_id.clone(),
                    device_kind: today_sample.device_kind,
                    source_label: today_sample.source_label.clone(),
                    value_ms: today_sample.value,
                    baseline_median_ms,
                    baseline_days,
                },
            ));
        }

        baselines.push(HrvBaselineSeries {
            method: method.clone(),
            device_id: device_id.clone(),
            device_kind,
            source_label,
            latest_value_ms,
            baseline_median_ms,
            baseline_days,
            history_7d,
        });
    }

    today_candidates.sort_by(|a, b| {
        a.0.cmp(&b.0)
            .then_with(|| a.1.cmp(&b.1))
            .then_with(|| a.2.cmp(&b.2))
    });
    let selected = today_candidates.into_iter().next().map(|(_, _, _, m)| m);

    HrvSummary {
        selected,
        baselines,
        sources: all_sources.into_iter().collect(),
    }
}

pub(crate) struct SelectedDailyRhr {
    bpm: f64,
    device_id: String,
    source_label: String,
}

pub(crate) fn daily_rhr(
    samples: &[RestingHrSampleInput],
    policy: &WatchPriorityPolicy,
) -> BTreeMap<NaiveDate, SelectedDailyRhr> {
    // Group valid samples by date -> device_id.
    let mut by_date_device: BTreeMap<NaiveDate, BTreeMap<String, Vec<&RestingHrSampleInput>>> =
        BTreeMap::new();
    for sample in samples {
        if !sample.bpm.is_finite() || sample.bpm <= 0.0 {
            continue;
        }
        let device_id = sample.device_id.trim().to_string();
        if device_id.is_empty() {
            continue;
        }
        by_date_device
            .entry(sample.recorded_date)
            .or_default()
            .entry(device_id)
            .or_default()
            .push(sample);
    }

    let mut selected_by_date: BTreeMap<NaiveDate, SelectedDailyRhr> = BTreeMap::new();
    for (date, devices_map) in &by_date_device {
        let mut candidates: Vec<(u8, String, SelectedDailyRhr)> = Vec::new();
        for (device_id, dev_samples) in devices_map {
            let vals: Vec<f64> = dev_samples.iter().map(|s| s.bpm).collect();
            let Some(day_bpm) = compute_median(&vals) else {
                continue;
            };
            let latest = dev_samples
                .iter()
                .max_by_key(|s| s.recorded_at_ms)
                .copied()
                .unwrap();
            let rank =
                source_priority_rank(policy, latest.recorded_at_ms, device_id, latest.device_kind);
            let source_label = effective_source_label(latest.source_label.as_deref(), device_id);
            candidates.push((
                rank,
                device_id.clone(),
                SelectedDailyRhr {
                    bpm: day_bpm,
                    device_id: device_id.clone(),
                    source_label,
                },
            ));
        }

        candidates.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| a.1.cmp(&b.1)));
        if let Some((_, _, winner)) = candidates.into_iter().next() {
            selected_by_date.insert(*date, winner);
        }
    }

    selected_by_date
}

pub(crate) fn compute_resting_hr_summary(
    target_date: NaiveDate,
    selected_by_date: &BTreeMap<NaiveDate, SelectedDailyRhr>,
) -> RestingHrSummary {
    let (baseline_start, baseline_end) = baseline_window_bounds(target_date);
    let history_dates = history_window_dates(target_date);
    let all_sources: BTreeSet<_> = selected_by_date
        .range(baseline_start..=target_date)
        .map(|(_, sample)| sample.source_label.clone())
        .collect();
    let baseline_vals: Vec<f64> = selected_by_date
        .range(baseline_start..=baseline_end)
        .map(|(_, d)| d.bpm)
        .collect();
    let baseline_days = baseline_vals.len();
    let baseline_median_bpm = if baseline_days >= BASELINE_MIN_DAYS {
        compute_median(&baseline_vals)
    } else {
        None
    };

    let today = selected_by_date.get(&target_date);

    let history_7d = history_dates
        .iter()
        .map(|&d| match selected_by_date.get(&d) {
            Some(sel) => DailyScalarPoint {
                date: d,
                value: Some(sel.bpm),
                source: Some(sel.source_label.clone()),
            },
            None => DailyScalarPoint {
                date: d,
                value: None,
                source: None,
            },
        })
        .collect();

    RestingHrSummary {
        latest_bpm: today.map(|t| t.bpm),
        baseline_median_bpm,
        baseline_days,
        selected_device_id: today.map(|t| t.device_id.clone()),
        selected_source_label: today.map(|t| t.source_label.clone()),
        history_7d,
        sources: all_sources.into_iter().collect(),
    }
}

/// Computes the §11 sleep component score: `100 * min(1, hours_asleep / sleep_goal_hours)`, clamped to `[0, 100]`.
/// Returns `None` if `hours_asleep` or `sleep_goal_hours` is non-finite or non-positive.
pub fn compute_sleep_component_score(hours_asleep: f64, sleep_goal_hours: f64) -> Option<f64> {
    if !hours_asleep.is_finite()
        || hours_asleep <= 0.0
        || !sleep_goal_hours.is_finite()
        || sleep_goal_hours <= 0.0
    {
        return None;
    }
    Some((100.0 * (hours_asleep / sleep_goal_hours).min(1.0)).clamp(0.0, 100.0))
}

/// Computes the §11 HRV component score: `clamp(75 + 100 * (last_night_ms - baseline_ms) / baseline_ms, 0, 100)`.
/// Returns `None` if `last_night_ms` or `baseline_ms` is non-finite or non-positive.
pub fn compute_hrv_component_score(last_night_ms: f64, baseline_ms: f64) -> Option<f64> {
    if !last_night_ms.is_finite()
        || last_night_ms <= 0.0
        || !baseline_ms.is_finite()
        || baseline_ms <= 0.0
    {
        return None;
    }
    Some((75.0 + 100.0 * (last_night_ms - baseline_ms) / baseline_ms).clamp(0.0, 100.0))
}

/// Computes the §11 RHR component score: `clamp(75 - 200 * (last_night_bpm - baseline_bpm) / baseline_bpm, 0, 100)`.
/// Returns `None` if `last_night_bpm` or `baseline_bpm` is non-finite or non-positive.
pub fn compute_rhr_component_score(last_night_bpm: f64, baseline_bpm: f64) -> Option<f64> {
    if !last_night_bpm.is_finite()
        || last_night_bpm <= 0.0
        || !baseline_bpm.is_finite()
        || baseline_bpm <= 0.0
    {
        return None;
    }
    Some((75.0 - 200.0 * (last_night_bpm - baseline_bpm) / baseline_bpm).clamp(0.0, 100.0))
}

/// Computes the §11 weighted readiness score: `clamp(0.40 * hrv + 0.30 * rhr + 0.30 * sleep, 0, 100)`.
pub fn compute_readiness_score(hrv_score: f64, rhr_score: f64, sleep_score: f64) -> f64 {
    (0.40 * hrv_score + 0.30 * rhr_score + 0.30 * sleep_score).clamp(0.0, 100.0)
}

fn round_clamped_component_score(raw_score: f64) -> i32 {
    (raw_score.clamp(0.0, 100.0).round() as i32).clamp(0, 100)
}

fn compute_vault_readiness_components(
    config: &HealthSummaryConfig,
    sleep: &SleepSummary,
    hrv: &HrvSummary,
    resting_hr: &RestingHrSummary,
) -> VaultReadinessComponents {
    let mut hrv_scores: Vec<VaultHrvComponentScore> = hrv
        .baselines
        .iter()
        .filter_map(|series| {
            let last_night_ms = series.latest_value_ms?;
            let baseline_ms = series.baseline_median_ms?;
            if series.baseline_days < BASELINE_MIN_DAYS {
                return None;
            }
            let raw_score = compute_hrv_component_score(last_night_ms, baseline_ms)?;
            Some(VaultHrvComponentScore {
                device_id: series.device_id.clone(),
                method: series.method.clone(),
                score: round_clamped_component_score(raw_score),
                raw_score,
                baseline_days: series.baseline_days,
                baseline_ms,
                last_night_ms,
            })
        })
        .collect();

    hrv_scores.sort_by(|a, b| {
        a.device_id
            .cmp(&b.device_id)
            .then_with(|| a.method.cmp(&b.method))
    });

    let resting_raw_score = match (resting_hr.latest_bpm, resting_hr.baseline_median_bpm) {
        (Some(last_night_bpm), Some(baseline_bpm))
            if resting_hr.baseline_days >= BASELINE_MIN_DAYS =>
        {
            compute_rhr_component_score(last_night_bpm, baseline_bpm)
        }
        _ => None,
    };
    let resting_score = resting_raw_score.map(round_clamped_component_score);

    let sleep_goal_hours = config.effective_sleep_goal_hours();
    let sleep_raw_score = sleep
        .last_night
        .as_ref()
        .filter(|s| s.asleep_duration_ms > 0 && sleep.sleep_baseline_days >= BASELINE_MIN_DAYS)
        .and_then(|s| {
            compute_sleep_component_score(
                s.asleep_duration_ms as f64 / 3_600_000.0,
                sleep_goal_hours,
            )
        });
    let sleep_score = sleep_raw_score.map(round_clamped_component_score);

    VaultReadinessComponents {
        hrv_scores,
        resting_score,
        resting_raw_score,
        resting_baseline_days: resting_hr.baseline_days,
        resting_source_device_id: resting_hr.selected_device_id.clone(),
        sleep_score,
        sleep_raw_score,
        sleep_baseline_days: sleep.sleep_baseline_days,
        is_estimate: true,
    }
}

fn compute_readiness_summary(
    config: &HealthSummaryConfig,
    last_night_sleep: Option<&SleepNightSummary>,
    sleep_baseline_days: usize,
    selected_hrv: Option<&SelectedHrvMetric>,
    resting_hr: &RestingHrSummary,
) -> ReadinessSummary {
    let sleep_goal_hours = config.effective_sleep_goal_hours();
    let mut missing_reasons: Vec<String> = Vec::new();

    let last_night_sleep_hours = last_night_sleep
        .filter(|s| s.asleep_duration_ms > 0)
        .map(|s| s.asleep_duration_ms as f64 / 3_600_000.0);

    let sleep_score = match last_night_sleep_hours.filter(|h| h.is_finite() && *h > 0.0) {
        Some(hours_asleep) if sleep_baseline_days >= BASELINE_MIN_DAYS => {
            compute_sleep_component_score(hours_asleep, sleep_goal_hours)
        }
        Some(_) => {
            missing_reasons.push(REASON_SLEEP_BASELINE_INSUFFICIENT.to_string());
            None
        }
        None => {
            missing_reasons.push(REASON_SLEEP_MISSING.to_string());
            None
        }
    };

    let hrv_score = match selected_hrv.filter(|h| h.value_ms.is_finite() && h.value_ms > 0.0) {
        Some(hrv) => match hrv.baseline_median_ms {
            Some(baseline)
                if baseline.is_finite()
                    && baseline > 0.0
                    && hrv.baseline_days >= BASELINE_MIN_DAYS =>
            {
                compute_hrv_component_score(hrv.value_ms, baseline)
            }
            _ => {
                missing_reasons.push(REASON_HRV_BASELINE_INSUFFICIENT.to_string());
                None
            }
        },
        None => {
            missing_reasons.push(REASON_HRV_MISSING.to_string());
            None
        }
    };

    let rhr_score = match resting_hr
        .latest_bpm
        .filter(|bpm| bpm.is_finite() && *bpm > 0.0)
    {
        Some(last_night_rhr) => match resting_hr.baseline_median_bpm {
            Some(baseline)
                if baseline.is_finite()
                    && baseline > 0.0
                    && resting_hr.baseline_days >= BASELINE_MIN_DAYS =>
            {
                compute_rhr_component_score(last_night_rhr, baseline)
            }
            _ => {
                missing_reasons.push(REASON_RHR_BASELINE_INSUFFICIENT.to_string());
                None
            }
        },
        None => {
            missing_reasons.push(REASON_RHR_MISSING.to_string());
            None
        }
    };

    let (score, status) = match (hrv_score, rhr_score, sleep_score) {
        (Some(hrv), Some(rhr), Some(sleep)) => (
            Some(compute_readiness_score(hrv, rhr, sleep)),
            ReadinessStatus::Ready,
        ),
        _ => (None, ReadinessStatus::NotEnoughData),
    };

    let sleep_source = last_night_sleep.and_then(|s| {
        if s.sources.is_empty() {
            None
        } else {
            Some(s.sources.join(", "))
        }
    });

    ReadinessSummary {
        score,
        status,
        is_estimate: true,
        components: ReadinessComponents {
            sleep_score,
            hrv_score,
            rhr_score,
        },
        inputs: ReadinessInputs {
            sleep_goal_hours,
            last_night_sleep_hours,
            sleep_baseline_days,
            hrv_value_ms: selected_hrv.map(|h| h.value_ms),
            hrv_baseline_ms: selected_hrv.and_then(|h| h.baseline_median_ms),
            hrv_baseline_days: selected_hrv.map_or(0, |h| h.baseline_days),
            hrv_method: selected_hrv.map(|h| h.method.clone()),
            hrv_device_id: selected_hrv.map(|h| h.device_id.clone()),
            rhr_bpm: resting_hr.latest_bpm,
            rhr_baseline_bpm: resting_hr.baseline_median_bpm,
            rhr_baseline_days: resting_hr.baseline_days,
            rhr_device_id: resting_hr.selected_device_id.clone(),
        },
        sources: ReadinessSources {
            sleep: sleep_source,
            hrv: selected_hrv.map(|h| h.source_label.clone()),
            rhr: resting_hr.selected_source_label.clone(),
        },
        missing_reasons,
    }
}

fn workout_effort_value(review_effort: Option<u8>) -> (f64, bool) {
    match review_effort {
        Some(e) if (1..=10).contains(&e) => (f64::from(e), false),
        _ => (DEFAULT_WORKOUT_EFFORT, true),
    }
}

struct DayStrainResult {
    daily_load: Option<f64>,
    workout_load: Option<f64>,
    missing_reason: Option<String>,
    contributors: Vec<StrainContributor>,
    inputs: StrainInputs,
    sources: Vec<String>,
}

fn compute_day_strain(
    workouts: &[&CanonicalWorkoutSummaryInput],
    activity: Option<&DailyActivityInput>,
) -> DayStrainResult {
    let mut sorted_workouts: Vec<&CanonicalWorkoutSummaryInput> = workouts
        .iter()
        .copied()
        .filter(|w| w.duration_ms > 0)
        .collect();
    sorted_workouts.sort_by(|a, b| a.canonical_id.cmp(&b.canonical_id));

    let mut contributors: Vec<StrainContributor> = Vec::new();
    let mut sources: BTreeSet<String> = BTreeSet::new();
    let mut workout_load_sum = 0.0;
    let mut total_active_minutes = 0.0;
    let mut default_effort_used_count = 0usize;

    for w in &sorted_workouts {
        let active_minutes = w.duration_ms as f64 / 60_000.0;
        let (effort, used_default) = workout_effort_value(w.review_effort);
        if used_default {
            default_effort_used_count += 1;
        }
        let load = active_minutes * effort / 5.0;
        workout_load_sum += load;
        total_active_minutes += active_minutes;

        let src = w.source_label.trim();
        let source_label = if src.is_empty() {
            None
        } else {
            sources.insert(src.to_string());
            Some(src.to_string())
        };

        let label = w
            .title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(w.subtype.as_str())
            .to_string();

        contributors.push(StrainContributor {
            kind: StrainContributorKind::Workout,
            id: Some(w.canonical_id.clone()),
            label,
            load,
            active_minutes: Some(active_minutes),
            effort_used: Some(effort),
            used_default_effort: used_default,
            steps: None,
            source_label,
        });
    }

    let workout_load = if !sorted_workouts.is_empty() {
        Some(workout_load_sum)
    } else {
        None
    };

    let valid_steps = activity.and_then(|a| a.steps).filter(|&s| s >= 0);
    let (daily_load, missing_reason) = if let Some(steps) = valid_steps {
        let step_load = steps as f64 / 1000.0;

        let step_sources: Vec<String> = activity
            .map(|a| {
                a.sources
                    .iter()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
                    .collect::<BTreeSet<_>>()
                    .into_iter()
                    .collect()
            })
            .unwrap_or_default();
        for s in &step_sources {
            sources.insert(s.clone());
        }
        let step_source_label = if step_sources.is_empty() {
            None
        } else {
            Some(step_sources.join(", "))
        };

        contributors.push(StrainContributor {
            kind: StrainContributorKind::DailySteps,
            id: None,
            label: "Daily Steps".to_string(),
            load: step_load,
            active_minutes: None,
            effort_used: None,
            used_default_effort: false,
            steps: Some(steps),
            source_label: step_source_label,
        });

        (Some(workout_load_sum + step_load), None)
    } else {
        (None, Some("Steps missing".to_string()))
    };

    let inputs = StrainInputs {
        workout_count: sorted_workouts.len(),
        total_workout_active_minutes: if sorted_workouts.is_empty() {
            None
        } else {
            Some(total_active_minutes)
        },
        daily_steps: valid_steps,
        default_effort_used_count,
    };

    DayStrainResult {
        daily_load,
        workout_load,
        missing_reason,
        contributors,
        inputs,
        sources: sources.into_iter().collect(),
    }
}

fn compute_strain_summary(
    target_date: NaiveDate,
    workouts: &[CanonicalWorkoutSummaryInput],
    activities: &[DailyActivityInput],
) -> StrainSummary {
    let mut workouts_by_date: BTreeMap<NaiveDate, Vec<&CanonicalWorkoutSummaryInput>> =
        BTreeMap::new();
    for w in workouts {
        workouts_by_date.entry(w.date).or_default().push(w);
    }

    let mut activity_by_date: BTreeMap<NaiveDate, &DailyActivityInput> = BTreeMap::new();
    for a in activities {
        activity_by_date.insert(a.date, a);
    }

    let mut history_7d = Vec::with_capacity(HISTORY_WINDOW_DAYS as usize);
    let mut prior_7d_loads: Vec<f64> = Vec::with_capacity(HISTORY_WINDOW_DAYS as usize);
    let mut target_day: Option<DayStrainResult> = None;

    for offset in (0..=HISTORY_WINDOW_DAYS).rev() {
        let date = target_date - Duration::days(offset);
        let day_workouts = workouts_by_date
            .get(&date)
            .map(Vec::as_slice)
            .unwrap_or(&[]);
        let day_activity = activity_by_date.get(&date).copied();
        let day = compute_day_strain(day_workouts, day_activity);

        if offset >= 1 {
            if let Some(v) = day.daily_load {
                prior_7d_loads.push(v);
            }
        }

        if offset < HISTORY_WINDOW_DAYS {
            let point_source = if day.daily_load.is_some() && !day.sources.is_empty() {
                Some(day.sources.join(", "))
            } else {
                None
            };
            history_7d.push(DailyScalarPoint {
                date,
                value: day.daily_load,
                source: point_source,
            });
        }

        if offset == 0 {
            target_day = Some(day);
        }
    }

    let target = target_day.unwrap_or_else(|| compute_day_strain(&[], None));
    let seven_day_average = if prior_7d_loads.is_empty() {
        None
    } else {
        Some(prior_7d_loads.iter().sum::<f64>() / prior_7d_loads.len() as f64)
    };

    StrainSummary {
        daily_load: target.daily_load,
        workout_load: target.workout_load,
        missing_reason: target.missing_reason,
        contributors: target.contributors,
        seven_day_average,
        history_7d,
        is_estimate: true,
        scale: "unbounded_load_units".to_string(),
        inputs: target.inputs,
        sources: target.sources,
    }
}

fn compute_daily_activity_summary(
    target_date: NaiveDate,
    activities: &[DailyActivityInput],
    workouts: &[CanonicalWorkoutSummaryInput],
    unresolved_triage_ids: &[String],
) -> DailyActivitySummary {
    let today_activity = activities.iter().find(|a| a.date == target_date);
    let today_workouts: Vec<&CanonicalWorkoutSummaryInput> = workouts
        .iter()
        .filter(|w| w.date == target_date && w.duration_ms > 0)
        .collect();

    let steps = today_activity.and_then(|a| a.steps).filter(|&s| s >= 0);
    let distance_meters = today_activity
        .and_then(|a| a.distance_meters)
        .filter(|d| d.is_finite() && *d >= 0.0);
    let active_energy_kcal = today_activity
        .and_then(|a| a.active_energy_kcal)
        .filter(|e| e.is_finite() && *e >= 0.0);

    let workout_count = today_workouts.len();
    let total_workout_duration_ms = today_workouts
        .iter()
        .fold(0i64, |acc, w| acc.saturating_add(w.duration_ms));

    let mut sources: BTreeSet<String> = BTreeSet::new();
    if let Some(a) = today_activity {
        for s in &a.sources {
            let trimmed = s.trim();
            if !trimmed.is_empty() {
                sources.insert(trimmed.to_string());
            }
        }
    }
    for w in &today_workouts {
        let trimmed = w.source_label.trim();
        if !trimmed.is_empty() {
            sources.insert(trimmed.to_string());
        }
    }

    let deduped_triage: Vec<String> = unresolved_triage_ids
        .iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect();

    DailyActivitySummary {
        date: target_date,
        steps,
        distance_meters,
        active_energy_kcal,
        workout_count,
        total_workout_duration_ms,
        may_include_duplicates: !deduped_triage.is_empty(),
        unresolved_triage_ids: deduped_triage,
        sources: sources.into_iter().collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn day(y: i32, m: u32, d: u32) -> NaiveDate {
        NaiveDate::from_ymd_opt(y, m, d).unwrap()
    }

    fn day_ts_ms(date: NaiveDate, hour: u32) -> i64 {
        date.and_hms_opt(hour, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis()
    }

    fn assert_approx(actual: f64, expected: f64, eps: f64) {
        assert!(
            (actual - expected).abs() <= eps,
            "expected {expected} ± {eps}, got {actual}"
        );
    }

    /// Acceptance Criterion 28: 28-day synthetic dataset produces exact readiness, sleep, strain,
    /// HRV, RHR, and daily activity summaries, all labeled `is_estimate: true` with inputs/sources.
    #[test]
    fn criterion_28_full_28_day_synthetic_calculations() {
        let target = day(2026, 6, 29);
        let mut policy = WatchPriorityPolicy::new();
        policy.append_version(0, Some("watch_alpha".to_string()));

        let mut hrv_samples = Vec::new();
        let mut rhr_samples = Vec::new();
        let mut sleep_entries = Vec::new();
        let mut workouts = Vec::new();
        let mut activities = Vec::new();

        // Populate 28 baseline days: target - 28 ..= target - 1
        // HRV baseline values: 50.0 on days 1..=14, 70.0 on days 15..=28 -> exact median = 60.0 ms
        // RHR baseline values: 56.0 on days 1..=14, 60.0 on days 15..=28 -> exact median = 58.0 bpm
        for offset in 1..=28 {
            let d = target - Duration::days(offset);
            let hrv_val = if offset <= 14 { 50.0 } else { 70.0 };
            let rhr_val = if offset <= 14 { 56.0 } else { 60.0 };
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_alpha".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: hrv_val,
                source_label: Some("Watch Alpha".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_alpha".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: rhr_val,
                source_label: Some("Watch Alpha".to_string()),
            });
        }

        // Add day target - 29 outlier that MUST be excluded from the 28-day baseline window
        let day_29 = target - Duration::days(29);
        hrv_samples.push(HrvSampleInput {
            recorded_date: day_29,
            recorded_at_ms: day_ts_ms(day_29, 6),
            device_id: "watch_alpha".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 999.0,
            source_label: Some("Watch Alpha".to_string()),
        });

        // Target day measurements (MUST NOT contaminate baseline!):
        // HRV today = 66.0 ms -> +10% over 60.0 baseline -> 75 + 100*(6/60) = 85.0
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_alpha".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 66.0,
            source_label: Some("Watch Alpha".to_string()),
        });
        // RHR today = 55.1 bpm -> -5% below 58.0 baseline -> 75 - 200*(-2.9/58.0) = 85.0
        rhr_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_alpha".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 55.1,
            source_label: Some("Watch Alpha".to_string()),
        });

        // 28 prior nights of sleep (target - 28 ..= target - 1) + target night:
        // Prior nights = 7h asleep (25_200_000 ms), 8h in bed; Target night = 7.2h asleep (25_920_000 ms), 8.0h in bed (28_800_000 ms)
        // Sleep score today = 100 * (7.2 / 8.0) = 90.0
        // Sleep efficiency today = 25_920_000 / 28_800_000 = 0.90
        for offset in 1..=28 {
            let d = target - Duration::days(offset);
            let start = day_ts_ms(d - Duration::days(1), 22);
            let end = start + 8 * 3_600_000;
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: start,
                end_ms: end,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch Alpha".to_string(),
            });
        }
        let target_sleep_start = day_ts_ms(target - Duration::days(1), 22);
        let target_sleep_end = target_sleep_start + 8 * 3_600_000;
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: target_sleep_start,
            end_ms: target_sleep_end,
            asleep_duration_ms: 25_920_000,       // 7.2h
            in_bed_duration_ms: Some(28_800_000), // 8.0h
            stages: vec![
                SleepStageSegmentInput {
                    start_ms: target_sleep_start,
                    end_ms: target_sleep_start + 2_880_000, // 0.8h awake
                    stage: SleepStageKind::Awake,
                },
                SleepStageSegmentInput {
                    start_ms: target_sleep_start + 2_880_000,
                    end_ms: target_sleep_start + 10_080_000, // 2.0h deep
                    stage: SleepStageKind::Deep,
                },
                SleepStageSegmentInput {
                    start_ms: target_sleep_start + 10_080_000,
                    end_ms: target_sleep_start + 21_600_000, // 3.2h core
                    stage: SleepStageKind::Core,
                },
                SleepStageSegmentInput {
                    start_ms: target_sleep_start + 21_600_000,
                    end_ms: target_sleep_end, // 2.0h rem
                    stage: SleepStageKind::Rem,
                },
            ],
            source_label: "Watch Alpha".to_string(),
        });

        // Previous 7 days of activity & workouts for strain (target - 7 ..= target - 1):
        // Each prior day: 8,000 steps (load = 8.0) + one 30-min default-effort workout (load = 30.0) => daily load = 38.0
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            workouts.push(CanonicalWorkoutSummaryInput {
                canonical_id: format!("cw_hist_{offset}"),
                date: d,
                title: Some("Easy Run".to_string()),
                subtype: "running_outdoor".to_string(),
                duration_ms: 30 * 60_000,
                review_effort: None,
                source_label: "Watch Alpha".to_string(),
            });
            activities.push(DailyActivityInput {
                date: d,
                steps: Some(8_000),
                distance_meters: Some(6_200.0),
                active_energy_kcal: Some(450.0),
                sources: vec!["Watch Alpha".to_string()],
            });
        }

        // Target day:
        // Workout 1: 60 min with review effort 8 => 60 * 8 / 5 = 96.0
        // Workout 2: 45 min with no review effort => 45 * 5 / 5 = 45.0
        // Daily steps: 12,500 => 12.5
        // Total target strain load = 96.0 + 45.0 + 12.5 = 153.5 (clearly unbounded, NOT 0-21)
        workouts.push(CanonicalWorkoutSummaryInput {
            canonical_id: "cw_today_1".to_string(),
            date: target,
            title: Some("Threshold Run".to_string()),
            subtype: "running_outdoor".to_string(),
            duration_ms: 60 * 60_000,
            review_effort: Some(8),
            source_label: "Watch Alpha".to_string(),
        });
        workouts.push(CanonicalWorkoutSummaryInput {
            canonical_id: "cw_today_2".to_string(),
            date: target,
            title: None,
            subtype: "traditional_strength".to_string(),
            duration_ms: 45 * 60_000,
            review_effort: None,
            source_label: "Hearth Fit".to_string(),
        });
        activities.push(DailyActivityInput {
            date: target,
            steps: Some(12_500),
            distance_meters: Some(11_400.0),
            active_energy_kcal: Some(890.0),
            sources: vec!["Watch Alpha".to_string()],
        });

        let input = HealthSummaryInput {
            config: HealthSummaryConfig::default(),
            policy,
            tz_offset_minutes: 0,
            sleep_entries,
            hrv_samples,
            resting_hr_samples: rhr_samples,
            canonical_workouts: workouts,
            daily_activity: activities,
            unresolved_triage_ids: vec!["triage_1".to_string()],
        };
        let page = TrendInputs::new(&input);
        // Walk past both edges so future readings cannot leak into earlier
        // windows and expired devices disappear with their last baseline.
        for offset in -29..=29 {
            let date = target + Duration::days(offset);
            let reading = page.reading(date);
            let feed = compute_health_summary(date, &input);
            assert_eq!(reading.readiness, feed.readiness);
            assert_eq!(reading.last_night, feed.sleep.last_night.as_ref());
            assert_eq!(reading.hrv, feed.hrv);
            assert_eq!(reading.resting_hr, feed.resting_hr);
            assert_eq!(reading.daily_load, feed.strain.daily_load);
        }
        let summary = compute_health_summary(target, &input);

        // Readiness: 0.40 * 85.0 + 0.30 * 85.0 + 0.30 * 90.0 = 34.0 + 25.5 + 27.0 = 86.5
        assert!(summary.readiness.is_estimate);
        assert_eq!(summary.readiness.status, ReadinessStatus::Ready);
        assert!(summary.readiness.missing_reasons.is_empty());
        assert_approx(summary.readiness.score.unwrap(), 86.5, 1e-9);
        assert_approx(summary.readiness.components.hrv_score.unwrap(), 85.0, 1e-9);
        assert_approx(summary.readiness.components.rhr_score.unwrap(), 85.0, 1e-9);
        assert_approx(
            summary.readiness.components.sleep_score.unwrap(),
            90.0,
            1e-9,
        );
        assert_approx(
            summary.readiness.inputs.hrv_baseline_ms.unwrap(),
            60.0,
            1e-9,
        );
        assert_eq!(summary.readiness.inputs.hrv_baseline_days, 28);
        assert_approx(
            summary.readiness.inputs.rhr_baseline_bpm.unwrap(),
            58.0,
            1e-9,
        );
        assert_eq!(summary.readiness.inputs.rhr_baseline_days, 28);
        assert_eq!(summary.readiness.inputs.sleep_baseline_days, 28);
        assert_eq!(summary.readiness_components.sleep_baseline_days, 28);
        assert_eq!(summary.sleep.sleep_baseline_days, 28);
        assert!(summary.sleep.naps.is_empty());
        assert_eq!(
            summary.readiness.sources.hrv.as_deref(),
            Some("Watch Alpha")
        );
        assert_eq!(
            summary.readiness.sources.rhr.as_deref(),
            Some("Watch Alpha")
        );
        assert_eq!(
            summary.readiness.sources.sleep.as_deref(),
            Some("Watch Alpha")
        );

        // Sleep summary
        assert!(summary.sleep.is_estimate);
        let night = summary.sleep.last_night.as_ref().unwrap();
        assert_eq!(night.asleep_duration_ms, 25_920_000);
        assert_eq!(night.in_bed_duration_ms, Some(28_800_000));
        assert_approx(night.efficiency.unwrap(), 0.9, 1e-9);
        let totals = night.stage_totals_ms.as_ref().unwrap();
        assert_eq!(totals.awake_ms, 2_880_000);
        assert_eq!(totals.deep_ms, 7_200_000);
        assert_eq!(totals.core_ms, 11_520_000);
        assert_eq!(totals.rem_ms, 7_200_000);
        assert_eq!(summary.sleep.history_7d.len(), 7);
        let expected_avg_sleep = (6 * 7 * 3_600_000 + 25_920_000) / 7;
        assert_eq!(
            summary.sleep.seven_day_average_asleep_ms,
            Some(expected_avg_sleep)
        );

        // Strain summary
        assert!(summary.strain.is_estimate);
        assert_eq!(summary.strain.scale, "unbounded_load_units");
        assert_approx(summary.strain.daily_load.unwrap(), 153.5, 1e-9);
        assert_approx(summary.strain.workout_load.unwrap(), 141.0, 1e-9);
        assert_eq!(summary.strain.missing_reason, None);
        assert_eq!(summary.strain.contributors.len(), 3);
        assert_eq!(summary.strain.inputs.workout_count, 2);
        assert_eq!(summary.strain.inputs.default_effort_used_count, 1);
        assert_eq!(summary.strain.inputs.daily_steps, Some(12_500));
        // 7-day average covers the previous 7 days [target - 7 ..= target - 1] and EXCLUDES today (153.5).
        assert_approx(summary.strain.seven_day_average.unwrap(), 38.0, 1e-9);

        // Daily activity
        assert_eq!(summary.daily_activity.steps, Some(12_500));
        assert_approx(
            summary.daily_activity.distance_meters.unwrap(),
            11_400.0,
            1e-9,
        );
        assert_approx(
            summary.daily_activity.active_energy_kcal.unwrap(),
            890.0,
            1e-9,
        );
        assert_eq!(summary.daily_activity.workout_count, 2);
        assert_eq!(
            summary.daily_activity.total_workout_duration_ms,
            105 * 60_000
        );
        assert!(summary.daily_activity.may_include_duplicates);
        assert_eq!(
            summary.daily_activity.unresolved_triage_ids,
            vec!["triage_1"]
        );
    }

    /// Acceptance Criterion 28 (boundary): 6 days of baseline -> `not_enough_data` with
    /// `readiness.score = None`, while still returning all available measurements.
    /// 7 days of baseline -> `ready`.
    #[test]
    fn criterion_28_six_days_baseline_is_not_enough_data_seven_days_is_ready() {
        let target = day(2026, 7, 10);

        let build_input = |baseline_days: i64| -> HealthSummaryInput {
            let mut hrv = Vec::new();
            let mut rhr = Vec::new();
            let mut sleep = Vec::new();
            for offset in 1..=baseline_days {
                let d = target - Duration::days(offset);
                hrv.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_RMSSD.to_string(),
                    value_ms: 50.0,
                    source_label: Some("Watch A".to_string()),
                });
                rhr.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
                let prior_sleep_start = day_ts_ms(d - Duration::days(1), 23);
                sleep.push(SleepEntryInput {
                    sleep_date: d,
                    start_ms: prior_sleep_start,
                    end_ms: prior_sleep_start + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
            }
            hrv.push(HrvSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 50.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr.push(RestingHrSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
            let sleep_start = day_ts_ms(target - Duration::days(1), 23);
            sleep.push(SleepEntryInput {
                sleep_date: target,
                start_ms: sleep_start,
                end_ms: sleep_start + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            HealthSummaryInput {
                sleep_entries: sleep,
                hrv_samples: hrv,
                resting_hr_samples: rhr,
                ..Default::default()
            }
        };

        // 6 days -> not_enough_data, score = None, measurements STILL returned!
        let six = compute_health_summary(target, &build_input(6));
        assert_eq!(six.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(six.readiness.score, None);
        assert_eq!(six.readiness.inputs.hrv_baseline_days, 6);
        assert_eq!(six.readiness.inputs.rhr_baseline_days, 6);
        assert_eq!(six.readiness.inputs.sleep_baseline_days, 6);
        assert_eq!(six.readiness.inputs.hrv_value_ms, Some(50.0));
        assert_eq!(six.readiness.inputs.rhr_bpm, Some(60.0));
        assert_eq!(six.readiness.inputs.last_night_sleep_hours, Some(8.0));
        assert_eq!(six.readiness.components.sleep_score, None);
        assert_eq!(six.readiness.components.hrv_score, None);
        assert_eq!(six.readiness.components.rhr_score, None);
        assert_eq!(six.readiness_components.sleep_score, None);
        assert_eq!(six.readiness_components.sleep_baseline_days, 6);
        assert!(six
            .readiness
            .missing_reasons
            .contains(&"sleep_baseline_insufficient".to_string()));
        assert!(six.sleep.last_night.is_some());
        assert!(six.hrv.selected.is_some());
        assert_eq!(six.resting_hr.latest_bpm, Some(60.0));

        // 7 days -> ready! (HRV=75, RHR=75, Sleep=100 => 0.4*75 + 0.3*75 + 0.3*100 = 82.5)
        let seven = compute_health_summary(target, &build_input(7));
        assert_eq!(seven.readiness.status, ReadinessStatus::Ready);
        assert_eq!(seven.readiness.inputs.sleep_baseline_days, 7);
        assert_approx(seven.readiness.components.sleep_score.unwrap(), 100.0, 1e-9);
        assert_approx(seven.readiness.score.unwrap(), 82.5, 1e-9);
    }

    /// Missing data MUST always be represented as `Option::None`, NEVER zero.
    #[test]
    fn missing_data_is_always_none_never_zero() {
        let target = day(2026, 7, 15);
        let summary = compute_health_summary(target, &HealthSummaryInput::default());

        assert_eq!(summary.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(summary.readiness.score, None);
        assert_eq!(
            summary.readiness.missing_reasons,
            vec![
                REASON_SLEEP_MISSING.to_string(),
                REASON_HRV_MISSING.to_string(),
                REASON_RHR_MISSING.to_string(),
            ]
        );
        assert_eq!(summary.readiness.components.sleep_score, None);
        assert_eq!(summary.readiness.components.hrv_score, None);
        assert_eq!(summary.readiness.components.rhr_score, None);
        assert_eq!(summary.readiness.inputs.last_night_sleep_hours, None);
        assert_eq!(summary.readiness.inputs.hrv_value_ms, None);
        assert_eq!(summary.readiness.inputs.hrv_baseline_ms, None);
        assert_eq!(summary.readiness.inputs.rhr_bpm, None);
        assert_eq!(summary.readiness.inputs.rhr_baseline_bpm, None);

        assert!(summary.readiness_components.hrv_scores.is_empty());
        assert_eq!(summary.readiness_components.resting_score, None);
        assert_eq!(summary.readiness_components.resting_raw_score, None);
        assert_eq!(summary.readiness_components.resting_baseline_days, 0);
        assert_eq!(summary.readiness_components.resting_source_device_id, None);
        assert_eq!(summary.readiness_components.sleep_score, None);
        assert_eq!(summary.readiness_components.sleep_raw_score, None);
        assert_eq!(summary.readiness_components.sleep_baseline_days, 0);
        assert!(summary.readiness_components.is_estimate);

        assert!(summary.sleep.last_night.is_none());
        assert!(summary.sleep.naps.is_empty());
        assert_eq!(summary.sleep.sleep_baseline_days, 0);
        assert_eq!(summary.sleep.seven_day_average_asleep_ms, None);
        assert!(summary
            .sleep
            .history_7d
            .iter()
            .all(|p| p.asleep_duration_ms.is_none()
                && p.in_bed_duration_ms.is_none()
                && p.efficiency.is_none()));

        assert!(summary.hrv.selected.is_none());
        assert!(summary.hrv.baselines.is_empty());

        assert_eq!(summary.resting_hr.latest_bpm, None);
        assert_eq!(summary.resting_hr.baseline_median_bpm, None);

        assert_eq!(summary.strain.daily_load, None);
        assert_eq!(summary.strain.workout_load, None);
        assert_eq!(
            summary.strain.missing_reason.as_deref(),
            Some("Steps missing")
        );
        assert_eq!(summary.strain.seven_day_average, None);
        assert_eq!(summary.strain.inputs.total_workout_active_minutes, None);
        assert_eq!(summary.strain.inputs.daily_steps, None);

        assert_eq!(summary.daily_activity.steps, None);
        assert_eq!(summary.daily_activity.distance_meters, None);
        assert_eq!(summary.daily_activity.active_energy_kcal, None);
        assert!(!summary.daily_activity.may_include_duplicates);
    }

    /// Sleep efficiency is computed ONLY when both `asleep_duration_ms` and `in_bed_duration_ms`
    /// exist and `in_bed_duration_ms > 0`.
    #[test]
    fn sleep_efficiency_requires_positive_in_bed_duration() {
        let target = day(2026, 8, 1);
        let start = day_ts_ms(target - Duration::days(1), 23);

        let missing_in_bed = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: vec![SleepEntryInput {
                    sleep_date: target,
                    start_ms: start,
                    end_ms: start + 7 * 3_600_000,
                    asleep_duration_ms: 7 * 3_600_000,
                    in_bed_duration_ms: None,
                    stages: vec![],
                    source_label: "Wearable".to_string(),
                }],
                ..Default::default()
            },
        );
        let night = missing_in_bed.sleep.last_night.unwrap();
        assert_eq!(night.in_bed_duration_ms, None);
        assert_eq!(night.efficiency, None);
        assert_eq!(night.stage_totals_ms, None);

        let zero_in_bed = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: vec![SleepEntryInput {
                    sleep_date: target,
                    start_ms: start,
                    end_ms: start + 7 * 3_600_000,
                    asleep_duration_ms: 7 * 3_600_000,
                    in_bed_duration_ms: Some(0),
                    stages: vec![],
                    source_label: "Wearable".to_string(),
                }],
                ..Default::default()
            },
        );
        let night_zero = zero_in_bed.sleep.last_night.unwrap();
        assert_eq!(night_zero.in_bed_duration_ms, None);
        assert_eq!(night_zero.efficiency, None);
    }

    /// Acceptance Criterion 30: HRV baselines are strictly isolated by `(method, device_id)`.
    /// SDNN and RMSSD are NEVER combined into a single baseline — even when switching primary watches
    /// or when the same device emits two different methods.
    #[test]
    fn criterion_30_hrv_baselines_strictly_separated_by_method_and_device() {
        let target = day(2026, 8, 20);
        let mut hrv_samples = Vec::new();
        let mut rhr_samples = Vec::new();

        // Watch A (SDNN): 14 baseline days @ 40.0 ms + today @ 44.0 ms
        for offset in 1..=14 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: "SDNN".to_string(), // case-insensitive normalization check
                value_ms: 40.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 44.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 60.0,
            source_label: Some("Watch A".to_string()),
        });

        // Watch B (RMSSD): only 4 baseline days @ 90.0 ms + today @ 95.0 ms
        for offset in 1..=4 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_b".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 90.0,
                source_label: Some("Watch B".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_b".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: "RMSSD".to_string(),
            value_ms: 95.0,
            source_label: Some("Watch B".to_string()),
        });

        // Also add 10 baseline days of RMSSD from Watch A (same device_id, different method!)
        for offset in 1..=10 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 5),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 75.0,
                source_label: Some("Watch A".to_string()),
            });
        }

        let mut sleep = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 23);
            sleep.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 23);
        sleep.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });

        // Policy 1: primary watch is watch_b today -> watch_b (rmssd) has only 4 baseline days
        // and MUST NOT borrow watch_a's 14-day SDNN or 10-day RMSSD baseline!
        let mut policy_b = WatchPriorityPolicy::new();
        policy_b.append_version(0, Some("watch_a".to_string()));
        policy_b.append_version(day_ts_ms(target, 0), Some("watch_b".to_string()));

        let res_b = compute_health_summary(
            target,
            &HealthSummaryInput {
                policy: policy_b,
                sleep_entries: sleep.clone(),
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: rhr_samples.clone(),
                ..Default::default()
            },
        );

        assert_eq!(res_b.hrv.baselines.len(), 3);
        let sdnn_a = res_b
            .hrv
            .baselines
            .iter()
            .find(|b| b.method == "sdnn" && b.device_id == "watch_a")
            .unwrap();
        assert_approx(sdnn_a.baseline_median_ms.unwrap(), 40.0, 1e-9);
        assert_eq!(sdnn_a.baseline_days, 14);

        let rmssd_a = res_b
            .hrv
            .baselines
            .iter()
            .find(|b| b.method == "rmssd" && b.device_id == "watch_a")
            .unwrap();
        assert_approx(rmssd_a.baseline_median_ms.unwrap(), 75.0, 1e-9);
        assert_eq!(rmssd_a.baseline_days, 10);

        let rmssd_b = res_b
            .hrv
            .baselines
            .iter()
            .find(|b| b.method == "rmssd" && b.device_id == "watch_b")
            .unwrap();
        assert_eq!(rmssd_b.baseline_median_ms, None);
        assert_eq!(rmssd_b.baseline_days, 4);

        let sel_b = res_b.hrv.selected.as_ref().unwrap();
        assert_eq!(sel_b.device_id, "watch_b");
        assert_eq!(sel_b.method, "rmssd");
        assert_eq!(sel_b.baseline_median_ms, None);
        assert_eq!(res_b.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(res_b.readiness.score, None);
        assert!(res_b
            .readiness
            .missing_reasons
            .contains(&"hrv_baseline_insufficient".to_string()));

        // Policy 2: primary watch stays watch_a -> watch_a (sdnn) uses ONLY its 40.0 ms SDNN baseline
        let mut policy_a = WatchPriorityPolicy::new();
        policy_a.append_version(0, Some("watch_a".to_string()));
        let res_a = compute_health_summary(
            target,
            &HealthSummaryInput {
                policy: policy_a,
                sleep_entries: sleep,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );
        let sel_a = res_a.hrv.selected.as_ref().unwrap();
        assert_eq!(sel_a.device_id, "watch_a");
        assert_eq!(sel_a.method, "sdnn");
        assert_approx(sel_a.baseline_median_ms.unwrap(), 40.0, 1e-9);
        // HRV component: 75 + 100 * (44 - 40) / 40 = 85.0
        assert_approx(res_a.readiness.components.hrv_score.unwrap(), 85.0, 1e-9);
        assert_eq!(res_a.readiness.status, ReadinessStatus::Ready);
    }

    /// Source priority order: active primary watch at timestamp -> another watch/wearable ->
    /// remaining sources -> lexicographically smallest `device_id`.
    #[test]
    fn source_priority_order_and_policy_timestamp_cutover() {
        let target = day(2026, 9, 10);
        let cutover_day = day(2026, 9, 5);

        let mut policy = WatchPriorityPolicy::new();
        policy.append_version(0, Some("watch_z".to_string()));
        policy.append_version(day_ts_ms(cutover_day, 0), Some("watch_b".to_string()));

        // On day 2026-09-03 (before cutover): watch_z is active primary watch -> beats watch_a & phone_a
        // On day 2026-09-10 (after cutover): watch_b is active primary watch -> beats watch_a & watch_z
        let mut rhr = Vec::new();
        for offset in 1..=10 {
            let d = target - Duration::days(offset);
            let ts = day_ts_ms(d, 6);
            rhr.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "phone_a".to_string(),
                device_kind: HealthDeviceKind::Phone,
                bpm: 90.0,
                source_label: Some("Phone A".to_string()),
            });
            rhr.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 70.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "watch_z".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 55.0,
                source_label: Some("Watch Z".to_string()),
            });
            rhr.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "watch_b".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 61.0,
                source_label: Some("Watch B".to_string()),
            });
        }
        // Target day: only non-primary watches watch_m and watch_c + phone_a -> watch_c wins (watch > phone, "watch_c" < "watch_m")
        rhr.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "phone_a".to_string(),
            device_kind: HealthDeviceKind::Phone,
            bpm: 88.0,
            source_label: Some("Phone A".to_string()),
        });
        rhr.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_m".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 64.0,
            source_label: Some("Watch M".to_string()),
        });
        rhr.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_c".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 58.0,
            source_label: Some("Watch C".to_string()),
        });

        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                policy,
                resting_hr_samples: rhr,
                ..Default::default()
            },
        );

        // Today winner is watch_c (58.0)
        assert_eq!(
            summary.resting_hr.selected_device_id.as_deref(),
            Some("watch_c")
        );
        assert_approx(summary.resting_hr.latest_bpm.unwrap(), 58.0, 1e-9);
        // Historical 10 baseline days:
        // Sept 1, 2, 3, 4 (4 days before cutover) => watch_z (55.0)
        // Sept 5, 6, 7, 8, 9 (5 days on/after cutover) => watch_b (61.0)
        // Aug 31 (1 day before cutover) => watch_z (55.0)
        // Total: five 55.0s and five 61.0s => exact median = 58.0!
        assert_eq!(summary.resting_hr.baseline_days, 10);
        assert_approx(summary.resting_hr.baseline_median_bpm.unwrap(), 58.0, 1e-9);
    }

    #[test]
    fn editable_sleep_goal_clamping_and_strain_edge_cases() {
        let target = day(2026, 10, 1);
        let mut hrv = Vec::new();
        let mut rhr = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            hrv.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "w1".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 50.0,
                source_label: None,
            });
            rhr.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "w1".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: None,
            });
        }
        // Extreme positive HRV (+50% -> 75+50=125 -> clamped to 100.0)
        // Extreme high RHR (+50% -> 75-100=-25 -> clamped to 0.0)
        hrv.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "w1".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 75.0,
            source_label: None,
        });
        rhr.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "w1".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 90.0,
            source_label: None,
        });
        let mut sleep_entries = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 23);
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 7 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "w1".to_string(),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 23);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 7 * 3_600_000 + 1_800_000,
            asleep_duration_ms: 7 * 3_600_000 + 1_800_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "w1".to_string(),
        });
        // 7.5h asleep with editable goal 7.0h -> capped at 100.0
        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig {
                    sleep_goal_hours: 7.0,
                },
                sleep_entries,
                hrv_samples: hrv,
                resting_hr_samples: rhr,
                canonical_workouts: vec![
                    // Out-of-range review_effort (0 and 11) must fall back to default 5.0
                    CanonicalWorkoutSummaryInput {
                        canonical_id: "cw_bad_effort_low".to_string(),
                        date: target,
                        title: Some("Ride".to_string()),
                        subtype: "cycling_outdoor".to_string(),
                        duration_ms: 20 * 60_000,
                        review_effort: Some(0),
                        source_label: "w1".to_string(),
                    },
                    CanonicalWorkoutSummaryInput {
                        canonical_id: "cw_bad_effort_high".to_string(),
                        date: target,
                        title: Some("Walk".to_string()),
                        subtype: "walking".to_string(),
                        duration_ms: 10 * 60_000,
                        review_effort: Some(11),
                        source_label: "w1".to_string(),
                    },
                ],
                // Missing steps on target day -> NO strain total (`daily_load == None`),
                // workout_load alone = 30.0 with missing_reason = "Steps missing",
                // and no prior days with valid strain -> seven_day_average == None.
                daily_activity: vec![],
                ..Default::default()
            },
        );

        assert_approx(summary.readiness.components.hrv_score.unwrap(), 100.0, 1e-9);
        assert_approx(summary.readiness.components.rhr_score.unwrap(), 0.0, 1e-9);
        assert_approx(
            summary.readiness.components.sleep_score.unwrap(),
            100.0,
            1e-9,
        );
        // 0.4*100 + 0.3*0 + 0.3*100 = 70.0
        assert_approx(summary.readiness.score.unwrap(), 70.0, 1e-9);
        assert_eq!(summary.strain.daily_load, None);
        assert_approx(summary.strain.workout_load.unwrap(), 30.0, 1e-9);
        assert_eq!(
            summary.strain.missing_reason.as_deref(),
            Some("Steps missing")
        );
        assert_eq!(summary.strain.seven_day_average, None);
        assert_eq!(summary.strain.inputs.default_effort_used_count, 2);
        assert_eq!(summary.daily_activity.steps, None);
    }

    #[test]
    fn date_from_timestamp_respects_timezone_offset() {
        // 2026-06-15T03:00:00Z -> UTC is June 15, UTC-07:00 is June 14 (20:00)
        let ts = day_ts_ms(day(2026, 6, 15), 3);
        assert_eq!(date_from_timestamp_ms(ts, 0), day(2026, 6, 15));
        assert_eq!(date_from_timestamp_ms(ts, -420), day(2026, 6, 14));
        assert_eq!(date_from_timestamp_ms(ts, 540), day(2026, 6, 15));
    }

    #[test]
    fn readiness_components_emits_per_device_method_hrv_scores_and_resting_score_only_with_seven_day_baselines(
    ) {
        let target = day(2026, 11, 15);
        let mut policy = WatchPriorityPolicy::new();
        policy.append_version(0, Some("watch_a".to_string()));

        let mut hrv_samples = Vec::new();

        // 1. watch_b / RMSSD (mixed case -> normalized "rmssd"): 10 baseline days @ 80.0 ms, today 88.0 ms
        //    raw = 75 + 100 * (88 - 80) / 80 = 85.0 -> score = 85
        for offset in 1..=10 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_b".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: "RMSSD".to_string(),
                value_ms: 80.0,
                source_label: Some("Watch B".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_b".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: "RmSsD".to_string(),
            value_ms: 88.0,
            source_label: Some("Watch B".to_string()),
        });

        // 2. watch_a / SDNN (exact 7-day baseline boundary): 7 baseline days @ 50.0 ms, today 51.2 ms
        //    raw = 75 + 100 * (51.2 - 50.0) / 50.0 = 77.4 -> rounded score = 77
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: "SDNN".to_string(),
                value_ms: 50.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 51.2,
            source_label: Some("Watch A".to_string()),
        });

        // 3. watch_a / RMSSD (same device, distinct method): 14 baseline days @ 60.0 ms, today 90.0 ms
        //    unclamped = 75 + 50 = 125.0 -> clamped raw = 100.0 -> score = 100
        for offset in 1..=14 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 5),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 60.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 5),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 90.0,
            source_label: Some("Watch A".to_string()),
        });

        // 4. watch_c / rmssd: only 6 baseline days + today -> MUST NEVER be emitted!
        for offset in 1..=6 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_c".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 70.0,
                source_label: Some("Watch C".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_c".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 75.0,
            source_label: Some("Watch C".to_string()),
        });

        // 5. watch_d / sdnn: 12 baseline days, NO today reading -> MUST NOT be emitted!
        for offset in 1..=12 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_d".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: 55.0,
                source_label: Some("Watch D".to_string()),
            });
        }

        let build_rhr = |baseline_days: i64, include_today: bool| -> Vec<RestingHrSampleInput> {
            let mut rhr = Vec::new();
            for offset in 1..=baseline_days {
                let d = target - Duration::days(offset);
                rhr.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            if include_today {
                rhr.push(RestingHrSampleInput {
                    recorded_date: target,
                    recorded_at_ms: day_ts_ms(target, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 57.5, // 75 - 200 * (-2.5 / 60.0) = 83.3333... -> rounded 83
                    source_label: Some("Watch A".to_string()),
                });
            }
            rhr
        };

        let mut sleep_entries = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 22);
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 22);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 25_920_000, // 7.2h / 8.0h => 90.0
            in_bed_duration_ms: Some(28_800_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });

        // Case A: 6 RHR baseline days (< 7) -> resting_score is None, but HRV scores & sleep_score
        // are still independently emitted!
        let six_day_rhr_summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig::default(),
                policy: policy.clone(),
                sleep_entries: sleep_entries.clone(),
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: build_rhr(6, true),
                ..Default::default()
            },
        );
        let rc_six = &six_day_rhr_summary.readiness_components;
        assert!(rc_six.is_estimate);
        assert_eq!(rc_six.resting_score, None);
        assert_eq!(rc_six.resting_raw_score, None);
        assert_eq!(rc_six.resting_baseline_days, 6);
        assert_eq!(rc_six.resting_source_device_id.as_deref(), Some("watch_a"));
        assert_eq!(rc_six.sleep_score, Some(90));
        assert_approx(rc_six.sleep_raw_score.unwrap(), 90.0, 1e-9);

        // Deterministic (device_id, method) order: (watch_a, rmssd), (watch_a, sdnn), (watch_b, rmssd)
        assert_eq!(rc_six.hrv_scores.len(), 3);
        let keys: Vec<(&str, &str)> = rc_six
            .hrv_scores
            .iter()
            .map(|s| (s.device_id.as_str(), s.method.as_str()))
            .collect();
        assert_eq!(
            keys,
            vec![
                ("watch_a", "rmssd"),
                ("watch_a", "sdnn"),
                ("watch_b", "rmssd"),
            ]
        );

        assert_eq!(rc_six.hrv_scores[0].score, 100);
        assert_approx(rc_six.hrv_scores[0].raw_score, 100.0, 1e-9);
        assert_eq!(rc_six.hrv_scores[0].baseline_days, 14);
        assert_approx(rc_six.hrv_scores[0].baseline_ms, 60.0, 1e-9);
        assert_approx(rc_six.hrv_scores[0].last_night_ms, 90.0, 1e-9);

        assert_eq!(rc_six.hrv_scores[1].score, 77);
        assert_approx(rc_six.hrv_scores[1].raw_score, 77.4, 1e-9);
        assert_eq!(rc_six.hrv_scores[1].baseline_days, 7);
        assert_approx(rc_six.hrv_scores[1].baseline_ms, 50.0, 1e-9);
        assert_approx(rc_six.hrv_scores[1].last_night_ms, 51.2, 1e-9);

        assert_eq!(rc_six.hrv_scores[2].score, 85);
        assert_approx(rc_six.hrv_scores[2].raw_score, 85.0, 1e-9);
        assert_eq!(rc_six.hrv_scores[2].baseline_days, 10);
        assert_approx(rc_six.hrv_scores[2].baseline_ms, 80.0, 1e-9);
        assert_approx(rc_six.hrv_scores[2].last_night_ms, 88.0, 1e-9);

        // Case B: 7 RHR baseline days + today -> resting_score emitted!
        let seven_day_rhr_summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig::default(),
                policy: policy.clone(),
                sleep_entries,
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: build_rhr(7, true),
                ..Default::default()
            },
        );
        let rc_seven = &seven_day_rhr_summary.readiness_components;
        assert_eq!(rc_seven.resting_score, Some(83));
        assert_approx(rc_seven.resting_raw_score.unwrap(), 83.333_333_333, 1e-6);
        assert_eq!(rc_seven.resting_baseline_days, 7);
        assert_eq!(
            rc_seven.resting_source_device_id.as_deref(),
            Some("watch_a")
        );

        // Case C: 7 RHR baseline days WITHOUT today's reading, and NO sleep -> both None.
        let no_today_rhr_or_sleep = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig::default(),
                policy,
                sleep_entries: vec![],
                hrv_samples,
                resting_hr_samples: build_rhr(7, false),
                ..Default::default()
            },
        );
        let rc_missing_today = &no_today_rhr_or_sleep.readiness_components;
        assert_eq!(rc_missing_today.resting_score, None);
        assert_eq!(rc_missing_today.resting_raw_score, None);
        assert_eq!(rc_missing_today.resting_baseline_days, 7);
        assert_eq!(rc_missing_today.resting_source_device_id, None);
        assert_eq!(rc_missing_today.sleep_score, None);
        assert_eq!(rc_missing_today.sleep_raw_score, None);
        assert_eq!(rc_missing_today.hrv_scores.len(), 3);
    }

    #[test]
    fn readiness_baseline_window_includes_day_minus_28_excludes_day_minus_29_and_excludes_today() {
        let target = day(2026, 12, 1);
        let mut sleep_entries = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 22);
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 22);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });

        let make_hrv = |date: NaiveDate, value_ms: f64| HrvSampleInput {
            recorded_date: date,
            recorded_at_ms: day_ts_ms(date, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms,
            source_label: Some("Watch A".to_string()),
        };
        let make_rhr = |date: NaiveDate, bpm: f64| RestingHrSampleInput {
            recorded_date: date,
            recorded_at_ms: day_ts_ms(date, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm,
            source_label: Some("Watch A".to_string()),
        };

        // Base fixture: 6 days inside [T - 27, T - 1], an extreme outlier on T - 29 (excluded),
        // and an extreme value on T (excluded from baseline median).
        let six_day_offsets_hrv = [
            (1, 40.0),
            (2, 42.0),
            (3, 44.0),
            (4, 56.0),
            (5, 58.0),
            (6, 60.0),
        ];
        let six_day_offsets_rhr = [
            (1, 52.0),
            (2, 54.0),
            (3, 56.0),
            (4, 64.0),
            (5, 66.0),
            (6, 68.0),
        ];

        let mut hrv_6: Vec<HrvSampleInput> = six_day_offsets_hrv
            .iter()
            .map(|&(off, val)| make_hrv(target - Duration::days(off), val))
            .collect();
        let mut rhr_6: Vec<RestingHrSampleInput> = six_day_offsets_rhr
            .iter()
            .map(|&(off, val)| make_rhr(target - Duration::days(off), val))
            .collect();

        // Day T - 29 extreme outliers (MUST be excluded from the 28-day window).
        hrv_6.push(make_hrv(target - Duration::days(29), 9_999.0));
        rhr_6.push(make_rhr(target - Duration::days(29), 199.0));
        // Today (T) extreme values (MUST be excluded from baseline medians).
        hrv_6.push(make_hrv(target, 500.0));
        rhr_6.push(make_rhr(target, 200.0));

        // 1. Without T - 28: only 6 valid baseline days (T - 29 and T are both excluded).
        let res_6 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_entries.clone(),
                hrv_samples: hrv_6.clone(),
                resting_hr_samples: rhr_6.clone(),
                ..Default::default()
            },
        );
        assert_eq!(res_6.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(res_6.readiness.score, None);
        assert_eq!(res_6.readiness.inputs.hrv_baseline_days, 6);
        assert_eq!(res_6.readiness.inputs.hrv_baseline_ms, None);
        assert_eq!(res_6.readiness.inputs.rhr_baseline_days, 6);
        assert_eq!(res_6.readiness.inputs.rhr_baseline_bpm, None);
        assert!(res_6.readiness_components.hrv_scores.is_empty());
        assert_eq!(res_6.readiness_components.resting_score, None);

        // 2. Add T - 28 -> brings count 6 -> 7 (odd median directly affected by T - 28).
        //    Sorted HRV: [40, 42, 44, 50, 56, 58, 60] => median = 50.0
        //    Sorted RHR: [52, 54, 56, 60, 64, 66, 68] => median = 60.0
        let mut hrv_7 = hrv_6;
        let mut rhr_7 = rhr_6;
        hrv_7.push(make_hrv(target - Duration::days(28), 50.0));
        rhr_7.push(make_rhr(target - Duration::days(28), 60.0));

        let res_7 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_entries.clone(),
                hrv_samples: hrv_7.clone(),
                resting_hr_samples: rhr_7.clone(),
                ..Default::default()
            },
        );
        assert_eq!(res_7.readiness.status, ReadinessStatus::Ready);
        assert_eq!(res_7.readiness.inputs.hrv_baseline_days, 7);
        assert_approx(res_7.readiness.inputs.hrv_baseline_ms.unwrap(), 50.0, 1e-9);
        assert_eq!(res_7.readiness.inputs.rhr_baseline_days, 7);
        assert_approx(res_7.readiness.inputs.rhr_baseline_bpm.unwrap(), 60.0, 1e-9);
        assert_eq!(res_7.readiness_components.hrv_scores.len(), 1);
        assert_eq!(res_7.readiness_components.hrv_scores[0].baseline_days, 7);
        assert_approx(
            res_7.readiness_components.hrv_scores[0].baseline_ms,
            50.0,
            1e-9,
        );
        assert_eq!(res_7.readiness_components.resting_baseline_days, 7);
        // Today HRV=500 -> clamped 100, RHR=200 -> clamped 0, Sleep=8h/8h -> 100 => 0.4*100 + 0.3*0 + 0.3*100 = 70.0
        assert_approx(res_7.readiness.score.unwrap(), 70.0, 1e-9);

        // 3. Even 8-day baseline: add T - 15 -> 8 days total.
        //    Sorted HRV: [40, 42, 44, 50, 54, 56, 58, 60] => median = (50 + 54) / 2 = 52.0
        //    Sorted RHR: [52, 54, 56, 60, 62, 64, 66, 68] => median = (60 + 62) / 2 = 61.0
        let mut hrv_8 = hrv_7;
        let mut rhr_8 = rhr_7;
        hrv_8.push(make_hrv(target - Duration::days(15), 54.0));
        rhr_8.push(make_rhr(target - Duration::days(15), 62.0));

        let res_8 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_entries.clone(),
                hrv_samples: hrv_8,
                resting_hr_samples: rhr_8,
                ..Default::default()
            },
        );
        assert_eq!(res_8.readiness.status, ReadinessStatus::Ready);
        assert_eq!(res_8.readiness.inputs.hrv_baseline_days, 8);
        assert_approx(res_8.readiness.inputs.hrv_baseline_ms.unwrap(), 52.0, 1e-9);
        assert_eq!(res_8.readiness.inputs.rhr_baseline_days, 8);
        assert_approx(res_8.readiness.inputs.rhr_baseline_bpm.unwrap(), 61.0, 1e-9);
        assert_eq!(res_8.readiness_components.hrv_scores[0].baseline_days, 8);
        assert_approx(
            res_8.readiness_components.hrv_scores[0].baseline_ms,
            52.0,
            1e-9,
        );

        // 4. Even 28-day full baseline [T - 28, T - 1] with T - 29 and T extreme values excluded.
        //    HRV: 41.0..=68.0 => 14th = 54.0, 15th = 55.0 => median = 54.5
        //    RHR: 51.0..=78.0 => 14th = 64.0, 15th = 65.0 => median = 64.5
        let mut hrv_28 = Vec::new();
        let mut rhr_28 = Vec::new();
        for offset in 1..=28 {
            let d = target - Duration::days(offset);
            hrv_28.push(make_hrv(d, 40.0 + offset as f64));
            rhr_28.push(make_rhr(d, 50.0 + offset as f64));
        }
        hrv_28.push(make_hrv(target - Duration::days(29), 9_999.0));
        rhr_28.push(make_rhr(target - Duration::days(29), 199.0));
        hrv_28.push(make_hrv(target, 500.0));
        rhr_28.push(make_rhr(target, 200.0));

        let res_28 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries,
                hrv_samples: hrv_28,
                resting_hr_samples: rhr_28,
                ..Default::default()
            },
        );
        assert_eq!(res_28.readiness.status, ReadinessStatus::Ready);
        assert_eq!(res_28.readiness.inputs.hrv_baseline_days, 28);
        assert_approx(res_28.readiness.inputs.hrv_baseline_ms.unwrap(), 54.5, 1e-9);
        assert_eq!(res_28.readiness.inputs.rhr_baseline_days, 28);
        assert_approx(
            res_28.readiness.inputs.rhr_baseline_bpm.unwrap(),
            64.5,
            1e-9,
        );
        assert_eq!(res_28.readiness_components.hrv_scores[0].baseline_days, 28);
        assert_approx(
            res_28.readiness_components.hrv_scores[0].baseline_ms,
            54.5,
            1e-9,
        );
        assert_eq!(res_28.readiness_components.resting_baseline_days, 28);
    }

    #[test]
    fn readiness_exact_clamp_boundaries_for_hrv_rhr_and_sleep() {
        let hrv_base = 80.0;
        let rhr_base = 64.0;

        // Direct single-source-of-truth component boundary checks:
        // HRV clamp boundaries: 0.25*base -> 0, <0.25*base -> 0, base -> 75, 1.25*base -> 100, >1.25*base -> 100.
        assert_approx(
            compute_hrv_component_score(0.25 * hrv_base, hrv_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(0.10 * hrv_base, hrv_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(hrv_base, hrv_base).unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(1.25 * hrv_base, hrv_base).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(1.60 * hrv_base, hrv_base).unwrap(),
            100.0,
            1e-9,
        );

        // RHR clamp boundaries: 1.375*base -> 0, >1.375*base -> 0, base -> 75, 0.875*base -> 100, <0.875*base -> 100.
        assert_approx(
            compute_rhr_component_score(1.375 * rhr_base, rhr_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(1.50 * rhr_base, rhr_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(rhr_base, rhr_base).unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(0.875 * rhr_base, rhr_base).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(0.75 * rhr_base, rhr_base).unwrap(),
            100.0,
            1e-9,
        );

        // Sleep component boundaries with default 8h goal and custom 7.5h goal.
        assert_approx(compute_sleep_component_score(4.0, 8.0).unwrap(), 50.0, 1e-9);
        assert_approx(
            compute_sleep_component_score(8.0, 8.0).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_sleep_component_score(10.0, 8.0).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_sleep_component_score(3.75, 7.5).unwrap(),
            50.0,
            1e-9,
        );
        assert_approx(
            compute_sleep_component_score(7.5, 7.5).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_sleep_component_score(9.0, 7.5).unwrap(),
            100.0,
            1e-9,
        );

        // Exact weighted combination at asymmetric scores:
        // 0.4 * 100 + 0.3 * 0 + 0.3 * 50 = 55.0
        assert_approx(compute_readiness_score(100.0, 0.0, 50.0), 55.0, 1e-9);
        // 0.4 * 0 + 0.3 * 100 + 0.3 * 100 = 60.0
        assert_approx(compute_readiness_score(0.0, 100.0, 100.0), 60.0, 1e-9);

        // End-to-end verification through compute_health_summary for both ReadinessSummary and VaultReadinessComponents.
        let target = day(2026, 12, 10);
        let run_case = |today_hrv: f64, today_rhr: f64, sleep_hours: f64, goal_hours: f64| {
            let mut hrv_samples = Vec::new();
            let mut rhr_samples = Vec::new();
            for offset in 1..=7 {
                let d = target - Duration::days(offset);
                hrv_samples.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_RMSSD.to_string(),
                    value_ms: hrv_base,
                    source_label: Some("Watch A".to_string()),
                });
                rhr_samples.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: rhr_base,
                    source_label: Some("Watch A".to_string()),
                });
            }
            hrv_samples.push(HrvSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: today_hrv,
                source_label: Some("Watch A".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: today_rhr,
                source_label: Some("Watch A".to_string()),
            });
            let mut sleep_entries = Vec::new();
            for offset in 1..=7 {
                let d = target - Duration::days(offset);
                let s = day_ts_ms(d - Duration::days(1), 22);
                sleep_entries.push(SleepEntryInput {
                    sleep_date: d,
                    start_ms: s,
                    end_ms: s + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
            }
            let sleep_start = day_ts_ms(target - Duration::days(1), 22);
            let asleep_ms = (sleep_hours * 3_600_000.0).round() as i64;
            sleep_entries.push(SleepEntryInput {
                sleep_date: target,
                start_ms: sleep_start,
                end_ms: sleep_start + asleep_ms.max(8 * 3_600_000),
                asleep_duration_ms: asleep_ms,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            compute_health_summary(
                target,
                &HealthSummaryInput {
                    config: HealthSummaryConfig {
                        sleep_goal_hours: goal_hours,
                    },
                    sleep_entries,
                    hrv_samples,
                    resting_hr_samples: rhr_samples,
                    ..Default::default()
                },
            )
        };

        // Sleep asleep == 0 -> treated as missing ("sleep_missing"), readiness None.
        let zero_sleep = run_case(hrv_base, rhr_base, 0.0, 8.0);
        assert_eq!(zero_sleep.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(zero_sleep.readiness.score, None);
        assert_eq!(
            zero_sleep.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );
        assert_eq!(zero_sleep.readiness.components.sleep_score, None);
        assert_eq!(zero_sleep.readiness_components.sleep_score, None);
        assert_eq!(zero_sleep.readiness_components.sleep_raw_score, None);

        // Asymmetric case 1: HRV=1.25*base (100), RHR=1.375*base (0), Sleep=4h/8h (50) => 55.0.
        let asym_1 = run_case(1.25 * hrv_base, 1.375 * rhr_base, 4.0, 8.0);
        assert_eq!(asym_1.readiness.status, ReadinessStatus::Ready);
        assert_approx(asym_1.readiness.components.hrv_score.unwrap(), 100.0, 1e-9);
        assert_approx(asym_1.readiness.components.rhr_score.unwrap(), 0.0, 1e-9);
        assert_approx(asym_1.readiness.components.sleep_score.unwrap(), 50.0, 1e-9);
        assert_approx(asym_1.readiness.score.unwrap(), 55.0, 1e-9);
        assert_eq!(asym_1.readiness_components.hrv_scores[0].score, 100);
        assert_eq!(asym_1.readiness_components.resting_score, Some(0));
        assert_eq!(asym_1.readiness_components.sleep_score, Some(50));

        // Asymmetric case 2: HRV=0.25*base (0), RHR=0.875*base (100), Sleep=10h/8h (100) => 60.0.
        let asym_2 = run_case(0.25 * hrv_base, 0.875 * rhr_base, 10.0, 8.0);
        assert_eq!(asym_2.readiness.status, ReadinessStatus::Ready);
        assert_approx(asym_2.readiness.components.hrv_score.unwrap(), 0.0, 1e-9);
        assert_approx(asym_2.readiness.components.rhr_score.unwrap(), 100.0, 1e-9);
        assert_approx(
            asym_2.readiness.components.sleep_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(asym_2.readiness.score.unwrap(), 60.0, 1e-9);
        assert_eq!(asym_2.readiness_components.hrv_scores[0].score, 0);
        assert_eq!(asym_2.readiness_components.resting_score, Some(100));
        assert_eq!(asym_2.readiness_components.sleep_score, Some(100));

        // Beyond-clamp values + custom global goal 7.5h:
        // HRV < 0.25*base (0), RHR < 0.875*base (100), Sleep 3.75h / 7.5h (50) => 0.4*0 + 0.3*100 + 0.3*50 = 45.0.
        let custom_half = run_case(0.10 * hrv_base, 0.70 * rhr_base, 3.75, 7.5);
        assert_approx(
            custom_half.readiness.components.hrv_score.unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            custom_half.readiness.components.rhr_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            custom_half.readiness.components.sleep_score.unwrap(),
            50.0,
            1e-9,
        );
        assert_approx(custom_half.readiness.score.unwrap(), 45.0, 1e-9);

        // HRV > 1.25*base (100), RHR > 1.375*base (0), Sleep 7.5h / 7.5h (100) => 70.0.
        let custom_exact = run_case(1.50 * hrv_base, 1.50 * rhr_base, 7.5, 7.5);
        assert_approx(
            custom_exact.readiness.components.hrv_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            custom_exact.readiness.components.rhr_score.unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            custom_exact.readiness.components.sleep_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(custom_exact.readiness.score.unwrap(), 70.0, 1e-9);

        // At-baseline HRV (75), at-baseline RHR (75), Sleep 9.0h / 7.5h (100) => 0.4*75 + 0.3*75 + 0.3*100 = 82.5.
        let custom_over = run_case(hrv_base, rhr_base, 9.0, 7.5);
        assert_approx(
            custom_over.readiness.components.hrv_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            custom_over.readiness.components.rhr_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            custom_over.readiness.components.sleep_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(custom_over.readiness.score.unwrap(), 82.5, 1e-9);
    }

    #[test]
    fn readiness_absent_with_reason_codes_when_any_component_missing_or_under_seven_days() {
        let target = day(2026, 12, 15);
        let build_fixture = |hrv_days: i64,
                             include_today_hrv: bool,
                             rhr_days: i64,
                             include_today_rhr: bool,
                             include_sleep: bool| {
            let mut hrv_samples = Vec::new();
            for offset in 1..=hrv_days {
                let d = target - Duration::days(offset);
                hrv_samples.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_SDNN.to_string(),
                    value_ms: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            if include_today_hrv {
                hrv_samples.push(HrvSampleInput {
                    recorded_date: target,
                    recorded_at_ms: day_ts_ms(target, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_SDNN.to_string(),
                    value_ms: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }

            let mut rhr_samples = Vec::new();
            for offset in 1..=rhr_days {
                let d = target - Duration::days(offset);
                rhr_samples.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 58.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            if include_today_rhr {
                rhr_samples.push(RestingHrSampleInput {
                    recorded_date: target,
                    recorded_at_ms: day_ts_ms(target, 6),
                    device_id: "watch_a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 58.0,
                    source_label: Some("Watch A".to_string()),
                });
            }

            let sleep_entries = if include_sleep {
                let mut entries = Vec::new();
                for offset in 1..=7 {
                    let d = target - Duration::days(offset);
                    let s = day_ts_ms(d - Duration::days(1), 22);
                    entries.push(SleepEntryInput {
                        sleep_date: d,
                        start_ms: s,
                        end_ms: s + 8 * 3_600_000,
                        asleep_duration_ms: 8 * 3_600_000,
                        in_bed_duration_ms: Some(8 * 3_600_000),
                        stages: vec![],
                        source_label: "Watch A".to_string(),
                    });
                }
                let sleep_start = day_ts_ms(target - Duration::days(1), 22);
                entries.push(SleepEntryInput {
                    sleep_date: target,
                    start_ms: sleep_start,
                    end_ms: sleep_start + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
                entries
            } else {
                vec![]
            };

            compute_health_summary(
                target,
                &HealthSummaryInput {
                    sleep_entries,
                    hrv_samples,
                    resting_hr_samples: rhr_samples,
                    ..Default::default()
                },
            )
        };

        // (a) 6 HRV + 7 RHR + sleep
        let case_a = build_fixture(6, true, 7, true, true);
        assert_eq!(case_a.readiness.score, None);
        assert_eq!(case_a.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            case_a.readiness.missing_reasons,
            vec!["hrv_baseline_insufficient".to_string()]
        );
        assert!(case_a.readiness.components.hrv_score.is_none());
        assert!(case_a.readiness.components.rhr_score.is_some());
        assert!(case_a.readiness.components.sleep_score.is_some());
        assert!(case_a.readiness_components.hrv_scores.is_empty());
        assert!(case_a.readiness_components.resting_score.is_some());
        assert!(case_a.readiness_components.sleep_score.is_some());

        // (b) 7 HRV + 6 RHR + sleep
        let case_b = build_fixture(7, true, 6, true, true);
        assert_eq!(case_b.readiness.score, None);
        assert_eq!(case_b.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            case_b.readiness.missing_reasons,
            vec!["rhr_baseline_insufficient".to_string()]
        );
        assert!(case_b.readiness.components.hrv_score.is_some());
        assert!(case_b.readiness.components.rhr_score.is_none());
        assert!(case_b.readiness.components.sleep_score.is_some());
        assert_eq!(case_b.readiness_components.hrv_scores.len(), 1);
        assert!(case_b.readiness_components.resting_score.is_none());
        assert!(case_b.readiness_components.sleep_score.is_some());

        // (c) 7 HRV + 7 RHR + no sleep
        let case_c = build_fixture(7, true, 7, true, false);
        assert_eq!(case_c.readiness.score, None);
        assert_eq!(case_c.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            case_c.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );
        assert!(case_c.readiness.components.hrv_score.is_some());
        assert!(case_c.readiness.components.rhr_score.is_some());
        assert!(case_c.readiness.components.sleep_score.is_none());
        assert_eq!(case_c.readiness_components.hrv_scores.len(), 1);
        assert!(case_c.readiness_components.resting_score.is_some());
        assert!(case_c.readiness_components.sleep_score.is_none());

        // (d1) Missing today's HRV (7 baseline days exist)
        let case_d_hrv = build_fixture(7, false, 7, true, true);
        assert_eq!(case_d_hrv.readiness.score, None);
        assert_eq!(case_d_hrv.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            case_d_hrv.readiness.missing_reasons,
            vec!["hrv_missing".to_string()]
        );
        assert!(case_d_hrv.readiness.components.hrv_score.is_none());
        assert!(case_d_hrv.readiness.components.rhr_score.is_some());
        assert!(case_d_hrv.readiness.components.sleep_score.is_some());
        assert!(case_d_hrv.readiness_components.hrv_scores.is_empty());
        assert!(case_d_hrv.readiness_components.resting_score.is_some());
        assert!(case_d_hrv.readiness_components.sleep_score.is_some());

        // (d2) Missing today's RHR (7 baseline days exist)
        let case_d_rhr = build_fixture(7, true, 7, false, true);
        assert_eq!(case_d_rhr.readiness.score, None);
        assert_eq!(case_d_rhr.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            case_d_rhr.readiness.missing_reasons,
            vec!["rhr_missing".to_string()]
        );
        assert!(case_d_rhr.readiness.components.hrv_score.is_some());
        assert!(case_d_rhr.readiness.components.rhr_score.is_none());
        assert!(case_d_rhr.readiness.components.sleep_score.is_some());
        assert_eq!(case_d_rhr.readiness_components.hrv_scores.len(), 1);
        assert!(case_d_rhr.readiness_components.resting_score.is_none());
        assert!(case_d_rhr.readiness_components.sleep_score.is_some());
    }

    #[test]
    fn readiness_hrv_never_pools_across_methods_or_devices_to_reach_seven_days() {
        let target = day(2026, 12, 20);
        let mut hrv_samples = Vec::new();

        // 4 days (watch-a, sdnn) on offsets 1..=4
        for offset in 1..=4 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: 55.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        // 4 days (watch-a, rmssd) on distinct offsets 5..=8
        for offset in 5..=8 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 72.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        // 4 days (watch-b, sdnn) on distinct offsets 9..=12
        for offset in 9..=12 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-b".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: 58.0,
                source_label: Some("Watch B".to_string()),
            });
        }

        // Today's samples on all three series (12 baseline samples across 12 distinct days, 0 series reaching 7).
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 60.0,
            source_label: Some("Watch A".to_string()),
        });
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 75.0,
            source_label: Some("Watch A".to_string()),
        });
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-b".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 62.0,
            source_label: Some("Watch B".to_string()),
        });

        // Valid 7-day RHR + today RHR + today sleep so ONLY HRV prevents readiness.
        let mut rhr_samples = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 58.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        rhr_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 58.0,
            source_label: Some("Watch A".to_string()),
        });
        let mut sleep_entries = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 22);
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 22);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });

        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );

        assert_eq!(summary.readiness.score, None);
        assert_eq!(summary.readiness.status, ReadinessStatus::NotEnoughData);
        assert!(summary
            .readiness
            .missing_reasons
            .contains(&"hrv_baseline_insufficient".to_string()));
        assert_eq!(
            summary.readiness.missing_reasons,
            vec!["hrv_baseline_insufficient".to_string()]
        );
        assert!(summary.readiness.components.hrv_score.is_none());
        assert!(summary.readiness.components.rhr_score.is_some());
        assert!(summary.readiness.components.sleep_score.is_some());
        assert!(summary.readiness_components.hrv_scores.is_empty());
        assert!(summary.readiness_components.resting_score.is_some());
        assert!(summary.readiness_components.sleep_score.is_some());

        assert_eq!(summary.hrv.baselines.len(), 3);
        for series in &summary.hrv.baselines {
            assert_eq!(series.baseline_days, 4);
            assert_eq!(series.baseline_median_ms, None);
        }
    }

    #[test]
    fn readiness_last_night_sleep_uses_main_overnight_session_only_and_keeps_naps_separate() {
        let target = day(2026, 12, 22);
        let mut hrv_samples = Vec::new();
        let mut rhr_samples = Vec::new();
        let mut sleep_entries = Vec::new();

        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 60.0,
                source_label: Some("Watch Alpha".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 58.0,
                source_label: Some("Watch Alpha".to_string()),
            });
            let s = day_ts_ms(d - Duration::days(1), 22);
            sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 7 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch Alpha".to_string(),
            });
        }
        // Add a nap on target - 1 to confirm history_7d also uses ONLY the main overnight session.
        let prev_day = target - Duration::days(1);
        let prev_nap_start = day_ts_ms(prev_day, 14);
        sleep_entries.push(SleepEntryInput {
            sleep_date: prev_day,
            start_ms: prev_nap_start,
            end_ms: prev_nap_start + 2 * 3_600_000,
            asleep_duration_ms: 2 * 3_600_000,
            in_bed_duration_ms: Some(2 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 60.0,
            source_label: Some("Watch Alpha".to_string()),
        });
        rhr_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 58.0,
            source_label: Some("Watch Alpha".to_string()),
        });

        // Target day sessions:
        // 1. Main overnight sleep: 6.0h asleep, 7.5h in bed, with stages.
        let main_start = day_ts_ms(target - Duration::days(1), 23);
        let main_end = main_start + 27_000_000; // 7.5h
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: main_start,
            end_ms: main_end,
            asleep_duration_ms: 21_600_000,       // 6.0h
            in_bed_duration_ms: Some(27_000_000), // 7.5h -> efficiency = 0.80
            stages: vec![
                SleepStageSegmentInput {
                    start_ms: main_start,
                    end_ms: main_start + 7_200_000,
                    stage: SleepStageKind::Deep,
                },
                SleepStageSegmentInput {
                    start_ms: main_start + 7_200_000,
                    end_ms: main_start + 21_600_000,
                    stage: SleepStageKind::Core,
                },
            ],
            source_label: "Watch Alpha".to_string(),
        });
        // 2. Afternoon nap (added BEFORE morning nap to verify naps sorting by start_ms): 1.5h asleep.
        let afternoon_nap_start = day_ts_ms(target, 14);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: afternoon_nap_start,
            end_ms: afternoon_nap_start + 7_200_000,
            asleep_duration_ms: 5_400_000, // 1.5h
            in_bed_duration_ms: Some(7_200_000),
            stages: vec![SleepStageSegmentInput {
                start_ms: afternoon_nap_start,
                end_ms: afternoon_nap_start + 5_400_000,
                stage: SleepStageKind::Rem,
            }],
            source_label: "Watch Alpha".to_string(),
        });
        // 3. Morning nap: 0.5h asleep, starts earlier at 10:00, no in_bed_duration_ms.
        let morning_nap_start = day_ts_ms(target, 10);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: morning_nap_start,
            end_ms: morning_nap_start + 1_800_000,
            asleep_duration_ms: 1_800_000, // 0.5h
            in_bed_duration_ms: None,
            stages: vec![],
            source_label: "Phone Health".to_string(),
        });
        // 4. Invalid zero-duration entry -> ignored everywhere.
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: day_ts_ms(target, 18),
            end_ms: day_ts_ms(target, 18),
            asleep_duration_ms: 0,
            in_bed_duration_ms: None,
            stages: vec![],
            source_label: "Ignored".to_string(),
        });

        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );

        // Main overnight session ONLY (6.0h, NEVER summed with 1.5h + 0.5h naps to 8.0h!).
        let night = summary.sleep.last_night.as_ref().unwrap();
        assert_eq!(night.start_ms, main_start);
        assert_eq!(night.end_ms, main_end);
        assert_eq!(night.asleep_duration_ms, 21_600_000);
        assert_eq!(night.in_bed_duration_ms, Some(27_000_000));
        assert_approx(night.efficiency.unwrap(), 0.8, 1e-9);
        assert_eq!(night.sources, vec!["Watch Alpha"]);
        let totals = night.stage_totals_ms.as_ref().unwrap();
        assert_eq!(totals.deep_ms, 7_200_000);
        assert_eq!(totals.core_ms, 14_400_000);
        assert_eq!(totals.rem_ms, 0); // Afternoon nap's REM stage is NOT merged into last_night!

        // Naps stay separate, sorted by start_ms: morning (10:00) then afternoon (14:00).
        assert_eq!(summary.sleep.naps.len(), 2);
        assert_eq!(summary.sleep.naps[0].start_ms, morning_nap_start);
        assert_eq!(summary.sleep.naps[0].asleep_duration_ms, 1_800_000);
        assert_eq!(summary.sleep.naps[0].in_bed_duration_ms, None);
        assert_eq!(summary.sleep.naps[0].efficiency, None);
        assert_eq!(summary.sleep.naps[0].sources, vec!["Phone Health"]);

        assert_eq!(summary.sleep.naps[1].start_ms, afternoon_nap_start);
        assert_eq!(summary.sleep.naps[1].asleep_duration_ms, 5_400_000);
        assert_eq!(summary.sleep.naps[1].in_bed_duration_ms, Some(7_200_000));
        assert_approx(summary.sleep.naps[1].efficiency.unwrap(), 0.75, 1e-9);
        assert_eq!(
            summary.sleep.naps[1]
                .stage_totals_ms
                .as_ref()
                .unwrap()
                .rem_ms,
            5_400_000
        );

        // Readiness uses ONLY main overnight sleep (6.0h / 8.0h => 75.0, NOT 8.0h => 100.0!).
        assert_eq!(summary.readiness.status, ReadinessStatus::Ready);
        assert_approx(
            summary.readiness.inputs.last_night_sleep_hours.unwrap(),
            6.0,
            1e-9,
        );
        assert_approx(
            summary.readiness.components.sleep_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_eq!(summary.readiness_components.sleep_score, Some(75));
        assert_approx(
            summary.readiness_components.sleep_raw_score.unwrap(),
            75.0,
            1e-9,
        );
        // 0.4*75 + 0.3*75 + 0.3*75 = 75.0
        assert_approx(summary.readiness.score.unwrap(), 75.0, 1e-9);
        assert_eq!(
            summary.readiness.sources.sleep.as_deref(),
            Some("Watch Alpha")
        );

        // History point for target - 1 also reflects ONLY the 7h main sleep (not 7h + 2h nap = 9h).
        let prev_point = summary
            .sleep
            .history_7d
            .iter()
            .find(|p| p.date == prev_day)
            .unwrap();
        assert_eq!(prev_point.asleep_duration_ms, Some(7 * 3_600_000));

        // Tie-breaking check: equal asleep_duration_ms -> having stages -> earliest start_ms -> source_label.
        let tie_date = day(2026, 12, 23);
        let t1 = day_ts_ms(tie_date - Duration::days(1), 23);
        let t2 = day_ts_ms(tie_date, 0);
        let tie_summary = compute_health_summary(
            tie_date,
            &HealthSummaryInput {
                sleep_entries: vec![
                    SleepEntryInput {
                        sleep_date: tie_date,
                        start_ms: t1,
                        end_ms: t1 + 4 * 3_600_000,
                        asleep_duration_ms: 4 * 3_600_000,
                        in_bed_duration_ms: None,
                        stages: vec![], // earlier start, but NO stages
                        source_label: "Source A".to_string(),
                    },
                    SleepEntryInput {
                        sleep_date: tie_date,
                        start_ms: t2,
                        end_ms: t2 + 4 * 3_600_000,
                        asleep_duration_ms: 4 * 3_600_000,
                        in_bed_duration_ms: None,
                        stages: vec![SleepStageSegmentInput {
                            start_ms: t2,
                            end_ms: t2 + 3_600_000,
                            stage: SleepStageKind::Core,
                        }],
                        source_label: "Source Z".to_string(),
                    },
                    SleepEntryInput {
                        sleep_date: tie_date,
                        start_ms: t2,
                        end_ms: t2 + 4 * 3_600_000,
                        asleep_duration_ms: 4 * 3_600_000,
                        in_bed_duration_ms: None,
                        stages: vec![SleepStageSegmentInput {
                            start_ms: t2,
                            end_ms: t2 + 3_600_000,
                            stage: SleepStageKind::Core,
                        }],
                        source_label: "Source B".to_string(), // same duration, stages, start_ms -> lexicographically earlier source wins
                    },
                ],
                ..Default::default()
            },
        );
        let tie_winner = tie_summary.sleep.last_night.as_ref().unwrap();
        assert_eq!(tie_winner.sources, vec!["Source B"]);
        assert_eq!(tie_summary.sleep.naps.len(), 2);
        assert_eq!(tie_summary.sleep.naps[0].start_ms, t1);
        assert_eq!(tie_summary.sleep.naps[1].sources, vec!["Source Z"]);
    }

    #[test]
    fn readiness_sleep_component_requires_seven_prior_days_independently() {
        let target = day(2026, 12, 24);
        let mut hrv_samples = Vec::new();
        let mut rhr_samples = Vec::new();

        // Full valid 7-day HRV + RHR baselines + today's HRV + RHR so ONLY sleep gates readiness.
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: 60.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        hrv_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_SDNN.to_string(),
            value_ms: 60.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch_a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 60.0,
            source_label: Some("Watch A".to_string()),
        });

        let make_sleep = |d: NaiveDate, asleep_ms: i64, start_hour: u32| {
            let start = day_ts_ms(d - Duration::days(1), start_hour);
            SleepEntryInput {
                sleep_date: d,
                start_ms: start,
                end_ms: start + asleep_ms.max(0),
                asleep_duration_ms: asleep_ms,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            }
        };

        // 6 distinct valid prior sleep days in [target - 28, target - 1]:
        // plus an excluded day at target - 29, a zero-duration day at target - 10,
        // and a second nap session on target - 1 (same date -> must NOT double count!).
        let mut sleep_six: Vec<SleepEntryInput> = (1..=6)
            .map(|off| make_sleep(target - Duration::days(off), 7 * 3_600_000, 22))
            .collect();
        sleep_six.push(make_sleep(target - Duration::days(1), 1_800_000, 14)); // same date nap
        sleep_six.push(make_sleep(target - Duration::days(10), 0, 22)); // invalid 0ms
        sleep_six.push(make_sleep(target - Duration::days(29), 8 * 3_600_000, 22)); // outside 28d window
        sleep_six.push(make_sleep(target, 25_920_000, 22)); // today 7.2h (excluded from prior count!)

        let res_six = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_six.clone(),
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: rhr_samples.clone(),
                ..Default::default()
            },
        );
        assert_eq!(res_six.sleep.sleep_baseline_days, 6);
        assert_eq!(res_six.readiness.inputs.sleep_baseline_days, 6);
        assert_eq!(res_six.readiness_components.sleep_baseline_days, 6);
        assert_approx(
            res_six.readiness.inputs.last_night_sleep_hours.unwrap(),
            7.2,
            1e-9,
        );
        assert_eq!(res_six.readiness.components.sleep_score, None);
        assert_eq!(res_six.readiness_components.sleep_score, None);
        assert_eq!(res_six.readiness_components.sleep_raw_score, None);
        assert!(res_six.readiness.components.hrv_score.is_some());
        assert!(res_six.readiness.components.rhr_score.is_some());
        assert_eq!(res_six.readiness_components.hrv_scores.len(), 1);
        assert!(res_six.readiness_components.resting_score.is_some());
        assert_eq!(res_six.readiness.score, None);
        assert_eq!(res_six.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            res_six.readiness.missing_reasons,
            vec!["sleep_baseline_insufficient".to_string()]
        );

        // Add day target - 28 (exact inclusive lower boundary) -> 7 distinct prior sleep days -> Ready!
        let mut sleep_seven = sleep_six;
        sleep_seven.push(make_sleep(target - Duration::days(28), 7 * 3_600_000, 22));

        let res_seven = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_seven.clone(),
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: rhr_samples.clone(),
                ..Default::default()
            },
        );
        assert_eq!(res_seven.sleep.sleep_baseline_days, 7);
        assert_eq!(res_seven.readiness.inputs.sleep_baseline_days, 7);
        assert_eq!(res_seven.readiness_components.sleep_baseline_days, 7);
        assert_approx(
            res_seven.readiness.components.sleep_score.unwrap(),
            90.0,
            1e-9,
        );
        assert_eq!(res_seven.readiness_components.sleep_score, Some(90));
        assert_approx(
            res_seven.readiness_components.sleep_raw_score.unwrap(),
            90.0,
            1e-9,
        );
        assert_eq!(res_seven.readiness.status, ReadinessStatus::Ready);
        assert!(res_seven.readiness.missing_reasons.is_empty());
        // 0.4*75 + 0.3*75 + 0.3*90 = 79.5
        assert_approx(res_seven.readiness.score.unwrap(), 79.5, 1e-9);

        // 7 prior sleep days WITHOUT last night's sleep -> "sleep_missing" (not baseline insufficient).
        let sleep_no_today: Vec<SleepEntryInput> = sleep_seven
            .into_iter()
            .filter(|e| e.sleep_date != target)
            .collect();
        let res_missing_today = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_no_today,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );
        assert_eq!(res_missing_today.sleep.sleep_baseline_days, 7);
        assert_eq!(res_missing_today.readiness.inputs.sleep_baseline_days, 7);
        assert_eq!(
            res_missing_today.readiness_components.sleep_baseline_days,
            7
        );
        assert_eq!(
            res_missing_today.readiness.inputs.last_night_sleep_hours,
            None
        );
        assert_eq!(res_missing_today.readiness.components.sleep_score, None);
        assert_eq!(res_missing_today.readiness_components.sleep_score, None);
        assert_eq!(res_missing_today.readiness.score, None);
        assert_eq!(
            res_missing_today.readiness.status,
            ReadinessStatus::NotEnoughData
        );
        assert_eq!(
            res_missing_today.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );
    }

    fn local_hms_ts_ms(
        date: NaiveDate,
        hour: u32,
        min: u32,
        sec: u32,
        tz_offset_minutes: i32,
    ) -> i64 {
        let local_dt = date.and_hms_opt(hour, min, sec).unwrap();
        let utc_dt = local_dt - Duration::minutes(i64::from(tz_offset_minutes));
        utc_dt.and_utc().timestamp_millis()
    }

    fn build_valid_hrv_rhr_and_prior_sleep(
        target: NaiveDate,
        tz_offset_minutes: i32,
        include_prior_sleep: bool,
    ) -> (
        Vec<HrvSampleInput>,
        Vec<RestingHrSampleInput>,
        Vec<SleepEntryInput>,
    ) {
        let mut hrv_samples = Vec::new();
        let mut rhr_samples = Vec::new();
        let mut sleep_entries = Vec::new();

        for offset in 0..=7 {
            let d = target - Duration::days(offset);
            let ts = local_hms_ts_ms(d, 6, 0, 0, tz_offset_minutes);
            hrv_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_SDNN.to_string(),
                value_ms: 60.0,
                source_label: Some("Watch Alpha".to_string()),
            });
            rhr_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: ts,
                device_id: "watch_a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch Alpha".to_string()),
            });
            if include_prior_sleep && offset >= 1 {
                let end_ms = local_hms_ts_ms(d, 7, 0, 0, tz_offset_minutes);
                let start_ms = end_ms - 8 * 3_600_000;
                sleep_entries.push(SleepEntryInput {
                    sleep_date: d,
                    start_ms,
                    end_ms,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch Alpha".to_string(),
                });
            }
        }

        (hrv_samples, rhr_samples, sleep_entries)
    }

    #[test]
    fn last_night_sleep_nap_only_day_never_promotes_naps_and_does_not_inflate_baseline() {
        let target = day(2026, 12, 25);
        let tz = -360; // UTC-06:00

        // 1. Valid 7-day HRV, RHR, and prior sleep baselines, but today has ONLY afternoon naps:
        //    - short afternoon nap: 14:00..15:30 local (1.5h)
        //    - long afternoon nap:  14:00..18:00 local (4.0h >= 3h, but ends after 13:00!)
        let (hrv_samples, rhr_samples, mut sleep_entries) =
            build_valid_hrv_rhr_and_prior_sleep(target, tz, true);

        let short_nap_start = local_hms_ts_ms(target, 14, 0, 0, tz);
        let short_nap_end = local_hms_ts_ms(target, 15, 30, 0, tz);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: short_nap_start,
            end_ms: short_nap_end,
            asleep_duration_ms: 5_400_000, // 1.5h
            in_bed_duration_ms: Some(5_400_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        let long_nap_start = local_hms_ts_ms(target, 14, 0, 0, tz);
        let long_nap_end = local_hms_ts_ms(target, 18, 0, 0, tz);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: long_nap_start,
            end_ms: long_nap_end,
            asleep_duration_ms: 4 * 3_600_000, // 4.0h, ends at 18:00 local (> 13:00)
            in_bed_duration_ms: Some(4 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        let nap_only = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries,
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: rhr_samples.clone(),
                ..Default::default()
            },
        );

        assert!(nap_only.sleep.last_night.is_none());
        assert_eq!(nap_only.sleep.naps.len(), 2);
        assert_eq!(nap_only.sleep.naps[0].asleep_duration_ms, 5_400_000);
        assert_eq!(nap_only.sleep.naps[1].asleep_duration_ms, 4 * 3_600_000);
        assert_eq!(nap_only.sleep.sleep_baseline_days, 7);
        assert_eq!(nap_only.readiness.components.sleep_score, None);
        assert_eq!(nap_only.readiness_components.sleep_score, None);
        assert_eq!(nap_only.readiness_components.sleep_raw_score, None);
        assert_eq!(nap_only.readiness.inputs.last_night_sleep_hours, None);
        assert_eq!(nap_only.readiness.sources.sleep, None);
        assert!(nap_only.readiness.components.hrv_score.is_some());
        assert!(nap_only.readiness.components.rhr_score.is_some());
        assert_eq!(nap_only.readiness.score, None);
        assert_eq!(nap_only.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            nap_only.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );
        // Today's history_7d point has no qualifying overnight sleep.
        let today_point = nap_only
            .sleep
            .history_7d
            .iter()
            .find(|p| p.date == target)
            .unwrap();
        assert_eq!(today_point.asleep_duration_ms, None);

        // 2. 7 prior nap-only days (including 4h afternoon naps!) do NOT inflate sleep_baseline_days
        //    or history_7d / seven_day_average_asleep_ms.
        let mut prior_nap_only_sleep = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s1 = local_hms_ts_ms(d, 14, 0, 0, tz);
            let e1 = local_hms_ts_ms(d, 18, 0, 0, tz);
            prior_nap_only_sleep.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s1,
                end_ms: e1,
                asleep_duration_ms: 4 * 3_600_000,
                in_bed_duration_ms: Some(4 * 3_600_000),
                stages: vec![],
                source_label: "Watch Alpha".to_string(),
            });
            let s2 = local_hms_ts_ms(d, 9, 0, 0, tz);
            let e2 = local_hms_ts_ms(d, 11, 0, 0, tz);
            prior_nap_only_sleep.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s2,
                end_ms: e2,
                asleep_duration_ms: 2 * 3_600_000, // ends in window, but < 3h
                in_bed_duration_ms: Some(2 * 3_600_000),
                stages: vec![],
                source_label: "Watch Alpha".to_string(),
            });
        }
        // Add a qualifying overnight sleep on target day only -> baseline must still be 0!
        let today_end = local_hms_ts_ms(target, 7, 0, 0, tz);
        prior_nap_only_sleep.push(SleepEntryInput {
            sleep_date: target,
            start_ms: today_end - 8 * 3_600_000,
            end_ms: today_end,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        let baseline_check = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries: prior_nap_only_sleep,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );
        assert_eq!(baseline_check.sleep.sleep_baseline_days, 0);
        assert_eq!(baseline_check.readiness.inputs.sleep_baseline_days, 0);
        assert_eq!(baseline_check.readiness_components.sleep_baseline_days, 0);
        assert!(baseline_check.sleep.last_night.is_some());
        assert_eq!(baseline_check.readiness.components.sleep_score, None);
        assert_eq!(baseline_check.readiness_components.sleep_score, None);
        assert_eq!(baseline_check.readiness.score, None);
        assert_eq!(
            baseline_check.readiness.missing_reasons,
            vec!["sleep_baseline_insufficient".to_string()]
        );
        // Prior 6 days in history_7d MUST all be None; only target day is populated.
        for pt in &baseline_check.sleep.history_7d {
            if pt.date == target {
                assert_eq!(pt.asleep_duration_ms, Some(8 * 3_600_000));
            } else {
                assert_eq!(pt.asleep_duration_ms, None);
            }
        }
        assert_eq!(
            baseline_check.sleep.seven_day_average_asleep_ms,
            Some(8 * 3_600_000)
        );
    }

    #[test]
    fn last_night_sleep_exact_three_hour_duration_boundary() {
        let target = day(2026, 12, 25);
        let tz = -360; // UTC-06:00
        let (hrv_samples, rhr_samples, prior_sleep) =
            build_valid_hrv_rhr_and_prior_sleep(target, tz, true);

        let end_0700 = local_hms_ts_ms(target, 7, 0, 0, tz);

        // 2h 59m 59s (10_799_000 ms) ending at 07:00 local -> does NOT qualify.
        let mut under_entries = prior_sleep.clone();
        under_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: end_0700 - 10_799_000,
            end_ms: end_0700,
            asleep_duration_ms: 10_799_000,
            in_bed_duration_ms: Some(12_000_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });
        let under = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries: under_entries,
                hrv_samples: hrv_samples.clone(),
                resting_hr_samples: rhr_samples.clone(),
                ..Default::default()
            },
        );
        assert!(under.sleep.last_night.is_none());
        assert_eq!(under.sleep.naps.len(), 1);
        assert_eq!(under.sleep.naps[0].asleep_duration_ms, 10_799_000);
        assert_eq!(under.readiness.components.sleep_score, None);
        assert_eq!(under.readiness_components.sleep_score, None);
        assert_eq!(under.readiness.score, None);
        assert_eq!(under.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            under.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );

        // Exact 3h 00m 00s (10_800_000 ms) ending at 07:00 local -> DOES qualify.
        let mut exact_entries = prior_sleep;
        exact_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: end_0700 - LAST_NIGHT_SLEEP_MIN_ASLEEP_MS,
            end_ms: end_0700,
            asleep_duration_ms: LAST_NIGHT_SLEEP_MIN_ASLEEP_MS,
            in_bed_duration_ms: Some(12_000_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });
        let exact = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries: exact_entries,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );
        let night = exact.sleep.last_night.as_ref().unwrap();
        assert_eq!(night.asleep_duration_ms, 10_800_000);
        assert!(exact.sleep.naps.is_empty());
        // 3.0h / 8.0h * 100 = 37.5 -> rounded component 38; readiness = 0.4*75 + 0.3*75 + 0.3*37.5 = 63.75
        assert_approx(exact.readiness.components.sleep_score.unwrap(), 37.5, 1e-9);
        assert_eq!(exact.readiness_components.sleep_score, Some(38));
        assert_eq!(exact.readiness.status, ReadinessStatus::Ready);
        assert!(exact.readiness.missing_reasons.is_empty());
        assert_approx(exact.readiness.score.unwrap(), 63.75, 1e-9);
    }

    #[test]
    fn last_night_sleep_exact_local_time_window_boundaries_with_non_utc_offsets() {
        let target = day(2026, 12, 25);
        let tz_west = -360; // UTC-06:00
        let (hrv_west, rhr_west, prior_west) =
            build_valid_hrv_rhr_and_prior_sleep(target, tz_west, true);

        let run_west = |end_hour: u32, end_min: u32, end_sec: u32| {
            let end_ms = local_hms_ts_ms(target, end_hour, end_min, end_sec, tz_west);
            let mut entries = prior_west.clone();
            entries.push(SleepEntryInput {
                sleep_date: target,
                start_ms: end_ms - 4 * 3_600_000,
                end_ms,
                asleep_duration_ms: 4 * 3_600_000, // 4h >= 3h
                in_bed_duration_ms: Some(4 * 3_600_000),
                stages: vec![],
                source_label: "Watch Alpha".to_string(),
            });
            compute_health_summary(
                target,
                &HealthSummaryInput {
                    tz_offset_minutes: tz_west,
                    sleep_entries: entries,
                    hrv_samples: hrv_west.clone(),
                    resting_hr_samples: rhr_west.clone(),
                    ..Default::default()
                },
            )
        };

        // 02:59:59 local (-06:00) == 08:59:59 UTC (inside UTC window, OUTSIDE local window!) -> rejected.
        let before_0300 = run_west(2, 59, 59);
        assert!(before_0300.sleep.last_night.is_none());
        assert_eq!(before_0300.sleep.naps.len(), 1);
        assert_eq!(before_0300.readiness.components.sleep_score, None);
        assert_eq!(before_0300.readiness_components.sleep_score, None);
        assert_eq!(before_0300.readiness.score, None);
        assert_eq!(before_0300.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            before_0300.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );

        // Exact 03:00:00 local (-06:00) == 09:00:00 UTC -> qualifies!
        let at_0300 = run_west(3, 0, 0);
        assert!(at_0300.sleep.last_night.is_some());
        assert!(at_0300.sleep.naps.is_empty());
        assert_eq!(at_0300.readiness.status, ReadinessStatus::Ready);
        assert_approx(
            at_0300.readiness.components.sleep_score.unwrap(),
            50.0,
            1e-9,
        );

        // Exact 13:00:00 local (-06:00) == 19:00:00 UTC (OUTSIDE UTC window, inside local window!) -> qualifies!
        let at_1300 = run_west(13, 0, 0);
        assert!(at_1300.sleep.last_night.is_some());
        assert!(at_1300.sleep.naps.is_empty());
        assert_eq!(at_1300.readiness.status, ReadinessStatus::Ready);
        assert_approx(
            at_1300.readiness.components.sleep_score.unwrap(),
            50.0,
            1e-9,
        );

        // 13:00:01 local (-06:00) == 19:00:01 UTC -> rejected!
        let after_1300 = run_west(13, 0, 1);
        assert!(after_1300.sleep.last_night.is_none());
        assert_eq!(after_1300.sleep.naps.len(), 1);
        assert_eq!(after_1300.readiness.components.sleep_score, None);
        assert_eq!(after_1300.readiness_components.sleep_score, None);
        assert_eq!(after_1300.readiness.score, None);
        assert_eq!(after_1300.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(
            after_1300.readiness.missing_reasons,
            vec!["sleep_missing".to_string()]
        );

        // Positive offset check: UTC+09:00 (+540 min), 03:00:00 local == 18:00:00 UTC prior day
        // (OUTSIDE UTC window, inside local window!) -> qualifies!
        let tz_east = 540;
        let (hrv_east, rhr_east, mut entries_east) =
            build_valid_hrv_rhr_and_prior_sleep(target, tz_east, true);
        let east_end = local_hms_ts_ms(target, 3, 0, 0, tz_east);
        entries_east.push(SleepEntryInput {
            sleep_date: target,
            start_ms: east_end - 4 * 3_600_000,
            end_ms: east_end,
            asleep_duration_ms: 4 * 3_600_000,
            in_bed_duration_ms: Some(4 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });
        let east_at_0300 = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz_east,
                sleep_entries: entries_east,
                hrv_samples: hrv_east,
                resting_hr_samples: rhr_east,
                ..Default::default()
            },
        );
        assert!(east_at_0300.sleep.last_night.is_some());
        assert!(east_at_0300.sleep.naps.is_empty());
        assert_eq!(east_at_0300.readiness.status, ReadinessStatus::Ready);
    }

    #[test]
    fn last_night_sleep_mixed_day_prefers_qualifying_overnight_over_longer_afternoon_nap() {
        let target = day(2026, 12, 25);
        let tz = -360; // UTC-06:00
        let (hrv_samples, rhr_samples, mut sleep_entries) =
            build_valid_hrv_rhr_and_prior_sleep(target, tz, true);

        // Qualifying overnight session: 4.0h asleep ending at 07:00 local.
        let overnight_end = local_hms_ts_ms(target, 7, 0, 0, tz);
        let overnight_start = overnight_end - 4 * 3_600_000;
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: overnight_start,
            end_ms: overnight_end,
            asleep_duration_ms: 4 * 3_600_000,
            in_bed_duration_ms: Some(5 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        // Shorter afternoon nap: 14:00..15:30 local (1.5h).
        let short_nap_start = local_hms_ts_ms(target, 14, 0, 0, tz);
        let short_nap_end = local_hms_ts_ms(target, 15, 30, 0, tz);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: short_nap_start,
            end_ms: short_nap_end,
            asleep_duration_ms: 5_400_000,
            in_bed_duration_ms: Some(5_400_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        // Longer non-qualifying afternoon sleep: 16:00..21:00 local (5.0h > 4.0h overnight, but ends after 13:00!).
        // MUST NOT override the qualifying 4.0h overnight session!
        let long_nap_start = local_hms_ts_ms(target, 16, 0, 0, tz);
        let long_nap_end = local_hms_ts_ms(target, 21, 0, 0, tz);
        sleep_entries.push(SleepEntryInput {
            sleep_date: target,
            start_ms: long_nap_start,
            end_ms: long_nap_end,
            asleep_duration_ms: 5 * 3_600_000,
            in_bed_duration_ms: Some(5 * 3_600_000),
            stages: vec![],
            source_label: "Watch Alpha".to_string(),
        });

        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries,
                hrv_samples,
                resting_hr_samples: rhr_samples,
                ..Default::default()
            },
        );

        let night = summary.sleep.last_night.as_ref().unwrap();
        assert_eq!(night.start_ms, overnight_start);
        assert_eq!(night.end_ms, overnight_end);
        assert_eq!(night.asleep_duration_ms, 4 * 3_600_000);
        assert_eq!(summary.sleep.naps.len(), 2);
        assert_eq!(summary.sleep.naps[0].start_ms, short_nap_start);
        assert_eq!(summary.sleep.naps[1].start_ms, long_nap_start);
        assert_eq!(summary.readiness.status, ReadinessStatus::Ready);
        assert_approx(
            summary.readiness.inputs.last_night_sleep_hours.unwrap(),
            4.0,
            1e-9,
        );
        assert_approx(
            summary.readiness.components.sleep_score.unwrap(),
            50.0,
            1e-9,
        );
        assert_eq!(summary.readiness_components.sleep_score, Some(50));
        // 0.4*75 + 0.3*75 + 0.3*50 = 67.5
        assert_approx(summary.readiness.score.unwrap(), 67.5, 1e-9);

        // Two qualifying sessions on the same day (3.5h ending 04:00 local + 5.0h ending 11:00 local):
        // longest qualifying session (5.0h) wins `last_night`, shorter qualifying session stays in `naps`.
        let q1_end = local_hms_ts_ms(target, 4, 0, 0, tz);
        let q1_start = q1_end - 12_600_000; // 3.5h
        let q2_end = local_hms_ts_ms(target, 11, 0, 0, tz);
        let q2_start = q2_end - 5 * 3_600_000; // 5.0h
        let two_qual = compute_health_summary(
            target,
            &HealthSummaryInput {
                tz_offset_minutes: tz,
                sleep_entries: vec![
                    SleepEntryInput {
                        sleep_date: target,
                        start_ms: q1_start,
                        end_ms: q1_end,
                        asleep_duration_ms: 12_600_000,
                        in_bed_duration_ms: Some(12_600_000),
                        stages: vec![],
                        source_label: "Watch Alpha".to_string(),
                    },
                    SleepEntryInput {
                        sleep_date: target,
                        start_ms: q2_start,
                        end_ms: q2_end,
                        asleep_duration_ms: 5 * 3_600_000,
                        in_bed_duration_ms: Some(5 * 3_600_000),
                        stages: vec![],
                        source_label: "Watch Alpha".to_string(),
                    },
                ],
                ..Default::default()
            },
        );
        assert_eq!(
            two_qual
                .sleep
                .last_night
                .as_ref()
                .unwrap()
                .asleep_duration_ms,
            5 * 3_600_000
        );
        assert_eq!(two_qual.sleep.naps.len(), 1);
        assert_eq!(two_qual.sleep.naps[0].asleep_duration_ms, 12_600_000);
    }

    #[test]
    fn strain_missing_steps_omits_total_and_shows_workout_load_with_steps_missing_reason() {
        let target = day(2026, 12, 26);
        let workouts = vec![
            CanonicalWorkoutSummaryInput {
                canonical_id: "cw_1".to_string(),
                date: target,
                title: Some("Tempo Run".to_string()),
                subtype: "running_outdoor".to_string(),
                duration_ms: 60 * 60_000, // 60 * 8 / 5 = 96.0
                review_effort: Some(8),
                source_label: "Watch Alpha".to_string(),
            },
            CanonicalWorkoutSummaryInput {
                canonical_id: "cw_2".to_string(),
                date: target,
                title: None,
                subtype: "strength".to_string(),
                duration_ms: 30 * 60_000, // 30 * 5 / 5 = 30.0
                review_effort: None,
                source_label: "Hearth Fit".to_string(),
            },
        ];

        // 1. Workouts present, steps missing (activity present with steps: None) ->
        //    NO daily_load total, workout_load = 126.0, missing_reason = "Steps missing", both workouts kept.
        let missing_steps = compute_health_summary(
            target,
            &HealthSummaryInput {
                canonical_workouts: workouts.clone(),
                daily_activity: vec![DailyActivityInput {
                    date: target,
                    steps: None,
                    distance_meters: Some(8_000.0),
                    active_energy_kcal: Some(600.0),
                    sources: vec!["Watch Alpha".to_string()],
                }],
                ..Default::default()
            },
        );
        assert_eq!(missing_steps.strain.daily_load, None);
        assert_approx(missing_steps.strain.workout_load.unwrap(), 126.0, 1e-9);
        assert_eq!(
            missing_steps.strain.missing_reason.as_deref(),
            Some("Steps missing")
        );
        assert_eq!(missing_steps.strain.contributors.len(), 2);
        assert!(missing_steps
            .strain
            .contributors
            .iter()
            .all(|c| c.kind == StrainContributorKind::Workout));
        assert_eq!(missing_steps.strain.inputs.workout_count, 2);
        assert_eq!(missing_steps.strain.inputs.daily_steps, None);

        // 2. Negative steps also treated as missing steps.
        let negative_steps = compute_health_summary(
            target,
            &HealthSummaryInput {
                canonical_workouts: workouts.clone(),
                daily_activity: vec![DailyActivityInput {
                    date: target,
                    steps: Some(-50),
                    distance_meters: None,
                    active_energy_kcal: None,
                    sources: vec!["Watch Alpha".to_string()],
                }],
                ..Default::default()
            },
        );
        assert_eq!(negative_steps.strain.daily_load, None);
        assert_approx(negative_steps.strain.workout_load.unwrap(), 126.0, 1e-9);
        assert_eq!(
            negative_steps.strain.missing_reason.as_deref(),
            Some("Steps missing")
        );

        // 3. Valid steps present alongside workouts -> daily_load = 126.0 + 10.0 = 136.0, missing_reason = None.
        let with_steps = compute_health_summary(
            target,
            &HealthSummaryInput {
                canonical_workouts: workouts,
                daily_activity: vec![DailyActivityInput {
                    date: target,
                    steps: Some(10_000),
                    distance_meters: Some(9_000.0),
                    active_energy_kcal: Some(700.0),
                    sources: vec!["Watch Alpha".to_string()],
                }],
                ..Default::default()
            },
        );
        assert_approx(with_steps.strain.daily_load.unwrap(), 136.0, 1e-9);
        assert_approx(with_steps.strain.workout_load.unwrap(), 126.0, 1e-9);
        assert_eq!(with_steps.strain.missing_reason, None);
        assert_eq!(with_steps.strain.contributors.len(), 3);

        // 4. Valid steps with NO workouts -> workout_load = None, daily_load = 8.5, missing_reason = None.
        let steps_only = compute_health_summary(
            target,
            &HealthSummaryInput {
                daily_activity: vec![DailyActivityInput {
                    date: target,
                    steps: Some(8_500),
                    distance_meters: None,
                    active_energy_kcal: None,
                    sources: vec!["Watch Alpha".to_string()],
                }],
                ..Default::default()
            },
        );
        assert_approx(steps_only.strain.daily_load.unwrap(), 8.5, 1e-9);
        assert_eq!(steps_only.strain.workout_load, None);
        assert_eq!(steps_only.strain.missing_reason, None);
        assert_eq!(steps_only.strain.contributors.len(), 1);
    }

    #[test]
    fn strain_seven_day_average_covers_previous_seven_days_excluding_today() {
        let target = day(2026, 12, 28);

        let make_steps = |offset: i64, steps: i64| DailyActivityInput {
            date: target - Duration::days(offset),
            steps: Some(steps),
            distance_meters: None,
            active_energy_kcal: None,
            sources: vec!["Watch Alpha".to_string()],
        };

        // Day target - 8 (outlier 500.0) MUST be excluded.
        // Day target - 7 (10.0) MUST be included.
        // Days target - 6, -4, -3, -2, -1 => 20.0, 30.0, 40.0, 50.0, 60.0.
        // Day target - 5 has only a workout (NO steps -> daily_load = None) -> excluded from average denominator.
        // Today (target) has huge load (900.0 steps + 60.0 workout = 960.0) -> MUST be excluded from seven_day_average!
        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                canonical_workouts: vec![
                    CanonicalWorkoutSummaryInput {
                        canonical_id: "cw_day_minus_5".to_string(),
                        date: target - Duration::days(5),
                        title: Some("No Steps Run".to_string()),
                        subtype: "running_outdoor".to_string(),
                        duration_ms: 60 * 60_000,
                        review_effort: Some(5),
                        source_label: "Watch Alpha".to_string(),
                    },
                    CanonicalWorkoutSummaryInput {
                        canonical_id: "cw_today".to_string(),
                        date: target,
                        title: Some("Race".to_string()),
                        subtype: "running_outdoor".to_string(),
                        duration_ms: 60 * 60_000,
                        review_effort: Some(5),
                        source_label: "Watch Alpha".to_string(),
                    },
                ],
                daily_activity: vec![
                    make_steps(8, 500_000), // target - 8: EXCLUDED
                    make_steps(7, 10_000),  // target - 7: INCLUDED (10.0)
                    make_steps(6, 20_000),  // target - 6: INCLUDED (20.0)
                    make_steps(4, 30_000),  // target - 4: INCLUDED (30.0)
                    make_steps(3, 40_000),  // target - 3: INCLUDED (40.0)
                    make_steps(2, 50_000),  // target - 2: INCLUDED (50.0)
                    make_steps(1, 60_000),  // target - 1: INCLUDED (60.0)
                    make_steps(0, 900_000), // target (today): EXCLUDED from 7-day average
                ],
                ..Default::default()
            },
        );

        // Today's own daily_load is 900.0 + 60.0 = 960.0.
        assert_approx(summary.strain.daily_load.unwrap(), 960.0, 1e-9);
        assert_approx(summary.strain.workout_load.unwrap(), 60.0, 1e-9);
        assert_eq!(summary.strain.missing_reason, None);
        // Average strictly over valid days in [target - 7 ..= target - 1]:
        // (10 + 20 + 30 + 40 + 50 + 60) / 6 = 210 / 6 = 35.0.
        assert_approx(summary.strain.seven_day_average.unwrap(), 35.0, 1e-9);

        // Also verify all 7 prior days populated -> average = (10+20+30+40+50+60+70)/7 = 40.0,
        // unaffected by target - 8 (888.0) or target (999.0).
        let full_prior_7 = compute_health_summary(
            target,
            &HealthSummaryInput {
                daily_activity: vec![
                    make_steps(8, 888_000),
                    make_steps(7, 10_000),
                    make_steps(6, 20_000),
                    make_steps(5, 30_000),
                    make_steps(4, 40_000),
                    make_steps(3, 50_000),
                    make_steps(2, 60_000),
                    make_steps(1, 70_000),
                    make_steps(0, 999_000),
                ],
                ..Default::default()
            },
        );
        assert_approx(full_prior_7.strain.daily_load.unwrap(), 999.0, 1e-9);
        assert_approx(full_prior_7.strain.seven_day_average.unwrap(), 40.0, 1e-9);

        // Only today and target - 8 have valid loads -> zero valid days in [target - 7 ..= target - 1] -> None!
        let only_today_and_minus_8 = compute_health_summary(
            target,
            &HealthSummaryInput {
                daily_activity: vec![make_steps(8, 50_000), make_steps(0, 25_000)],
                ..Default::default()
            },
        );
        assert_approx(
            only_today_and_minus_8.strain.daily_load.unwrap(),
            25.0,
            1e-9,
        );
        assert_eq!(only_today_and_minus_8.strain.seven_day_average, None);
    }

    #[test]
    fn criterion_28_exact_boundary_clamp_matrix_and_invalid_guards() {
        // 1. Direct HRV formula boundaries: clamp(75 + 100 * (last - base) / base, 0, 100)
        let hrv_base = 80.0;
        assert_approx(
            compute_hrv_component_score(0.25 * hrv_base, hrv_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(0.10 * hrv_base, hrv_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(hrv_base, hrv_base).unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(1.25 * hrv_base, hrv_base).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_hrv_component_score(1.50 * hrv_base, hrv_base).unwrap(),
            100.0,
            1e-9,
        );

        // 2. Direct RHR formula boundaries: clamp(75 - 200 * (last - base) / base, 0, 100)
        let rhr_base = 64.0;
        assert_approx(
            compute_rhr_component_score(1.375 * rhr_base, rhr_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(1.50 * rhr_base, rhr_base).unwrap(),
            0.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(rhr_base, rhr_base).unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(0.875 * rhr_base, rhr_base).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_rhr_component_score(0.50 * rhr_base, rhr_base).unwrap(),
            100.0,
            1e-9,
        );

        // 3. Direct Sleep formula boundaries: 100 * min(1, asleep / goal)
        assert_approx(compute_sleep_component_score(4.0, 8.0).unwrap(), 50.0, 1e-9);
        assert_approx(
            compute_sleep_component_score(8.0, 8.0).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(
            compute_sleep_component_score(10.0, 8.0).unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(compute_sleep_component_score(6.0, 7.5).unwrap(), 80.0, 1e-9);
        assert_approx(
            compute_sleep_component_score(9.0, 7.5).unwrap(),
            100.0,
            1e-9,
        );

        // 4. Non-positive / non-finite guards on all component score helpers & config
        for bad in [0.0, -1.0, -50.0, f64::NAN, f64::INFINITY, f64::NEG_INFINITY] {
            assert_eq!(compute_hrv_component_score(60.0, bad), None);
            assert_eq!(compute_hrv_component_score(bad, 60.0), None);
            assert_eq!(compute_rhr_component_score(60.0, bad), None);
            assert_eq!(compute_rhr_component_score(bad, 60.0), None);
            assert_eq!(compute_sleep_component_score(7.0, bad), None);
            assert_eq!(compute_sleep_component_score(bad, 8.0), None);
            assert_approx(
                HealthSummaryConfig {
                    sleep_goal_hours: bad,
                }
                .effective_sleep_goal_hours(),
                DEFAULT_SLEEP_GOAL_HOURS,
                1e-9,
            );
        }

        // 5. Direct `compute_readiness_summary` guards against crafted invalid inputs
        let empty_sleep = SleepSummary {
            last_night: None,
            naps: vec![],
            sleep_baseline_days: 0,
            history_7d: vec![],
            seven_day_average_asleep_ms: None,
            is_estimate: true,
            sources: vec![],
        };
        let bad_hrv = SelectedHrvMetric {
            method: HRV_METHOD_RMSSD.to_string(),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            source_label: "Watch A".to_string(),
            value_ms: f64::NAN,
            baseline_median_ms: Some(0.0),
            baseline_days: 10,
        };
        let bad_rhr = RestingHrSummary {
            latest_bpm: Some(60.0),
            baseline_median_bpm: Some(f64::INFINITY),
            baseline_days: 10,
            selected_device_id: Some("watch-a".to_string()),
            selected_source_label: Some("Watch A".to_string()),
            history_7d: vec![],
            sources: vec![],
        };
        let guarded = compute_readiness_summary(
            &HealthSummaryConfig {
                sleep_goal_hours: -4.0,
            },
            empty_sleep.last_night.as_ref(),
            empty_sleep.sleep_baseline_days,
            Some(&bad_hrv),
            &bad_rhr,
        );
        assert_eq!(guarded.status, ReadinessStatus::NotEnoughData);
        assert_eq!(guarded.score, None);
        assert_eq!(guarded.components.sleep_score, None);
        assert_eq!(guarded.components.hrv_score, None);
        assert_eq!(guarded.components.rhr_score, None);
        assert_eq!(
            guarded.missing_reasons,
            vec![
                REASON_SLEEP_MISSING.to_string(),
                REASON_HRV_MISSING.to_string(),
                REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
            ]
        );
        assert_approx(
            guarded.inputs.sleep_goal_hours,
            DEFAULT_SLEEP_GOAL_HOURS,
            1e-9,
        );

        // 6. Full summary checks: asleep vs in-bed (6h asleep / 9h in_bed @ 8h goal -> 75.0, NOT 100.0)
        //    and in-bed-only (0h asleep / 8h in_bed -> sleep_missing) with 7 prior sleep days seeded.
        let target = day(2026, 12, 10);
        let mut hrv_base_samples = Vec::new();
        let mut rhr_base_samples = Vec::new();
        let mut prior_sleep_entries = Vec::new();
        for offset in 1..=7 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 22);
            prior_sleep_entries.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            hrv_base_samples.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 80.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr_base_samples.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 64.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        hrv_base_samples.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 80.0, // exact baseline -> 75.0
            source_label: Some("Watch A".to_string()),
        });
        rhr_base_samples.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 64.0, // exact baseline -> 75.0
            source_label: Some("Watch A".to_string()),
        });

        let sleep_start = day_ts_ms(target - Duration::days(1), 22);
        let mut sleep_with_today = prior_sleep_entries.clone();
        sleep_with_today.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 9 * 3_600_000,
            asleep_duration_ms: 6 * 3_600_000,
            in_bed_duration_ms: Some(9 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });

        let asleep_vs_in_bed = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig {
                    sleep_goal_hours: 8.0,
                },
                sleep_entries: sleep_with_today.clone(),
                hrv_samples: hrv_base_samples.clone(),
                resting_hr_samples: rhr_base_samples.clone(),
                ..Default::default()
            },
        );
        assert_eq!(asleep_vs_in_bed.readiness.status, ReadinessStatus::Ready);
        assert_approx(
            asleep_vs_in_bed.readiness.components.sleep_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            asleep_vs_in_bed.readiness.components.hrv_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(
            asleep_vs_in_bed.readiness.components.rhr_score.unwrap(),
            75.0,
            1e-9,
        );
        assert_approx(asleep_vs_in_bed.readiness.score.unwrap(), 75.0, 1e-9);
        assert_approx(
            asleep_vs_in_bed
                .readiness
                .inputs
                .last_night_sleep_hours
                .unwrap(),
            6.0,
            1e-9,
        );

        let custom_goal_summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig {
                    sleep_goal_hours: 7.5,
                },
                sleep_entries: sleep_with_today,
                hrv_samples: hrv_base_samples.clone(),
                resting_hr_samples: rhr_base_samples.clone(),
                ..Default::default()
            },
        );
        assert_approx(
            custom_goal_summary
                .readiness
                .components
                .sleep_score
                .unwrap(),
            80.0,
            1e-9,
        );
        assert_approx(
            custom_goal_summary.readiness.inputs.sleep_goal_hours,
            7.5,
            1e-9,
        );
        // 0.4 * 75 + 0.3 * 75 + 0.3 * 80 = 30 + 22.5 + 24 = 76.5
        assert_approx(custom_goal_summary.readiness.score.unwrap(), 76.5, 1e-9);

        let mut sleep_in_bed_only = prior_sleep_entries;
        sleep_in_bed_only.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 0,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Phone Health".to_string(),
        });
        let in_bed_only = compute_health_summary(
            target,
            &HealthSummaryInput {
                config: HealthSummaryConfig::default(),
                sleep_entries: sleep_in_bed_only,
                hrv_samples: hrv_base_samples,
                resting_hr_samples: rhr_base_samples,
                ..Default::default()
            },
        );
        assert!(in_bed_only.sleep.last_night.is_none());
        assert_eq!(in_bed_only.sleep.sleep_baseline_days, 7);
        assert_eq!(in_bed_only.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(in_bed_only.readiness.score, None);
        assert_eq!(in_bed_only.readiness.components.sleep_score, None);
        assert_eq!(in_bed_only.readiness_components.sleep_score, None);
        assert_eq!(
            in_bed_only.readiness.missing_reasons,
            vec![REASON_SLEEP_MISSING.to_string()]
        );

        // 7. Odd and even median calculations (direct + full 7d odd and 8d even baselines)
        assert_eq!(compute_median(&[]), None);
        assert_eq!(compute_median(&[f64::NAN, f64::INFINITY]), None);
        assert_approx(compute_median(&[90.0, 10.0, 50.0]).unwrap(), 50.0, 1e-9);
        assert_approx(
            compute_median(&[90.0, 10.0, 40.0, 60.0]).unwrap(),
            50.0,
            1e-9,
        );
        assert_approx(
            compute_median(&[f64::NAN, 30.0, 10.0, f64::INFINITY, 20.0]).unwrap(),
            20.0,
            1e-9,
        );

        let build_median_test = |vals: &[f64]| -> HealthSummary {
            let mut hrv = Vec::new();
            let mut rhr = Vec::new();
            for (idx, &v) in vals.iter().enumerate() {
                let d = target - Duration::days((idx + 1) as i64);
                hrv.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_RMSSD.to_string(),
                    value_ms: v,
                    source_label: None,
                });
                rhr.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: v,
                    source_label: None,
                });
            }
            compute_health_summary(
                target,
                &HealthSummaryInput {
                    hrv_samples: hrv,
                    resting_hr_samples: rhr,
                    ..Default::default()
                },
            )
        };
        // 7-day odd median of [30, 70, 40, 60, 50, 80, 90] -> sorted [30,40,50,60,70,80,90] -> 60.0
        let odd_res = build_median_test(&[30.0, 70.0, 40.0, 60.0, 50.0, 80.0, 90.0]);
        assert_eq!(odd_res.hrv.baselines[0].baseline_days, 7);
        assert_approx(
            odd_res.hrv.baselines[0].baseline_median_ms.unwrap(),
            60.0,
            1e-9,
        );
        assert_eq!(odd_res.resting_hr.baseline_days, 7);
        assert_approx(odd_res.resting_hr.baseline_median_bpm.unwrap(), 60.0, 1e-9);
        // 8-day even median of [30, 70, 40, 62, 50, 80, 90, 58] -> sorted [30,40,50,58,62,70,80,90] -> 60.0
        let even_res = build_median_test(&[30.0, 70.0, 40.0, 62.0, 50.0, 80.0, 90.0, 58.0]);
        assert_eq!(even_res.hrv.baselines[0].baseline_days, 8);
        assert_approx(
            even_res.hrv.baselines[0].baseline_median_ms.unwrap(),
            60.0,
            1e-9,
        );
        assert_eq!(even_res.resting_hr.baseline_days, 8);
        assert_approx(even_res.resting_hr.baseline_median_bpm.unwrap(), 60.0, 1e-9);
    }

    #[test]
    fn criterion_28_independent_seven_day_threshold_and_same_day_anti_inflation() {
        let target = day(2026, 12, 12);

        let build_sleep = |baseline_days: usize| -> Vec<SleepEntryInput> {
            let mut out = Vec::new();
            for offset in 1..=(baseline_days as i64) {
                let d = target - Duration::days(offset);
                let s = day_ts_ms(d - Duration::days(1), 23);
                out.push(SleepEntryInput {
                    sleep_date: d,
                    start_ms: s,
                    end_ms: s + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
            }
            let sleep_start = day_ts_ms(target - Duration::days(1), 23);
            out.push(SleepEntryInput {
                sleep_date: target,
                start_ms: sleep_start,
                end_ms: sleep_start + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            out
        };

        let build_hrv = |baseline_days: usize| -> Vec<HrvSampleInput> {
            let mut out = Vec::new();
            for offset in 1..=(baseline_days as i64) {
                let d = target - Duration::days(offset);
                out.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_RMSSD.to_string(),
                    value_ms: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            out.push(HrvSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 60.0,
                source_label: Some("Watch A".to_string()),
            });
            out
        };

        let build_rhr = |baseline_days: usize| -> Vec<RestingHrSampleInput> {
            let mut out = Vec::new();
            for offset in 1..=(baseline_days as i64) {
                let d = target - Duration::days(offset);
                out.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            out.push(RestingHrSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
            out
        };

        // Sweep Sleep baseline days 0..=7 with HRV pinned at 7 days + RHR pinned at 7 days.
        for n in 0..=7 {
            let res = compute_health_summary(
                target,
                &HealthSummaryInput {
                    sleep_entries: build_sleep(n),
                    hrv_samples: build_hrv(7),
                    resting_hr_samples: build_rhr(7),
                    ..Default::default()
                },
            );
            assert_eq!(res.sleep.sleep_baseline_days, n);
            assert_eq!(res.readiness.inputs.sleep_baseline_days, n);
            assert_eq!(res.readiness_components.sleep_baseline_days, n);
            assert_eq!(res.readiness.inputs.hrv_baseline_days, 7);
            assert_eq!(res.readiness.inputs.rhr_baseline_days, 7);
            assert!(res.readiness.components.hrv_score.is_some());
            assert!(res.readiness.components.rhr_score.is_some());
            if n < 7 {
                assert_eq!(res.readiness.status, ReadinessStatus::NotEnoughData);
                assert_eq!(res.readiness.score, None);
                assert_eq!(res.readiness.components.sleep_score, None);
                assert_eq!(res.readiness_components.sleep_score, None);
                assert_eq!(res.readiness_components.sleep_raw_score, None);
                assert_eq!(
                    res.readiness.missing_reasons,
                    vec![REASON_SLEEP_BASELINE_INSUFFICIENT.to_string()]
                );
                assert_eq!(res.readiness_components.hrv_scores.len(), 1);
                assert!(res.readiness_components.resting_score.is_some());
            } else {
                assert_eq!(res.readiness.status, ReadinessStatus::Ready);
                assert_approx(res.readiness.score.unwrap(), 82.5, 1e-9);
                assert!(res.readiness.components.sleep_score.is_some());
                assert_eq!(res.readiness_components.sleep_score, Some(100));
                assert!(res.readiness.missing_reasons.is_empty());
            }
        }

        // Sweep HRV baseline days 0..=7 with RHR pinned at 7 days + Sleep pinned at 7 prior days.
        for n in 0..=7 {
            let res = compute_health_summary(
                target,
                &HealthSummaryInput {
                    sleep_entries: build_sleep(7),
                    hrv_samples: build_hrv(n),
                    resting_hr_samples: build_rhr(7),
                    ..Default::default()
                },
            );
            assert_eq!(res.readiness.inputs.sleep_baseline_days, 7);
            assert_eq!(res.readiness.inputs.hrv_baseline_days, n);
            assert_eq!(res.readiness.inputs.rhr_baseline_days, 7);
            assert!(res.readiness.components.rhr_score.is_some());
            assert!(res.readiness.components.sleep_score.is_some());
            if n < 7 {
                assert_eq!(res.readiness.status, ReadinessStatus::NotEnoughData);
                assert_eq!(res.readiness.score, None);
                assert_eq!(res.readiness.components.hrv_score, None);
                assert_eq!(res.readiness.inputs.hrv_baseline_ms, None);
                assert_eq!(
                    res.readiness.missing_reasons,
                    vec![REASON_HRV_BASELINE_INSUFFICIENT.to_string()]
                );
                assert!(res.readiness_components.hrv_scores.is_empty());
                assert!(res.readiness_components.resting_score.is_some());
                assert!(res.readiness_components.sleep_score.is_some());
            } else {
                assert_eq!(res.readiness.status, ReadinessStatus::Ready);
                assert_approx(res.readiness.score.unwrap(), 82.5, 1e-9);
                assert!(res.readiness.components.hrv_score.is_some());
                assert!(res.readiness.missing_reasons.is_empty());
                assert_eq!(res.readiness_components.hrv_scores.len(), 1);
            }
        }

        // Sweep RHR baseline days 0..=7 with HRV pinned at 7 days + Sleep pinned at 7 prior days.
        for n in 0..=7 {
            let res = compute_health_summary(
                target,
                &HealthSummaryInput {
                    sleep_entries: build_sleep(7),
                    hrv_samples: build_hrv(7),
                    resting_hr_samples: build_rhr(n),
                    ..Default::default()
                },
            );
            assert_eq!(res.readiness.inputs.sleep_baseline_days, 7);
            assert_eq!(res.readiness.inputs.hrv_baseline_days, 7);
            assert_eq!(res.readiness.inputs.rhr_baseline_days, n);
            assert!(res.readiness.components.hrv_score.is_some());
            assert!(res.readiness.components.sleep_score.is_some());
            if n < 7 {
                assert_eq!(res.readiness.status, ReadinessStatus::NotEnoughData);
                assert_eq!(res.readiness.score, None);
                assert_eq!(res.readiness.components.rhr_score, None);
                assert_eq!(res.readiness.inputs.rhr_baseline_bpm, None);
                assert_eq!(
                    res.readiness.missing_reasons,
                    vec![REASON_RHR_BASELINE_INSUFFICIENT.to_string()]
                );
                assert_eq!(res.readiness_components.resting_score, None);
                assert_eq!(res.readiness_components.hrv_scores.len(), 1);
                assert!(res.readiness_components.sleep_score.is_some());
            } else {
                assert_eq!(res.readiness.status, ReadinessStatus::Ready);
                assert_approx(res.readiness.score.unwrap(), 82.5, 1e-9);
                assert!(res.readiness.components.rhr_score.is_some());
                assert!(res.readiness.missing_reasons.is_empty());
                assert!(res.readiness_components.resting_score.is_some());
            }
        }

        // Multi-sample same-day anti-inflation: 10 Sleep + 10 HRV + 10 RHR samples all on day - 1 ->
        // baseline_days == 1 for ALL THREE, NOT 10.
        let prev = target - Duration::days(1);
        let mut sleep_same_day = Vec::new();
        let mut hrv_same_day = Vec::new();
        let mut rhr_same_day = Vec::new();
        for idx in 0..10 {
            let ts = day_ts_ms(prev, 1) + idx * 600_000;
            sleep_same_day.push(SleepEntryInput {
                sleep_date: prev,
                start_ms: ts,
                end_ms: ts + 4 * 3_600_000,
                asleep_duration_ms: 4 * 3_600_000,
                in_bed_duration_ms: Some(4 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            hrv_same_day.push(HrvSampleInput {
                recorded_date: prev,
                recorded_at_ms: ts,
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 55.0 + idx as f64,
                source_label: Some("Watch A".to_string()),
            });
            rhr_same_day.push(RestingHrSampleInput {
                recorded_date: prev,
                recorded_at_ms: ts,
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 58.0 + idx as f64,
                source_label: Some("Watch A".to_string()),
            });
        }
        let sleep_start = day_ts_ms(target - Duration::days(1), 23);
        sleep_same_day.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });
        hrv_same_day.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 60.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_same_day.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 60.0,
            source_label: Some("Watch A".to_string()),
        });

        let anti_infl = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_same_day,
                hrv_samples: hrv_same_day,
                resting_hr_samples: rhr_same_day,
                ..Default::default()
            },
        );
        assert_eq!(anti_infl.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(anti_infl.readiness.score, None);
        assert_eq!(anti_infl.readiness.inputs.sleep_baseline_days, 1);
        assert_eq!(anti_infl.readiness.inputs.hrv_baseline_days, 1);
        assert_eq!(anti_infl.readiness.inputs.rhr_baseline_days, 1);
        assert_eq!(anti_infl.readiness.inputs.hrv_baseline_ms, None);
        assert_eq!(anti_infl.readiness.inputs.rhr_baseline_bpm, None);
        assert_eq!(
            anti_infl.readiness.missing_reasons,
            vec![
                REASON_SLEEP_BASELINE_INSUFFICIENT.to_string(),
                REASON_HRV_BASELINE_INSUFFICIENT.to_string(),
                REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
            ]
        );
    }

    #[test]
    fn criterion_28_every_missing_reason_code_individually_and_combined() {
        let target = day(2026, 12, 15);

        let make_sleep = |base_days: usize, include_today: bool| -> Vec<SleepEntryInput> {
            let mut out = Vec::new();
            for offset in 1..=(base_days as i64) {
                let d = target - Duration::days(offset);
                let s = day_ts_ms(d - Duration::days(1), 23);
                out.push(SleepEntryInput {
                    sleep_date: d,
                    start_ms: s,
                    end_ms: s + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
            }
            if include_today {
                let sleep_start = day_ts_ms(target - Duration::days(1), 23);
                out.push(SleepEntryInput {
                    sleep_date: target,
                    start_ms: sleep_start,
                    end_ms: sleep_start + 8 * 3_600_000,
                    asleep_duration_ms: 8 * 3_600_000,
                    in_bed_duration_ms: Some(8 * 3_600_000),
                    stages: vec![],
                    source_label: "Watch A".to_string(),
                });
            }
            out
        };

        let make_hrv = |base_days: usize, include_today: bool| -> Vec<HrvSampleInput> {
            let mut out = Vec::new();
            for offset in 1..=(base_days as i64) {
                let d = target - Duration::days(offset);
                out.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_SDNN.to_string(),
                    value_ms: 50.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            if include_today {
                out.push(HrvSampleInput {
                    recorded_date: target,
                    recorded_at_ms: day_ts_ms(target, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: HRV_METHOD_SDNN.to_string(),
                    value_ms: 52.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            out
        };

        let make_rhr = |base_days: usize, include_today: bool| -> Vec<RestingHrSampleInput> {
            let mut out = Vec::new();
            for offset in 1..=(base_days as i64) {
                let d = target - Duration::days(offset);
                out.push(RestingHrSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 60.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            if include_today {
                out.push(RestingHrSampleInput {
                    recorded_date: target,
                    recorded_at_ms: day_ts_ms(target, 6),
                    device_id: "watch-a".to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    bpm: 58.0,
                    source_label: Some("Watch A".to_string()),
                });
            }
            out
        };

        // 1. Individual: sleep_missing
        let r1 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(7, false),
                hrv_samples: make_hrv(7, true),
                resting_hr_samples: make_rhr(7, true),
                ..Default::default()
            },
        );
        assert_eq!(r1.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r1.readiness.score, None);
        assert_eq!(r1.readiness.components.sleep_score, None);
        assert!(r1.readiness.components.hrv_score.is_some());
        assert!(r1.readiness.components.rhr_score.is_some());
        assert_eq!(
            r1.readiness.missing_reasons,
            vec![REASON_SLEEP_MISSING.to_string()]
        );

        // 2. Individual: sleep_baseline_insufficient
        let r2 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(6, true),
                hrv_samples: make_hrv(7, true),
                resting_hr_samples: make_rhr(7, true),
                ..Default::default()
            },
        );
        assert_eq!(r2.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r2.readiness.score, None);
        assert_eq!(r2.readiness.components.sleep_score, None);
        assert_eq!(r2.readiness.inputs.sleep_baseline_days, 6);
        assert!(r2.readiness.components.hrv_score.is_some());
        assert!(r2.readiness.components.rhr_score.is_some());
        assert_eq!(
            r2.readiness.missing_reasons,
            vec![REASON_SLEEP_BASELINE_INSUFFICIENT.to_string()]
        );

        // 3. Individual: hrv_missing
        let r3 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(7, true),
                hrv_samples: make_hrv(7, false),
                resting_hr_samples: make_rhr(7, true),
                ..Default::default()
            },
        );
        assert_eq!(r3.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r3.readiness.score, None);
        assert_eq!(r3.readiness.components.hrv_score, None);
        assert!(r3.readiness.components.sleep_score.is_some());
        assert!(r3.readiness.components.rhr_score.is_some());
        assert_eq!(
            r3.readiness.missing_reasons,
            vec![REASON_HRV_MISSING.to_string()]
        );

        // 4. Individual: hrv_baseline_insufficient
        let r4 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(7, true),
                hrv_samples: make_hrv(6, true),
                resting_hr_samples: make_rhr(7, true),
                ..Default::default()
            },
        );
        assert_eq!(r4.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r4.readiness.score, None);
        assert_eq!(r4.readiness.components.hrv_score, None);
        assert_eq!(r4.readiness.inputs.hrv_baseline_ms, None);
        assert_eq!(
            r4.readiness.missing_reasons,
            vec![REASON_HRV_BASELINE_INSUFFICIENT.to_string()]
        );

        // 5. Individual: rhr_missing
        let r5 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(7, true),
                hrv_samples: make_hrv(7, true),
                resting_hr_samples: make_rhr(7, false),
                ..Default::default()
            },
        );
        assert_eq!(r5.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r5.readiness.score, None);
        assert_eq!(r5.readiness.components.rhr_score, None);
        assert!(r5.readiness.components.sleep_score.is_some());
        assert!(r5.readiness.components.hrv_score.is_some());
        assert_eq!(
            r5.readiness.missing_reasons,
            vec![REASON_RHR_MISSING.to_string()]
        );

        // 6. Individual: rhr_baseline_insufficient
        let r6 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(7, true),
                hrv_samples: make_hrv(7, true),
                resting_hr_samples: make_rhr(6, true),
                ..Default::default()
            },
        );
        assert_eq!(r6.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(r6.readiness.score, None);
        assert_eq!(r6.readiness.components.rhr_score, None);
        assert_eq!(r6.readiness.inputs.rhr_baseline_bpm, None);
        assert_eq!(
            r6.readiness.missing_reasons,
            vec![REASON_RHR_BASELINE_INSUFFICIENT.to_string()]
        );

        // 7. Combined: all three missing
        let c1 = compute_health_summary(target, &HealthSummaryInput::default());
        assert_eq!(c1.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(c1.readiness.score, None);
        assert_eq!(
            c1.readiness.missing_reasons,
            vec![
                REASON_SLEEP_MISSING.to_string(),
                REASON_HRV_MISSING.to_string(),
                REASON_RHR_MISSING.to_string(),
            ]
        );

        // 8. Combined: all three baselines insufficient
        let c2 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(6, true),
                hrv_samples: make_hrv(5, true),
                resting_hr_samples: make_rhr(3, true),
                ..Default::default()
            },
        );
        assert_eq!(c2.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(c2.readiness.score, None);
        assert_eq!(
            c2.readiness.missing_reasons,
            vec![
                REASON_SLEEP_BASELINE_INSUFFICIENT.to_string(),
                REASON_HRV_BASELINE_INSUFFICIENT.to_string(),
                REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
            ]
        );

        // 9. Combined: sleep_missing + hrv_baseline_insufficient + rhr_missing
        let c3 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: vec![],
                hrv_samples: make_hrv(4, true),
                resting_hr_samples: vec![],
                ..Default::default()
            },
        );
        assert_eq!(c3.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(c3.readiness.score, None);
        assert_eq!(c3.readiness.components.sleep_score, None);
        assert_eq!(c3.readiness.components.hrv_score, None);
        assert_eq!(c3.readiness.components.rhr_score, None);
        assert_eq!(
            c3.readiness.missing_reasons,
            vec![
                REASON_SLEEP_MISSING.to_string(),
                REASON_HRV_BASELINE_INSUFFICIENT.to_string(),
                REASON_RHR_MISSING.to_string(),
            ]
        );

        // 10. Combined: sleep_baseline_insufficient + hrv_missing + rhr_baseline_insufficient
        let c4 = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: make_sleep(2, true),
                hrv_samples: make_hrv(7, false),
                resting_hr_samples: make_rhr(4, true),
                ..Default::default()
            },
        );
        assert_eq!(c4.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(c4.readiness.score, None);
        assert_eq!(
            c4.readiness.missing_reasons,
            vec![
                REASON_SLEEP_BASELINE_INSUFFICIENT.to_string(),
                REASON_HRV_MISSING.to_string(),
                REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
            ]
        );
    }

    #[test]
    fn criterion_28_hrv_device_and_method_isolation_across_baselines_scores_and_history_7d() {
        let target = day(2026, 12, 20);
        let series_specs = [
            ("watch-a", HRV_METHOD_RMSSD, 40.0, 44.0, 85.0),
            ("watch-a", HRV_METHOD_SDNN, 60.0, 66.0, 85.0),
            ("watch-b", HRV_METHOD_RMSSD, 80.0, 72.0, 65.0),
            ("watch-b", HRV_METHOD_SDNN, 100.0, 120.0, 95.0),
        ];

        let mut hrv_samples = Vec::new();
        for &(dev, method, base_val, today_val, _) in &series_specs {
            for offset in 1..=10 {
                let d = target - Duration::days(offset);
                hrv_samples.push(HrvSampleInput {
                    recorded_date: d,
                    recorded_at_ms: day_ts_ms(d, 6),
                    device_id: dev.to_string(),
                    device_kind: HealthDeviceKind::WatchOrWearable,
                    method: method.to_string(),
                    value_ms: base_val,
                    source_label: Some(format!("{dev}-{method}")),
                });
            }
            hrv_samples.push(HrvSampleInput {
                recorded_date: target,
                recorded_at_ms: day_ts_ms(target, 6),
                device_id: dev.to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: method.to_string(),
                value_ms: today_val,
                source_label: Some(format!("{dev}-{method}")),
            });
        }

        let summary = compute_health_summary(
            target,
            &HealthSummaryInput {
                hrv_samples,
                ..Default::default()
            },
        );

        assert_eq!(summary.hrv.baselines.len(), 4);
        assert_eq!(summary.readiness_components.hrv_scores.len(), 4);

        for &(dev, method, base_val, today_val, expected_score) in &series_specs {
            let b = summary
                .hrv
                .baselines
                .iter()
                .find(|s| s.device_id == dev && s.method == method)
                .unwrap();
            assert_eq!(b.baseline_days, 10);
            assert_approx(b.baseline_median_ms.unwrap(), base_val, 1e-9);
            assert_approx(b.latest_value_ms.unwrap(), today_val, 1e-9);
            assert_eq!(b.history_7d.len(), 7);
            for pt in &b.history_7d {
                let expected = if pt.date == target {
                    today_val
                } else {
                    base_val
                };
                assert_approx(pt.value.unwrap(), expected, 1e-9);
                assert_eq!(
                    pt.source.as_deref(),
                    Some(format!("{dev}-{method}").as_str())
                );
            }

            let rc = summary
                .readiness_components
                .hrv_scores
                .iter()
                .find(|s| s.device_id == dev && s.method == method)
                .unwrap();
            assert_eq!(rc.baseline_days, 10);
            assert_approx(rc.baseline_ms, base_val, 1e-9);
            assert_approx(rc.last_night_ms, today_val, 1e-9);
            assert_approx(rc.raw_score, expected_score, 1e-9);
            assert_eq!(rc.score, expected_score.round() as i32);
        }
    }

    #[test]
    fn criterion_28_today_excluded_and_exact_28_day_window_bounds_for_hrv_and_rhr() {
        let target = day(2026, 12, 25);
        let sleep_start = day_ts_ms(target - Duration::days(1), 23);

        // Case 1: 7 baseline days on [day-28 ..= day-22] (day-28 included!) plus extreme day-29
        // and extreme today outliers (500.0 ms HRV, 180.0 bpm RHR). Neither day-29 nor today may
        // shift baseline_days or baseline_median!
        let mut sleep_in = Vec::new();
        let mut hrv_in = Vec::new();
        let mut rhr_in = Vec::new();
        for offset in 22..=28 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 23);
            sleep_in.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            hrv_in.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 50.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr_in.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        // day-29 extreme outliers (MUST be excluded)
        let d29 = target - Duration::days(29);
        let s29 = day_ts_ms(d29 - Duration::days(1), 23);
        sleep_in.push(SleepEntryInput {
            sleep_date: d29,
            start_ms: s29,
            end_ms: s29 + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });
        hrv_in.push(HrvSampleInput {
            recorded_date: d29,
            recorded_at_ms: day_ts_ms(d29, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 999.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_in.push(RestingHrSampleInput {
            recorded_date: d29,
            recorded_at_ms: day_ts_ms(d29, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 220.0,
            source_label: Some("Watch A".to_string()),
        });
        // Today sleep + extreme HRV/RHR outliers (MUST be excluded from baseline!)
        sleep_in.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });
        hrv_in.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 500.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_in.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 180.0,
            source_label: Some("Watch A".to_string()),
        });

        let included = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_in,
                hrv_samples: hrv_in,
                resting_hr_samples: rhr_in,
                ..Default::default()
            },
        );
        assert_eq!(included.readiness.status, ReadinessStatus::Ready);
        assert_eq!(included.readiness.inputs.sleep_baseline_days, 7);
        assert_eq!(included.readiness.inputs.hrv_baseline_days, 7);
        assert_eq!(included.readiness.inputs.rhr_baseline_days, 7);
        assert_approx(
            included.readiness.inputs.hrv_baseline_ms.unwrap(),
            50.0,
            1e-9,
        );
        assert_approx(
            included.readiness.inputs.rhr_baseline_bpm.unwrap(),
            60.0,
            1e-9,
        );
        // HRV 500 vs 50 -> clamped 100.0; RHR 180 vs 60 -> clamped 0.0; Sleep 8/8 -> 100.0
        assert_approx(
            included.readiness.components.hrv_score.unwrap(),
            100.0,
            1e-9,
        );
        assert_approx(included.readiness.components.rhr_score.unwrap(), 0.0, 1e-9);
        assert_approx(included.readiness.score.unwrap(), 70.0, 1e-9);

        // Case 2: Shift baseline 1 day older to [day-29 ..= day-23] -> day-29 is excluded, leaving
        // only 6 days in [day-28, day-1] for Sleep, HRV, and RHR -> all three baselines insufficient!
        let mut sleep_shifted = Vec::new();
        let mut hrv_shifted = Vec::new();
        let mut rhr_shifted = Vec::new();
        for offset in 23..=29 {
            let d = target - Duration::days(offset);
            let s = day_ts_ms(d - Duration::days(1), 23);
            sleep_shifted.push(SleepEntryInput {
                sleep_date: d,
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_label: "Watch A".to_string(),
            });
            hrv_shifted.push(HrvSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                method: HRV_METHOD_RMSSD.to_string(),
                value_ms: 50.0,
                source_label: Some("Watch A".to_string()),
            });
            rhr_shifted.push(RestingHrSampleInput {
                recorded_date: d,
                recorded_at_ms: day_ts_ms(d, 6),
                device_id: "watch-a".to_string(),
                device_kind: HealthDeviceKind::WatchOrWearable,
                bpm: 60.0,
                source_label: Some("Watch A".to_string()),
            });
        }
        sleep_shifted.push(SleepEntryInput {
            sleep_date: target,
            start_ms: sleep_start,
            end_ms: sleep_start + 8 * 3_600_000,
            asleep_duration_ms: 8 * 3_600_000,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![],
            source_label: "Watch A".to_string(),
        });
        hrv_shifted.push(HrvSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            method: HRV_METHOD_RMSSD.to_string(),
            value_ms: 55.0,
            source_label: Some("Watch A".to_string()),
        });
        rhr_shifted.push(RestingHrSampleInput {
            recorded_date: target,
            recorded_at_ms: day_ts_ms(target, 6),
            device_id: "watch-a".to_string(),
            device_kind: HealthDeviceKind::WatchOrWearable,
            bpm: 58.0,
            source_label: Some("Watch A".to_string()),
        });

        let shifted = compute_health_summary(
            target,
            &HealthSummaryInput {
                sleep_entries: sleep_shifted,
                hrv_samples: hrv_shifted,
                resting_hr_samples: rhr_shifted,
                ..Default::default()
            },
        );
        assert_eq!(shifted.readiness.status, ReadinessStatus::NotEnoughData);
        assert_eq!(shifted.readiness.score, None);
        assert_eq!(shifted.readiness.inputs.sleep_baseline_days, 6);
        assert_eq!(shifted.readiness.inputs.hrv_baseline_days, 6);
        assert_eq!(shifted.readiness.inputs.rhr_baseline_days, 6);
        assert_eq!(shifted.readiness.inputs.hrv_baseline_ms, None);
        assert_eq!(shifted.readiness.inputs.rhr_baseline_bpm, None);
        assert_eq!(shifted.readiness.components.sleep_score, None);
        assert_eq!(shifted.readiness.components.hrv_score, None);
        assert_eq!(shifted.readiness.components.rhr_score, None);
        assert_eq!(
            shifted.readiness.missing_reasons,
            vec![
                REASON_SLEEP_BASELINE_INSUFFICIENT.to_string(),
                REASON_HRV_BASELINE_INSUFFICIENT.to_string(),
                REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
            ]
        );
    }
}

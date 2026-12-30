use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use thiserror::Error;

/// Absolute UTC timestamp in milliseconds since the Unix epoch.
pub type TimestampMs = i64;

/// Maximum inclusive difference between start times (and between end times) for auto-matching: 15 minutes.
pub const AUTO_WINDOW_MS: i64 = 15 * 60 * 1_000;

/// Minimum overlap percentage of EACH workout's elapsed duration required for auto-matching (65%).
pub const AUTO_OVERLAP_PERCENT: u128 = 65;

/// Minimum shorter/longer duration ratio percentage required for auto-matching (60%).
pub const AUTO_DURATION_RATIO_PERCENT: u128 = 60;

/// Minimum overlap percentage on at least one workout required to enter triage (50%).
pub const TRIAGE_OVERLAP_PERCENT: u128 = 50;

/// Duration used when expanding instantaneous (`start_ms == end_ms`) heart-rate point samples.
pub const INSTANTANEOUS_HR_WINDOW_MS: i64 = 1_000;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum DedupeError {
    #[error("invalid RFC3339 timestamp: {0}")]
    InvalidTimestamp(String),
    #[error("invalid duration: end_ms ({end_ms}) must be greater than start_ms ({start_ms})")]
    InvalidDuration {
        start_ms: TimestampMs,
        end_ms: TimestampMs,
    },
    #[error("source record not found: {0:?}")]
    RecordNotFound(RecordKey),
    #[error("canonical workout not found: {0:?}")]
    CanonicalWorkoutNotFound(CanonicalWorkoutId),
    #[error("record {key:?} is not a member of canonical workout {canonical_id:?}")]
    MemberNotInGroup {
        canonical_id: CanonicalWorkoutId,
        key: RecordKey,
    },
    #[error("triage decision not found: {0:?}")]
    DecisionNotFound(DecisionId),
    #[error("orphaned review not found: {0}")]
    OrphanedReviewNotFound(String),
    #[error("record is blocked by tombstone: {0:?}")]
    BlockedByTombstone(RecordKey),
    #[error("invalid triage action: {0}")]
    InvalidAction(String),
    #[error("stale revision for {key:?}: incoming {incoming}, existing {existing}")]
    StaleRevision {
        key: RecordKey,
        incoming: u64,
        existing: u64,
    },
    #[error("storage error: {0}")]
    Storage(String),
    #[error("serialization error: {0}")]
    Serialization(String),
}

/// Source health store or native training log ecosystem.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Ecosystem {
    AppleHealth,
    HealthConnect,
    HearthFit,
}

impl Ecosystem {
    pub const fn as_str(&self) -> &'static str {
        match self {
            Self::AppleHealth => "apple_health",
            Self::HealthConnect => "health_connect",
            Self::HearthFit => "hearth_fit",
        }
    }

    pub const fn display_name(&self) -> &'static str {
        match self {
            Self::AppleHealth => "Apple Health",
            Self::HealthConnect => "Health Connect",
            Self::HearthFit => "Hearth Fit",
        }
    }
}

/// Stable primary identity for a source record: `(ecosystem, origin_record_id)`.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct RecordKey {
    pub ecosystem: Ecosystem,
    pub origin_record_id: String,
}

impl RecordKey {
    pub fn new(ecosystem: Ecosystem, origin_record_id: impl Into<String>) -> Self {
        Self {
            ecosystem,
            origin_record_id: origin_record_id.into(),
        }
    }

    /// Deterministic stable key used for tie-breaking and canonical ID derivation.
    pub fn stable_key(&self) -> String {
        format!("{}:{}", self.ecosystem.as_str(), self.origin_record_id)
    }

    /// Returns an ordered unordered-pair key `(min, max)`.
    pub fn normalized_pair(a: RecordKey, b: RecordKey) -> (RecordKey, RecordKey) {
        if a <= b {
            (a, b)
        } else {
            (b, a)
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct CanonicalWorkoutId(pub String);

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct TriageId(pub String);

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct DecisionId(pub String);

/// Hardware/source tier used in richness tie-breakers and passive interval selection.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceKind {
    WatchOrWearable,
    Phone,
    ConnectedEquipment,
    Unknown,
}

impl DeviceKind {
    pub const fn is_watch_or_wearable(&self) -> bool {
        matches!(self, Self::WatchOrWearable)
    }
}

/// Originating app and recording device metadata attached to a source record.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct SourceAttribution {
    pub ecosystem: Ecosystem,
    pub originating_app: Option<String>,
    pub device_id: Option<String>,
    pub device_kind: DeviceKind,
}

impl SourceAttribution {
    pub fn new(
        ecosystem: Ecosystem,
        originating_app: Option<String>,
        device_id: Option<String>,
        device_kind: DeviceKind,
    ) -> Self {
        Self {
            ecosystem,
            originating_app,
            device_id,
            device_kind,
        }
    }

    /// Human-readable source label. Never guesses when app and device metadata are absent.
    pub fn display_label(&self) -> String {
        let app = self
            .originating_app
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let dev = self
            .device_id
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty());
        match (app, dev) {
            (Some(a), Some(d)) => format!("{a} ({d})"),
            (Some(a), None) => a.to_string(),
            (None, Some(d)) => d.to_string(),
            (None, None) => self.ecosystem.display_name().to_string(),
        }
    }

    /// Normalized `(ecosystem, originating_app, device_id)` tuple used to determine
    /// whether two records came from the same source.
    pub fn source_signature(&self) -> (Ecosystem, Option<String>, Option<String>) {
        let norm = |opt: &Option<String>| {
            opt.as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(|s| s.to_ascii_lowercase())
        };
        (
            self.ecosystem,
            norm(&self.originating_app),
            norm(&self.device_id),
        )
    }
}

/// Normalized workout activity subtypes across Apple Health, Health Connect, and Hearth Fit.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum WorkoutSubtype {
    RunningOutdoor,
    RunningIndoor,
    CyclingOutdoor,
    CyclingIndoor,
    SwimmingOutdoor,
    SwimmingIndoor,
    Walking,
    Hiking,
    TraditionalStrength,
    FunctionalStrength,
    CoreTraining,
    Yoga,
    Pilates,
    Flexibility,
    Rowing,
    Elliptical,
    StairClimbing,
    Hiit,
    MixedCardio,
    CrossTraining,
    Dance,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SubtypeCompatibility {
    AutoCompatible,
    ReviewOnly,
    Incompatible,
}

/// Optional metrics carried by a source workout record.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct WorkoutMetrics {
    pub hr_series_count: u32,
    pub avg_hr_bpm: Option<f64>,
    pub max_hr_bpm: Option<f64>,
    pub gps_route_completed: bool,
    pub gps_route_consent: bool,
    pub gps_route_points: u32,
    pub gps_route_revision: u64,
    pub gps_route_hash: Option<String>,
    pub distance_meters: Option<f64>,
    pub active_energy_kcal: Option<f64>,
    /// Never contributes to richness score and never substitutes for `active_energy_kcal`.
    pub total_energy_kcal: Option<f64>,
    pub has_splits: bool,
    pub has_elevation: bool,
    pub elevation_gain_meters: Option<f64>,
    pub has_pause_intervals: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LoggedSet {
    pub set_id: String,
    pub exercise: String,
    pub reps: u32,
    pub weight_kg: Option<f64>,
}

/// Metadata specific to a local Hearth Fit strength/core training session.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct HearthFitSessionMeta {
    pub session_id: String,
    pub completed_sets: Vec<LoggedSet>,
    /// True when the local session contains only Core Training work.
    pub is_core_only: bool,
}

/// Raw workout recording ingested from one source. Never mutated into a merged deletion.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SourceWorkoutRecord {
    pub key: RecordKey,
    pub revision: u64,
    pub title: Option<String>,
    pub subtype: WorkoutSubtype,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    /// Display-only original timezone offset; matching always uses UTC `start_ms`/`end_ms`.
    pub tz_offset_minutes: Option<i32>,
    pub attribution: SourceAttribution,
    pub metrics: WorkoutMetrics,
    pub hearth_fit: Option<HearthFitSessionMeta>,
    /// Preserved Apple HealthKit UUID for review linkage (defaults to `key.origin_record_id` for Apple Health).
    pub healthkit_uuid: Option<String>,
    /// Set when a stale sync update contains a new user edit against a tombstoned record.
    pub contains_new_user_edit: bool,
}

impl SourceWorkoutRecord {
    pub fn duration_ms(&self) -> i64 {
        self.end_ms - self.start_ms
    }

    pub fn effective_healthkit_uuid(&self) -> Option<&str> {
        if let Some(uuid) = self.healthkit_uuid.as_deref() {
            if !uuid.is_empty() {
                return Some(uuid);
            }
        }
        if self.key.ecosystem == Ecosystem::AppleHealth {
            Some(self.key.origin_record_id.as_str())
        } else {
            None
        }
    }
}

/// User workout review linked by canonical workout ID and/or HealthKit UUID.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkoutReview {
    pub review_id: String,
    pub linked_canonical_id: Option<CanonicalWorkoutId>,
    pub linked_healthkit_uuid: Option<String>,
    pub effort: Option<u8>,
    pub focus: Option<String>,
    pub notes: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OrphanedReviewStatus {
    PromptKeepOrDelete,
    KeptPrivately,
}

/// Private review retained when all underlying source workouts are deleted.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct OrphanedReview {
    pub review: WorkoutReview,
    pub original_canonical_id: CanonicalWorkoutId,
    pub status: OrphanedReviewStatus,
}

/// Fixed richness score breakdown for a source workout record.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RichnessBreakdown {
    pub hearth_fit_sets_pts: u8,
    pub hr_series_pts: u8,
    pub hr_summary_pts: u8,
    pub gps_route_pts: u8,
    pub distance_pts: u8,
    pub active_energy_pts: u8,
    pub extras_pts: u8,
    pub total: u8,
}

/// Value paired with the exact source record and human-readable label that supplied it.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AttributedValue<T> {
    pub value: T,
    pub source_key: RecordKey,
    pub source_label: String,
}

/// Resolved canonical workout view produced from one or more source records.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CanonicalWorkout {
    pub id: CanonicalWorkoutId,
    pub primary_key: RecordKey,
    pub primary_source_label: String,
    pub source_keys: Vec<RecordKey>,
    pub healthkit_uuids: Vec<String>,
    pub title: Option<String>,
    pub subtype: WorkoutSubtype,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub duration_ms: i64,
    pub is_manual_group: bool,
    pub manual_primary: Option<RecordKey>,
    pub possible_duplicate: bool,
    pub richness_breakdown: RichnessBreakdown,
    pub distance_meters: Option<AttributedValue<f64>>,
    pub active_energy_kcal: Option<AttributedValue<f64>>,
    pub avg_hr_bpm: Option<AttributedValue<f64>>,
    pub max_hr_bpm: Option<AttributedValue<f64>>,
    pub hr_series_count: Option<AttributedValue<u32>>,
    pub gps_route_points: Option<AttributedValue<u32>>,
    pub elevation_gain_meters: Option<AttributedValue<f64>>,
    pub has_splits: Option<AttributedValue<bool>>,
    pub has_pause_intervals: Option<AttributedValue<bool>>,
    pub attached_sets: Vec<LoggedSet>,
    pub attached_reviews: Vec<WorkoutReview>,
}

/// De-duplicated daily totals across canonical workouts with duplicate-warning metadata.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct DailyTotalsSummary {
    pub workout_count: usize,
    pub total_duration_ms: i64,
    pub total_distance_meters: f64,
    pub total_active_energy_kcal: f64,
    pub may_include_duplicates: bool,
    pub unresolved_triage_ids: Vec<TriageId>,
}

/// Append-only primary watch policy entry. No personal hardware default is hardcoded.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PolicyVersion {
    pub version: u64,
    pub effective_from_ms: TimestampMs,
    pub primary_watch_device_id: Option<String>,
}

/// History of primary-watch priority policies, preserving historical decisions.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DevicePriorityPolicy {
    pub versions: Vec<PolicyVersion>,
}

impl DevicePriorityPolicy {
    pub fn new() -> Self {
        Self {
            versions: Vec::new(),
        }
    }

    pub fn append_version(
        &mut self,
        effective_from_ms: TimestampMs,
        primary_watch_device_id: Option<String>,
    ) -> u64 {
        let next_version = self
            .versions
            .iter()
            .map(|v| v.version)
            .max()
            .unwrap_or(0)
            + 1;
        self.versions.push(PolicyVersion {
            version: next_version,
            effective_from_ms,
            primary_watch_device_id,
        });
        next_version
    }

    /// Returns the active policy version at `ts`: latest `effective_from_ms <= ts`,
    /// breaking ties by highest `version`.
    pub fn active_version_at(&self, ts: TimestampMs) -> Option<&PolicyVersion> {
        self.versions
            .iter()
            .filter(|v| v.effective_from_ms <= ts)
            .max_by_key(|v| (v.effective_from_ms, v.version))
    }

    pub fn primary_watch_at(&self, ts: TimestampMs) -> Option<&str> {
        self.active_version_at(ts)
            .and_then(|v| v.primary_watch_device_id.as_deref())
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Tombstone {
    pub key: RecordKey,
    pub deleted_at_ms: TimestampMs,
    pub revision: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ConflictRecord {
    pub key: RecordKey,
    pub reason: String,
    pub incoming_revision: u64,
}

/// Batch payload from a health store or client sync.
/// Empty `records` or `permission_revoked == true` never deletes existing records.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct SyncBatch {
    pub batch_id: Option<String>,
    pub ecosystem: Option<Ecosystem>,
    pub records: Vec<SourceWorkoutRecord>,
    pub permission_revoked: bool,
    pub explicit_deletions: Vec<(RecordKey, TimestampMs, u64)>,
}

/// Late enrichment patch (e.g., foreground-consented GPS route or late HR series).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct LateDataPatch {
    pub gps_route_completed: Option<bool>,
    pub gps_route_consent: Option<bool>,
    pub gps_route_points: Option<u32>,
    pub gps_route_revision: Option<u64>,
    pub gps_route_hash: Option<String>,
    pub hr_series_count: Option<u32>,
    pub avg_hr_bpm: Option<f64>,
    pub max_hr_bpm: Option<f64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum IngestOutcome {
    Inserted,
    Updated,
    CollapsedMirror { original_key: RecordKey },
    IgnoredIdempotent,
    BlockedByTombstone { conflict_recorded: bool },
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct BatchIngestReport {
    pub duplicate_batch_ignored: bool,
    pub outcomes: Vec<(RecordKey, IngestOutcome)>,
    pub deletions_applied: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum DeleteOutcome {
    GroupRecomputed {
        canonical_id: CanonicalWorkoutId,
        new_primary: RecordKey,
    },
    CanonicalRemoved {
        canonical_id: CanonicalWorkoutId,
        orphaned_review_ids: Vec<String>,
    },
    AlreadyDeletedOrMissing,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct OverlapStats {
    pub overlap_ms: i64,
    pub duration_a_ms: i64,
    pub duration_b_ms: i64,
    pub ratio_a: f64,
    pub ratio_b: f64,
    pub duration_ratio: f64,
    pub start_diff_ms: i64,
    pub end_diff_ms: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TriageReason {
    StartDiffExceeded,
    EndDiffExceeded,
    OverlapBelowAutoThreshold,
    DurationRatioBelowThreshold,
    SubtypeReviewOnly,
    SameSource,
    FailedClique,
    ConflictsWithManualGroup,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum PairVerdict {
    AutoMatch(OverlapStats),
    NeedsReview {
        stats: OverlapStats,
        reasons: Vec<TriageReason>,
    },
    NoRelation,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FailingPairDetail {
    pub key_a: RecordKey,
    pub key_b: RecordKey,
    pub overlap: OverlapStats,
    pub reasons: Vec<TriageReason>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FailedCliqueGroup {
    pub members: Vec<RecordKey>,
    pub failing_pairs: Vec<FailingPairDetail>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct ComponentAnalysis {
    pub singletons: Vec<RecordKey>,
    pub auto_cliques: Vec<Vec<RecordKey>>,
    pub failed_cliques: Vec<FailedCliqueGroup>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TriageKind {
    PairReview,
    FailedClique,
    ManualGroupConflict,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TriageStatus {
    Unresolved,
    Resolved,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PairOverlapDetail {
    pub key_a: RecordKey,
    pub key_b: RecordKey,
    pub overlap_ms: i64,
    pub ratio_a: f64,
    pub ratio_b: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TriageItem {
    pub id: TriageId,
    pub kind: TriageKind,
    pub record_keys: Vec<RecordKey>,
    pub source_labels: Vec<String>,
    pub time_ranges: Vec<(TimestampMs, TimestampMs)>,
    pub overlap_ratios: Vec<PairOverlapDetail>,
    pub reasons: Vec<TriageReason>,
    pub status: TriageStatus,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TriageAction {
    Merge {
        keys: Vec<RecordKey>,
        manual_primary: Option<RecordKey>,
    },
    KeepSeparate {
        keys: Vec<RecordKey>,
    },
    Split {
        canonical_id: CanonicalWorkoutId,
    },
    SetManualPrimary {
        canonical_id: CanonicalWorkoutId,
        primary_key: RecordKey,
    },
    Undo {
        decision_id: DecisionId,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ManualGroupRecord {
    pub canonical_id: CanonicalWorkoutId,
    pub members: BTreeSet<RecordKey>,
    pub manual_primary: Option<RecordKey>,
    pub is_legacy_link: bool,
}

/// Snapshot of user-decision state captured prior to applying a triage action,
/// enabling exact, deterministic `Undo` without losing original source records.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DecisionUndoSnapshot {
    pub manual_groups: BTreeMap<CanonicalWorkoutId, ManualGroupRecord>,
    pub keep_separate_pairs: BTreeSet<(RecordKey, RecordKey)>,
    pub auto_manual_primaries: BTreeMap<CanonicalWorkoutId, RecordKey>,
    pub canonical_id_hints: BTreeMap<RecordKey, CanonicalWorkoutId>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DecisionLogEntry {
    pub id: DecisionId,
    pub action: TriageAction,
    pub undone: bool,
    pub prior_state: DecisionUndoSnapshot,
}

/// Passive health metric kinds reconciled by watch-first interval partitioning.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PassiveMetricKind {
    Steps,
    ActiveEnergyKcal,
    DistanceWalkingRunningMeters,
    DistanceCyclingMeters,
    DistanceSwimmingMeters,
    HeartRateBpm,
}

impl PassiveMetricKind {
    /// Intensive metrics (heart rate) are never divided across splits and average on same-device overlap.
    pub const fn is_intensive(&self) -> bool {
        matches!(self, Self::HeartRateBpm)
    }

    /// Integer extensive metrics (steps) conserve exact integer totals across splits.
    pub const fn is_integer_metric(&self) -> bool {
        matches!(self, Self::Steps)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
pub enum PassiveSampleValue {
    Integer(i64),
    Float(f64),
}

impl PassiveSampleValue {
    pub fn as_f64(&self) -> f64 {
        match *self {
            Self::Integer(v) => v as f64,
            Self::Float(v) => v,
        }
    }

    pub fn is_positive(&self) -> bool {
        match *self {
            Self::Integer(v) => v > 0,
            Self::Float(v) => v.is_finite() && v > 0.0,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PassiveIntervalSample {
    pub key: RecordKey,
    pub metric: PassiveMetricKind,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub value: PassiveSampleValue,
    pub attribution: SourceAttribution,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ReconciledPassiveInterval {
    pub metric: PassiveMetricKind,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub int_value: Option<i64>,
    pub real_value: Option<f64>,
    pub is_estimated: bool,
    pub source_attribution: SourceAttribution,
    pub policy_version: Option<u64>,
}

/// Tombstone for passive samples supporting exact ID and `origin_prefix:` child matching
/// (e.g., deleting `hr-1` tombstones `hr-1`, `hr-1:0`, `hr-1:1`).
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
pub struct PassiveTombstone {
    pub ecosystem: Ecosystem,
    pub origin_prefix: String,
    pub deleted_at_ms: TimestampMs,
}

impl PassiveTombstone {
    pub fn matches(&self, key: &RecordKey) -> bool {
        if self.ecosystem != key.ecosystem {
            return false;
        }
        key.origin_record_id == self.origin_prefix
            || key
                .origin_record_id
                .strip_prefix(&self.origin_prefix)
                .is_some_and(|rest| rest.starts_with(':'))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SleepStageKind {
    Awake,
    Rem,
    Core,
    Deep,
    Unspecified,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SleepStageSegment {
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub stage: SleepStageKind,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SleepSession {
    pub key: RecordKey,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    pub stages: Vec<SleepStageSegment>,
    pub attribution: SourceAttribution,
}

impl SleepSession {
    pub fn has_stages(&self) -> bool {
        !self.stages.is_empty()
    }

    pub fn effective_sleep_ms(&self) -> i64 {
        if self.asleep_duration_ms > 0 {
            self.asleep_duration_ms
        } else {
            (self.end_ms - self.start_ms).max(0)
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CanonicalSleepEntry {
    pub winner_key: RecordKey,
    pub winner_source_label: String,
    pub start_ms: TimestampMs,
    pub end_ms: TimestampMs,
    pub asleep_duration_ms: i64,
    pub in_bed_duration_ms: Option<i64>,
    pub stages: Vec<SleepStageSegment>,
    pub suppressed_source_keys: Vec<RecordKey>,
}

/// Complete persisted state snapshot owned by `DedupeEngine` and stored by `DedupeStore`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct EngineStateSnapshot {
    pub source_records: BTreeMap<RecordKey, SourceWorkoutRecord>,
    pub mirror_map: BTreeMap<RecordKey, RecordKey>,
    pub tombstones: BTreeMap<RecordKey, Tombstone>,
    pub manual_groups: BTreeMap<CanonicalWorkoutId, ManualGroupRecord>,
    pub keep_separate_pairs: BTreeSet<(RecordKey, RecordKey)>,
    pub auto_manual_primaries: BTreeMap<CanonicalWorkoutId, RecordKey>,
    pub canonical_id_hints: BTreeMap<RecordKey, CanonicalWorkoutId>,
    pub reviews: BTreeMap<String, WorkoutReview>,
    pub orphaned_reviews: BTreeMap<String, OrphanedReview>,
    pub conflicts: Vec<ConflictRecord>,
    pub decision_log: Vec<DecisionLogEntry>,
    pub next_decision_seq: u64,
    pub policy: DevicePriorityPolicy,
    pub passive_samples: BTreeMap<RecordKey, PassiveIntervalSample>,
    pub passive_tombstones: Vec<PassiveTombstone>,
    pub sleep_sessions: BTreeMap<RecordKey, SleepSession>,
    pub processed_batch_ids: BTreeSet<String>,
}

impl EngineStateSnapshot {
    pub fn to_json_pretty(&self) -> Result<String, DedupeError> {
        serde_json::to_string_pretty(self).map_err(|e| DedupeError::Serialization(e.to_string()))
    }

    pub fn from_json(input: &str) -> Result<Self, DedupeError> {
        serde_json::from_str(input).map_err(|e| DedupeError::Serialization(e.to_string()))
    }
}

/// Persistence abstraction implemented by `MemoryStore` and `SqliteStore`.
pub trait DedupeStore {
    fn load_snapshot(&self) -> Result<EngineStateSnapshot, DedupeError>;
    fn save_snapshot(&mut self, snapshot: &EngineStateSnapshot) -> Result<(), DedupeError>;
}

/// Parses an RFC3339 timestamp string (`YYYY-MM-DDTHH:MM:SS[.fff](Z|+HH:MM|-HH:MM)`)
/// into absolute UTC epoch milliseconds.
pub fn parse_rfc3339_to_ms(input: &str) -> Result<TimestampMs, DedupeError> {
    let err = || DedupeError::InvalidTimestamp(input.to_string());
    let s = input.trim();
    if s.len() < 20 {
        return Err(err());
    }
    let bytes = s.as_bytes();
    if bytes[4] != b'-'
        || bytes[7] != b'-'
        || (bytes[10] != b'T' && bytes[10] != b't' && bytes[10] != b' ')
        || bytes[13] != b':'
        || bytes[16] != b':'
    {
        return Err(err());
    }

    let year: i64 = s[0..4].parse().map_err(|_| err())?;
    let month: u32 = s[5..7].parse().map_err(|_| err())?;
    let day: u32 = s[8..10].parse().map_err(|_| err())?;
    let hour: u32 = s[11..13].parse().map_err(|_| err())?;
    let minute: u32 = s[14..16].parse().map_err(|_| err())?;
    let second: u32 = s[17..19].parse().map_err(|_| err())?;

    if !(1..=12).contains(&month)
        || !(1..=days_in_month(year, month)).contains(&day)
        || hour > 23
        || minute > 59
        || second > 59
    {
        return Err(err());
    }

    let rest = &s[19..];
    let (millis, tz_part) = if let Some(after_dot) = rest.strip_prefix('.') {
        let digit_len = after_dot
            .bytes()
            .take_while(|b| b.is_ascii_digit())
            .count();
        if digit_len == 0 {
            return Err(err());
        }
        let frac = &after_dot[..digit_len];
        let mut ms: i64 = 0;
        let mut scale = 100;
        for b in frac.bytes().take(3) {
            ms += i64::from(b - b'0') * scale;
            scale /= 10;
        }
        (ms, &after_dot[digit_len..])
    } else {
        (0, rest)
    };

    let tz_offset_secs: i64 = if tz_part == "Z" || tz_part == "z" {
        0
    } else if tz_part.len() == 6
        && (tz_part.starts_with('+') || tz_part.starts_with('-'))
        && tz_part.as_bytes()[3] == b':'
    {
        let sign: i64 = if tz_part.starts_with('+') { 1 } else { -1 };
        let tz_h: i64 = tz_part[1..3].parse().map_err(|_| err())?;
        let tz_m: i64 = tz_part[4..6].parse().map_err(|_| err())?;
        if tz_h > 23 || tz_m > 59 {
            return Err(err());
        }
        sign * (tz_h * 3600 + tz_m * 60)
    } else {
        return Err(err());
    };

    let days = days_from_civil(year, month, day);
    let local_secs = days
        .checked_mul(86_400)
        .and_then(|d| d.checked_add(i64::from(hour) * 3600 + i64::from(minute) * 60 + i64::from(second)))
        .ok_or_else(err)?;
    let utc_secs = local_secs.checked_sub(tz_offset_secs).ok_or_else(err)?;
    utc_secs
        .checked_mul(1_000)
        .and_then(|ms| ms.checked_add(millis))
        .ok_or_else(err)
}

fn is_leap_year(year: i64) -> bool {
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
}

fn days_in_month(year: i64, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if is_leap_year(year) {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

/// Howard Hinnant's civil-to-days algorithm relative to 1970-01-01.
fn days_from_civil(year: i64, month: u32, day: u32) -> i64 {
    let y = year - i64::from(month <= 2);
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let m = i64::from(month);
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + i64::from(day) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_rfc3339_utc_and_timezone_offsets() {
        let utc = parse_rfc3339_to_ms("2026-06-15T14:00:00Z").unwrap();
        let minus_four = parse_rfc3339_to_ms("2026-06-15T10:00:00-04:00").unwrap();
        let minus_seven = parse_rfc3339_to_ms("2026-06-15T10:00:00-07:00").unwrap();
        assert_eq!(utc, minus_four);
        assert_eq!(minus_seven - minus_four, 3 * 3600 * 1_000);
        let with_ms = parse_rfc3339_to_ms("1970-01-01T00:00:01.250Z").unwrap();
        assert_eq!(with_ms, 1_250);
    }

    #[test]
    fn policy_lookup_has_no_hardcoded_default_and_respects_versions() {
        let mut policy = DevicePriorityPolicy::new();
        assert_eq!(policy.primary_watch_at(1_000), None);
        let v1 = policy.append_version(1_000, Some("watch_a".into()));
        let v2 = policy.append_version(5_000, Some("watch_b".into()));
        assert_eq!(v1, 1);
        assert_eq!(v2, 2);
        assert_eq!(policy.primary_watch_at(999), None);
        assert_eq!(policy.primary_watch_at(1_000), Some("watch_a"));
        assert_eq!(policy.primary_watch_at(4_999), Some("watch_a"));
        assert_eq!(policy.primary_watch_at(5_000), Some("watch_b"));
    }

    #[test]
    fn passive_tombstone_matches_exact_and_colon_children() {
        let tomb = PassiveTombstone {
            ecosystem: Ecosystem::AppleHealth,
            origin_prefix: "hr-1".into(),
            deleted_at_ms: 100,
        };
        assert!(tomb.matches(&RecordKey::new(Ecosystem::AppleHealth, "hr-1")));
        assert!(tomb.matches(&RecordKey::new(Ecosystem::AppleHealth, "hr-1:0")));
        assert!(tomb.matches(&RecordKey::new(Ecosystem::AppleHealth, "hr-1:1")));
        assert!(!tomb.matches(&RecordKey::new(Ecosystem::AppleHealth, "hr-10")));
        assert!(!tomb.matches(&RecordKey::new(Ecosystem::HealthConnect, "hr-1:0")));
    }
}

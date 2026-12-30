use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Ecosystem {
    Ios,
    Android,
}

impl Ecosystem {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Ios => "ios",
            Self::Android => "android",
        }
    }

    pub fn opposite(&self) -> Self {
        match self {
            Self::Ios => Self::Android,
            Self::Android => Self::Ios,
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "ios" => Some(Self::Ios),
            "android" => Some(Self::Android),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceTier {
    Watch,
    Phone,
    Unknown,
    Manual,
}

impl DeviceTier {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Watch => "watch",
            Self::Phone => "phone",
            Self::Unknown => "unknown",
            Self::Manual => "manual",
        }
    }

    pub fn parse(s: &str) -> Self {
        match s {
            "watch" => Self::Watch,
            "phone" => Self::Phone,
            "manual" => Self::Manual,
            _ => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MetricType {
    Steps,
    ActiveCaloriesKcal,
    TotalCaloriesKcal,
    DistanceWalkRunM,
    DistanceCyclingM,
    DistanceSwimmingM,
    HeartRateBpm,
}

impl MetricType {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Steps => "steps",
            Self::ActiveCaloriesKcal => "active_calories_kcal",
            Self::TotalCaloriesKcal => "total_calories_kcal",
            Self::DistanceWalkRunM => "distance_walk_run_m",
            Self::DistanceCyclingM => "distance_cycling_m",
            Self::DistanceSwimmingM => "distance_swimming_m",
            Self::HeartRateBpm => "heart_rate_bpm",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "steps" => Some(Self::Steps),
            "active_calories_kcal" => Some(Self::ActiveCaloriesKcal),
            "total_calories_kcal" => Some(Self::TotalCaloriesKcal),
            "distance_walk_run_m" | "distance_meters" => Some(Self::DistanceWalkRunM),
            "distance_cycling_m" => Some(Self::DistanceCyclingM),
            "distance_swimming_m" => Some(Self::DistanceSwimmingM),
            "heart_rate_bpm" => Some(Self::HeartRateBpm),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CanonicalSubtype {
    Running,
    RunningTreadmill,
    Walking,
    Hiking,
    Cycling,
    CyclingStationary,
    SwimmingPool,
    SwimmingOpenWater,
    TraditionalStrengthTraining,
    FunctionalStrengthTraining,
    CoreTraining,
    Hiit,
    Rowing,
    Yoga,
    Pilates,
    Flexibility,
    Elliptical,
    StairClimbing,
    Other,
}

impl CanonicalSubtype {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Running => "running",
            Self::RunningTreadmill => "running_treadmill",
            Self::Walking => "walking",
            Self::Hiking => "hiking",
            Self::Cycling => "cycling",
            Self::CyclingStationary => "cycling_stationary",
            Self::SwimmingPool => "swimming_pool",
            Self::SwimmingOpenWater => "swimming_open_water",
            Self::TraditionalStrengthTraining => "traditional_strength_training",
            Self::FunctionalStrengthTraining => "functional_strength_training",
            Self::CoreTraining => "core_training",
            Self::Hiit => "hiit",
            Self::Rowing => "rowing",
            Self::Yoga => "yoga",
            Self::Pilates => "pilates",
            Self::Flexibility => "flexibility",
            Self::Elliptical => "elliptical",
            Self::StairClimbing => "stair_climbing",
            Self::Other => "other",
        }
    }

    pub fn parse(s: &str) -> Self {
        match s {
            "running" => Self::Running,
            "running_treadmill" => Self::RunningTreadmill,
            "walking" => Self::Walking,
            "hiking" => Self::Hiking,
            "cycling" => Self::Cycling,
            "cycling_stationary" => Self::CyclingStationary,
            "swimming_pool" => Self::SwimmingPool,
            "swimming_open_water" => Self::SwimmingOpenWater,
            "traditional_strength_training" => Self::TraditionalStrengthTraining,
            "functional_strength_training" => Self::FunctionalStrengthTraining,
            "core_training" => Self::CoreTraining,
            "hiit" => Self::Hiit,
            "rowing" => Self::Rowing,
            "yoga" => Self::Yoga,
            "pilates" => Self::Pilates,
            "flexibility" => Self::Flexibility,
            "elliptical" => Self::Elliptical,
            "stair_climbing" => Self::StairClimbing,
            _ => Self::Other,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RouteStatus {
    Complete,
    PendingForegroundConsent,
    None,
}

impl RouteStatus {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Complete => "complete",
            Self::PendingForegroundConsent => "pending_foreground_consent",
            Self::None => "none",
        }
    }

    pub fn parse(s: &str) -> Self {
        match s {
            "complete" => Self::Complete,
            "pending_foreground_consent" => Self::PendingForegroundConsent,
            _ => Self::None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PairStatus {
    AutoMatched,
    ManualPaired,
    NeedsReview,
}

impl PairStatus {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::AutoMatched => "auto_matched",
            Self::ManualPaired => "manual_paired",
            Self::NeedsReview => "needs_review",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ExportDecision {
    None,
    GapFill,
    SuppressedNative,
    SuppressedWorkout,
}

impl ExportDecision {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::None => "none",
            Self::GapFill => "gap_fill",
            Self::SuppressedNative => "suppressed_native",
            Self::SuppressedWorkout => "suppressed_workout",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeletionClass {
    SourceDeletion,
    ExpectedMirrorRetraction,
    UserDeletedMirror,
    VersionReplacement,
    UnknownDeletion,
}

impl DeletionClass {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::SourceDeletion => "source_deletion",
            Self::ExpectedMirrorRetraction => "expected_mirror_retraction",
            Self::UserDeletedMirror => "user_deleted_mirror",
            Self::VersionReplacement => "version_replacement",
            Self::UnknownDeletion => "unknown_deletion",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ComponentKind {
    Workout,
    Route,
    ActiveEnergy,
    Distance,
    HeartRate,
    Steps,
}

impl ComponentKind {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Workout => "workout",
            Self::Route => "route",
            Self::ActiveEnergy => "active_energy",
            Self::Distance => "distance",
            Self::HeartRate => "heart_rate",
            Self::Steps => "steps",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PolicyVersion {
    pub version: i64,
    pub primary_watch_id: String,
    pub effective_from: String,
    pub created_at: String,
    pub note: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceRecord {
    pub id: String,
    pub ecosystem: Ecosystem,
    pub device_tier: DeviceTier,
    pub display_name: String,
    pub watch_name: Option<String>,
    pub e2ee_public_key_hex: Option<String>,
    pub revoked_at: Option<String>,
    pub last_ack_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AuditLogEntry {
    pub id: i64,
    pub level: String,
    pub category: String,
    pub message: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GpsPoint {
    pub offset_sec: f64,
    pub lat: f64,
    pub lon: f64,
    pub alt_m: Option<f64>,
    pub horiz_acc_m: Option<f64>,
    pub speed_mps: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HrSamplePoint {
    pub offset_sec: i64,
    pub bpm: f64,
}

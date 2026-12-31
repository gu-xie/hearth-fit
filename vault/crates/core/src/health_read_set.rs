use serde::{Deserialize, Serialize};
use std::fmt;
use std::str::FromStr;
use std::sync::OnceLock;

pub const HEALTH_READ_SET_CONTRACT_JSON: &str = include_str!("../../../contracts/health-read-set.json");
pub const HEALTH_READ_SET_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HealthMetricFamily {
    Workouts,
    Sleep,
    Hrv,
    Rhr,
    HeartRate,
    Vitals,
    Body,
    Activity,
    Routes,
}

impl HealthMetricFamily {
    pub const fn as_str(&self) -> &'static str {
        match self {
            Self::Workouts => "workouts",
            Self::Sleep => "sleep",
            Self::Hrv => "hrv",
            Self::Rhr => "rhr",
            Self::HeartRate => "heart_rate",
            Self::Vitals => "vitals",
            Self::Body => "body",
            Self::Activity => "activity",
            Self::Routes => "routes",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HealthReadPhase {
    PhaseA,
    PhaseB,
}

impl HealthReadPhase {
    pub const fn as_str(&self) -> &'static str {
        match self {
            Self::PhaseA => "phase_a",
            Self::PhaseB => "phase_b",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HealthReadType {
    Workout,
    WorkoutEffortScore,
    EstimatedWorkoutEffortScore,
    WorkoutRoute,
    Sleep,
    Hrv,
    RestingHeartRate,
    HeartRate,
    HeartRateRecoveryOneMinute,
    RespiratoryRate,
    OxygenSaturation,
    SkinTemperature,
    BodyTemperature,
    Vo2Max,
    BloodPressure,
    BodyMass,
    BodyFatPercentage,
    LeanBodyMass,
    ActiveEnergyBurned,
    BasalEnergyBurned,
    TotalCaloriesBurned,
    Steps,
    Distance,
    FlightsClimbed,
    ElevationGained,
    ActivityIntensity,
    Speed,
    Power,
    CyclingCadence,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParseHealthReadTypeError(pub String);

impl fmt::Display for ParseHealthReadTypeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "unknown health read type: {}", self.0)
    }
}

impl std::error::Error for ParseHealthReadTypeError {}

impl HealthReadType {
    pub const ALL: &'static [HealthReadType] = &[
        Self::Workout,
        Self::WorkoutEffortScore,
        Self::EstimatedWorkoutEffortScore,
        Self::WorkoutRoute,
        Self::Sleep,
        Self::Hrv,
        Self::RestingHeartRate,
        Self::HeartRate,
        Self::HeartRateRecoveryOneMinute,
        Self::RespiratoryRate,
        Self::OxygenSaturation,
        Self::SkinTemperature,
        Self::BodyTemperature,
        Self::Vo2Max,
        Self::BloodPressure,
        Self::BodyMass,
        Self::BodyFatPercentage,
        Self::LeanBodyMass,
        Self::ActiveEnergyBurned,
        Self::BasalEnergyBurned,
        Self::TotalCaloriesBurned,
        Self::Steps,
        Self::Distance,
        Self::FlightsClimbed,
        Self::ElevationGained,
        Self::ActivityIntensity,
        Self::Speed,
        Self::Power,
        Self::CyclingCadence,
    ];

    pub const fn as_str(&self) -> &'static str {
        match self {
            Self::Workout => "workout",
            Self::WorkoutEffortScore => "workout_effort_score",
            Self::EstimatedWorkoutEffortScore => "estimated_workout_effort_score",
            Self::WorkoutRoute => "workout_route",
            Self::Sleep => "sleep",
            Self::Hrv => "hrv",
            Self::RestingHeartRate => "resting_heart_rate",
            Self::HeartRate => "heart_rate",
            Self::HeartRateRecoveryOneMinute => "heart_rate_recovery_one_minute",
            Self::RespiratoryRate => "respiratory_rate",
            Self::OxygenSaturation => "oxygen_saturation",
            Self::SkinTemperature => "skin_temperature",
            Self::BodyTemperature => "body_temperature",
            Self::Vo2Max => "vo2_max",
            Self::BloodPressure => "blood_pressure",
            Self::BodyMass => "body_mass",
            Self::BodyFatPercentage => "body_fat_percentage",
            Self::LeanBodyMass => "lean_body_mass",
            Self::ActiveEnergyBurned => "active_energy_burned",
            Self::BasalEnergyBurned => "basal_energy_burned",
            Self::TotalCaloriesBurned => "total_calories_burned",
            Self::Steps => "steps",
            Self::Distance => "distance",
            Self::FlightsClimbed => "flights_climbed",
            Self::ElevationGained => "elevation_gained",
            Self::ActivityIntensity => "activity_intensity",
            Self::Speed => "speed",
            Self::Power => "power",
            Self::CyclingCadence => "cycling_cadence",
        }
    }

    #[allow(clippy::should_implement_trait)]
    pub fn from_str(s: &str) -> Option<Self> {
        match s.trim() {
            "workout" => Some(Self::Workout),
            "workout_effort_score" => Some(Self::WorkoutEffortScore),
            "estimated_workout_effort_score" => Some(Self::EstimatedWorkoutEffortScore),
            "workout_route" => Some(Self::WorkoutRoute),
            "sleep" => Some(Self::Sleep),
            "hrv" => Some(Self::Hrv),
            "resting_heart_rate" => Some(Self::RestingHeartRate),
            "heart_rate" => Some(Self::HeartRate),
            "heart_rate_recovery_one_minute" => Some(Self::HeartRateRecoveryOneMinute),
            "respiratory_rate" => Some(Self::RespiratoryRate),
            "oxygen_saturation" => Some(Self::OxygenSaturation),
            "skin_temperature" => Some(Self::SkinTemperature),
            "body_temperature" => Some(Self::BodyTemperature),
            "vo2_max" => Some(Self::Vo2Max),
            "blood_pressure" => Some(Self::BloodPressure),
            "body_mass" => Some(Self::BodyMass),
            "body_fat_percentage" => Some(Self::BodyFatPercentage),
            "lean_body_mass" => Some(Self::LeanBodyMass),
            "active_energy_burned" => Some(Self::ActiveEnergyBurned),
            "basal_energy_burned" => Some(Self::BasalEnergyBurned),
            "total_calories_burned" => Some(Self::TotalCaloriesBurned),
            "steps" => Some(Self::Steps),
            "distance" => Some(Self::Distance),
            "flights_climbed" => Some(Self::FlightsClimbed),
            "elevation_gained" => Some(Self::ElevationGained),
            "activity_intensity" => Some(Self::ActivityIntensity),
            "speed" => Some(Self::Speed),
            "power" => Some(Self::Power),
            "cycling_cadence" => Some(Self::CyclingCadence),
            _ => None,
        }
    }

    pub const fn family(&self) -> HealthMetricFamily {
        match self {
            Self::Workout | Self::WorkoutEffortScore | Self::EstimatedWorkoutEffortScore => {
                HealthMetricFamily::Workouts
            }
            Self::WorkoutRoute => HealthMetricFamily::Routes,
            Self::Sleep => HealthMetricFamily::Sleep,
            Self::Hrv => HealthMetricFamily::Hrv,
            Self::RestingHeartRate => HealthMetricFamily::Rhr,
            Self::HeartRate | Self::HeartRateRecoveryOneMinute => HealthMetricFamily::HeartRate,
            Self::RespiratoryRate
            | Self::OxygenSaturation
            | Self::SkinTemperature
            | Self::BodyTemperature
            | Self::Vo2Max
            | Self::BloodPressure => HealthMetricFamily::Vitals,
            Self::BodyMass | Self::BodyFatPercentage | Self::LeanBodyMass => {
                HealthMetricFamily::Body
            }
            Self::ActiveEnergyBurned
            | Self::BasalEnergyBurned
            | Self::TotalCaloriesBurned
            | Self::Steps
            | Self::Distance
            | Self::FlightsClimbed
            | Self::ElevationGained
            | Self::ActivityIntensity
            | Self::Speed
            | Self::Power
            | Self::CyclingCadence => HealthMetricFamily::Activity,
        }
    }

    pub const fn vault_table(&self) -> &'static str {
        match self {
            Self::Workout | Self::WorkoutEffortScore | Self::EstimatedWorkoutEffortScore => {
                "raw_workouts"
            }
            Self::WorkoutRoute => "workout_streams",
            Self::Sleep => "raw_sleep_sessions",
            Self::Hrv => "raw_hrv_samples",
            Self::RestingHeartRate => "raw_rhr_samples",
            Self::HeartRate => "raw_hr_samples",
            Self::HeartRateRecoveryOneMinute
            | Self::RespiratoryRate
            | Self::OxygenSaturation
            | Self::SkinTemperature
            | Self::BodyTemperature
            | Self::Vo2Max
            | Self::BloodPressure => "raw_vital_samples",
            Self::BodyMass | Self::BodyFatPercentage | Self::LeanBodyMass => "raw_body_samples",
            Self::ActiveEnergyBurned
            | Self::BasalEnergyBurned
            | Self::TotalCaloriesBurned
            | Self::Steps
            | Self::Distance
            | Self::FlightsClimbed
            | Self::ElevationGained
            | Self::ActivityIntensity
            | Self::Speed
            | Self::Power
            | Self::CyclingCadence => "raw_activity_samples",
        }
    }

    pub const fn canonical_unit(&self) -> &'static str {
        match self {
            Self::Workout | Self::Sleep => "session",
            Self::WorkoutEffortScore | Self::EstimatedWorkoutEffortScore => "score",
            Self::WorkoutRoute => "route",
            Self::Hrv => "ms",
            Self::RestingHeartRate | Self::HeartRate | Self::HeartRateRecoveryOneMinute => "bpm",
            Self::RespiratoryRate => "breaths/min",
            Self::OxygenSaturation | Self::BodyFatPercentage => "percent",
            Self::SkinTemperature | Self::BodyTemperature => "degC",
            Self::Vo2Max => "ml/kg/min",
            Self::BloodPressure => "mmHg",
            Self::BodyMass | Self::LeanBodyMass => "kg",
            Self::ActiveEnergyBurned | Self::BasalEnergyBurned | Self::TotalCaloriesBurned => {
                "kcal"
            }
            Self::Steps => "count",
            Self::Distance | Self::ElevationGained => "m",
            Self::FlightsClimbed => "floors",
            Self::ActivityIntensity => "min",
            Self::Speed => "m/s",
            Self::Power => "W",
            Self::CyclingCadence => "rpm",
        }
    }
}

impl FromStr for HealthReadType {
    type Err = ParseHealthReadTypeError;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        Self::from_str(s).ok_or_else(|| ParseHealthReadTypeError(s.to_string()))
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IosAvailabilityGuard {
    pub identifier: String,
    pub min_ios_version: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HealthReadTypeEntry {
    pub id: HealthReadType,
    pub display_name: String,
    pub family: HealthMetricFamily,
    pub vault_table: String,
    pub canonical_unit: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub value_kinds: Option<Vec<String>>,
    pub android_permissions: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub android_note: Option<String>,
    pub ios_types: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ios_note: Option<String>,
    pub foreground_consent_only: bool,
    pub phase: HealthReadPhase,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeferredExcludedSpec {
    pub categories: Vec<String>,
    pub android_permissions: Vec<String>,
    pub ios_types: Vec<String>,
    pub ios_prefixes: Vec<String>,
    pub metric_aliases: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HealthReadSetContract {
    pub schema_version: u32,
    pub android_permissions: Vec<String>,
    pub android_platform_capabilities: Vec<String>,
    pub android_feature_gated_permissions: Vec<String>,
    pub android_foreground_consent_only_permissions: Vec<String>,
    pub ios_read_types: Vec<String>,
    pub ios_share_types: Vec<String>,
    pub ios_availability_guards: Vec<IosAvailabilityGuard>,
    pub ios_foreground_consent_only_types: Vec<String>,
    pub types: Vec<HealthReadTypeEntry>,
    pub deferred_excluded: DeferredExcludedSpec,
}

static CONTRACT_CACHE: OnceLock<HealthReadSetContract> = OnceLock::new();

pub fn health_read_set_contract() -> &'static HealthReadSetContract {
    CONTRACT_CACHE.get_or_init(|| {
        serde_json::from_str(HEALTH_READ_SET_CONTRACT_JSON)
            .expect("embedded vault/contracts/health-read-set.json must be valid JSON")
    })
}

pub fn load_health_read_set_contract() -> HealthReadSetContract {
    health_read_set_contract().clone()
}

fn normalize_identifier(raw: &str) -> String {
    raw.trim()
        .to_ascii_lowercase()
        .replace(['-', ' '], "_")
}

/// Returns `true` if `name` refers to a deferred/excluded v1.1 health metric, Android permission,
/// or HealthKit identifier (such as nutrition, hydration/water, caffeine, blood glucose, height,
/// body water/bone mass, basal metabolic rate, mindfulness, cycle, or clinical records) so ingest
/// can reject it deterministically.
pub fn is_deferred_excluded_metric(name: &str) -> bool {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return false;
    }

    let lower = trimmed.to_ascii_lowercase();
    let normalized = normalize_identifier(trimmed);
    let contract = health_read_set_contract();
    let excluded = &contract.deferred_excluded;

    if excluded
        .categories
        .iter()
        .any(|c| normalize_identifier(c) == normalized)
    {
        return true;
    }

    if excluded
        .metric_aliases
        .iter()
        .any(|a| normalize_identifier(a) == normalized)
    {
        return true;
    }

    if excluded
        .android_permissions
        .iter()
        .any(|p| p.eq_ignore_ascii_case(trimmed))
    {
        return true;
    }

    if lower.starts_with("android.permission.health.read_medical_data_") {
        return true;
    }

    if excluded
        .ios_types
        .iter()
        .any(|t| t.eq_ignore_ascii_case(trimmed) || normalize_identifier(t) == normalized)
    {
        return true;
    }

    if excluded
        .ios_prefixes
        .iter()
        .any(|prefix| lower.starts_with(&prefix.to_ascii_lowercase()))
    {
        return true;
    }

    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;

    const EXPECTED_ANDROID_PERMISSIONS: &[&str] = &[
        "android.permission.health.READ_EXERCISE",
        "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
        "android.permission.health.READ_HEART_RATE",
        "android.permission.health.READ_DISTANCE",
        "android.permission.health.READ_STEPS",
        "android.permission.health.READ_TOTAL_CALORIES_BURNED",
        "android.permission.health.READ_ELEVATION_GAINED",
        "android.permission.health.READ_FLOORS_CLIMBED",
        "android.permission.health.READ_SPEED",
        "android.permission.health.READ_POWER",
        "android.permission.health.READ_ACTIVITY_INTENSITY",
        "android.permission.health.READ_SLEEP",
        "android.permission.health.READ_HEART_RATE_VARIABILITY",
        "android.permission.health.READ_RESTING_HEART_RATE",
        "android.permission.health.READ_RESPIRATORY_RATE",
        "android.permission.health.READ_OXYGEN_SATURATION",
        "android.permission.health.READ_SKIN_TEMPERATURE",
        "android.permission.health.READ_BODY_TEMPERATURE",
        "android.permission.health.READ_VO2_MAX",
        "android.permission.health.READ_WEIGHT",
        "android.permission.health.READ_BODY_FAT",
        "android.permission.health.READ_LEAN_BODY_MASS",
        "android.permission.health.READ_BLOOD_PRESSURE",
        "android.permission.health.READ_EXERCISE_ROUTES",
        "android.permission.health.READ_HEALTH_DATA_HISTORY",
        "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
    ];

    const EXPECTED_IOS_READ_TYPES: &[&str] = &[
        "HKWorkoutType",
        "heartRate",
        "activeEnergyBurned",
        "workoutEffortScore",
        "estimatedWorkoutEffortScore",
        "sleepAnalysis",
        "heartRateVariabilitySDNN",
        "heartRateVariabilityRMSSD",
        "restingHeartRate",
        "respiratoryRate",
        "oxygenSaturation",
        "appleSleepingWristTemperature",
        "bodyTemperature",
        "vo2Max",
        "stepCount",
        "basalEnergyBurned",
        "distanceWalkingRunning",
        "distanceCycling",
        "distanceSwimming",
        "flightsClimbed",
        "appleExerciseTime",
        "heartRateRecoveryOneMinute",
        "runningSpeed",
        "cyclingSpeed",
        "runningPower",
        "cyclingPower",
        "cyclingCadence",
        "bodyMass",
        "bodyFatPercentage",
        "leanBodyMass",
        "bloodPressureSystolic",
        "bloodPressureDiastolic",
        "HKSeriesType.workoutRoute()",
    ];

    #[test]
    fn android_permissions_are_exact_26_unique_read_only() {
        let contract = load_health_read_set_contract();
        assert_eq!(contract.schema_version, HEALTH_READ_SET_SCHEMA_VERSION);
        assert_eq!(contract.android_permissions.len(), 26);

        let unique: BTreeSet<&str> = contract
            .android_permissions
            .iter()
            .map(String::as_str)
            .collect();
        assert_eq!(unique.len(), 26, "android_permissions must have no duplicates");

        for perm in &contract.android_permissions {
            assert!(
                perm.starts_with("android.permission.health.READ_"),
                "Android permission must be read-only: {perm}"
            );
            assert!(
                !perm.contains("WRITE_"),
                "Android permission must never contain WRITE_: {perm}"
            );
        }

        let expected: BTreeSet<&str> = EXPECTED_ANDROID_PERMISSIONS.iter().copied().collect();
        assert_eq!(unique, expected);

        let feature_gated: BTreeSet<&str> = contract
            .android_feature_gated_permissions
            .iter()
            .map(String::as_str)
            .collect();
        let expected_gated: BTreeSet<&str> = [
            "android.permission.health.READ_ACTIVITY_INTENSITY",
            "android.permission.health.READ_SKIN_TEMPERATURE",
            "android.permission.health.READ_HEALTH_DATA_HISTORY",
            "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
        ]
        .into_iter()
        .collect();
        assert_eq!(feature_gated, expected_gated);
        assert!(feature_gated.is_subset(&unique));

        assert_eq!(
            contract.android_foreground_consent_only_permissions,
            vec!["android.permission.health.READ_EXERCISE_ROUTES"]
        );
    }

    #[test]
    fn ios_read_types_are_exact_33_unique_read_only() {
        let contract = load_health_read_set_contract();
        assert_eq!(contract.ios_read_types.len(), 33);
        assert!(
            contract.ios_share_types.is_empty(),
            "iOS share types must remain empty (read-only)"
        );

        let unique: BTreeSet<&str> = contract.ios_read_types.iter().map(String::as_str).collect();
        assert_eq!(unique.len(), 33, "ios_read_types must have no duplicates");

        for ident in &contract.ios_read_types {
            assert!(
                !ident.to_ascii_lowercase().contains("write"),
                "iOS identifier must not be a write type: {ident}"
            );
        }

        let expected: BTreeSet<&str> = EXPECTED_IOS_READ_TYPES.iter().copied().collect();
        assert_eq!(unique, expected);

        assert_eq!(contract.ios_availability_guards.len(), 3);
        for guard in &contract.ios_availability_guards {
            assert!(
                unique.contains(guard.identifier.as_str()),
                "Availability guard references unknown iOS type: {}",
                guard.identifier
            );
        }
        assert_eq!(
            contract.ios_foreground_consent_only_types,
            vec!["HKSeriesType.workoutRoute()"]
        );
    }

    #[test]
    fn rust_enum_is_bijection_with_contract_types() {
        let contract = load_health_read_set_contract();
        assert_eq!(HealthReadType::ALL.len(), contract.types.len());

        let enum_ids: BTreeSet<&str> = HealthReadType::ALL
            .iter()
            .map(HealthReadType::as_str)
            .collect();
        assert_eq!(enum_ids.len(), HealthReadType::ALL.len());

        let mut seen_contract_types = BTreeSet::new();
        for entry in &contract.types {
            assert!(
                seen_contract_types.insert(entry.id),
                "duplicate contract entry for {:?}",
                entry.id
            );
            assert_eq!(HealthReadType::from_str(entry.id.as_str()), Some(entry.id));
            assert_eq!(entry.id.as_str().parse::<HealthReadType>(), Ok(entry.id));
            assert_eq!(entry.family, entry.id.family());
            assert_eq!(entry.vault_table, entry.id.vault_table());
            assert_eq!(entry.canonical_unit, entry.id.canonical_unit());
            assert!(
                !entry.display_name.trim().is_empty(),
                "display_name must be non-empty for {:?}",
                entry.id
            );

            if entry.android_permissions.is_empty() {
                assert!(
                    entry
                        .android_note
                        .as_deref()
                        .is_some_and(|n| !n.trim().is_empty()),
                    "android_note is required when android_permissions is empty ({:?})",
                    entry.id
                );
            }
            if entry.ios_types.is_empty() {
                assert!(
                    entry
                        .ios_note
                        .as_deref()
                        .is_some_and(|n| !n.trim().is_empty()),
                    "ios_note is required when ios_types is empty ({:?})",
                    entry.id
                );
            }
            assert_eq!(
                entry.foreground_consent_only,
                entry.id == HealthReadType::WorkoutRoute,
                "foreground_consent_only must be true only for workout_route"
            );
        }

        let all_enum_set: BTreeSet<HealthReadType> = HealthReadType::ALL.iter().copied().collect();
        assert_eq!(seen_contract_types, all_enum_set);
    }

    #[test]
    fn parity_table_covers_all_24_android_data_permissions_and_33_ios_types_with_zero_orphans() {
        let contract = load_health_read_set_contract();

        let capabilities: BTreeSet<&str> = contract
            .android_platform_capabilities
            .iter()
            .map(String::as_str)
            .collect();
        assert_eq!(
            capabilities,
            [
                "android.permission.health.READ_HEALTH_DATA_HISTORY",
                "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
            ]
            .into_iter()
            .collect()
        );

        let all_android: BTreeSet<&str> = contract
            .android_permissions
            .iter()
            .map(String::as_str)
            .collect();
        assert!(capabilities.is_subset(&all_android));

        let expected_android_data: BTreeSet<&str> =
            all_android.difference(&capabilities).copied().collect();
        assert_eq!(expected_android_data.len(), 24);

        let mut covered_android = BTreeSet::new();
        let mut covered_ios = BTreeSet::new();

        for entry in &contract.types {
            for perm in &entry.android_permissions {
                assert!(
                    expected_android_data.contains(perm.as_str()),
                    "parity entry {:?} references unknown or capability Android permission {perm}",
                    entry.id
                );
                assert!(
                    covered_android.insert(perm.as_str()),
                    "Android permission {perm} mapped more than once"
                );
            }
            for ios_type in &entry.ios_types {
                assert!(
                    contract.ios_read_types.iter().any(|t| t == ios_type),
                    "parity entry {:?} references unknown iOS type {ios_type}",
                    entry.id
                );
                assert!(
                    covered_ios.insert(ios_type.as_str()),
                    "iOS type {ios_type} mapped more than once"
                );
            }
        }

        assert_eq!(
            covered_android, expected_android_data,
            "every Android data permission must appear in types"
        );
        let all_ios: BTreeSet<&str> = contract.ios_read_types.iter().map(String::as_str).collect();
        assert_eq!(
            covered_ios, all_ios,
            "every iOS read type must appear in types"
        );
    }

    #[test]
    fn zero_overlap_with_deferred_excluded_types_and_permissions() {
        let contract = load_health_read_set_contract();
        let excluded = &contract.deferred_excluded;

        for perm in &contract.android_permissions {
            assert!(
                !excluded
                    .android_permissions
                    .iter()
                    .any(|p| p.eq_ignore_ascii_case(perm)),
                "shipped Android permission overlaps deferred_excluded: {perm}"
            );
            assert!(
                !is_deferred_excluded_metric(perm),
                "is_deferred_excluded_metric falsely flagged Android permission: {perm}"
            );
        }

        for ios_type in &contract.ios_read_types {
            assert!(
                !excluded
                    .ios_types
                    .iter()
                    .any(|t| t.eq_ignore_ascii_case(ios_type)),
                "shipped iOS type overlaps deferred_excluded: {ios_type}"
            );
            assert!(
                !is_deferred_excluded_metric(ios_type),
                "is_deferred_excluded_metric falsely flagged iOS type: {ios_type}"
            );
        }

        for entry in &contract.types {
            assert!(
                !is_deferred_excluded_metric(entry.id.as_str()),
                "is_deferred_excluded_metric falsely flagged shipped type: {:?}",
                entry.id
            );
        }

        // Verify key deferred/excluded metrics & identifiers are rejected.
        for forbidden in [
            "nutrition",
            "hydration",
            "water",
            "caffeine",
            "blood_glucose",
            "glucose",
            "height",
            "body_water_mass",
            "bone_mass",
            "basal_metabolic_rate",
            "bmr",
            "mindfulness",
            "cycle",
            "clinical_records",
            "android.permission.health.READ_NUTRITION",
            "android.permission.health.READ_HYDRATION",
            "android.permission.health.READ_BLOOD_GLUCOSE",
            "android.permission.health.READ_MEDICAL_DATA_CONDITIONS",
            "dietaryWater",
            "dietaryCaffeine",
            "dietaryPotassium",
            "bloodGlucose",
            "HKClinicalTypeIdentifierAllergyRecord",
        ] {
            assert!(
                is_deferred_excluded_metric(forbidden),
                "expected deferred/excluded metric to be rejected: {forbidden}"
            );
        }
    }
}

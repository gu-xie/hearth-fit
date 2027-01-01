package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Human-readable app name resolver for imported workouts across Health Connect
 * (Android package names) and Apple Health (bundle IDs, HKSource names, and devices).
 */
object WorkoutSourceName {
    private val exactMap: Map<String, String> = mapOf(
        // Fitbit
        "com.fitbit.fitbitmobile" to "Fitbit",
        "com.fitbit.fitbit" to "Fitbit",

        // Pixel Watch / Wear OS
        "com.google.android.wearable.fitbit" to "Pixel Watch",
        "com.google.android.apps.wear.companion" to "Pixel Watch",
        "com.google.android.wearable.healthservices" to "Pixel Watch",
        "com.google.android.apps.pixel.watch" to "Pixel Watch",

        // Peloton
        "com.onepeloton.callisto" to "Peloton",
        "com.onepeloton.peloton" to "Peloton",
        "com.peloton.onepeloton" to "Peloton",

        // Apple Watch / Apple Fitness / Apple Health
        "com.apple.sessiontrackerapp" to "Apple Watch",

        // Garmin
        "com.garmin.android.apps.connectmobile" to "Garmin",
        "com.garmin.connect.mobile" to "Garmin",

        // Strava
        "com.strava" to "Strava",
        "com.strava.stravaride" to "Strava",

        // Samsung Health
        "com.sec.android.app.shealth" to "Samsung Health",
        "com.samsung.android.app.shealth" to "Samsung Health",
        "com.samsung.shealth" to "Samsung Health",
        "com.samsung.android.wear.shealth" to "Samsung Health",

        // Google Fit
        "com.google.android.apps.fitness" to "Google Fit",
        "com.google.ios.fit" to "Google Fit",

        // Oura
        "com.ouraring.oura" to "Oura",
        "com.ouraring.ouraring" to "Oura",

        // Whoop
        "com.whoop.android" to "Whoop",
        "com.whoop.whoop" to "Whoop",

        // Polar
        "fi.polar.polarflow" to "Polar",
        "fi.polar.beat" to "Polar",
        "fi.polar.polarbeat" to "Polar",

        // Coros
        "com.coros.coros" to "Coros",
        "com.yf.smart.coros" to "Coros",

        // Wahoo
        "com.wahoofitness.fitness" to "Wahoo",
        "com.wahoofitness.elemnt" to "Wahoo",
        "com.wahoofitness.wahoofitness" to "Wahoo",
        "com.wahoofitness.wahooutility" to "Wahoo",

        // Zwift
        "com.zwift.zwiftgame" to "Zwift",
        "com.zwift.android.prod" to "Zwift",
        "com.zwift.zgame" to "Zwift",

        // Other popular cardio & training apps
        "com.nike.plusgps" to "Nike Run Club",
        "com.nike.nikeplus-gps" to "Nike Run Club",
        "com.runtastic.android" to "Adidas Running",
        "com.runtastic.android.pro2" to "Adidas Running",
        "com.runtastic.runtastic" to "Adidas Running",
        "com.mapmyrun.android2" to "MapMyRun",
        "com.mapmyfitness.mapmyrun" to "MapMyRun",
        "com.mapmyride.android2" to "MapMyRide",
        "com.mapmyfitness.mapmyride" to "MapMyRide",
        "com.mapmyfitness.android2" to "MapMyFitness",
        "com.mapmyfitness.mapmyfitness" to "MapMyFitness",
        "com.alltrails.alltrails" to "AllTrails",
        "de.komoot.android" to "Komoot",
        "de.komoot.berlinbikeapp" to "Komoot",
        "com.stt.android.suunto" to "Suunto",
        "com.suunto.movescount" to "Suunto",
        "com.amer.suunto" to "Suunto",
        "com.runna.app" to "Runna",
        "com.runna.runna" to "Runna",
        "com.concept2.ergdata" to "Concept2",
        "com.hevy" to "Hevy",
        "com.hevyapp.hevy" to "Hevy",
        "io.strongapp.strong" to "Strong",
        "com.strongapp.strong" to "Strong",
        "com.myfitnesspal.android" to "MyFitnessPal",
        "com.myfitnesspal.mfp" to "MyFitnessPal",
        "nl.appyhapps.healthsync" to "Health Sync",
        "app.hearthfit.android" to "Hearth Fit",
        "app.hearthfit.ios" to "Hearth Fit",
        "com.hearthfit.hearthfit" to "Hearth Fit",
    )

    private val commonBundleRoots: Set<String> = setOf(
        "com", "org", "net", "io", "app", "de", "fi", "nl", "uk", "ch", "co",
    )

    /** Direct lookup in the known package/bundle-ID catalog without fallbacks. */
    fun knownDisplayName(identifier: String): String? {
        val trimmed = identifier.trim()
        if (trimmed.isEmpty()) return null
        return exactMap[trimmed.lowercase(Locale.ROOT)]
    }

    /**
     * Resolves a human-readable source name from a package/bundle identifier plus
     * optional Apple Health HKSource name and hardware/device descriptors.
     * Falls back to the raw identifier when unknown.
     */
    fun resolve(
        identifier: String?,
        hkSourceName: String? = null,
        deviceName: String? = null,
        deviceModel: String? = null,
        productType: String? = null,
    ): String {
        val rawId = identifier?.trim().orEmpty()
        val lowerId = rawId.lowercase(Locale.ROOT)
        val cleanSource = hkSourceName?.trim().orEmpty()

        val isAppleWatchHardware = isWatchHardware(
            productType = productType,
            deviceModel = deviceModel,
            deviceName = deviceName,
            hkSourceName = cleanSource,
        )

        // 1. Exact known package or bundle identifier.
        exactMap[lowerId]?.let { return it }

        // 2. Apple first-party Health / Fitness / Watch bundle identifiers.
        if (isAppleFirstPartyIdentifier(lowerId)) {
            if (isAppleWatchHardware) return "Apple Watch"
            if (lowerId == "com.apple.fitness" || lowerId.startsWith("com.apple.fitness.")) {
                return "Apple Fitness"
            }
            if (cleanSource.isNotEmpty() && !looksLikeBundleIdentifier(cleanSource)) {
                if (cleanSource.equals("Health", ignoreCase = true)) return "Apple Health"
                return cleanSource
            }
            return "Apple Health"
        }

        // 3. Apple Health HKSource name fallback for third-party iOS apps not in the static map.
        if (cleanSource.isNotEmpty() && !looksLikeBundleIdentifier(cleanSource)) {
            if (isAppleWatchHardware &&
                (cleanSource.equals("Health", ignoreCase = true) ||
                    cleanSource.equals("Fitness", ignoreCase = true))
            ) {
                return "Apple Watch"
            }
            return cleanSource
        }

        // 4. Hardware-only Apple Watch fallback when no identifier or clean source exists.
        if (rawId.isEmpty() && isAppleWatchHardware) {
            return "Apple Watch"
        }

        // 5. Fall back to the raw identifier when unknown.
        return rawId.ifEmpty { "Unknown" }
    }

    private fun isAppleFirstPartyIdentifier(lowerId: String): Boolean =
        lowerId == "com.apple.health" ||
            lowerId.startsWith("com.apple.health.") ||
            lowerId == "com.apple.fitness" ||
            lowerId.startsWith("com.apple.fitness.") ||
            lowerId == "com.apple.nanohealth" ||
            lowerId.startsWith("com.apple.nanohealth.")

    private fun isWatchHardware(
        productType: String?,
        deviceModel: String?,
        deviceName: String?,
        hkSourceName: String,
    ): Boolean {
        val pt = productType?.trim()?.lowercase(Locale.ROOT)
        if (pt != null && pt.startsWith("watch")) return true
        val model = deviceModel?.trim()?.lowercase(Locale.ROOT)
        if (model != null && model.contains("watch")) return true
        val name = deviceName?.trim()?.lowercase(Locale.ROOT)
        if (name != null && name.contains("apple watch")) return true
        return hkSourceName.lowercase(Locale.ROOT).contains("apple watch")
    }

    private fun looksLikeBundleIdentifier(value: String): Boolean {
        if (!value.contains('.') || value.contains(' ')) return false
        val segments = value.split('.')
        if (segments.size < 2) return false
        return segments[0].lowercase(Locale.ROOT) in commonBundleRoots
    }
}

/** Distance display unit for cardio splits, pace, and speed. */
@Serializable
enum class DistanceUnit {
    miles,
    kilometers;

    val metersPerUnit: Double
        get() = when (this) {
            miles -> 1609.344
            kilometers -> 1000.0
        }

    val shortLabel: String
        get() = when (this) {
            miles -> "mi"
            kilometers -> "km"
        }

    val paceUnitLabel: String
        get() = when (this) {
            miles -> "/mi"
            kilometers -> "/km"
        }

    val speedUnitLabel: String
        get() = when (this) {
            miles -> "mph"
            kilometers -> "km/h"
        }

    companion object {
        private val imperialCountries = setOf("US", "GB", "LR", "MM")

        fun from(weightUnit: WeightUnit): DistanceUnit =
            if (weightUnit == WeightUnit.kg) kilometers else miles

        fun fromLocale(locale: Locale = Locale.getDefault()): DistanceUnit =
            if (locale.country in imperialCountries) miles else kilometers

        fun resolve(
            explicit: DistanceUnit? = null,
            healthSettings: HealthSettings? = null,
            weightUnit: WeightUnit? = null,
            locale: Locale = Locale.getDefault(),
        ): DistanceUnit {
            if (explicit != null) return explicit
            if (healthSettings?.distanceUnit != null) return healthSettings.distanceUnit
            if (weightUnit != null) return from(weightUnit)
            return fromLocale(locale)
        }
    }
}

/** One energy interval sample (active, total, or basal) from Health Connect or HealthKit. */
data class EnergyIntervalSample(
    val start: Instant,
    val end: Instant,
    val kilocalories: Double,
    val sourceIdentifier: String? = null,
)

data class EnergyIntervalSummary(
    val kilocalories: Double,
    val coveredSeconds: Double,
    val coverageRatio: Double,
    val sampleCount: Int,
)

@Serializable
enum class CaloriesKind {
    /** Active energy passed both coverage and plausibility checks. */
    active,

    /** Total energy used as fallback because active was missing, incomplete, or implausible. */
    total,

    /** Active energy was present but failed coverage or plausibility checks, and total calories were unavailable. */
    activePartial,
}

@Serializable
enum class CaloriesFallbackReason {
    activeMissing,
    incompleteActiveCoverage,
    implausibleActiveRate,
}

@Serializable
data class ResolvedCalories(
    val kilocalories: Double,
    val kind: CaloriesKind,
    val label: String,
    val fallbackReason: CaloriesFallbackReason? = null,
    val activeCoverageRatio: Double? = null,
)

/**
 * Resolves workout calories with duration coverage and per-activity sanity thresholds.
 *
 * Documented minimum plausible active calorie burn rates (kcal/min):
 * - `run`: 2.0 kcal/min (slow jogging is ~6–10 kcal/min; below 2.0 indicates partial/broken active reads)
 * - `ride`: 1.5 kcal/min (easy cycling is ~4–7 kcal/min; conservative floor avoids rejecting recovery spins)
 * - `walk`: 1.0 kcal/min (light walking is ~2–4 kcal/min; conservative floor avoids rejecting slow walks)
 * - `swim`, `row`: 2.0 kcal/min (vigorous full-body endurance sports)
 * - `legs`, `upper`, `mixed`: 1.5 kcal/min (hiking, stairs, elliptical, HIIT, mixed cardio)
 * - `strength`, `core`: 1.0 kcal/min (includes rest intervals between sets)
 * - `other`: 0.5 kcal/min (yoga, mobility, stretching)
 */
object CardioCaloriesResolver {
    const val minimumActiveCoverageRatio: Double = 0.50

    fun minimumPlausibleActiveKcalPerMinute(activity: HealthWorkout.Activity): Double = when (activity) {
        HealthWorkout.Activity.run,
        HealthWorkout.Activity.swim,
        HealthWorkout.Activity.row -> 2.0

        HealthWorkout.Activity.ride,
        HealthWorkout.Activity.legs,
        HealthWorkout.Activity.upper,
        HealthWorkout.Activity.mixed -> 1.5

        HealthWorkout.Activity.walk,
        HealthWorkout.Activity.strength,
        HealthWorkout.Activity.core -> 1.0

        HealthWorkout.Activity.other -> 0.5
    }

    /**
     * Summarizes overlapping energy interval records clipped and prorated proportionally to
     * `[workoutStart, workoutEnd]`. When `preferredSourceIdentifier` matches at least one valid
     * overlapping sample, only samples from that source are used.
     */
    fun summarizeIntervals(
        samples: List<EnergyIntervalSample>,
        workoutStart: Instant,
        workoutEnd: Instant,
        preferredSourceIdentifier: String? = null,
    ): EnergyIntervalSummary? {
        val workoutDuration = workoutEnd.secondsSince(workoutStart)
        if (!workoutDuration.isFiniteDouble() || workoutDuration <= 0.0) return null

        val validOverlapping = samples.filter { sample ->
            sample.kilocalories.isFiniteDouble() && sample.kilocalories > 0.0 &&
                !sample.start.isAfter(sample.end) &&
                sample.end.isAfter(workoutStart) &&
                sample.start.isBefore(workoutEnd)
        }
        if (validOverlapping.isEmpty()) return null

        val preferred = preferredSourceIdentifier?.trim()?.lowercase(Locale.ROOT)
        val filtered = if (!preferred.isNullOrEmpty()) {
            val matching = validOverlapping.filter {
                it.sourceIdentifier?.trim()?.lowercase(Locale.ROOT) == preferred
            }
            if (matching.isEmpty()) validOverlapping else matching
        } else {
            validOverlapping
        }

        var totalKcal = 0.0
        val clippedIntervals = ArrayList<Pair<Double, Double>>(filtered.size)

        for (sample in filtered) {
            val clippedStart = if (sample.start.isAfter(workoutStart)) sample.start else workoutStart
            val clippedEnd = if (sample.end.isBefore(workoutEnd)) sample.end else workoutEnd
            val clippedDuration = clippedEnd.secondsSince(clippedStart)
            val rawDuration = sample.end.secondsSince(sample.start)
            if (rawDuration > 0.0) {
                if (clippedDuration <= 0.0) continue
                val fraction = min(1.0, clippedDuration / rawDuration)
                totalKcal += sample.kilocalories * fraction
                clippedIntervals.add(
                    clippedStart.secondsSince(workoutStart) to clippedEnd.secondsSince(workoutStart),
                )
            } else {
                totalKcal += sample.kilocalories
            }
        }

        if (!totalKcal.isFiniteDouble() || totalKcal <= 0.0) return null

        val coveredSeconds = mergedDurationSeconds(clippedIntervals)
        val coverageRatio = min(1.0, max(0.0, coveredSeconds / workoutDuration))
        return EnergyIntervalSummary(
            kilocalories = totalKcal,
            coveredSeconds = coveredSeconds,
            coverageRatio = coverageRatio,
            sampleCount = filtered.size,
        )
    }

    /**
     * Resolves active vs. total calories according to coverage (< 50%) and plausibility thresholds.
     * Never invents a value; returns `null` when neither active nor total calories are available.
     */
    fun resolve(
        activity: HealthWorkout.Activity,
        durationSeconds: Double,
        activeKilocalories: Double?,
        activeCoverageRatio: Double?,
        totalKilocalories: Double?,
    ): ResolvedCalories? {
        val validActive = activeKilocalories?.takeIf { it.isFiniteDouble() && it > 0.0 }
        val validTotal = totalKilocalories?.takeIf { it.isFiniteDouble() && it > 0.0 }

        val durationMinutes = if (durationSeconds.isFiniteDouble() && durationSeconds > 0.0) {
            durationSeconds / 60.0
        } else {
            0.0
        }
        val minRate = minimumPlausibleActiveKcalPerMinute(activity)

        val activeIssue: CaloriesFallbackReason? = when {
            validActive == null -> CaloriesFallbackReason.activeMissing
            activeCoverageRatio != null &&
                activeCoverageRatio.isFiniteDouble() &&
                activeCoverageRatio < minimumActiveCoverageRatio -> CaloriesFallbackReason.incompleteActiveCoverage
            durationMinutes > 0.0 && (validActive / durationMinutes) < minRate ->
                CaloriesFallbackReason.implausibleActiveRate
            else -> null
        }

        if (validActive != null && activeIssue == null) {
            return ResolvedCalories(
                kilocalories = validActive,
                kind = CaloriesKind.active,
                label = "Active calories",
                fallbackReason = null,
                activeCoverageRatio = activeCoverageRatio,
            )
        }

        if (validTotal != null) {
            return ResolvedCalories(
                kilocalories = validTotal,
                kind = CaloriesKind.total,
                label = "Total calories",
                fallbackReason = activeIssue,
                activeCoverageRatio = activeCoverageRatio,
            )
        }

        if (validActive != null) {
            val label = if (activeIssue == CaloriesFallbackReason.incompleteActiveCoverage) {
                "Active calories (partial)"
            } else {
                "Active calories (low)"
            }
            return ResolvedCalories(
                kilocalories = validActive,
                kind = CaloriesKind.activePartial,
                label = label,
                fallbackReason = activeIssue,
                activeCoverageRatio = activeCoverageRatio,
            )
        }

        return null
    }

    /**
     * Resolves Apple Health calories across `HKWorkout` active/basal statistics,
     * `HKWorkout.totalEnergyBurned`, and boundary-prorated interval samples.
     */
    fun resolveAppleHealth(
        activity: HealthWorkout.Activity,
        workoutStart: Instant,
        workoutEnd: Instant,
        durationSeconds: Double,
        sourceBundleIdentifier: String? = null,
        statisticsActiveKcal: Double? = null,
        statisticsBasalKcal: Double? = null,
        workoutTotalEnergyKcal: Double? = null,
        activeIntervalSamples: List<EnergyIntervalSample> = emptyList(),
        basalIntervalSamples: List<EnergyIntervalSample> = emptyList(),
    ): ResolvedCalories? {
        val activeSummary = summarizeIntervals(
            activeIntervalSamples,
            workoutStart = workoutStart,
            workoutEnd = workoutEnd,
            preferredSourceIdentifier = sourceBundleIdentifier,
        )
        val basalSummary = summarizeIntervals(
            basalIntervalSamples,
            workoutStart = workoutStart,
            workoutEnd = workoutEnd,
            preferredSourceIdentifier = sourceBundleIdentifier,
        )

        val validStatActive = statisticsActiveKcal?.takeIf { it.isFiniteDouble() && it > 0.0 }
        val activeKcal = validStatActive ?: activeSummary?.kilocalories
        val activeCoverage = activeSummary?.coverageRatio

        val validStatBasal = statisticsBasalKcal?.takeIf { it.isFiniteDouble() && it > 0.0 }
        val basalKcal = validStatBasal ?: basalSummary?.kilocalories
        val totalFromBasal = basalKcal?.let { it + (activeKcal ?: 0.0) }

        val validWorkoutTotal = workoutTotalEnergyKcal?.takeIf { it.isFiniteDouble() && it > 0.0 }
        val distinctWorkoutTotal = validWorkoutTotal?.takeUnless { total ->
            activeKcal != null && activeKcal > 0.0 && abs(total - activeKcal) / activeKcal < 0.01
        }

        val totalKcal = when {
            totalFromBasal != null && distinctWorkoutTotal != null -> max(totalFromBasal, distinctWorkoutTotal)
            totalFromBasal != null -> totalFromBasal
            distinctWorkoutTotal != null -> distinctWorkoutTotal
            else -> null
        }

        return resolve(
            activity = activity,
            durationSeconds = durationSeconds,
            activeKilocalories = activeKcal,
            activeCoverageRatio = activeCoverage,
            totalKilocalories = totalKcal,
        )
    }

    private fun mergedDurationSeconds(intervals: List<Pair<Double, Double>>): Double {
        if (intervals.isEmpty()) return 0.0
        val sorted = intervals.sortedBy { it.first }
        var total = 0.0
        var currentStart = sorted[0].first
        var currentEnd = sorted[0].second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s <= currentEnd) {
                if (e > currentEnd) currentEnd = e
            } else {
                total += max(0.0, currentEnd - currentStart)
                currentStart = s
                currentEnd = e
            }
        }
        total += max(0.0, currentEnd - currentStart)
        return total
    }
}

/** Heart rate training zones 1–5 derived from max HR (% of max HR). */
@Serializable
enum class HeartRateZone(val number: Int, val nameLabel: String) {
    zone1(1, "Warm-up"),
    zone2(2, "Easy"),
    zone3(3, "Aerobic"),
    zone4(4, "Threshold"),
    zone5(5, "Peak");

    val shortLabel: String get() = "Z$number"
}

enum class MaxHeartRateSource {
    custom,
    ageFormula,
    profileAgeBand,
    defaultEstimate,
}

data class HeartRateZoneThresholds(
    val z2Min: Int,
    val z3Min: Int,
    val z4Min: Int,
    val z5Min: Int,
)

data class ResolvedMaxHeartRate(
    val bpm: Int,
    val source: MaxHeartRateSource,
    val ageUsed: Int? = null,
) {
    val zoneThresholds: HeartRateZoneThresholds
        get() {
            val maxValue = bpm.toDouble()
            return HeartRateZoneThresholds(
                z2Min = (maxValue * 0.60).swiftRounded().toInt(),
                z3Min = (maxValue * 0.70).swiftRounded().toInt(),
                z4Min = (maxValue * 0.80).swiftRounded().toInt(),
                z5Min = (maxValue * 0.90).swiftRounded().toInt(),
            )
        }

    fun zone(forBpm: Double): HeartRateZone {
        val t = zoneThresholds
        val roundedBpm = forBpm.swiftRounded().toInt()
        return when {
            roundedBpm < t.z2Min -> HeartRateZone.zone1
            roundedBpm < t.z3Min -> HeartRateZone.zone2
            roundedBpm < t.z4Min -> HeartRateZone.zone3
            roundedBpm < t.z5Min -> HeartRateZone.zone4
            else -> HeartRateZone.zone5
        }
    }

    companion object {
        val validRange: IntRange = 100..240
        val validAgeRange: IntRange = 10..110
        const val defaultAge: Int = 30

        /**
         * Resolves max HR using explicit override -> HealthSettings -> explicit age ->
         * HealthSettings age -> StrengthProfile.AgeBand midpoint -> default (220 - 30 = 190).
         */
        fun resolve(
            explicitMaxHR: Int? = null,
            ageYears: Int? = null,
            healthSettings: HealthSettings? = null,
            strengthProfile: StrengthProfile? = null,
        ): ResolvedMaxHeartRate {
            if (explicitMaxHR != null && explicitMaxHR in validRange) {
                return ResolvedMaxHeartRate(bpm = explicitMaxHR, source = MaxHeartRateSource.custom, ageUsed = null)
            }
            val savedMaxHR = healthSettings?.maxHeartRateBpm
            if (savedMaxHR != null && savedMaxHR in validRange) {
                return ResolvedMaxHeartRate(bpm = savedMaxHR, source = MaxHeartRateSource.custom, ageUsed = null)
            }
            if (ageYears != null && ageYears in validAgeRange) {
                val computed = (220 - ageYears).coerceIn(100, 220)
                return ResolvedMaxHeartRate(bpm = computed, source = MaxHeartRateSource.ageFormula, ageUsed = ageYears)
            }
            val savedAge = healthSettings?.ageYears
            if (savedAge != null && savedAge in validAgeRange) {
                val computed = (220 - savedAge).coerceIn(100, 220)
                return ResolvedMaxHeartRate(bpm = computed, source = MaxHeartRateSource.ageFormula, ageUsed = savedAge)
            }
            val band = strengthProfile?.age
            if (band != null) {
                val representativeAge = when (band) {
                    StrengthProfile.AgeBand.under18 -> 16
                    StrengthProfile.AgeBand.young -> 29
                    StrengthProfile.AgeBand.middle -> 50
                    StrengthProfile.AgeBand.older -> 65
                }
                return ResolvedMaxHeartRate(
                    bpm = 220 - representativeAge,
                    source = MaxHeartRateSource.profileAgeBand,
                    ageUsed = representativeAge,
                )
            }
            return ResolvedMaxHeartRate(
                bpm = 220 - defaultAge,
                source = MaxHeartRateSource.defaultEstimate,
                ageUsed = defaultAge,
            )
        }
    }
}

data class HeartRateSample(
    val timestamp: Instant,
    val bpm: Double,
)

@Serializable
data class HeartRateZoneBucket(
    val zone: HeartRateZone,
    val minBpm: Int?,
    val maxBpm: Int?,
    val durationSeconds: Double,
    val fraction: Double,
)

data class HeartRateChartPoint(
    val offsetSeconds: Double,
    val bpm: Double,
)

data class DistanceIntervalSample(
    val start: Instant,
    val end: Instant,
    val meters: Double,
    val sourceIdentifier: String? = null,
)

data class ElevationIntervalSample(
    val start: Instant,
    val end: Instant,
    val meters: Double,
    val sourceIdentifier: String? = null,
)

enum class CadenceUnit(val shortLabel: String) {
    stepsPerMinute("spm"),
    revolutionsPerMinute("rpm"),
}

data class CadenceSample(
    val timestamp: Instant,
    val value: Double,
    val unit: CadenceUnit,
    val sourceIdentifier: String? = null,
)

data class RouteCoordinatePoint(
    val offsetSeconds: Double,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
)

sealed interface RouteAvailability {
    data object Unavailable : RouteAvailability
    data object RequiresForegroundConsent : RouteAvailability
    data class Available(val points: List<RouteCoordinatePoint>) : RouteAvailability
}

data class WorkoutSplit(
    val index: Int,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val paceSecondsPerUnit: Double?,
    val speedMetersPerSecond: Double?,
    val averageHeartRateBpm: Double?,
    val elevationGainMeters: Double?,
    val isPartial: Boolean,
)

data class PaceChartPoint(
    val offsetSeconds: Double,
    val paceSecondsPerUnit: Double,
    val speedMetersPerSecond: Double,
)

data class CadenceSummary(
    val average: Double,
    val peak: Double,
    val unit: CadenceUnit,
)

/** Raw samples collected from Health Connect or HealthKit for a single workout window. */
data class CardioWorkoutSamples(
    val heartRateSamples: List<HeartRateSample> = emptyList(),
    val distanceSamples: List<DistanceIntervalSample> = emptyList(),
    val activeEnergySamples: List<EnergyIntervalSample> = emptyList(),
    val totalEnergySamples: List<EnergyIntervalSample> = emptyList(),
    val basalEnergySamples: List<EnergyIntervalSample> = emptyList(),
    val activeCaloriesTotalKcal: Double? = null,
    val totalCaloriesTotalKcal: Double? = null,
    val elevationSamples: List<ElevationIntervalSample> = emptyList(),
    val cadenceSamples: List<CadenceSample> = emptyList(),
    val routeAvailability: RouteAvailability = RouteAvailability.Unavailable,
    val sourceDeviceName: String? = null,
    val sourceDeviceModel: String? = null,
    val sourceProductType: String? = null,
    val hkSourceName: String? = null,
)

/**
 * Presentation-ready cardio workout detail view-model shape.
 * Optional sections are `null` when empty so UI layers hide them rather than showing zeros.
 */
data class CardioWorkoutDetail(
    val workoutId: UUID,
    val title: String,
    val activity: HealthWorkout.Activity,
    val source: SourceInfo,
    val startedAt: Instant,
    val endedAt: Instant,
    val unit: DistanceUnit,
    val summary: SummarySection,
    val heartRate: HeartRateSection?,
    val paceAndSplits: PaceAndSplitsSection?,
    val supplementalMetrics: SupplementalMetricsSection?,
    val route: RouteSection?,
    val effort: EffortSection?,
) {
    enum class SectionKind {
        summary,
        heartRate,
        paceAndSplits,
        supplementalMetrics,
        route,
        effort,
    }

    data class SourceInfo(
        val displayName: String,
        val rawIdentifier: String,
        val deviceName: String? = null,
    )

    data class SummarySection(
        val durationSeconds: Double,
        val distanceMeters: Double?,
        val averagePaceSecondsPerUnit: Double?,
        val averageSpeedMetersPerSecond: Double?,
        val prefersSpeed: Boolean,
        val averageHeartRateBpm: Double?,
        val calories: ResolvedCalories?,
    )

    data class HeartRateSection(
        val averageBpm: Double?,
        val peakBpm: Double,
        val minBpm: Double?,
        val maxHeartRate: ResolvedMaxHeartRate,
        val series: List<HeartRateChartPoint>,
        val zones: List<HeartRateZoneBucket>,
    ) {
        val hasChart: Boolean get() = series.size >= 2
        val hasZones: Boolean get() = zones.any { it.durationSeconds > 0.0 }
    }

    data class PaceAndSplitsSection(
        val unit: DistanceUnit,
        val averagePaceSecondsPerUnit: Double?,
        val averageSpeedMetersPerSecond: Double?,
        val splits: List<WorkoutSplit>,
        val paceSeries: List<PaceChartPoint>,
    )

    data class SupplementalMetricsSection(
        val elevationGainMeters: Double?,
        val cadence: CadenceSummary?,
    )

    data class RouteSection(
        val availability: RouteAvailability,
        val consentPrompt: String? = null,
    )

    data class EffortSection(
        val strainContribution: Double?,
        val recoveryImpactPoints: Double?,
        val affectedMuscles: List<Muscle>,
        val recoveryActive: Boolean,
        val healthEffortScore: Double?,
        val reviewEffortRpe: Int?,
        val reviewNotes: String?,
        val autoRating: WorkoutAutoRating? = null,
    )

    val visibleSections: List<SectionKind>
        get() = buildList {
            add(SectionKind.summary)
            if (heartRate != null) add(SectionKind.heartRate)
            if (paceAndSplits != null) add(SectionKind.paceAndSplits)
            if (supplementalMetrics != null) add(SectionKind.supplementalMetrics)
            if (route != null) add(SectionKind.route)
            if (effort != null) add(SectionKind.effort)
        }
}

/** Pure, deterministic builder for [CardioWorkoutDetail]. */
object CardioWorkoutDetailBuilder {
    const val defaultMaxChartPoints: Int = 240
    const val defaultMaxHeartRateGapSeconds: Double = 300.0
    const val minimumPartialSplitMeters: Double = 10.0
    const val minimumValidSpeedMps: Double = 0.1
    const val maximumValidSpeedMps: Double = 35.0

    data class Options(
        val unit: DistanceUnit = DistanceUnit.miles,
        val maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        val maxChartPoints: Int = defaultMaxChartPoints,
        val maxHeartRateGapSeconds: Double = defaultMaxHeartRateGapSeconds,
        val now: Instant = Instant.now(),
    )

    fun build(
        workout: HealthWorkout,
        samples: CardioWorkoutSamples = CardioWorkoutSamples(),
        options: Options = Options(),
    ): CardioWorkoutDetail {
        val maxChartPoints = max(2, options.maxChartPoints)
        val maxGapSeconds = max(1.0, options.maxHeartRateGapSeconds)

        val rawSourceId = workout.rawSource ?: workout.source
        val preferredSource = workout.rawSource?.trim()
        val resolvedSourceName = WorkoutSourceName.resolve(
            identifier = rawSourceId,
            hkSourceName = samples.hkSourceName ?: if (workout.rawSource != null) workout.source else null,
            deviceName = samples.sourceDeviceName,
            deviceModel = samples.sourceDeviceModel,
            productType = samples.sourceProductType,
        )
        val sourceInfo = CardioWorkoutDetail.SourceInfo(
            displayName = resolvedSourceName,
            rawIdentifier = rawSourceId,
            deviceName = samples.sourceDeviceName,
        )

        val workoutDuration = if (workout.duration.isFiniteDouble() && workout.duration > 0.0) {
            workout.duration
        } else {
            max(0.0, workout.endedAt.secondsSince(workout.startedAt))
        }

        // 1. Heart rate analysis (single-pass O(N) zones + peak/avg/min + downsampled chart).
        val inWindowHR = extractInWindowHeartRate(
            samples.heartRateSamples,
            start = workout.startedAt,
            end = workout.endedAt,
        )
        val heartRateSection = buildHeartRateSection(
            inWindowSamples = inWindowHR,
            workout = workout,
            maxHR = options.maxHeartRate,
            maxChartPoints = maxChartPoints,
            maxGapSeconds = maxGapSeconds,
        )

        // 2. Distance, splits & pace series.
        val cleanedDistances = cleanDistanceIntervals(
            samples.distanceSamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )
        val cleanedElevations = cleanElevationIntervals(
            samples.elevationSamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )

        val sampleDistanceTotal = cleanedDistances.sumOf { it.meters }
        val effectiveDistanceMeters = workout.distanceMeters?.takeIf { it.isFiniteDouble() && it > 0.0 }
            ?: sampleDistanceTotal.takeIf { it > 0.0 }

        val averageSpeedMps = if (effectiveDistanceMeters != null && effectiveDistanceMeters > 0.0 && workoutDuration > 0.0) {
            (effectiveDistanceMeters / workoutDuration).takeIf { it.isFiniteDouble() && it > 0.0 }
        } else {
            null
        }

        val averagePaceSecPerUnit = if (effectiveDistanceMeters != null && effectiveDistanceMeters > 0.0 && workoutDuration > 0.0) {
            val units = effectiveDistanceMeters / options.unit.metersPerUnit
            if (units > 0.0) (workoutDuration / units).takeIf { it.isFiniteDouble() && it > 0.0 } else null
        } else {
            null
        }

        val paceAndSplitsSection = buildPaceAndSplitsSection(
            cleanedDistances = cleanedDistances,
            inWindowHR = inWindowHR,
            cleanedElevations = cleanedElevations,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            unit = options.unit,
            averagePaceSecondsPerUnit = averagePaceSecPerUnit,
            averageSpeedMetersPerSecond = averageSpeedMps,
            maxChartPoints = maxChartPoints,
        )

        // 3. Calories fallback & sanity check.
        val resolvedCalories = resolveWorkoutCalories(
            workout = workout,
            samples = samples,
            workoutDuration = workoutDuration,
            preferredSource = preferredSource,
        )

        // 4. Supplemental metrics (elevation & cadence ONLY when recorded).
        val elevationGainMeters = if (cleanedElevations.isNotEmpty()) {
            cleanedElevations.sumOf { it.meters }.takeIf { it.isFiniteDouble() && it > 0.0 }
        } else {
            workout.elevationGainMeters?.takeIf { it.isFiniteDouble() && it > 0.0 }
        }

        val cadenceSummary = buildCadenceSummary(
            samples.cadenceSamples,
            activity = workout.activity,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )

        val supplementalMetrics = if (elevationGainMeters != null || cadenceSummary != null) {
            CardioWorkoutDetail.SupplementalMetricsSection(
                elevationGainMeters = elevationGainMeters,
                cadence = cadenceSummary,
            )
        } else {
            null
        }

        // 5. Route section (hidden when unavailable).
        val routeSection = when (val avail = samples.routeAvailability) {
            RouteAvailability.Unavailable -> null
            RouteAvailability.RequiresForegroundConsent -> CardioWorkoutDetail.RouteSection(
                availability = avail,
                consentPrompt = "Allow workout route access to view the GPS map for this workout.",
            )
            is RouteAvailability.Available -> if (avail.points.isNotEmpty()) {
                CardioWorkoutDetail.RouteSection(availability = avail, consentPrompt = null)
            } else {
                null
            }
        }

        // 6. Effort & recovery section (§11 strain contribution + 48h recovery + auto-rating / RPE).
        val effortSection = buildEffortSection(
            workout = workout,
            heartRateSection = heartRateSection,
            durationSeconds = workoutDuration,
            maxHeartRate = options.maxHeartRate,
            now = options.now,
        )

        val summary = CardioWorkoutDetail.SummarySection(
            durationSeconds = workoutDuration,
            distanceMeters = effectiveDistanceMeters,
            averagePaceSecondsPerUnit = averagePaceSecPerUnit,
            averageSpeedMetersPerSecond = averageSpeedMps,
            prefersSpeed = workout.activity == HealthWorkout.Activity.ride,
            averageHeartRateBpm = heartRateSection?.averageBpm,
            calories = resolvedCalories,
        )

        return CardioWorkoutDetail(
            workoutId = workout.id,
            title = workout.title,
            activity = workout.activity,
            source = sourceInfo,
            startedAt = workout.startedAt,
            endedAt = workout.endedAt,
            unit = options.unit,
            summary = summary,
            heartRate = heartRateSection,
            paceAndSplits = paceAndSplitsSection,
            supplementalMetrics = supplementalMetrics,
            route = routeSection,
            effort = effortSection,
        )
    }

    private fun resolveWorkoutCalories(
        workout: HealthWorkout,
        samples: CardioWorkoutSamples,
        workoutDuration: Double,
        preferredSource: String?,
    ): ResolvedCalories? {
        val activeSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.activeEnergySamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )
        val totalSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.totalEnergySamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )
        val basalSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.basalEnergySamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            preferredSourceIdentifier = preferredSource,
        )

        val hasFreshEnergyData = activeSummary != null ||
            totalSummary != null ||
            basalSummary != null ||
            samples.activeCaloriesTotalKcal != null ||
            samples.totalCaloriesTotalKcal != null

        val activeKcal: Double?
        val totalKcal: Double?
        if (hasFreshEnergyData) {
            activeKcal = samples.activeCaloriesTotalKcal ?: activeSummary?.kilocalories
            val derivedTotalFromBasal = basalSummary?.kilocalories?.takeIf { it > 0.0 }?.let { basal ->
                if (activeKcal != null && activeKcal.isFiniteDouble() && activeKcal > 0.0) {
                    activeKcal + basal
                } else {
                    basal
                }
            }
            totalKcal = samples.totalCaloriesTotalKcal
                ?: totalSummary?.kilocalories
                ?: derivedTotalFromBasal
        } else if (workout.caloriesKind == CaloriesKind.total) {
            activeKcal = null
            totalKcal = workout.kilocalories
        } else {
            activeKcal = workout.kilocalories
            totalKcal = null
        }

        return CardioCaloriesResolver.resolve(
            activity = workout.activity,
            durationSeconds = workoutDuration,
            activeKilocalories = activeKcal,
            activeCoverageRatio = activeSummary?.coverageRatio,
            totalKilocalories = totalKcal,
        )
    }

    private fun extractInWindowHeartRate(
        samples: List<HeartRateSample>,
        start: Instant,
        end: Instant,
    ): List<HeartRateSample> {
        if (samples.isEmpty() || start.isAfter(end)) return emptyList()
        val filtered = ArrayList<HeartRateSample>(samples.size)
        var sorted = true
        var lastTimestamp = Instant.MIN
        for (sample in samples) {
            if (!sample.bpm.isFiniteDouble() || sample.bpm < 20.0 || sample.bpm > 260.0) continue
            if (sample.timestamp.isBefore(start) || sample.timestamp.isAfter(end)) continue
            if (sample.timestamp.isBefore(lastTimestamp)) sorted = false
            lastTimestamp = sample.timestamp
            filtered.add(sample)
        }
        if (!sorted) {
            filtered.sortBy { it.timestamp }
        }
        return filtered
    }

    private fun buildHeartRateSection(
        inWindowSamples: List<HeartRateSample>,
        workout: HealthWorkout,
        maxHR: ResolvedMaxHeartRate,
        maxChartPoints: Int,
        maxGapSeconds: Double,
    ): CardioWorkoutDetail.HeartRateSection? {
        if (inWindowSamples.isEmpty()) {
            val avg = workout.averageHeartRate?.takeIf { it.isFiniteDouble() && it > 0.0 }
            val peak = workout.maximumHeartRate?.takeIf { it.isFiniteDouble() && it > 0.0 } ?: avg
                ?: return null
            return CardioWorkoutDetail.HeartRateSection(
                averageBpm = avg,
                peakBpm = peak,
                minBpm = null,
                maxHeartRate = maxHR,
                series = emptyList(),
                zones = emptyList(),
            )
        }

        val thresholds = maxHR.zoneThresholds
        val zoneDurations = DoubleArray(5)
        var peakBpm = Double.NEGATIVE_INFINITY
        var minBpm = Double.POSITIVE_INFINITY
        var weightedBpmSum = 0.0
        var totalWeight = 0.0
        var rawBpmSum = 0.0
        var lastStep = 0.0

        val count = inWindowSamples.size
        for (i in 0 until count) {
            val sample = inWindowSamples[i]
            val bpm = sample.bpm
            if (bpm > peakBpm) peakBpm = bpm
            if (bpm < minBpm) minBpm = bpm
            rawBpmSum += bpm

            val dt = when {
                i + 1 < count -> {
                    val rawDt = inWindowSamples[i + 1].timestamp.secondsSince(sample.timestamp)
                    min(max(0.0, rawDt), maxGapSeconds).also { if (it > 0.0) lastStep = it }
                }
                count >= 2 -> {
                    val remaining = max(0.0, workout.endedAt.secondsSince(sample.timestamp))
                    min(remaining, min(lastStep, maxGapSeconds))
                }
                else -> 0.0
            }

            if (dt > 0.0) {
                val zoneIdx = zoneIndexFor(bpm, thresholds)
                zoneDurations[zoneIdx] += dt
                weightedBpmSum += bpm * dt
                totalWeight += dt
            }
        }

        val averageBpm = if (totalWeight > 0.0) weightedBpmSum / totalWeight else rawBpmSum / count.toDouble()
        val totalZoneSeconds = zoneDurations.sum()

        val zones = if (totalZoneSeconds > 0.0) {
            val ranges = arrayOf(
                null to (thresholds.z2Min - 1),
                thresholds.z2Min to (thresholds.z3Min - 1),
                thresholds.z3Min to (thresholds.z4Min - 1),
                thresholds.z4Min to (thresholds.z5Min - 1),
                thresholds.z5Min to null,
            )
            HeartRateZone.entries.mapIndexed { idx, zone ->
                val dur = zoneDurations[idx]
                HeartRateZoneBucket(
                    zone = zone,
                    minBpm = ranges[idx].first,
                    maxBpm = ranges[idx].second,
                    durationSeconds = dur,
                    fraction = dur / totalZoneSeconds,
                )
            }
        } else {
            emptyList()
        }

        val series = downsampleHeartRate(
            inWindowSamples,
            workoutStart = workout.startedAt,
            workoutEnd = workout.endedAt,
            maxPoints = maxChartPoints,
        )

        return CardioWorkoutDetail.HeartRateSection(
            averageBpm = averageBpm,
            peakBpm = peakBpm,
            minBpm = minBpm,
            maxHeartRate = maxHR,
            series = series,
            zones = zones,
        )
    }

    private fun zoneIndexFor(bpm: Double, thresholds: HeartRateZoneThresholds): Int {
        val roundedBpm = bpm.swiftRounded().toInt()
        return when {
            roundedBpm < thresholds.z2Min -> 0
            roundedBpm < thresholds.z3Min -> 1
            roundedBpm < thresholds.z4Min -> 2
            roundedBpm < thresholds.z5Min -> 3
            else -> 4
        }
    }

    private fun downsampleHeartRate(
        samples: List<HeartRateSample>,
        workoutStart: Instant,
        workoutEnd: Instant,
        maxPoints: Int,
    ): List<HeartRateChartPoint> {
        if (samples.isEmpty()) return emptyList()
        if (samples.size <= maxPoints) {
            return samples.map {
                HeartRateChartPoint(
                    offsetSeconds = max(0.0, it.timestamp.secondsSince(workoutStart)),
                    bpm = it.bpm,
                )
            }
        }

        val span = max(1.0, workoutEnd.secondsSince(workoutStart))
        val binCount = max(2, maxPoints)
        val binSum = DoubleArray(binCount)
        val binOffsetSum = DoubleArray(binCount)
        val binCounts = IntArray(binCount)

        for (sample in samples) {
            val offset = max(0.0, sample.timestamp.secondsSince(workoutStart))
            val rawIndex = ((offset / span) * binCount.toDouble()).toInt()
            val idx = rawIndex.coerceIn(0, binCount - 1)
            binSum[idx] += sample.bpm
            binOffsetSum[idx] += offset
            binCounts[idx] += 1
        }

        val result = ArrayList<HeartRateChartPoint>(binCount)
        for (idx in 0 until binCount) {
            val n = binCounts[idx]
            if (n > 0) {
                result.add(
                    HeartRateChartPoint(
                        offsetSeconds = binOffsetSum[idx] / n.toDouble(),
                        bpm = binSum[idx] / n.toDouble(),
                    ),
                )
            }
        }
        return result
    }

    private data class CleanedInterval(
        val start: Instant,
        val end: Instant,
        val durationSeconds: Double,
        val meters: Double,
    )

    private fun cleanDistanceIntervals(
        samples: List<DistanceIntervalSample>,
        workoutStart: Instant,
        workoutEnd: Instant,
        preferredSourceIdentifier: String?,
    ): List<CleanedInterval> {
        if (samples.isEmpty() || !workoutStart.isBefore(workoutEnd)) return emptyList()

        val valid = samples.filter { s ->
            s.meters.isFiniteDouble() && s.meters > 0.0 &&
                s.start.isBefore(s.end) &&
                s.end.isAfter(workoutStart) &&
                s.start.isBefore(workoutEnd)
        }
        if (valid.isEmpty()) return emptyList()

        val preferred = preferredSourceIdentifier?.trim()?.lowercase(Locale.ROOT)
        val filtered = if (!preferred.isNullOrEmpty()) {
            val matching = valid.filter {
                it.sourceIdentifier?.trim()?.lowercase(Locale.ROOT) == preferred
            }
            if (matching.isEmpty()) valid else matching
        } else {
            valid
        }

        val sorted = filtered.sortedWith(compareBy<DistanceIntervalSample> { it.start }.thenBy { it.end })
        val result = ArrayList<CleanedInterval>(sorted.size)
        var cursor = workoutStart

        for (sample in sorted) {
            val rawDuration = sample.end.secondsSince(sample.start)
            if (rawDuration <= 0.0) continue
            val clippedStart = maxInstant(maxInstant(sample.start, workoutStart), cursor)
            val clippedEnd = minInstant(sample.end, workoutEnd)
            val clippedDuration = clippedEnd.secondsSince(clippedStart)
            if (clippedDuration <= 0.0) continue

            val proratedMeters = sample.meters * (clippedDuration / rawDuration)
            if (!proratedMeters.isFiniteDouble() || proratedMeters <= 0.0) continue

            result.add(
                CleanedInterval(
                    start = clippedStart,
                    end = clippedEnd,
                    durationSeconds = clippedDuration,
                    meters = proratedMeters,
                ),
            )
            cursor = clippedEnd
        }
        return result
    }

    private fun cleanElevationIntervals(
        samples: List<ElevationIntervalSample>,
        workoutStart: Instant,
        workoutEnd: Instant,
        preferredSourceIdentifier: String?,
    ): List<CleanedInterval> {
        if (samples.isEmpty() || !workoutStart.isBefore(workoutEnd)) return emptyList()

        val valid = samples.filter { s ->
            s.meters.isFiniteDouble() && s.meters > 0.0 &&
                s.start.isBefore(s.end) &&
                s.end.isAfter(workoutStart) &&
                s.start.isBefore(workoutEnd)
        }
        if (valid.isEmpty()) return emptyList()

        val preferred = preferredSourceIdentifier?.trim()?.lowercase(Locale.ROOT)
        val filtered = if (!preferred.isNullOrEmpty()) {
            val matching = valid.filter {
                it.sourceIdentifier?.trim()?.lowercase(Locale.ROOT) == preferred
            }
            if (matching.isEmpty()) valid else matching
        } else {
            valid
        }

        val sorted = filtered.sortedWith(compareBy<ElevationIntervalSample> { it.start }.thenBy { it.end })
        val result = ArrayList<CleanedInterval>(sorted.size)
        var cursor = workoutStart

        for (sample in sorted) {
            val rawDuration = sample.end.secondsSince(sample.start)
            if (rawDuration <= 0.0) continue
            val clippedStart = maxInstant(maxInstant(sample.start, workoutStart), cursor)
            val clippedEnd = minInstant(sample.end, workoutEnd)
            val clippedDuration = clippedEnd.secondsSince(clippedStart)
            if (clippedDuration <= 0.0) continue

            val proratedMeters = sample.meters * (clippedDuration / rawDuration)
            if (!proratedMeters.isFiniteDouble() || proratedMeters <= 0.0) continue

            result.add(
                CleanedInterval(
                    start = clippedStart,
                    end = clippedEnd,
                    durationSeconds = clippedDuration,
                    meters = proratedMeters,
                ),
            )
            cursor = clippedEnd
        }
        return result
    }

    private fun buildPaceAndSplitsSection(
        cleanedDistances: List<CleanedInterval>,
        inWindowHR: List<HeartRateSample>,
        cleanedElevations: List<CleanedInterval>,
        workoutStart: Instant,
        workoutEnd: Instant,
        unit: DistanceUnit,
        averagePaceSecondsPerUnit: Double?,
        averageSpeedMetersPerSecond: Double?,
        maxChartPoints: Int,
    ): CardioWorkoutDetail.PaceAndSplitsSection? {
        if (cleanedDistances.isEmpty()) return null

        val splits = computeSplits(
            cleanedDistances = cleanedDistances,
            inWindowHR = inWindowHR,
            cleanedElevations = cleanedElevations,
            unit = unit,
        )
        val paceSeries = computePaceSeries(
            cleanedDistances = cleanedDistances,
            workoutStart = workoutStart,
            workoutEnd = workoutEnd,
            unit = unit,
            maxPoints = maxChartPoints,
        )

        if (splits.isEmpty() && paceSeries.isEmpty()) return null
        return CardioWorkoutDetail.PaceAndSplitsSection(
            unit = unit,
            averagePaceSecondsPerUnit = averagePaceSecondsPerUnit,
            averageSpeedMetersPerSecond = averageSpeedMetersPerSecond,
            splits = splits,
            paceSeries = paceSeries,
        )
    }

    private data class SplitSpan(
        val index: Int,
        val start: Instant,
        val end: Instant,
        val distanceMeters: Double,
        val durationSeconds: Double,
        val isPartial: Boolean,
    )

    private fun computeSplits(
        cleanedDistances: List<CleanedInterval>,
        inWindowHR: List<HeartRateSample>,
        cleanedElevations: List<CleanedInterval>,
        unit: DistanceUnit,
    ): List<WorkoutSplit> {
        if (cleanedDistances.isEmpty()) return emptyList()
        val splitLength = unit.metersPerUnit

        val spans = ArrayList<SplitSpan>()
        var currentSplitMeters = 0.0
        var currentSplitSeconds = 0.0
        var currentSplitStart = cleanedDistances[0].start
        var nextIndex = 1

        for (interval in cleanedDistances) {
            var remainingMeters = interval.meters
            var remainingSeconds = interval.durationSeconds
            var segStart = interval.start

            while (remainingMeters > 1e-9) {
                val needed = splitLength - currentSplitMeters
                if (remainingMeters + 1e-9 >= needed) {
                    val fraction = (needed / remainingMeters).coerceIn(0.0, 1.0)
                    val usedSeconds = remainingSeconds * fraction
                    val crossingTime = segStart.plusNanos((usedSeconds * 1_000_000_000.0).toLong())
                    val totalSplitSeconds = currentSplitSeconds + usedSeconds

                    spans.add(
                        SplitSpan(
                            index = nextIndex,
                            start = currentSplitStart,
                            end = crossingTime,
                            distanceMeters = splitLength,
                            durationSeconds = totalSplitSeconds,
                            isPartial = false,
                        ),
                    )
                    nextIndex += 1
                    remainingMeters = max(0.0, remainingMeters - needed)
                    remainingSeconds = max(0.0, remainingSeconds - usedSeconds)
                    segStart = crossingTime
                    currentSplitMeters = 0.0
                    currentSplitSeconds = 0.0
                    currentSplitStart = crossingTime
                } else {
                    currentSplitMeters += remainingMeters
                    currentSplitSeconds += remainingSeconds
                    remainingMeters = 0.0
                    remainingSeconds = 0.0
                }
            }
        }

        if (currentSplitMeters >= minimumPartialSplitMeters && currentSplitSeconds > 0.0) {
            val lastEnd = cleanedDistances.last().end
            spans.add(
                SplitSpan(
                    index = nextIndex,
                    start = currentSplitStart,
                    end = lastEnd,
                    distanceMeters = currentSplitMeters,
                    durationSeconds = currentSplitSeconds,
                    isPartial = currentSplitMeters < splitLength - 1.0,
                ),
            )
        }

        // Two-pointer O(N + S) pass for per-split average HR and elevation gain.
        var hrPointer = 0
        var elevPointer = 0
        return spans.map { span ->
            while (hrPointer < inWindowHR.size && inWindowHR[hrPointer].timestamp.isBefore(span.start)) {
                hrPointer += 1
            }
            var hrSum = 0.0
            var hrCount = 0
            var scan = hrPointer
            while (scan < inWindowHR.size && !inWindowHR[scan].timestamp.isAfter(span.end)) {
                hrSum += inWindowHR[scan].bpm
                hrCount += 1
                scan += 1
            }
            hrPointer = scan

            while (elevPointer < cleanedElevations.size && !cleanedElevations[elevPointer].end.isAfter(span.start)) {
                elevPointer += 1
            }
            var elevSum = 0.0
            var hasElev = false
            var eScan = elevPointer
            while (eScan < cleanedElevations.size && cleanedElevations[eScan].start.isBefore(span.end)) {
                val seg = cleanedElevations[eScan]
                val overlapStart = maxInstant(seg.start, span.start)
                val overlapEnd = minInstant(seg.end, span.end)
                val overlap = overlapEnd.secondsSince(overlapStart)
                if (overlap > 0.0 && seg.durationSeconds > 0.0) {
                    elevSum += seg.meters * (overlap / seg.durationSeconds)
                    hasElev = true
                }
                if (!seg.end.isAfter(span.end)) {
                    eScan += 1
                } else {
                    break
                }
            }
            elevPointer = eScan

            val speed = if (span.durationSeconds > 0.0) span.distanceMeters / span.durationSeconds else null
            val units = span.distanceMeters / splitLength
            val pace = if (units > 0.0 && span.durationSeconds > 0.0) span.durationSeconds / units else null

            WorkoutSplit(
                index = span.index,
                distanceMeters = span.distanceMeters,
                durationSeconds = span.durationSeconds,
                paceSecondsPerUnit = pace?.takeIf { it.isFiniteDouble() },
                speedMetersPerSecond = speed?.takeIf { it.isFiniteDouble() },
                averageHeartRateBpm = if (hrCount > 0) hrSum / hrCount.toDouble() else null,
                elevationGainMeters = if (hasElev && elevSum > 0.0) elevSum else null,
                isPartial = span.isPartial,
            )
        }
    }

    private fun computePaceSeries(
        cleanedDistances: List<CleanedInterval>,
        workoutStart: Instant,
        workoutEnd: Instant,
        unit: DistanceUnit,
        maxPoints: Int,
    ): List<PaceChartPoint> {
        if (cleanedDistances.isEmpty()) return emptyList()
        val unitMeters = unit.metersPerUnit

        if (cleanedDistances.size <= maxPoints) {
            val points = ArrayList<PaceChartPoint>(cleanedDistances.size)
            for (interval in cleanedDistances) {
                val speed = interval.meters / interval.durationSeconds
                if (!speed.isFiniteDouble() || speed < minimumValidSpeedMps || speed > maximumValidSpeedMps) continue
                val pace = unitMeters / speed
                if (!pace.isFiniteDouble()) continue
                val midpoint = interval.start.plusNanos((interval.durationSeconds * 500_000_000.0).toLong())
                val offset = max(0.0, midpoint.secondsSince(workoutStart))
                points.add(
                    PaceChartPoint(
                        offsetSeconds = offset,
                        paceSecondsPerUnit = pace,
                        speedMetersPerSecond = speed,
                    ),
                )
            }
            return points
        }

        val span = max(1.0, workoutEnd.secondsSince(workoutStart))
        val binCount = max(2, maxPoints)
        val binMeters = DoubleArray(binCount)
        val binDuration = DoubleArray(binCount)
        val binOffsetSum = DoubleArray(binCount)
        val binWeight = DoubleArray(binCount)

        for (interval in cleanedDistances) {
            val midpoint = interval.start.plusNanos((interval.durationSeconds * 500_000_000.0).toLong())
            val offset = max(0.0, midpoint.secondsSince(workoutStart))
            val rawIdx = ((offset / span) * binCount.toDouble()).toInt()
            val idx = rawIdx.coerceIn(0, binCount - 1)
            binMeters[idx] += interval.meters
            binDuration[idx] += interval.durationSeconds
            binOffsetSum[idx] += offset * interval.durationSeconds
            binWeight[idx] += interval.durationSeconds
        }

        val points = ArrayList<PaceChartPoint>(binCount)
        for (idx in 0 until binCount) {
            if (binDuration[idx] <= 0.0 || binMeters[idx] <= 0.0) continue
            val speed = binMeters[idx] / binDuration[idx]
            if (!speed.isFiniteDouble() || speed < minimumValidSpeedMps || speed > maximumValidSpeedMps) continue
            val pace = unitMeters / speed
            if (!pace.isFiniteDouble()) continue
            val offset = if (binWeight[idx] > 0.0) binOffsetSum[idx] / binWeight[idx] else 0.0
            points.add(
                PaceChartPoint(
                    offsetSeconds = offset,
                    paceSecondsPerUnit = pace,
                    speedMetersPerSecond = speed,
                ),
            )
        }
        return points
    }

    private fun buildCadenceSummary(
        samples: List<CadenceSample>,
        activity: HealthWorkout.Activity,
        workoutStart: Instant,
        workoutEnd: Instant,
        preferredSourceIdentifier: String?,
    ): CadenceSummary? {
        if (samples.isEmpty()) return null
        val expectedUnit = if (activity == HealthWorkout.Activity.ride) {
            CadenceUnit.revolutionsPerMinute
        } else {
            CadenceUnit.stepsPerMinute
        }

        val valid = samples.filter { s ->
            s.value.isFiniteDouble() && s.value > 0.0 &&
                !s.timestamp.isBefore(workoutStart) && !s.timestamp.isAfter(workoutEnd)
        }
        if (valid.isEmpty()) return null

        val matchingUnit = valid.filter { it.unit == expectedUnit }
        val unitFiltered = if (matchingUnit.isEmpty()) valid else matchingUnit

        val preferred = preferredSourceIdentifier?.trim()?.lowercase(Locale.ROOT)
        val sourceFiltered = if (!preferred.isNullOrEmpty()) {
            val matching = unitFiltered.filter {
                it.sourceIdentifier?.trim()?.lowercase(Locale.ROOT) == preferred
            }
            if (matching.isEmpty()) unitFiltered else matching
        } else {
            unitFiltered
        }

        var sum = 0.0
        var peak = Double.NEGATIVE_INFINITY
        for (sample in sourceFiltered) {
            sum += sample.value
            if (sample.value > peak) peak = sample.value
        }
        if (!peak.isFiniteDouble() || peak <= 0.0) return null
        return CadenceSummary(
            average = sum / sourceFiltered.size.toDouble(),
            peak = peak,
            unit = sourceFiltered[0].unit,
        )
    }

    private fun buildEffortSection(
        workout: HealthWorkout,
        heartRateSection: CardioWorkoutDetail.HeartRateSection?,
        durationSeconds: Double,
        maxHeartRate: ResolvedMaxHeartRate,
        now: Instant,
    ): CardioWorkoutDetail.EffortSection? {
        val rating: WorkoutAutoRating = when {
            workout.review?.effort != null && workout.review.effort in 1..10 -> {
                val edited = workout.review.effort
                WorkoutAutoRating(
                    effort = edited,
                    method = WorkoutRatingMethod.manualEdit,
                    isEdited = true,
                    strainContribution = WorkoutAutoRater.strainContribution(durationSeconds, edited),
                    muscleLoad = WorkoutAutoRater.muscleLoadForImported(workout, durationSeconds, edited),
                )
            }
            heartRateSection != null && heartRateSection.hasZones -> {
                val trimp = WorkoutAutoRater.edwardsTrimp(heartRateSection.zones)
                val effort = WorkoutAutoRatingConfig.effortForTrimp(trimp)
                WorkoutAutoRating(
                    effort = effort,
                    method = WorkoutRatingMethod.heartRateTrimp,
                    isEdited = false,
                    trimpScore = trimp,
                    strainContribution = WorkoutAutoRater.strainContribution(durationSeconds, effort),
                    muscleLoad = WorkoutAutoRater.muscleLoadForImported(workout, durationSeconds, effort),
                )
            }
            else -> workout.autoRating ?: WorkoutAutoRater.rate(
                workout = workout,
                maxHeartRate = maxHeartRate,
            )
        }

        val strainContribution = if (durationSeconds > 0.0) rating.strainContribution else null

        val affectedMuscles = workout.muscles.filter { workout.review?.feelings?.get(it) != WorkoutReview.Feeling.fine }
        val remaining = WorkoutReview.remaining(since = workout.endedAt, at = now)
        val recoveryActive = remaining > 0.0 && affectedMuscles.isNotEmpty()
        val ratedWorkout = workout.copy(autoRating = rating)
        val recoveryImpact = if (recoveryActive) ratedWorkout.impact(at = now) else null

        val healthEffort = workout.effortScore?.takeIf { it.isFiniteDouble() && it in 1.0..10.0 }
        val notes = workout.review?.notes?.trim()?.takeIf { it.isNotEmpty() }

        if (strainContribution == null && recoveryImpact == null && healthEffort == null && workout.review?.effort == null && notes == null) {
            return null
        }

        return CardioWorkoutDetail.EffortSection(
            strainContribution = strainContribution,
            recoveryImpactPoints = recoveryImpact,
            affectedMuscles = affectedMuscles,
            recoveryActive = recoveryActive,
            healthEffortScore = healthEffort,
            reviewEffortRpe = workout.review?.effort,
            reviewNotes = notes,
            autoRating = rating,
        )
    }

    private fun maxInstant(a: Instant, b: Instant): Instant = if (a.isAfter(b)) a else b
    private fun minInstant(a: Instant, b: Instant): Instant = if (a.isBefore(b)) a else b
}

package app.hearthfit.android.ui.health

import java.util.Locale

internal enum class HrvMethod { SDNN, RMSSD }

internal data class SleepRecord(
    val id: String,
    val source: String,
    val startMinute: Long,
    val endMinute: Long,
    val asleepMinutes: Int,
    val stages: Int = 0,
    val watch: Boolean = false,
    val primaryWatch: Boolean = false,
) {
    init {
        require(asleepMinutes > 0 && asleepMinutes <= endMinute - startMinute)
    }
}

internal data class SleepEntry(val records: List<SleepRecord>) {
    val primary = records.minWith(
        compareByDescending<SleepRecord> { it.stages > 0 }
            .thenByDescending { it.asleepMinutes }
            .thenByDescending { it.watch }
            .thenByDescending { it.watch && it.primaryWatch }
            .thenBy { it.startMinute }
            .thenBy { it.id },
    )
}

// Half-open intervals on a common timeline, including nights that cross midnight.
internal fun sleepEntries(records: List<SleepRecord>): List<SleepEntry> {
    val groups = mutableListOf<MutableList<SleepRecord>>()
    var end = Long.MIN_VALUE
    for (record in records.sortedBy { it.startMinute }) {
        if (record.startMinute >= end) groups.add(mutableListOf())
        groups.last().add(record)
        end = maxOf(end, record.endMinute)
    }
    return groups.map(::SleepEntry)
}

internal data class Night(
    val sleepMinutes: Int? = null,
    val hrvMs: Map<HrvKey, Int> = emptyMap(),
    val restingBpm: Int? = null,
)

@kotlinx.serialization.Serializable
internal data class HrvKey(val deviceId: String, val method: HrvMethod)

internal data class VaultReadinessComponents(
    val hrvScores: Map<HrvKey, Int> = emptyMap(),
    val restingScore: Int? = null,
    val sleepScore: Int? = null,
    val readiness: Int? = null,
    val missingReasons: List<String> = emptyList(),
    val goalMinutes: Int = DEFAULT_SLEEP_GOAL,
)

internal data class HealthDay(
    val sleep: List<SleepRecord> = emptyList(),
    val hrvMs: Map<HrvKey, Int> = emptyMap(),
    val restingBpm: Int? = null,
    val components: VaultReadinessComponents = VaultReadinessComponents(),
    val readinessKey: HrvKey? = null,
    val steps: Int? = null,
    val distanceKm: Double? = null,
    val activeKcal: Int? = null,
    // One slot per prior calendar day, oldest first. Missing days stay in place.
    val history: List<Night> = emptyList(),
    val previousLoads: List<Double?> = emptyList(),
    val canonical: Boolean = false,
    val canonicalStrain: Double? = null,
) {
    val sleepTimeline = sleepEntries(sleep)
    val mainSleep = sleepTimeline.maxByOrNull { it.primary.asleepMinutes }?.primary
    private val window = history.takeLast(28)
    val hrvNights = window.count { (it.hrvMs[readinessKey] ?: 0) > 0 }
    val restingNights = window.count { (it.restingBpm ?: 0) > 0 }
    val sleepNights = window.count { (it.sleepMinutes ?: 0) > 0 }
    val baselineNights = minOf(hrvNights, restingNights, sleepNights)
    val averageLoad = previousLoads.takeLast(7).filterNotNull().takeIf { it.size == 7 }?.average()

    fun hrvHistory(method: HrvKey) = history.takeLast(28).map { it.hrvMs[method] }

    fun hrvMedian(method: HrvKey): Double? {
        val series = hrvHistory(method).filterNotNull().filter { it > 0 }.sorted()
        if (series.size < 7) return null
        return (series[(series.size - 1) / 2].toDouble() + series[series.size / 2]) / 2
    }

    val readinessReason: String? get() = when {
        components.missingReasons.isNotEmpty() -> components.missingReasons.joinToString(" · ") {
            when (it) {
                "hrv_missing" -> "Missing HRV"
                "rhr_missing" -> "Missing resting heart rate"
                "sleep_missing" -> "Missing sleep"
                "hrv_baseline_insufficient" -> "Not enough HRV baseline data"
                "rhr_baseline_insufficient" -> "Not enough resting heart rate baseline data"
                else -> "Readiness unavailable"
            }
        }
        history.isEmpty() && sleep.isEmpty() -> "No nights synced yet"
        mainSleep == null -> "Missing sleep"
        (hrvMs[readinessKey] ?: 0) <= 0 -> "Missing HRV"
        (restingBpm ?: 0) <= 0 -> "Missing resting heart rate"
        baselineNights < 7 -> "Not enough data · $baselineNights/7 nights"
        components.hrvScores[readinessKey] !in 0..100 -> "Missing HRV score"
        components.restingScore !in 0..100 -> "Missing resting heart rate score"
        components.sleepScore !in 0..100 -> "Missing sleep score"
        components.readiness !in 0..100 -> "Readiness unavailable"
        else -> null
    }

    fun readiness(goalMinutes: Int): Int? {
        require(validGoal(goalMinutes))
        if (canonical) return components.readiness
        return components.readiness.takeIf { readinessReason == null && components.goalMinutes == goalMinutes }
    }
}

internal const val DEFAULT_SLEEP_GOAL = 480
internal fun validGoal(minutes: Int) = minutes in 360..600 && minutes % 15 == 0

internal data class HealthMetrics(
    val day: HealthDay = HealthDay(),
    val goalMinutes: Int = DEFAULT_SLEEP_GOAL,
    val workouts: List<UnifiedWorkout> = emptyList(),
) {
    val readiness = day.readiness(goalMinutes)
    val strain = if (day.canonical) day.canonicalStrain else day.steps?.let { steps ->
        if (workouts.any { it.load == null }) null
        else steps / 1000.0 + workouts.sumOf { checkNotNull(it.load) }
    }

    val sections get() = listOf(
        Metric.Readiness to readiness?.toString(),
        Metric.Sleep to day.mainSleep?.asleepMinutes?.let { "${it / 60} h ${it % 60} min" },
        Metric.Strain to strain?.let { String.format(Locale.ROOT, "%.1f", it) },
        Metric.Hrv to day.hrvMs[day.readinessKey]?.let { "$it ms" },
        Metric.RestingHr to day.restingBpm?.let { "$it bpm" },
        Metric.Activity to day.steps?.let { "$it steps" },
    )
}

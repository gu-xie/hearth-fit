package app.hearthfit.android.ui.health

import java.time.LocalDate

/** Calendar days in the vault's reporting zone. Nulls are gaps, including partial days. */
@kotlinx.serialization.Serializable
internal data class VaultTrendDay(
    val readiness: Int? = null,
    val sleepMinutes: Int? = null,
    val strain: Double? = null,
    val hrv: Map<HrvKey, Int> = emptyMap(),
    val restingBpm: Int? = null,
    val steps: Int? = null,
    val distanceKm: Double? = null,
    val activeKcal: Int? = null,
    val hrvSourceLabels: Map<HrvKey, String> = emptyMap(),
)

internal data class VaultMetricBaseline(
    val median: Double? = null,
    val daysCount: Int = 0,
    val minDays: Int = 7,
    val daysNeeded: Int = (minDays - daysCount).coerceAtLeast(0),
) {
    val effectiveMinDays: Int get() = minDays.coerceAtLeast(1)
    val effectiveDaysCount: Int get() = daysCount.coerceAtLeast(0)
    val effectiveMedian: Double?
        get() = median?.takeIf { it.isFinite() && effectiveDaysCount >= effectiveMinDays }
    val isReady: Boolean get() = effectiveMedian != null
    val effectiveDaysNeeded: Int
        get() = if (isReady) {
            0
        } else {
            maxOf(daysNeeded.coerceAtLeast(0), (effectiveMinDays - effectiveDaysCount).coerceAtLeast(1))
        }
}

internal data class VaultHrvBaseline(
    val key: HrvKey,
    val sourceLabel: String = "",
    val baseline: VaultMetricBaseline = VaultMetricBaseline(),
)

/**
 * Vault-computed 28-day median baselines over `[through - 28, through - 1]` (strictly excluding
 * `through` / today), requiring at least `minDays` (7) prior days. Never carries an invented
 * IQR band or window median.
 */
internal data class VaultTrendBaselines(
    val windowDays: Int = 28,
    val minDays: Int = 7,
    val from: LocalDate? = null,
    val through: LocalDate? = null,
    val readiness: VaultMetricBaseline = VaultMetricBaseline(minDays = minDays),
    val sleepMinutes: VaultMetricBaseline = VaultMetricBaseline(minDays = minDays),
    val strain: VaultMetricBaseline = VaultMetricBaseline(minDays = minDays),
    val restingBpm: VaultMetricBaseline = VaultMetricBaseline(minDays = minDays),
    val hrv: Map<HrvKey, VaultHrvBaseline> = emptyMap(),
) {
    fun hrvBaselineFor(key: HrvKey): VaultMetricBaseline {
        val required = minDays.coerceAtLeast(1)
        return hrv[key]?.baseline ?: VaultMetricBaseline(
            median = null,
            daysCount = 0,
            minDays = required,
            daysNeeded = required,
        )
    }

    val hasAnyReadyBaseline: Boolean
        get() = readiness.isReady ||
            sleepMinutes.isReady ||
            strain.isReady ||
            restingBpm.isReady ||
            hrv.values.any { it.baseline.isReady }
}

internal data class VaultTrendsSnapshot(
    val days: Map<LocalDate, VaultTrendDay>,
    val baselines: VaultTrendBaselines? = null,
)

internal data class Trends90Result(
    val points: List<TrendPoint>,
    val baselines: VaultTrendBaselines? = null,
)

internal fun interface VaultHealthRepository {
    suspend fun history(from: LocalDate, through: LocalDate): Map<LocalDate, VaultTrendDay>

    suspend fun historyWithBaselines(from: LocalDate, through: LocalDate): VaultTrendsSnapshot =
        VaultTrendsSnapshot(days = history(from, through), baselines = null)
}

internal data class TrendPoint(val date: LocalDate, val day: VaultTrendDay?)

/** Errors propagate to the caller. Never substitute the device's workout log. */
internal suspend fun VaultHealthRepository.trends90(through: LocalDate): List<TrendPoint> =
    trends90WithBaselines(through).points

/** Errors propagate to the caller. Preserves Vault-computed 28-day median baselines. */
internal suspend fun VaultHealthRepository.trends90WithBaselines(through: LocalDate): Trends90Result {
    val start = through.minusDays(89)
    val snapshot = historyWithBaselines(start, through)
    val points = List(90) { index ->
        val date = start.plusDays(index.toLong())
        TrendPoint(date, snapshot.days[date])
    }
    return Trends90Result(points = points, baselines = snapshot.baselines)
}

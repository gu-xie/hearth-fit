package app.hearthfit.android.ui.health

import java.time.LocalDate

/** Calendar days in the vault's reporting zone. Nulls are gaps, including partial days. */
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

internal fun interface VaultHealthRepository {
    suspend fun history(from: LocalDate, through: LocalDate): Map<LocalDate, VaultTrendDay>
}

internal data class TrendPoint(val date: LocalDate, val day: VaultTrendDay?)

/** Errors propagate to the caller. Never substitute the device's workout log. */
internal suspend fun VaultHealthRepository.trends90(through: LocalDate): List<TrendPoint> {
    val start = through.minusDays(89)
    val days = history(start, through)
    return List(90) { index ->
        val date = start.plusDays(index.toLong())
        TrendPoint(date, days[date])
    }
}

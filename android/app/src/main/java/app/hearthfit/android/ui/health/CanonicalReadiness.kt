package app.hearthfit.android.ui.health

import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable private data class CanonicalFeed(@SerialName("health_summary") val health: Summary)
@Serializable private data class Summary(val date: String, val readiness: Readiness)
@Serializable private data class Readiness(
    val status: String,
    val score: Double?,
    val components: Scores,
    val inputs: Inputs,
    @SerialName("missing_reasons") val missingReasons: List<String>,
)
@Serializable private data class Scores(
    @SerialName("hrv_score") val hrv: Double?,
    @SerialName("rhr_score") val rhr: Double?,
    @SerialName("sleep_score") val sleep: Double?,
)
@Serializable private data class Inputs(
    @SerialName("sleep_goal_hours") val goalHours: Double,
    @SerialName("hrv_device_id") val device: String?,
    @SerialName("hrv_method") val method: String?,
)

private val feedJson = Json { ignoreUnknownKeys = true }
private fun Double?.points() = this?.takeIf { it in 0.0..100.0 }?.roundToInt()

// Apply the authenticated, decrypted feed to the matching day's vault history and readings.
internal fun HealthDay.withCanonicalReadiness(payload: String, date: LocalDate): HealthDay {
    val summary = feedJson.decodeFromString<CanonicalFeed>(payload).health
    require(summary.date == date.toString())
    val value = summary.readiness
    val inputs = value.inputs
    val method = HrvMethod.entries.find { it.name.lowercase() == inputs.method }
    val key = if (inputs.device != null && method != null) HrvKey(inputs.device, method) else null
    val hrv = value.components.hrv.points()
    val goal = inputs.goalHours * 60
    require(goal == goal.toInt().toDouble())
    return copy(
        readinessKey = key,
        components = VaultReadinessComponents(
            hrvScores = if (key != null && hrv != null) mapOf(key to hrv) else emptyMap(),
            restingScore = value.components.rhr.points(),
            sleepScore = value.components.sleep.points(),
            readiness = value.score.points().takeIf { value.status == "ready" },
            missingReasons = value.missingReasons,
            goalMinutes = goal.toInt(),
        ),
    )
}

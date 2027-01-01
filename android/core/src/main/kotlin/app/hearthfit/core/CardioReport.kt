package app.hearthfit.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@Serializable
data class ImportDecision(
    val deleted: Boolean = false,
    val peer: String? = null,
    val choice: Choice? = null,
) {
    @Serializable enum class Choice { both, first, second, linked }

    companion object {
        fun counted(
            rows: List<HealthWorkout>,
            edits: Map<String, ImportedWorkoutUserEdits>,
            key: (UUID) -> String,
        ): List<HealthWorkout> {
            val keyed = rows.associateBy { key(it.id) }
            val hidden = mutableSetOf<String>()
            for (id in keyed.keys) {
                val decision = edits[id]?.decision ?: continue
                if (decision.deleted) {
                    hidden.add(id)
                    continue
                }
                val peer = decision.peer ?: continue
                if (peer !in keyed || edits[peer]?.decision?.deleted == true) continue
                when (decision.choice) {
                    Choice.first, Choice.linked -> hidden.add(peer)
                    Choice.second -> hidden.add(id)
                    else -> Unit
                }
            }
            return keyed.filterKeys { it !in hidden }.values.toList()
        }
    }
}

val HealthWorkout.reportSource: String get() =
    WorkoutSourceName.resolve(rawSource ?: source, source)
        .takeUnless { it.isBlank() || it.contains('.') } ?: "Health Connect"

fun HealthWorkout.overlaps(other: HealthWorkout): Boolean {
    if (id == other.id || activity != other.activity || !activity.isCardio || reportSource == other.reportSource) return false
    val overlap = Duration.between(maxOf(startedAt, other.startedAt), minOf(endedAt, other.endedAt))
    return overlap.toMillis() / 1000.0 >= .8 * maxOf(duration, other.duration)
}

/** Presentation fields only. Never pass IDs, notes or device names into the document. */
fun cardioReport(
    w: HealthWorkout, data: CardioWorkoutSamples, settings: HealthSettings, profile: StrengthProfile?,
    timeline: TodayTimelineSnapshot, duplicate: HealthWorkout?, choice: ImportDecision.Choice?, offline: Instant?,
    suggestion: WeekActivity? = null,
): JsonObject = buildJsonObject {
    put("weekSuggestion", suggestion?.let { if (it.isStrength) "strength" else it.title.lowercase(Locale.US) })
    val maxRate = ResolvedMaxHeartRate.resolve(healthSettings = settings, strengthProfile = profile)
    val defaults = ResolvedMaxHeartRate.resolve(healthSettings = settings.copy(maxHeartRateBpm = null), strengthProfile = profile)
    val zone = ZoneId.systemDefault()
    fun format(time: Instant, pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(zone).format(time)
    put("id", if (offline == null) "workout" else "offline")
    if (offline != null) put("offlineSavedAt", format(offline, "h:mm a"))
    put("age", defaults.ageUsed ?: 30)
    put("maxHr", maxRate.bpm)
    put("unit", DistanceUnit.resolve(healthSettings = settings).shortLabel)
    val details = DistanceUnit.entries.map { unit ->
        CardioWorkoutDetailBuilder.build(w, data, CardioWorkoutDetailBuilder.Options(unit, maxRate))
    }
    putJsonObject("splits") {
        for (detail in details) putJsonArray(detail.unit.shortLabel) {
            for (split in detail.paceAndSplits?.splits.orEmpty()) {
                val pace = split.paceSecondsPerUnit?.takeIf { it > 0 } ?: continue
                addJsonObject {
                    put("sec", pace)
                    put("duration", split.durationSeconds)
                    put("hr", split.averageHeartRateBpm)
                }
            }
        }
    }
    val detail = details.first()
    val indoor = w.indoor || w.title.contains("indoor", true) || w.title.contains("treadmill", true)
    put("isRide", detail.summary.prefersSpeed)
    put("isIndoor", indoor)
    put("title", when (w.activity) {
        HealthWorkout.Activity.run -> if (indoor) "Treadmill" else "Outdoor run"
        HealthWorkout.Activity.ride -> if (indoor) "Indoor ride" else "Outdoor ride"
        else -> w.title
    })
    put("source", w.reportSource)
    put("duplicateSource", duplicate?.reportSource)
    put("resolution", choice?.name)
    put("dateShort", format(w.startedAt, "EEE, MMM d"))
    put("dateFull", format(w.startedAt, "EEE, MMM d, yyyy"))
    val startFormat = if (format(w.startedAt, "a") == format(w.endedAt, "a")) "h:mm" else "h:mm a"
    put("timeRange", format(w.startedAt, startFormat) + "–" + format(w.endedAt, "h:mm a"))
    put("durationSec", detail.summary.durationSeconds)
    put("elapsed", maxOf(1.0, Duration.between(w.startedAt, w.endedAt).toMillis()/1000.0))
    put("distanceMi", detail.summary.distanceMeters?.div(DistanceUnit.miles.metersPerUnit))
    detail.summary.calories?.let { c ->
        putJsonObject("calories") {
            put("value", c.kilocalories.roundToInt())
            put("kind", if (c.kind == CaloriesKind.activePartial) "active (partial)" else c.kind.name)
            put("fallbackApplied", c.kind == CaloriesKind.total && c.fallbackReason != null &&
                c.fallbackReason != CaloriesFallbackReason.activeMissing)
        }
    }
    val extra = detail.supplementalMetrics
    put("cadence", extra?.cadence?.average?.roundToInt())
    put("cadenceUnit", extra?.cadence?.unit?.shortLabel)
    put("elevationFt", extra?.elevationGainMeters?.div(.3048)?.roundToInt())
    val heart = detail.heartRate
    putJsonArray("samples") { heart?.series?.forEach { add(it.bpm.roundToInt()) } }
    putJsonArray("offsets") { heart?.series?.forEach { add(it.offsetSeconds) } }
    put("avg", heart?.averageBpm?.roundToInt())
    if (heart?.hasChart == true || w.maximumHeartRate != null) put("peak", heart?.peakBpm?.roundToInt())
    putJsonArray("zones") {
        (heart?.zones?.takeIf { it.isNotEmpty() } ?: w.heartRateZones).orEmpty().forEach {
            addJsonArray { add(it.durationSeconds); add(it.fraction) }
        }
    }
    put("defaultRpe", w.review?.effort)
    put("beforeStrain", timeline.pastItems.filter { it.time < w.startedAt && it.importedWorkoutId != w.id }
        .sumOf { it.strainContribution }.roundToInt())
    put("targetStrain", timeline.scorecard.strainTarget.roundToInt())
    val route = (data.routeAvailability as? RouteAvailability.Available)?.points.orEmpty()
    if (!indoor && route.size > 1) {
        put("routeMode", "map")
        val step = maxOf(1, (route.size + 1999) / 2000)
        putJsonArray("points") {
            route.forEachIndexed { i, p ->
                if (i % step == 0 || i == route.lastIndex) addJsonArray {
                    add(p.offsetSeconds); add(p.latitude); add(p.longitude)
                }
            }
        }
    } else if (!indoor && offline != null) put("routeMode", "offline")
    else if (!indoor && data.routeAvailability == RouteAvailability.RequiresForegroundConsent) put("routeMode", "route-off")
}

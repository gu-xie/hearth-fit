package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.VaultHealthUploadAck
import kotlinx.serialization.Serializable

internal val nightTypes = setOf("sleep_session", "hrv_rmssd", "resting_heart_rate")

/** Counts wire items, including individual HR points. A stale replay or a deletion
 * fence is a terminal disposition, but neither is an accepted sample. */
@Serializable
internal data class IngestCounts(
    val accepted: Long = 0,
    val stale: Long = 0,
    val tombstoned: Long = 0,
    val ignoredWorkouts: Long = 0,
    val invalid: Long = 0,
    val outsideGrant: Long = 0,
) {
    operator fun plus(other: IngestCounts) = IngestCounts(
        accepted + other.accepted, stale + other.stale, tombstoned + other.tombstoned,
        ignoredWorkouts + other.ignoredWorkouts, invalid + other.invalid, outsideGrant + other.outsideGrant,
    )
}

internal class InvalidHealthRecords(val count: Int) : IllegalArgumentException("Invalid Health Connect items: $count")

internal fun HealthConnectVaultSyncBatch.byType(): Map<String, HealthConnectVaultSyncBatch> {
    val result = linkedMapOf<String, HealthConnectVaultSyncBatch>()
    val empty = HealthConnectVaultSyncBatch(capturedAtIso = capturedAtIso, historyLimited = historyLimited)
    if (rawSleepSessions.isNotEmpty()) result["sleep_session"] = empty.copy(rawSleepSessions = rawSleepSessions)
    if (rawHrvSamples.isNotEmpty()) result["hrv_rmssd"] = empty.copy(rawHrvSamples = rawHrvSamples)
    if (rawRhrSamples.isNotEmpty()) result["resting_heart_rate"] = empty.copy(rawRhrSamples = rawRhrSamples)
    if (rawWorkouts.isNotEmpty()) result["exercise_session"] = empty.copy(rawWorkouts = rawWorkouts)
    if (rawHrSamples.isNotEmpty()) result["heart_rate"] = empty.copy(rawHrSamples = rawHrSamples)
    rawVitalSamples.groupBy { it.metric }.forEach { (key, rows) -> result[key] = empty.copy(rawVitalSamples = rows) }
    rawBodySamples.groupBy { if (it.metric.startsWith("blood_pressure_")) "blood_pressure" else it.metric }
        .forEach { (key, rows) -> result[key] = empty.copy(rawBodySamples = rows) }
    rawActivitySamples.groupBy { it.metricType }.forEach { (key, rows) -> result[key] = empty.copy(rawActivitySamples = rows) }
    tombstones.groupBy { it.recordTypeKey }.forEach { (key, rows) ->
        result[key] = (result[key] ?: empty).copy(tombstones = rows)
    }
    return result
}

// Both upload paths submit one type per part. Check the family as well as the
// balance so an unrelated accepted count can never advance a token.
internal fun VaultHealthUploadAck.verifiedFor(batch: HealthConnectVaultSyncBatch): IngestCounts {
    val expected = intArrayOf(
        batch.rawSleepSessions.size, batch.rawHrvSamples.size, batch.rawRhrSamples.size,
        batch.rawHrSamples.sumOf { it.samples.size.coerceAtLeast(1) },
        batch.rawVitalSamples.size, batch.rawBodySamples.size, batch.rawActivitySamples.size,
    )
    var workouts = batch.rawWorkouts.size
    for (item in batch.tombstones) {
        val index = when (item.recordTypeKey) {
            "sleep_session", "sleep" -> 0
            "hrv_rmssd", "hrv" -> 1
            "resting_heart_rate", "rhr" -> 2
            "heart_rate" -> 3
            "respiratory_rate", "oxygen_saturation", "skin_temperature", "body_temperature", "vo2_max" -> 4
            "weight", "body_mass", "body_fat", "body_fat_percentage", "lean_body_mass", "blood_pressure" -> 5
            "exercise_session" -> {
                workouts++
                continue
            }
            else -> 6
        }
        expected[index]++
    }
    val actual = intArrayOf(acceptedSleep, acceptedHrv, acceptedRhr, acceptedHeartRate,
        acceptedVitals, acceptedBody, acceptedActivity)
    val accepted = actual.sumOf { it.toLong() }
    require(readOnlyHealth && vaultRevision >= 0 && actual.indices.all { actual[it] in 0..expected[it] } &&
        ignoredStale >= 0 && blockedTombstoned >= 0 &&
        accepted + ignoredStale + blockedTombstoned == expected.sum().toLong() &&
        acceptedWorkouts in 0..workouts && ignoredWorkouts == workouts - acceptedWorkouts
    ) { "Unbalanced Vault health receipt" }
    return IngestCounts(accepted + acceptedWorkouts, ignoredStale.toLong(), blockedTombstoned.toLong(),
        ignoredWorkouts.toLong())
}

package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HistoryCheckpoint
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class HistoryWorkout(
    val id: String,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("duration_ms") val durationMs: Long,
    val title: String? = null,
    val subtype: String = "workout",
    @SerialName("primary_source_label") val source: String = "",
    @SerialName("possible_duplicate") val possibleDuplicate: Boolean = false,
    @SerialName("distance_meters") val distance: WorkoutValue? = null,
    @SerialName("active_energy_kcal") val energy: WorkoutValue? = null,
)

@Serializable
internal data class WorkoutValue(val value: Double)

@Serializable
internal data class MergedDay(
    val date: String,
    val summary: VaultTrendDay?,
    val sleep: CanonicalSleepDayDetail?,
    val workouts: List<HistoryWorkout>,
)

/** Separate small checkpoints from the timeline. The device and pinned key are authenticated
 * as associated data, never stored in a file name. No plaintext fallback or raw sample cache. */
internal class HistoryCache(
    private val directory: File,
    private val backend: KeystoreAeadBackend = AndroidKeystoreAesGcmBackend("hearthfit.merged-history.v1"),
) {
    private val json = Json { allowStructuredMapKeys = true }
    private val cursors = File(directory, "cursors.bin")
    init { File(directory, "timeline.bin").delete() }

    private fun aad(file: File, identity: String) = "history-v1/${file.name}/$identity".encodeToByteArray()

    private inline fun <reified T> read(file: File, identity: String): T? {
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<T>(backend.decrypt(file.readBytes(), aad(file, identity)).decodeToString())
        }.getOrNull()
    }

    private inline fun <reified T> write(file: File, identity: String, value: T) {
        val bytes = backend.encrypt(json.encodeToString(value).encodeToByteArray(), aad(file, identity))
        writeAtomicOwnerOnly(file, bytes)
    }

    fun checkpoint(identity: String) = read<HistoryCheckpoint>(cursors, identity) ?: HistoryCheckpoint()
    fun save(identity: String, data: HistoryCheckpoint) = write(cursors, identity, data)

    fun clear() {
        if (directory.exists()) {
            directory.deleteRecursively()
            runCatching { backend.deleteKey() }
        }
    }
}

internal fun ReplicaView.timeline(): List<MergedDay> {
    val training = workouts.groupBy { java.time.LocalDate.parse(it.data.date) }
    return (days.keys + training.keys).sortedDescending().map { date ->
        val d = days[date]
        MergedDay(date.toString(), d?.trend(), d?.sleep?.detail(date.toString(), zone),
            training[date].orEmpty().map { item ->
                val w = item.data
                HistoryWorkout(item.id, w.start_ms, w.active_ms, w.title, w.subtype, item.label,
                    distance = w.distance_mm?.let { WorkoutValue(it / 1000.0) },
                    energy = w.active_energy_mkcal?.let { WorkoutValue(it / 1000.0) })
            })
    }
}

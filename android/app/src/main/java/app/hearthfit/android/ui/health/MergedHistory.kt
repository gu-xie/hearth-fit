package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HistoryCheckpoint
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val VAULT_FEED_PATH = "/api/v1/sync/canonical/feed"

@Serializable
internal data class HistoryFeed(
    @SerialName("vault_revision") val revision: Long,
    @SerialName("read_only_health") val readOnlyHealth: Boolean,
    @SerialName("canonical_workouts") val workouts: List<HistoryWorkout>,
    // Earlier Vaults omit this field. Never infer the beginning from workouts or an empty range.
    @SerialName("earliest_history_date") val earliest: String? = "1970-01-01",
)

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

@Serializable
internal data class MergedHistory(
    val revision: Long = -1,
    val through: String = "",
    val goal: Int = 0,
    val zone: String = "",
    val nextThrough: String? = null,
    val syncedAtMs: Long? = null,
    val days: List<MergedDay> = emptyList(),
)

/** The feed contains all canonical winners. Only trends and sleep are range-scoped.
 * Replace whole days (including removals), retaining older cached pages while offline. */
internal suspend fun VaultHealthUploadClient.readMergedHistory(
    cached: MergedHistory,
    today: LocalDate,
    goal: Int,
    zone: ZoneId,
    awaitScreen: suspend () -> Unit = {},
    recentOnly: Boolean = false,
    save: (MergedHistory) -> Unit,
) {
    val feed = historyFeed(today)
    val workouts = feed.workouts.distinctBy { it.id }.groupBy {
        Instant.ofEpochMilli(it.startMs).atZone(zone).toLocalDate()
    }
    val first = listOfNotNull(feed.earliest?.let(LocalDate::parse), workouts.keys.minOrNull(), today).min()
    val same = cached.syncedAtMs != null && cached.revision == feed.revision && cached.through == today.toString() &&
        cached.goal == goal && cached.zone == zone.id
    if (same && (recentOnly || cached.nextThrough == null)) return
    var through = if (same) LocalDate.parse(cached.nextThrough) else today
    val days = cached.days.associateBy { LocalDate.parse(it.date) }.toMutableMap()
    days.keys.retainAll { it in first..today }
    while (through >= first) {
        awaitScreen()
        val from = maxOf(first, through.minusDays(89))
        val trends = historyTrends(from, through, goal)
        val sleep = fetchSleepDetail(from, through, goal).getOrThrow()
        require(sleep.readOnlyHealth && sleep.from == from.toString() && sleep.through == through.toString())
        val sessions = sleep.days.associateBy { LocalDate.parse(it.date) }
        var date = from
        while (date <= through) {
            val summary = trends[date]
            val night = sessions[date]?.takeIf { it.mainSleep != null || it.naps.isNotEmpty() }
            val training = workouts[date].orEmpty().sortedByDescending { it.startMs }
            if (summary == null && night == null && training.isEmpty()) {
                days.remove(date)
            } else {
                days[date] = MergedDay(date.toString(), summary, night, training)
            }
            date = date.plusDays(1)
        }
        through = from.minusDays(1)
        save(MergedHistory(
            revision = feed.revision,
            syncedAtMs = System.currentTimeMillis(),
            through = today.toString(),
            goal = goal,
            zone = zone.id,
            nextThrough = through.takeIf { it >= first }?.toString(),
            days = days.values.sortedByDescending { it.date },
        ))
        if (recentOnly) return
    }
}

/** Separate small checkpoints from the timeline. The device and pinned key are authenticated
 * as associated data, never stored in a file name. No plaintext fallback or raw sample cache. */
internal class HistoryCache(
    private val directory: File,
    private val backend: KeystoreAeadBackend = AndroidKeystoreAesGcmBackend("hearthfit.merged-history.v1"),
) {
    private val json = Json { allowStructuredMapKeys = true }
    private val cursors = File(directory, "cursors.bin")
    private val timeline = File(directory, "timeline.bin")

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
    fun timeline(identity: String) = read<MergedHistory>(timeline, identity) ?: MergedHistory()
    fun save(identity: String, data: HistoryCheckpoint) = write(cursors, identity, data)
    fun save(identity: String, data: MergedHistory) = write(timeline, identity, data)

    fun clear() {
        if (directory.exists()) {
            directory.deleteRecursively()
            runCatching { backend.deleteKey() }
        }
    }
}

package app.hearthfit.android.platform

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Independent of the local 120-day store and its change tokens. The snapshot end and
 * change token are fixed before the first read so edits during a long scan are replayed. */
@Serializable
internal data class HistoryCursor(
    val startMs: Long,
    val endMs: Long,
    val firstDay: Long,
    val coveredBefore: Long,
    val changes: String,
    val page: String? = null,
    val scanned: Boolean = false,
    val acknowledgedParts: Set<String> = emptySet(),
)

@Serializable
internal data class HistoryCheckpoint(
    val limited: Boolean = false,
    val cursors: Map<String, HistoryCursor> = emptyMap(),
)

@Serializable
internal data class HistoryProgress(val completed: Int, val total: Int, val finished: Boolean)

internal data class HistoryPage(
    val batch: HealthConnectVaultSyncBatch,
    val next: HistoryCursor,
    val hasMore: Boolean,
)

internal interface HealthHistorySource {
    suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant): HistoryCursor
    /** A null page means the provider expired this cursor. Only this type needs replay. */
    suspend fun read(type: HealthConnectReadTypeSpec, cursor: HistoryCursor, limited: Boolean): HistoryPage?
}

internal fun historyTypes(granted: Set<String>, support: HealthConnectFeatureSupport) =
    HealthConnectReadSet.SHIP_LIST_TYPES.filter {
        it.permission in granted && it.isFeatureAvailable(support) &&
            !it.requiresForegroundConsent && it.recordClass != null &&
            // Step cadence is a local derivative, outside the canonical read-set contract.
            it.typeKey != "steps_cadence"
    }

/** Oldest first, advancing the least covered type so progress counts whole days across types. */
internal class HealthHistorySync(
    private val source: HealthHistorySource,
    private val allowed: () -> Boolean,
    private val persist: (HistoryCheckpoint) -> Unit,
    private val upload: suspend (HealthConnectVaultSyncBatch) -> Unit,
    private val progress: suspend (HistoryProgress) -> Unit,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val awaitScreen: suspend () -> Unit = {},
    private val onWindow: (completed: Int, total: Int, type: String?) -> Unit = { _, _, _ -> },
) {
    suspend fun run(
        saved: HistoryCheckpoint,
        types: List<HealthConnectReadTypeSpec>,
        limited: Boolean,
        now: Instant,
    ) {
        if (!allowed()) return
        if (types.isEmpty()) {
            if (saved.cursors.isNotEmpty()) persist(HistoryCheckpoint(limited))
            return
        }
        val window = computeReadWindow(Instant.EPOCH, now, !limited)
        val cursors = saved.cursors.filterKeys { key -> types.any { it.typeKey == key } }
            .takeIf { saved.limited == limited }.orEmpty().toMutableMap()

        suspend fun guard() {
            currentCoroutineContext().ensureActive()
            check(allowed()) { "Health upload consent changed" }
        }

        suspend fun save(key: String, cursor: HistoryCursor) {
            guard()
            cursors[key] = cursor
            persist(HistoryCheckpoint(limited, cursors.toMap()))
        }

        suspend fun begin(type: HealthConnectReadTypeSpec) {
            awaitScreen()
            guard()
            save(type.typeKey, source.begin(type, window.effectiveStart, now))
        }

        for (type in types) if (type.typeKey !in cursors) begin(type)
        // Each initial snapshot and each per-type delta is one bounded read window.
        var snapshots = cursors.values.count { !it.scanned }
        val drained = mutableSetOf<String>()
        var last: HistoryProgress? = null
        while (true) {
            awaitScreen()
            guard()
            val start = cursors.values.minOf { it.firstDay }
            val end = cursors.values.maxOf { Instant.ofEpochMilli(it.endMs).atZone(zone).toLocalDate().toEpochDay() }
            val total = (end - start + 1).coerceAtLeast(1).toInt()
            val pending = types.filter { !cursors.getValue(it.typeKey).scanned }
            val through = pending.minOfOrNull { cursors.getValue(it.typeKey).coveredBefore }
            val completed = through?.let { (it - start).toInt().coerceIn(0, total - 1) } ?: total
            val next = HistoryProgress(completed, total, through == null)
            if (next != last && (through != null || drained.size == types.size)) {
                progress(next)
                last = next
            }
            val type = pending.minByOrNull { cursors.getValue(it.typeKey).coveredBefore }
                ?: types.firstOrNull { it.typeKey !in drained } ?: break
            onWindow(snapshots - pending.size + drained.size, snapshots + types.size, type.typeKey)
            val key = type.typeKey
            var cursor = cursors.getValue(key)
            awaitScreen()
            guard()
            val page = source.read(type, cursor, limited)
            if (page == null) {
                begin(type)
                if (cursor.scanned && !cursors.getValue(key).scanned) snapshots++
                continue
            }
            val parts = page.batch.uploadParts().iterator()
            while (parts.hasNext()) {
                awaitScreen()
                guard()
                val part = parts.next()
                val more = parts.hasNext()
                // On a provider page change, replay changed parts instead of skipping by index.
                val id = if (more) part.contentId() else null
                if (id != null && id in cursor.acknowledgedParts) continue
                upload(part)
                if (id != null) {
                    cursor = cursor.copy(acknowledgedParts = cursor.acknowledgedParts + id)
                    save(key, cursor)
                }
            }
            save(key, page.next.copy(acknowledgedParts = emptySet()))
            if (cursor.scanned && !page.hasMore) drained.add(key)
        }
        onWindow(snapshots + types.size, snapshots + types.size, null)
    }
}

private fun HealthConnectVaultSyncBatch.contentId(): String {
    val bytes = Json.encodeToString(copy(capturedAtIso = "")).encodeToByteArray()
    return java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
}

// One HC record can expand to thousands of wire samples. Bound those as well as record counts.
internal fun HealthConnectVaultSyncBatch.uploadParts(limit: Int = 400): Sequence<HealthConnectVaultSyncBatch> = sequence {
    val empty = HealthConnectVaultSyncBatch(capturedAtIso = capturedAtIso, historyLimited = historyLimited)
    rawWorkouts.asSequence().chunked(limit).forEach { yield(empty.copy(rawWorkouts = it)) }
    rawSleepSessions.asSequence().chunked(40).forEach { yield(empty.copy(rawSleepSessions = it)) }
    rawHrvSamples.asSequence().chunked(limit).forEach { yield(empty.copy(rawHrvSamples = it)) }
    rawRhrSamples.asSequence().chunked(limit).forEach { yield(empty.copy(rawRhrSamples = it)) }
    rawVitalSamples.asSequence().chunked(limit).forEach { yield(empty.copy(rawVitalSamples = it)) }
    rawBodySamples.asSequence().chunked(limit).forEach { yield(empty.copy(rawBodySamples = it)) }
    rawActivitySamples.asSequence().chunked(limit).forEach { yield(empty.copy(rawActivitySamples = it)) }
    val rows = mutableListOf<RawHrSampleDto>()
    var size = 0
    for (hr in rawHrSamples) {
        var offset = 0
        while (offset < hr.samples.size) {
            val end = minOf(offset + limit - size, hr.samples.size)
            rows.add(hr.copy(samples = hr.samples.subList(offset, end)))
            size += end - offset
            offset = end
            if (size == limit) {
                yield(empty.copy(rawHrSamples = rows.toList()))
                size = 0
                rows.clear()
            }
        }
    }
    if (rows.isNotEmpty()) yield(empty.copy(rawHrSamples = rows))
    tombstones.asSequence().chunked(limit).forEach { yield(empty.copy(tombstones = it)) }
}

// Offline data can predate the current grant. Apply the same boundary to the existing
// pending queue without marking excluded records as uploaded.
internal fun HealthConnectVaultSyncBatch.permittedHistory(
    granted: Set<String>,
    support: HealthConnectFeatureSupport,
    now: Instant = Instant.now(),
): HealthConnectVaultSyncBatch {
    val keys = historyTypes(granted, support).map { it.typeKey }.toSet()
    val limited = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
    val floor = now.minusSeconds(30L * 86400)
    fun allowed(key: String, time: String) = key in keys &&
        (!limited || runCatching { Instant.parse(time) >= floor }.getOrDefault(false))

    return copy(
        historyLimited = limited,
        rawWorkouts = rawWorkouts.filter { allowed("exercise_session", it.startTimeIso) },
        rawSleepSessions = rawSleepSessions.filter { allowed("sleep_session", it.startTimeIso) },
        rawHrvSamples = rawHrvSamples.filter { allowed("hrv_rmssd", it.recordedAtIso) },
        rawRhrSamples = rawRhrSamples.filter { allowed("resting_heart_rate", it.recordedAtIso) },
        rawHrSamples = rawHrSamples.filter { allowed("heart_rate", it.startTimeIso) },
        rawActivitySamples = rawActivitySamples.filter { allowed(it.metricType, it.startTimeIso) },
        rawVitalSamples = rawVitalSamples.filter { allowed(it.metric, it.startTimeIso) },
        rawBodySamples = rawBodySamples.filter {
            val key = if (it.metric.startsWith("blood_pressure_")) "blood_pressure" else it.metric
            allowed(key, it.recordedAtIso)
        },
        tombstones = tombstones.filter { it.recordTypeKey in keys },
    )
}

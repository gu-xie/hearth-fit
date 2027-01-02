package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.VaultHealthUploadAck
import app.hearthfit.android.ui.health.VaultSyncRevokedException
import app.hearthfit.android.ui.health.validRecords
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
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
    val deltaParts: Set<String> = emptySet(),
    val counts: IngestCounts = IngestCounts(),
    val reconciled: Boolean = false,
    val olderStartMs: Long? = null,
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
    val excluded: IngestCounts = IngestCounts(),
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

/** A change token and a snapshot page are independent positions, even within
 * the same type. Persist a receipt and its position in one atomic replacement. */
internal class HealthHistorySync(
    private val source: HealthHistorySource,
    private val allowed: () -> Boolean,
    private val persist: (HistoryCheckpoint) -> Unit,
    private val upload: suspend (HealthConnectVaultSyncBatch) -> VaultHealthUploadAck,
    private val progress: suspend (HistoryProgress) -> Unit,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val awaitScreen: suspend () -> Unit = {},
    private val onWindow: (completed: Int, total: Int, type: String?) -> Unit = { _, _, _ -> },
    private val onFailure: (String, Exception) -> Unit = { _, _ -> },
    private val recentReady: suspend () -> Unit = {},
    private val refreshRequested: () -> Boolean = { false },
) {
    suspend fun run(
        saved: HistoryCheckpoint,
        types: List<HealthConnectReadTypeSpec>,
        limited: Boolean,
        now: Instant,
    ) {
        if (!allowed()) return
        val (nights, others) = types.partition { it.typeKey in nightTypes }
        val ordered = nights + others
        val keys = types.map { it.typeKey }.toSet()
        val start = computeReadWindow(Instant.EPOCH, now, !limited).effectiveStart
        val cursors = saved.cursors.filterKeys { it in keys }
            .takeIf { saved.limited == limited }.orEmpty().toMutableMap()
        val failed = mutableMapOf<String, Exception>()
        val restarted = mutableSetOf<Pair<String, Boolean>>()

        suspend fun guard() {
            currentCoroutineContext().ensureActive()
            check(allowed()) { "Health upload consent changed" }
        }

        suspend fun save(key: String, cursor: HistoryCursor) {
            guard()
            persist(HistoryCheckpoint(limited, cursors + (key to cursor)))
            cursors[key] = cursor
        }

        if (saved.cursors.keys != cursors.keys) persist(HistoryCheckpoint(limited, cursors.toMap()))
        if (ordered.isEmpty()) return

        suspend fun independently(type: HealthConnectReadTypeSpec, work: suspend () -> Unit) {
            if (type.typeKey in failed) return
            awaitScreen()
            guard()
            try {
                work()
            } catch (error: Exception) {
                if (error is CancellationException || error is VaultSyncRevokedException) throw error
                guard()
                failed[type.typeKey] = error
                onFailure(type.typeKey, error)
            }
        }

        suspend fun begin(type: HealthConnectReadTypeSpec, old: HistoryCursor? = null) {
            awaitScreen()
            guard()
            val fresh = source.begin(type, start, now)
            val repair = type.typeKey in nightTypes && !fresh.scanned
            // Older builds could advance past missing records. Reconcile the whole
            // grant once, putting the ordinary 30-day window ahead of older pages.
            val boundary = computeReadWindow(Instant.EPOCH, now, false).effectiveStart.toEpochMilli()
            save(type.typeKey, fresh.copy(
                changes = old?.changes ?: fresh.changes, // keep outstanding deletions on upgrade
                startMs = if (repair) maxOf(boundary, fresh.startMs) else fresh.startMs,
                olderStartMs = if (repair) fresh.startMs else null,
                reconciled = true,
                counts = cursors[type.typeKey]?.counts ?: IngestCounts(),
            ))
        }

        suspend fun transfer(type: HealthConnectReadTypeSpec, delta: Boolean): Boolean {
            val key = type.typeKey
            var cursor = cursors.getValue(key)
            val request = if (delta) cursor.copy(scanned = true, page = null) else cursor
            val page = source.read(type, request, limited)
            if (page == null) {
                check(restarted.add(key to delta)) { "Provider cursor expired again" }
                if (delta) begin(type)
                else save(key, cursor.copy(page = null, acknowledgedParts = emptySet()))
                return !delta
            }
            var counts = page.excluded
            val batch = page.batch.validRecords { counts = counts.copy(invalid = counts.invalid + it) }
            val parts = batch.uploadParts().iterator()
            while (parts.hasNext()) {
                awaitScreen()
                guard()
                val part = parts.next()
                val id = if (parts.hasNext()) part.contentId() else null
                val sent = if (delta) cursor.deltaParts else cursor.acknowledgedParts
                if (id != null && id in sent) continue
                val receipt = upload(part).verifiedFor(part)
                cursor = cursor.copy(counts = cursor.counts + receipt)
                if (id != null) {
                    cursor = if (delta) cursor.copy(deltaParts = sent + id)
                        else cursor.copy(acknowledgedParts = sent + id)
                    save(key, cursor)
                }
            }
            val next = when {
                delta -> cursor.copy(changes = page.next.changes, deltaParts = emptySet())
                !page.hasMore && cursor.olderStartMs != null -> {
                    val older = requireNotNull(cursor.olderStartMs)
                    cursor.copy(startMs = older, endMs = cursor.startMs, olderStartMs = null, coveredBefore = cursor.firstDay,
                        page = null, scanned = older >= cursor.startMs, acknowledgedParts = emptySet())
                }
                else -> page.next.copy(acknowledgedParts = emptySet())
            }
            save(key, next.copy(counts = cursor.counts + counts))
            return page.hasMore
        }

        // One change page per turn prevents a long stream from starving a
        // sibling. Each stream stops only at the provider's end or its own failure.
        suspend fun drain(group: List<HealthConnectReadTypeSpec>) {
            val remaining = ArrayDeque(group)
            while (remaining.isNotEmpty()) {
                val type = remaining.removeFirst()
                independently(type) {
                    val previous = cursors[type.typeKey]
                    if (previous == null || (type.typeKey in nightTypes && !previous.reconciled)) begin(type, previous)
                    if (transfer(type, delta = true)) remaining.addLast(type)
                }
            }
        }

        suspend fun recent() {
            drain(nights)
            for (type in nights) independently(type) {
                while (cursors.getValue(type.typeKey).olderStartMs != null) {
                    awaitScreen()
                    guard()
                    transfer(type, delta = false)
                }
            }
            if (failed.isEmpty() && nights.isNotEmpty()) recentReady()
            drain(others)
            if (failed.isEmpty() && nights.isEmpty()) recentReady()
        }
        recent()

        val snapshots = cursors.values.count { !it.scanned }
        val windows = snapshots + types.size
        var last: HistoryProgress? = null
        suspend fun report(finished: Boolean) {
            if (cursors.isEmpty() || failed.isNotEmpty()) return
            val first = cursors.values.minOf { it.firstDay }
            val total = (now.atZone(zone).toLocalDate().toEpochDay() - first + 1).toInt().coerceAtLeast(1)
            val through = cursors.values.filterNot { it.scanned }.minOfOrNull { it.coveredBefore }
            val done = if (finished) total else ((through ?: first) - first).toInt().coerceIn(0, total - 1)
            val next = HistoryProgress(done, total, finished)
            if (next != last) progress(next)
            last = next
        }

        // Round-robin snapshot pages. A foreground or incremental notification
        // preempts backfill at the next page boundary without discarding its position.
        while (true) {
            var pending = false
            for (type in ordered) {
                if (refreshRequested()) recent()
                val key = type.typeKey
                if (key in failed || cursors.getValue(key).scanned) continue
                report(false)
                onWindow(snapshots - cursors.values.count { !it.scanned }, windows, key)
                independently(type) { transfer(type, delta = false) }
                pending = true
            }
            if (!pending) break
        }

        // Capture edits made during a scan, including deletion-only pages.
        if (snapshots > 0 || restarted.isNotEmpty()) drain(ordered)
        failed.values.firstOrNull()?.let { throw it }
        check(cursors.values.all { it.scanned }) { "Health Connect snapshot requires reconciliation" }
        report(true)
        onWindow(windows, windows, null)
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
        if (hr.samples.isEmpty()) {
            require(hr.deleted)
            yield(empty.copy(rawHrSamples = listOf(hr)))
        }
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

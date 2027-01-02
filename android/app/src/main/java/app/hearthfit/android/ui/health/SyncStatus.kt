package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.IngestCounts
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

internal const val QUIET_MS = 900_000L

internal fun Long.grouped() = String.format(Locale.US, "%,d", this)

internal fun syncAge(elapsedMs: Long): String? = when {
    elapsedMs < QUIET_MS -> null
    elapsedMs < 3_600_000 -> SyncCopy.minutes((elapsedMs / 60_000).toString())
    elapsedMs < 86_400_000 -> SyncCopy.hours((elapsedMs / 3_600_000).toString())
    else -> SyncCopy.days((elapsedMs / 86_400_000).toString())
}

internal data class SyncFailure(
    val since: Long,
    val vault: Boolean,
    val retries: Int,
    val lastAttempt: Long = since,
    val recentRead: Boolean = false,
) {
    fun visible(now: Long) = recentRead || now - since >= QUIET_MS
    val title get() = if (vault) SyncCopy.vault else SyncCopy.relay
}

internal fun SyncFailure?.failed(error: Throwable, now: Long) =
    SyncFailure(this?.since ?: now, error is VaultOfflineException, (this?.retries ?: 0) + 1, now)

internal data class Acknowledgement(val time: Long, val count: Int)

// A window is a type's bounded historical read or its subsequent change-token drain.
// The hub still receives its existing day coverage. Don't infer outstanding uploads from it.
internal data class SyncRun(
    val started: Long,
    val completed: Int = 0,
    val total: Int = 0,
    val records: Long = 0,
    val recent: List<Acknowledgement> = emptyList(),
    val activeType: String? = null,
    val indexingSince: Long? = null,
    val manual: Boolean = false,
) {
    val percent get() = if (total == 0) 0 else (100L * completed / total).toInt().coerceIn(0, 100)

    fun acknowledged(count: Int, now: Long) = copy(
        records = records + count,
        recent = recent.dropWhile { it.time <= now - 10_000 } + Acknowledgement(now, count),
    )

    fun line(now: Long, retrying: Boolean): String {
        if (!retrying && percent >= 99 && indexingSince != null && now - indexingSince in 0 until 10_000) {
            return SyncCopy.finishing
        }
        val elapsed = (now - started).coerceAtLeast(0)
        val rate = if (elapsed < 5_000) SyncCopy.missing else {
            val count = recent.sumOf { if (it.time > now - 10_000) it.count else 0 }
            (count * 1000.0 / elapsed.coerceAtMost(10_000)).roundToInt().toString()
        }
        val seconds = if (completed <= 0 || elapsed < 5_000 || completed >= total) null
            else elapsed / 1000.0 * (total - completed) / completed
        val line = if (seconds == null) SyncCopy.estimating(records.grouped(), percent.toString(), rate)
        else {
            val eta = if (seconds <= 5400) SyncCopy.minutes((seconds / 60).roundToInt().coerceAtLeast(1).toString())
                else SyncCopy.hours((seconds / 3600).roundToInt().toString())
            SyncCopy.progress(records.grouped(), percent.toString(), rate, eta)
        }
        return if (manual) SyncCopy.refreshing(line) else line
    }
}

internal data class RefreshResult(val at: Long, val records: Long?) {
    val label get() = when (records) {
        null -> SyncCopy.refreshFailed
        0L -> SyncCopy.refreshedEmpty
        else -> SyncCopy.refreshed(records.grouped())
    }
}

internal data class SyncStatus(
    val title: String = SyncCopy.upToDate,
    val detail: String? = null,
    val chip: String? = null,
    val fraction: Float? = null,
    val caution: Boolean = false,
    val diagnostics: String? = null,
    val activeType: String? = null,
    val queuedTypes: Set<String> = emptySet(),
    val savedChoices: Set<String> = emptySet(),
)

internal fun syncStatus(
    history: HistoryState,
    now: Long,
    trainingSuccess: Instant? = null,
    trainingFailure: SyncFailure? = null,
    queued: Boolean = false,
    latestEdit: Boolean = false,
    savedChoices: Set<String> = emptySet(),
): SyncStatus {
    val failed = history.failedTypes + history.readErrors + (if (history.paused) history.queuedTypes else emptySet())
    val totals = history.receipts.values.fold(IngestCounts()) { sum, row -> sum + row }
    val invalid = maxOf(history.localInvalid.toLong(), totals.invalid, history.pendingInvalid.toLong())
    val accounting = if (history.receipts.isEmpty() && history.outsideGrant == 0) null else
        "Accepted ${totals.accepted} · Stale ${totals.stale} · Blocked by deletion ${totals.tombstoned}" +
            " · Other workouts ignored ${totals.ignoredWorkouts} · Outside permission ${totals.outsideGrant}" +
            " · Local only ${history.outsideGrant}"
    if (failed.isNotEmpty() || invalid > 0) {
        val detail = listOfNotNull(
            when (failed.size) {
                0 -> null
                1 -> "Couldn’t sync one Health Connect type."
                else -> "Couldn’t sync ${failed.size} Health Connect types."
            },
            when (invalid) {
                0L -> null
                1L -> "Skipped one invalid record."
                else -> "Skipped $invalid invalid records."
            },
        ).joinToString(" ")
        return SyncStatus("Health sync incomplete", detail, "Health sync incomplete", caution = true,
            diagnostics = accounting, queuedTypes = failed)
    }
    val success = listOfNotNull(history.successAtMs ?: history.syncedAtMs, trainingSuccess?.toEpochMilli()).maxOrNull()
    // A completed upload or a successful training sync cannot confirm the timeline was read.
    val failure = history.failure?.takeIf { it.recentRead } ?: listOfNotNull(history.failure, trainingFailure)
        .filter { success == null || it.lastAttempt >= success }
        .map { if (success == null || it.since >= success) it else it.copy(since = success) }
        .minByOrNull { it.since }
    // A short failed pass must not turn into a visible long-running sync during backoff.
    val run = history.run?.takeIf {
        it.manual || history.failure == null || history.failure.since - it.started >= 3000
    }
    val displayTime = if (run?.manual == true) now else history.failure?.since ?: now
    val pendingTypes = if (failure != null && !failure.visible(now)) emptySet() else history.queuedTypes
    val result = history.result?.takeIf { now - it.at < 4000 && failure?.recentRead != true }
    val age = success?.let { syncAge(now - it) }
    val shown = when {
        failure?.visible(now) == true -> SyncStatus(
            failure.title, if (failure.vault) SyncCopy.vaultDetail else SyncCopy.relayDetail,
            failure.title, caution = true,
        )
        history.background && run != null -> SyncStatus(SyncCopy.background, SyncCopy.backgroundDetail, SyncCopy.background)
        run != null && (run.manual || displayTime - run.started >= 3000) -> {
            val preparing = run.total == 0 && !run.manual
            SyncStatus(
                if (preparing) SyncCopy.preparing else SyncCopy.syncingTitle,
                if (preparing) null else run.line(displayTime, failure != null),
                if (displayTime - run.started >= 3000) SyncCopy.syncing else null,
                if (preparing) null else run.percent / 100f,
                activeType = run.activeType,
            )
        }
        queued || savedChoices.isNotEmpty() || pendingTypes.isNotEmpty() ->
            SyncStatus(SyncCopy.waiting, SyncCopy.waitingDetail, SyncCopy.waiting)
        age != null -> SyncStatus(SyncCopy.lastSynced(age), chip = SyncCopy.lastSynced(age))
        else -> SyncStatus()
    }
    val diagnostics = listOfNotNull(
        failure?.takeIf { it.visible(now) }?.let { "${it.title} · Retries: ${it.retries}" },
        if (run == null) null else if (run.indexingSince != null) "Indexing" else "Health history",
        SyncCopy.latestEdit.takeIf { latestEdit },
        accounting,
    ).joinToString("\n").ifEmpty { null }
    return shown.copy(
        title = result?.label ?: shown.title,
        detail = when {
            result == null -> shown.detail
            result.records == null -> SyncCopy.relayDetail
            else -> null
        },
        caution = if (result == null) shown.caution else result.records == null,
        fraction = shown.fraction.takeIf { result == null },
        diagnostics = diagnostics, queuedTypes = pendingTypes, savedChoices = savedChoices,
    )
}

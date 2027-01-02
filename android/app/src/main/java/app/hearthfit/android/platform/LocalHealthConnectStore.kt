package app.hearthfit.android.platform

import android.content.Context
import app.hearthfit.android.ui.health.CachedSleep
import app.hearthfit.android.ui.health.DEFAULT_SLEEP_GOAL
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.Night
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultSyncRevokedException
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.health.validRecords
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val LOCAL_HEALTH_STORE_SCHEMA_VERSION = 1
private const val LOCAL_HEALTH_RETENTION_DAYS = 120L
private const val BASELINE_WINDOW_DAYS = 28L
private const val BASELINE_MIN_DAYS = 7

/**
 * Separates unpaired local Health Connect read consent from Mac Vault upload consent
 * (spec §7.2, §9 criterion 20).
 */
@Serializable
internal data class LocalHealthUploadConsent(
    @SerialName("local_read_enabled") val localReadEnabled: Boolean = false,
    @SerialName("offline_only_no_upload") val offlineOnlyNoUpload: Boolean = false,
    @SerialName("consented_vault_pubkey_hex") val consentedVaultPubkeyHex: String? = null,
    @SerialName("pending_account_vault_upload") val pendingAccountVaultUpload: Boolean = false,
    @SerialName("expected_account_vault_pubkey_hex") val expectedAccountVaultPubkeyHex: String? = null,
) {
    fun allowsUpload(vaultPubkeyHex: String): Boolean {
        if (!localReadEnabled || offlineOnlyNoUpload) return false
        val normalized = vaultPubkeyHex.trim().lowercase()
        if (normalized.isEmpty()) return false
        val consented = consentedVaultPubkeyHex?.trim()?.lowercase()
        if (pendingAccountVaultUpload) {
            val expected = expectedAccountVaultPubkeyHex?.trim()?.lowercase()
            return expected.isNullOrEmpty() || expected == normalized
        }
        return consented == normalized
    }

    fun resolvingForApprovedPairing(vaultPubkeyHex: String): LocalHealthUploadConsent {
        val normalized = vaultPubkeyHex.trim().lowercase()
        if (normalized.isEmpty() || !pendingAccountVaultUpload) return this
        val expected = expectedAccountVaultPubkeyHex?.trim()?.lowercase()
        if (!expected.isNullOrEmpty() && expected != normalized) {
            // Primary vault changed before upload: require explicit re-consent.
            return copy(
                offlineOnlyNoUpload = true,
                pendingAccountVaultUpload = false,
                expectedAccountVaultPubkeyHex = null,
            )
        }
        return copy(
            offlineOnlyNoUpload = false,
            consentedVaultPubkeyHex = normalized,
            pendingAccountVaultUpload = false,
            expectedAccountVaultPubkeyHex = null,
        )
    }
}

@Serializable
internal data class LocalHealthVaultProgress(
    @SerialName("uploaded_sleep_ids") val uploadedSleepIds: Set<String> = emptySet(),
    @SerialName("uploaded_hrv_ids") val uploadedHrvIds: Set<String> = emptySet(),
    @SerialName("uploaded_rhr_ids") val uploadedRhrIds: Set<String> = emptySet(),
    @SerialName("uploaded_vital_ids") val uploadedVitalIds: Set<String> = emptySet(),
    @SerialName("uploaded_body_ids") val uploadedBodyIds: Set<String> = emptySet(),
    @SerialName("uploaded_activity_ids") val uploadedActivityIds: Set<String> = emptySet(),
    @SerialName("uploaded_hr_ids") val uploadedHrIds: Set<String> = emptySet(),
    @SerialName("uploaded_workout_ids") val uploadedWorkoutIds: Set<String> = emptySet(),
    @SerialName("uploaded_tombstone_keys") val uploadedTombstoneKeys: Set<String> = emptySet(),
)

@Serializable
internal data class LocalHealthConnectStoreData(
    @SerialName("schema_version") val schemaVersion: Int = LOCAL_HEALTH_STORE_SCHEMA_VERSION,
    val consent: LocalHealthUploadConsent = LocalHealthUploadConsent(),
    val sleep: Map<String, RawSleepSessionDto> = emptyMap(),
    val cachedSleep: CachedSleep? = null,
    val hrv: Map<String, RawHrvSampleDto> = emptyMap(),
    val rhr: Map<String, RawRhrSampleDto> = emptyMap(),
    val vitals: Map<String, RawVitalSampleDto> = emptyMap(),
    val body: Map<String, RawBodySampleDto> = emptyMap(),
    val activity: Map<String, RawActivitySampleDto> = emptyMap(),
    val hr: Map<String, RawHrSampleDto> = emptyMap(),
    val workouts: Map<String, RawWorkoutDto> = emptyMap(),
    val tombstones: Map<String, RawDeletionTombstoneDto> = emptyMap(),
    @SerialName("vault_progress") val vaultProgress: Map<String, LocalHealthVaultProgress> = emptyMap(),
) {
    val totalRecordCount: Int
        get() = sleep.size + hrv.size + rhr.size + vitals.size + body.size + activity.size + hr.size + workouts.size
}

internal data class LocalHealthSyncOutcome(
    val uploadedRecordCount: Int,
    val skippedDueToConsent: Boolean,
    val outsideGrant: Int = 0,
)

/**
 * Durable no-backup local Health Connect store (spec §9 criteria 19-20, §13 step 2, §15 #1).
 *
 * - Persists the full Health Connect read set locally (excluding GPS routes) under
 *   `noBackupFilesDir`, so unpaired offline Android phones compute real §11 readiness
 *   and 7D/30D/90D trends with zero vault connection.
 * - Never loses records read while unpaired even as incremental Health Connect change tokens advance.
 * - Once paired AND vault-upload consent is granted for the paired vault, flushes pending local
 *   records through the existing E2EE v2 `VaultHealthUploadClient.uploadHealthBatch` protocol
 *   with zero protocol changes.
 */
internal class LocalHealthConnectStore(
    private val file: File,
) {
    constructor(context: Context) : this(
        File(context.applicationContext.noBackupFilesDir, "hearthfit/local-health-store-v1.json"),
    )

    private val lock = Any()
    private val pages by lazy { HealthRecordPages(file) }
    private val uploads = Mutex()

    @Volatile private var activeConsent: LocalHealthUploadConsent? = null
    var onConsentChanged: () -> Unit = {}

    fun allowsUpload(key: String): Boolean = (activeConsent ?: snapshotData().consent).allowsUpload(key)

    fun snapshotData(): LocalHealthConnectStoreData = synchronized(lock) {
        pages.metadata()
    }

    fun updateConsent(transform: (LocalHealthUploadConsent) -> LocalHealthUploadConsent): LocalHealthUploadConsent =
        synchronized(lock) {
            val current = pages.metadata()
            val updated = transform(current.consent)
            pages.metadata(current.copy(consent = updated))
            activeConsent = updated
            updated
        }.also { onConsentChanged() }

    fun grantLocalReadOnlyOfflineConsent(): LocalHealthUploadConsent = updateConsent {
        it.copy(
            localReadEnabled = true,
            offlineOnlyNoUpload = true,
            consentedVaultPubkeyHex = null,
            pendingAccountVaultUpload = false,
            expectedAccountVaultPubkeyHex = null,
        )
    }

    fun grantPendingAccountVaultUploadConsent(expectedVaultPubkeyHex: String?): LocalHealthUploadConsent =
        updateConsent {
            it.copy(
                localReadEnabled = true,
                offlineOnlyNoUpload = false,
                pendingAccountVaultUpload = true,
                expectedAccountVaultPubkeyHex = expectedVaultPubkeyHex?.trim()?.lowercase()?.ifEmpty { null },
            )
        }

    fun resolvePendingConsentForPairing(vaultPubkeyHex: String): Boolean = synchronized(lock) {
        val current = pages.metadata()
        val resolved = current.consent.resolvingForApprovedPairing(vaultPubkeyHex)
        if (resolved != current.consent) {
            pages.metadata(current.copy(consent = resolved))
        }
        activeConsent = resolved
        resolved.allowsUpload(vaultPubkeyHex)
    }

    fun ingest(
        batch: HealthConnectVaultSyncBatch,
        now: Instant = Instant.now(),
        pairedVaultPubkeyHex: String? = null,
    ) = synchronized(lock) {
        val data = pages.metadata()
        val consent = if (batch.totalRecordCount == 0) data.consent else {
            val base = data.consent.copy(localReadEnabled = true)
            if (pairedVaultPubkeyHex == null && base.consentedVaultPubkeyHex == null && !base.pendingAccountVaultUpload) {
                base.copy(offlineOnlyNoUpload = true)
            } else base
        }
        pages.transaction {
            pages.ingest(batch, now.minus(LOCAL_HEALTH_RETENTION_DAYS, ChronoUnit.DAYS).toEpochMilli())
            if (consent != data.consent) pages.metadata(data.copy(consent = consent))
        }
        activeConsent = consent
    }

    suspend fun syncPendingToVault(
        vaultPubkeyHex: String,
        now: Instant = Instant.now(),
        awaitScreen: suspend () -> Unit = {},
        filter: suspend (HealthConnectVaultSyncBatch) -> HealthConnectVaultSyncBatch = { it },
        onFailure: (String, Exception) -> Unit = { _, _ -> },
        uploadBatch: suspend (HealthConnectVaultSyncBatch) -> Result<VaultHealthUploadAck>,
    ): Result<LocalHealthSyncOutcome> = uploads.withLock {
        if (!resolvePendingConsentForPairing(vaultPubkeyHex)) {
            return Result.success(LocalHealthSyncOutcome(0, skippedDueToConsent = true))
        }
        val key = vaultPubkeyHex.trim().lowercase()
        var uploaded = 0
        var excluded = 0
        var failure: Exception? = null
        for (kind in listOf("sleep", "hrv", "rhr", "tombstones", "workouts", "vitals", "body", "activity", "hr")) {
            var before = Long.MAX_VALUE
            var seq = Long.MAX_VALUE
            while (true) {
                awaitScreen()
                if (!allowsUpload(key)) return Result.success(LocalHealthSyncOutcome(uploaded, true, excluded))
                val page = pages.pending(key, kind, before, seq)
                if (page.last == 0L) break
                before = page.lastTime
                seq = page.last
                val permitted = filter(page.batch(now))
                excluded += page.versions.size - permitted.totalRecordCount - permitted.tombstones.size
                for ((type, rows) in permitted.byType()) {
                    fun failed(error: Exception) {
                        if (error is CancellationException || error is VaultSyncRevokedException) throw error
                        if (failure == null) failure = error
                        onFailure(type, error)
                    }
                    val batch = rows.validRecords { failed(InvalidHealthRecords(it)) }
                    val size = batch.totalRecordCount + batch.tombstones.size
                    if (size == 0) continue
                    try {
                        var receipt = IngestCounts()
                        for (part in batch.uploadParts()) {
                            awaitScreen()
                            check(allowsUpload(key))
                            receipt += uploadBatch(part).getOrThrow().verifiedFor(part)
                        }
                        // Commit versions only after every point in a split row has a receipt.
                        pages.acknowledge(key, page, batch, type, receipt)
                        uploaded += size
                    } catch (error: Exception) {
                        failed(error)
                    }
                }
            }
        }
        failure?.let { return Result.failure(it) }
        Result.success(LocalHealthSyncOutcome(uploaded, skippedDueToConsent = false, excluded))
    }

    fun sleepSessions() = LocalHealthConnectStoreData(sleep = pages.sleepSessions())

    fun sleepSignals(start: Long, end: Long, permitted: Set<String>, consume: (LocalHealthConnectStoreData) -> Unit) =
        pages.sleepSignals(start, end, permitted, consume)

    /**
     * Computes a local [LocalHealthConnectSnapshot] including real §11 readiness scores
     * (matching `vault/crates/core/src/health_summary.rs` — requires >= 7 baseline days in
     * preceding 28 days for sleep, HRV RMSSD per device, and RHR; never fabricates scores).
     */
    fun buildLocalSnapshot(
        referenceDate: LocalDate = LocalDate.now(),
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalHealthConnectSnapshot = buildLocalHealthConnectSnapshotFromStore(
        data = sleepSessions(),
        pages = pages,
        referenceDate = referenceDate,
        sleepGoalMinutes = sleepGoalMinutes,
        zoneId = zoneId,
    )

    fun cacheSleep(snapshot: CachedSleep) = synchronized(lock) {
        pages.metadata(pages.metadata().copy(cachedSleep = snapshot))
    }

    fun clear() = synchronized(lock) {
        pages.clear()
        activeConsent = null
    }
}

/** Exact median with one primitive per observation, released after each calendar day. */
internal class DailySeries {
    private var values = DoubleArray(16)
    private var size = 0
    var watch = false
        private set

    fun add(value: Double, fromWatch: Boolean) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
        watch = watch || fromWatch
    }

    fun median(): Double {
        values.sort(0, size)
        return (values[(size - 1) / 2] + values[size / 2]) / 2
    }
}

internal fun buildLocalHealthConnectSnapshotFromStore(
    data: LocalHealthConnectStoreData,
    pages: HealthRecordPages,
    referenceDate: LocalDate = LocalDate.now(),
    sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    zoneId: ZoneId = ZoneId.systemDefault(),
): LocalHealthConnectSnapshot {
    val sleepByDate = LinkedHashMap<LocalDate, MutableList<RawSleepSessionDto>>()
    for (dto in data.sleep.values) {
        val end = runCatching { Instant.parse(dto.endTimeIso) }.getOrNull() ?: continue
        val date = end.atZone(zoneId).toLocalDate()
        if (!date.isAfter(referenceDate)) {
            sleepByDate.getOrPut(date) { ArrayList() }.add(dto)
        }
    }

    val stepsByDate = LinkedHashMap<LocalDate, Int>()
    val allDates = sleepByDate.keys.toSortedSet()

    fun median(values: List<Double>): Double? {
        val sorted = values.filter { it.isFinite() && it > 0.0 }.sorted()
        if (sorted.isEmpty()) return null
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    fun sleepRecordsForDate(date: LocalDate): List<SleepRecord> {
        val dayStart = date.atStartOfDay(zoneId).toInstant()
        return sleepByDate[date].orEmpty().mapNotNull { dto ->
            val start = runCatching { Instant.parse(dto.startTimeIso) }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { Instant.parse(dto.endTimeIso) }.getOrNull() ?: return@mapNotNull null
            val startMin = ChronoUnit.MINUTES.between(dayStart, start)
            val endMin = ChronoUnit.MINUTES.between(dayStart, end)
            val span = (endMin - startMin).toInt()
            val rawAsleep = dto.asleepMinutes ?: span
            val asleep = rawAsleep.coerceAtMost(span)
            if (asleep <= 0 || span <= 0) return@mapNotNull null
            SleepRecord(
                id = dto.originRecordId,
                source = dto.originatingApp.ifBlank { "Health Connect" },
                startMinute = startMin,
                endMinute = endMin,
                asleepMinutes = asleep,
                stages = dto.stages.size,
                watch = dto.deviceKind == "watch" || dto.stages.isNotEmpty(),
            )
        }
    }

    // Per-date daily values for §11 readiness calculation
    val dailySleepMin = LinkedHashMap<LocalDate, Int>()
    val dailyHrvRaw = LinkedHashMap<LocalDate, Map<HrvKey, Double>>()
    val dailyHrvWatch = LinkedHashMap<HrvKey, Boolean>()
    val dailyRhrRaw = LinkedHashMap<LocalDate, Double>()

    // Fold one calendar day at a time. Only daily medians and totals survive this loop.
    for (offset in LOCAL_HEALTH_RETENTION_DAYS downTo 0L) {
        val date = referenceDate.minusDays(offset)
        val start = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val hrv = mutableMapOf<String, DailySeries>()
        val rhr = mutableMapOf<String, DailySeries>()
        var steps = 0
        pages.dailySignals(start, end) { kind, source, watch, value ->
            if (value.isFinite() && value > 0) {
                val device = source.ifBlank { "health_connect" }
                when (kind) {
                    "hrv" -> hrv.getOrPut(device, ::DailySeries).add(value, watch)
                    "rhr" -> rhr.getOrPut(device, ::DailySeries).add(value, watch)
                    "activity" -> steps += value.roundToInt()
                }
            }
        }
        if (steps > 0) stepsByDate[date] = steps
        sleepRecordsForDate(date).maxOfOrNull { it.asleepMinutes }?.let { dailySleepMin[date] = it }
        if (hrv.isNotEmpty()) {
            dailyHrvRaw[date] = hrv.entries.associate { (device, series) ->
                val key = HrvKey(deviceId = device, method = HrvMethod.RMSSD)
                if (series.watch) dailyHrvWatch[key] = true
                key to series.median()
            }
        }
        rhr.entries.minWithOrNull(
            compareByDescending<Map.Entry<String, DailySeries>> { it.value.watch }.thenBy { it.key },
        )?.let { dailyRhrRaw[date] = it.value.median() }
    }

    allDates.addAll(dailyHrvRaw.keys)
    allDates.addAll(dailyRhrRaw.keys)
    allDates.addAll(stepsByDate.keys)
    val goalHours = sleepGoalMinutes.toDouble() / 60.0

    fun computeComponents(targetDate: LocalDate): Pair<HrvKey?, VaultReadinessComponents> {
        val windowStart = targetDate.minusDays(BASELINE_WINDOW_DAYS)
        val windowEnd = targetDate.minusDays(1)
        fun inBaseline(d: LocalDate): Boolean = !d.isBefore(windowStart) && !d.isAfter(windowEnd)

        val missing = ArrayList<String>()

        // 1. Sleep
        val todaySleep = dailySleepMin[targetDate]
        val sleepBaseCount = dailySleepMin.count { (d, v) -> inBaseline(d) && v > 0 }
        val sleepScoreRaw: Double? = when {
            todaySleep == null || todaySleep <= 0 -> {
                missing.add("sleep_missing")
                null
            }
            sleepBaseCount < BASELINE_MIN_DAYS -> {
                missing.add("sleep_baseline_insufficient")
                null
            }
            else -> (100.0 * minOf(1.0, (todaySleep / 60.0) / goalHours)).coerceIn(0.0, 100.0)
        }

        // 2. HRV (RMSSD, strictly isolated by (deviceId, method), watch priority)
        val todayHrvMap = dailyHrvRaw[targetDate].orEmpty()
        val selectedKey = todayHrvMap.keys
            .sortedWith(compareByDescending<HrvKey> { dailyHrvWatch[it] == true }.thenBy { it.deviceId })
            .firstOrNull()
        val hrvBaseVals = if (selectedKey != null) {
            dailyHrvRaw.entries
                .filter { (d, _) -> inBaseline(d) }
                .mapNotNull { (_, m) -> m[selectedKey] }
        } else {
            emptyList()
        }
        val hrvBaseline = if (hrvBaseVals.size >= BASELINE_MIN_DAYS) median(hrvBaseVals) else null
        val hrvScoreRaw: Double? = when {
            selectedKey == null || todayHrvMap[selectedKey] == null -> {
                missing.add("hrv_missing")
                null
            }
            hrvBaseline == null -> {
                missing.add("hrv_baseline_insufficient")
                null
            }
            else -> (75.0 + 100.0 * (todayHrvMap[selectedKey]!! - hrvBaseline) / hrvBaseline).coerceIn(0.0, 100.0)
        }

        // 3. RHR
        val todayRhr = dailyRhrRaw[targetDate]
        val rhrBaseVals = dailyRhrRaw.entries.filter { (d, _) -> inBaseline(d) }.map { it.value }
        val rhrBaseline = if (rhrBaseVals.size >= BASELINE_MIN_DAYS) median(rhrBaseVals) else null
        val rhrScoreRaw: Double? = when {
            todayRhr == null -> {
                missing.add("rhr_missing")
                null
            }
            rhrBaseline == null -> {
                missing.add("rhr_baseline_insufficient")
                null
            }
            else -> (75.0 - 200.0 * (todayRhr - rhrBaseline) / rhrBaseline).coerceIn(0.0, 100.0)
        }

        val finalScore = if (missing.isEmpty() && sleepScoreRaw != null && hrvScoreRaw != null && rhrScoreRaw != null) {
            (0.40 * hrvScoreRaw + 0.30 * rhrScoreRaw + 0.30 * sleepScoreRaw).coerceIn(0.0, 100.0).roundToInt()
        } else {
            null
        }

        val hrvScoreMap = if (selectedKey != null && hrvScoreRaw != null) {
            mapOf(selectedKey to hrvScoreRaw.roundToInt())
        } else {
            emptyMap()
        }

        return selectedKey to VaultReadinessComponents(
            hrvScores = hrvScoreMap,
            restingScore = rhrScoreRaw?.roundToInt(),
            sleepScore = sleepScoreRaw?.roundToInt(),
            readiness = finalScore,
            missingReasons = missing,
            goalMinutes = sleepGoalMinutes,
        )
    }

    val trendDays = LinkedHashMap<LocalDate, VaultTrendDay>()
    for (date in allDates) {
        val sleepMin = dailySleepMin[date]
        val hrvIntMap = dailyHrvRaw[date].orEmpty().mapValues { it.value.roundToInt() }.filterValues { it > 0 }
        val rhrInt = dailyRhrRaw[date]?.roundToInt()?.takeIf { it > 0 }
        val steps = stepsByDate[date]?.takeIf { it > 0 }
        val (_, comps) = computeComponents(date)
        if (sleepMin != null || hrvIntMap.isNotEmpty() || rhrInt != null || steps != null) {
            trendDays[date] = VaultTrendDay(
                readiness = comps.readiness,
                sleepMinutes = sleepMin,
                strain = steps?.let { it / 1000.0 },
                hrv = hrvIntMap,
                restingBpm = rhrInt,
                steps = steps,
            )
        }
    }

    val priorDates = allDates.filter { it.isBefore(referenceDate) }
    val history: List<Night> = if (priorDates.isEmpty()) {
        emptyList()
    } else {
        val earliestPrior = maxOf(priorDates.first(), referenceDate.minusDays(89))
        val dayCount = ChronoUnit.DAYS.between(earliestPrior, referenceDate).toInt().coerceIn(1, 90)
        List(dayCount) { offset ->
            val date = earliestPrior.plusDays(offset.toLong())
            val day = trendDays[date]
            Night(
                sleepMinutes = day?.sleepMinutes,
                hrvMs = day?.hrv.orEmpty(),
                restingBpm = day?.restingBpm,
            )
        }
    }

    val todaySleep = sleepRecordsForDate(referenceDate)
    val todayHrv = dailyHrvRaw[referenceDate].orEmpty().mapValues { it.value.roundToInt() }.filterValues { it > 0 }
    val todayRhr = dailyRhrRaw[referenceDate]?.roundToInt()?.takeIf { it > 0 }
    val todaySteps = stepsByDate[referenceDate]?.takeIf { it > 0 }
    val (computedKey, todayComponents) = computeComponents(referenceDate)
    val primaryKey = computedKey
        ?: todayHrv.keys.firstOrNull()
        ?: history.asReversed().firstNotNullOfOrNull { it.hrvMs.keys.firstOrNull() }

    val todayDay = if (
        todaySleep.isNotEmpty() ||
        todayHrv.isNotEmpty() ||
        todayRhr != null ||
        todaySteps != null ||
        history.isNotEmpty()
    ) {
        HealthDay(
            sleep = todaySleep,
            hrvMs = todayHrv,
            restingBpm = todayRhr,
            components = todayComponents,
            readinessKey = primaryKey,
            steps = todaySteps,
            history = history,
        )
    } else {
        null
    }

    return LocalHealthConnectSnapshot(
        referenceDate = referenceDate,
        todayDay = todayDay,
        trendDays = trendDays,
    )
}

package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.CachedSleep
import android.content.Context
import app.hearthfit.android.ui.health.DEFAULT_SLEEP_GOAL
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.Night
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultTrendDay
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Volatile private var activeConsent: LocalHealthUploadConsent? = null
    var onConsentChanged: () -> Unit = {}

    fun allowsUpload(key: String): Boolean = (activeConsent ?: snapshotData().consent).allowsUpload(key)

    fun snapshotData(): LocalHealthConnectStoreData = synchronized(lock) {
        readLocked()
    }

    fun updateConsent(transform: (LocalHealthUploadConsent) -> LocalHealthUploadConsent): LocalHealthUploadConsent =
        synchronized(lock) {
            val current = readLocked()
            val updated = transform(current.consent)
            writeLocked(current.copy(consent = updated))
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
        val current = readLocked()
        val resolved = current.consent.resolvingForApprovedPairing(vaultPubkeyHex)
        if (resolved != current.consent) {
            writeLocked(current.copy(consent = resolved))
        }
        activeConsent = resolved
        resolved.allowsUpload(vaultPubkeyHex)
    }

    /**
     * Ingests a full or incremental [HealthConnectVaultSyncBatch] into the durable local store.
     * Applies tombstones and prunes records older than 120 days.
     */
    fun ingest(
        batch: HealthConnectVaultSyncBatch,
        now: Instant = Instant.now(),
        pairedVaultPubkeyHex: String? = null,
    ): LocalHealthConnectStoreData = synchronized(lock) {
        val current = readLocked()
        val cutoff = now.minus(LOCAL_HEALTH_RETENTION_DAYS, ChronoUnit.DAYS)

        val sleep = current.sleep.toMutableMap()
        val hrv = current.hrv.toMutableMap()
        val rhr = current.rhr.toMutableMap()
        val vitals = current.vitals.toMutableMap()
        val body = current.body.toMutableMap()
        val activity = current.activity.toMutableMap()
        val hr = current.hr.toMutableMap()
        val workouts = current.workouts.toMutableMap()
        val tombstones = current.tombstones.toMutableMap()

        batch.rawSleepSessions.forEach { dto ->
            sleep[dto.originRecordId] = dto
            tombstones.remove("sleep_session:${dto.originRecordId}")
        }
        batch.rawHrvSamples.forEach { dto ->
            hrv[dto.originRecordId] = dto
            tombstones.remove("hrv_rmssd:${dto.originRecordId}")
        }
        batch.rawRhrSamples.forEach { dto ->
            rhr[dto.originRecordId] = dto
            tombstones.remove("resting_heart_rate:${dto.originRecordId}")
        }
        batch.rawVitalSamples.forEach { dto ->
            vitals[dto.originRecordId] = dto
            tombstones.remove("${dto.metric}:${dto.originRecordId}")
        }
        batch.rawBodySamples.forEach { dto ->
            body[dto.originRecordId] = dto
            tombstones.remove("${dto.metric}:${dto.originRecordId}")
        }
        batch.rawActivitySamples.forEach { dto ->
            activity[dto.originRecordId] = dto
            tombstones.remove("${dto.metricType}:${dto.originRecordId}")
        }
        batch.rawHrSamples.forEach { dto ->
            hr[dto.originRecordId] = dto
            tombstones.remove("heart_rate:${dto.originRecordId}")
        }
        batch.rawWorkouts.forEach { dto ->
            workouts[dto.originRecordId] = dto
            tombstones.remove("exercise_session:${dto.originRecordId}")
        }

        batch.tombstones.forEach { tomb ->
            val key = "${tomb.recordTypeKey}:${tomb.originRecordId}"
            tombstones[key] = tomb
            sleep.remove(tomb.originRecordId)
            hrv.remove(tomb.originRecordId)
            rhr.remove(tomb.originRecordId)
            vitals.remove(tomb.originRecordId)
            body.remove(tomb.originRecordId)
            activity.remove(tomb.originRecordId)
            hr.remove(tomb.originRecordId)
            workouts.remove(tomb.originRecordId)
        }

        fun keepAfterCutoff(iso: String): Boolean {
            val parsed = runCatching { Instant.parse(iso) }.getOrNull() ?: return true
            return !parsed.isBefore(cutoff)
        }

        val nextConsent = if (batch.totalRecordCount > 0) {
            val base = current.consent.copy(localReadEnabled = true)
            if (pairedVaultPubkeyHex == null && base.consentedVaultPubkeyHex == null && !base.pendingAccountVaultUpload) {
                base.copy(offlineOnlyNoUpload = true)
            } else {
                base
            }
        } else {
            current.consent
        }

        val updated = current.copy(
            consent = nextConsent,
            sleep = sleep.filterValues { keepAfterCutoff(it.endTimeIso) },
            hrv = hrv.filterValues { keepAfterCutoff(it.recordedAtIso) },
            rhr = rhr.filterValues { keepAfterCutoff(it.recordedAtIso) },
            vitals = vitals.filterValues { keepAfterCutoff(it.endTimeIso) },
            body = body.filterValues { keepAfterCutoff(it.recordedAtIso) },
            activity = activity.filterValues { keepAfterCutoff(it.endTimeIso) },
            hr = hr.filterValues { keepAfterCutoff(it.endTimeIso) },
            workouts = workouts.filterValues { keepAfterCutoff(it.endTimeIso) },
            tombstones = tombstones,
        )
        writeLocked(updated)
        updated
    }

    /**
     * Builds a standard [HealthConnectVaultSyncBatch] containing only records and tombstones
     * not yet acknowledged by [vaultPubkeyHex].
     */
    fun buildPendingUploadBatch(
        vaultPubkeyHex: String,
        now: Instant = Instant.now(),
    ): HealthConnectVaultSyncBatch = synchronized(lock) {
        val data = readLocked()
        val vaultKey = vaultPubkeyHex.trim().lowercase()
        val progress = data.vaultProgress[vaultKey] ?: LocalHealthVaultProgress()
        HealthConnectVaultSyncBatch(
            capturedAtIso = now.toString(),
            historyLimited = false,
            rawSleepSessions = data.sleep.values.filter { it.originRecordId !in progress.uploadedSleepIds },
            rawHrvSamples = data.hrv.values.filter { it.originRecordId !in progress.uploadedHrvIds },
            rawRhrSamples = data.rhr.values.filter { it.originRecordId !in progress.uploadedRhrIds },
            rawVitalSamples = data.vitals.values.filter { it.originRecordId !in progress.uploadedVitalIds },
            rawBodySamples = data.body.values.filter { it.originRecordId !in progress.uploadedBodyIds },
            rawActivitySamples = data.activity.values.filter { it.originRecordId !in progress.uploadedActivityIds },
            rawHrSamples = data.hr.values.filter { it.originRecordId !in progress.uploadedHrIds },
            rawWorkouts = data.workouts.values.filter { it.originRecordId !in progress.uploadedWorkoutIds },
            tombstones = data.tombstones.entries
                .filter { it.key !in progress.uploadedTombstoneKeys }
                .map { it.value },
        )
    }

    fun markUploaded(
        vaultPubkeyHex: String,
        batch: HealthConnectVaultSyncBatch,
    ) = synchronized(lock) {
        val data = readLocked()
        val vaultKey = vaultPubkeyHex.trim().lowercase()
        val prev = data.vaultProgress[vaultKey] ?: LocalHealthVaultProgress()
        val next = prev.copy(
            uploadedSleepIds = prev.uploadedSleepIds + batch.rawSleepSessions.map { it.originRecordId },
            uploadedHrvIds = prev.uploadedHrvIds + batch.rawHrvSamples.map { it.originRecordId },
            uploadedRhrIds = prev.uploadedRhrIds + batch.rawRhrSamples.map { it.originRecordId },
            uploadedVitalIds = prev.uploadedVitalIds + batch.rawVitalSamples.map { it.originRecordId },
            uploadedBodyIds = prev.uploadedBodyIds + batch.rawBodySamples.map { it.originRecordId },
            uploadedActivityIds = prev.uploadedActivityIds + batch.rawActivitySamples.map { it.originRecordId },
            uploadedHrIds = prev.uploadedHrIds + batch.rawHrSamples.map { it.originRecordId },
            uploadedWorkoutIds = prev.uploadedWorkoutIds + batch.rawWorkouts.map { it.originRecordId },
            uploadedTombstoneKeys = prev.uploadedTombstoneKeys + batch.tombstones.map {
                "${it.recordTypeKey}:${it.originRecordId}"
            },
        )
        writeLocked(data.copy(vaultProgress = data.vaultProgress + (vaultKey to next)))
    }

    /**
     * Syncs all pending local health records to the paired vault using the existing E2EE v2
     * upload pipeline ([uploadBatch]) ONLY when vault-upload consent is granted for [vaultPubkeyHex].
     */
    suspend fun syncPendingToVault(
        vaultPubkeyHex: String,
        now: Instant = Instant.now(),
        filter: suspend (HealthConnectVaultSyncBatch) -> HealthConnectVaultSyncBatch = { it },
        uploadBatch: suspend (HealthConnectVaultSyncBatch) -> Result<VaultHealthUploadAck>,
    ): Result<LocalHealthSyncOutcome> {
        val allowed = resolvePendingConsentForPairing(vaultPubkeyHex)
        if (!allowed) {
            return Result.success(LocalHealthSyncOutcome(uploadedRecordCount = 0, skippedDueToConsent = true))
        }
        val pending = filter(buildPendingUploadBatch(vaultPubkeyHex = vaultPubkeyHex, now = now))
        val count = pending.totalRecordCount + pending.tombstones.size
        if (count == 0) {
            return Result.success(LocalHealthSyncOutcome(uploadedRecordCount = 0, skippedDueToConsent = false))
        }
        return uploadBatch(pending).map {
            markUploaded(vaultPubkeyHex, pending)
            LocalHealthSyncOutcome(uploadedRecordCount = count, skippedDueToConsent = false)
        }
    }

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
        data = snapshotData(),
        referenceDate = referenceDate,
        sleepGoalMinutes = sleepGoalMinutes,
        zoneId = zoneId,
    )

    fun cacheSleep(snapshot: CachedSleep) = synchronized(lock) {
        writeLocked(readLocked().copy(cachedSleep = snapshot))
    }

    fun clear() = synchronized(lock) {
        activeConsent = null
        if (file.exists()) {
            file.delete()
        }
    }

    private fun readLocked(): LocalHealthConnectStoreData {
        if (!file.exists()) return LocalHealthConnectStoreData()
        return runCatching {
            val decoded = json.decodeFromString<LocalHealthConnectStoreData>(file.readText(Charsets.UTF_8))
            if (decoded.schemaVersion == LOCAL_HEALTH_STORE_SCHEMA_VERSION) decoded else LocalHealthConnectStoreData()
        }.getOrDefault(LocalHealthConnectStoreData())
    }

    private fun writeLocked(data: LocalHealthConnectStoreData) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(data), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(json.encodeToString(data), Charsets.UTF_8)
            tmp.delete()
        }
        activeConsent = data.consent
    }
}

internal fun buildLocalHealthConnectSnapshotFromStore(
    data: LocalHealthConnectStoreData,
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

    val hrvByDate = LinkedHashMap<LocalDate, MutableList<RawHrvSampleDto>>()
    for (dto in data.hrv.values) {
        val v = dto.value ?: continue
        if (!v.isFinite() || v <= 0.0) continue
        val time = runCatching { Instant.parse(dto.recordedAtIso) }.getOrNull() ?: continue
        val date = time.atZone(zoneId).toLocalDate()
        if (!date.isAfter(referenceDate)) {
            hrvByDate.getOrPut(date) { ArrayList() }.add(dto)
        }
    }

    val rhrByDate = LinkedHashMap<LocalDate, MutableList<RawRhrSampleDto>>()
    for (dto in data.rhr.values) {
        val v = dto.value ?: continue
        if (v <= 0L) continue
        val time = runCatching { Instant.parse(dto.recordedAtIso) }.getOrNull() ?: continue
        val date = time.atZone(zoneId).toLocalDate()
        if (!date.isAfter(referenceDate)) {
            rhrByDate.getOrPut(date) { ArrayList() }.add(dto)
        }
    }

    val stepsByDate = LinkedHashMap<LocalDate, Int>()
    for (dto in data.activity.values) {
        if (dto.metricType != "steps") continue
        val v = dto.value ?: continue
        if (!v.isFinite() || v <= 0.0) continue
        val start = runCatching { Instant.parse(dto.startTimeIso) }.getOrNull() ?: continue
        val date = start.atZone(zoneId).toLocalDate()
        if (!date.isAfter(referenceDate)) {
            stepsByDate[date] = (stepsByDate[date] ?: 0) + v.roundToInt()
        }
    }

    val allDates = (sleepByDate.keys + hrvByDate.keys + rhrByDate.keys + stepsByDate.keys)
        .filter { !it.isAfter(referenceDate) }
        .toSortedSet()

    if (allDates.isEmpty()) {
        return LocalHealthConnectSnapshot(
            referenceDate = referenceDate,
            todayDay = null,
            trendDays = emptyMap(),
        )
    }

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

    for (date in allDates) {
        val mainSleep = sleepRecordsForDate(date).maxOfOrNull { it.asleepMinutes }
        if (mainSleep != null && mainSleep > 0) {
            dailySleepMin[date] = mainSleep
        }
        val hrvSamples = hrvByDate[date].orEmpty()
        if (hrvSamples.isNotEmpty()) {
            val map = LinkedHashMap<HrvKey, Double>()
            for ((deviceId, list) in hrvSamples.groupBy { it.deviceId.ifBlank { it.originatingApp.ifBlank { "health_connect" } } }) {
                val med = median(list.mapNotNull { it.value }) ?: continue
                val key = HrvKey(deviceId = deviceId, method = HrvMethod.RMSSD)
                map[key] = med
                if (list.any { it.deviceKind == "watch" }) {
                    dailyHrvWatch[key] = true
                }
            }
            if (map.isNotEmpty()) {
                dailyHrvRaw[date] = map
            }
        }
        val rhrSamples = rhrByDate[date].orEmpty()
        if (rhrSamples.isNotEmpty()) {
            val byDevice = rhrSamples.groupBy { it.deviceId.ifBlank { it.originatingApp.ifBlank { "health_connect" } } }
            val candidates = byDevice.mapNotNull { (devId, list) ->
                val med = median(list.mapNotNull { it.value?.toDouble() }) ?: return@mapNotNull null
                Triple(list.any { it.deviceKind == "watch" }, devId, med)
            }.sortedWith(compareByDescending<Triple<Boolean, String, Double>> { it.first }.thenBy { it.second })
            candidates.firstOrNull()?.let { dailyRhrRaw[date] = it.third }
        }
    }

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

package app.hearthfit.android.ui.health

import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val VAULT_CANONICAL_TRENDS_PATH = "/api/v1/sync/canonical/trends"
private const val MAX_VAULT_TREND_SPAN_DAYS = 90L

private val vaultTrendsJson = Json {
    ignoreUnknownKeys = true
}

@Serializable
private data class VaultTrendsResponseWire(
    @SerialName("vault_revision") val vaultRevision: Long = 0,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    val from: String = "",
    val through: String = "",
    @SerialName("tz_offset_minutes") val tzOffsetMinutes: Int = 0,
    @SerialName("sleep_goal_hours") val sleepGoalHours: Double = DEFAULT_SLEEP_GOAL / 60.0,
    @SerialName("is_estimate") val isEstimate: Boolean = true,
    val days: List<VaultTrendDayWire> = emptyList(),
    val baselines: VaultTrendsBaselinesWire? = null,
)

@Serializable
private data class VaultTrendsBaselinesWire(
    @SerialName("window_days") val windowDays: Int = 28,
    @SerialName("min_days") val minDays: Int = 7,
    val from: String? = null,
    val through: String? = null,
    val readiness: VaultMetricBaselineWire? = null,
    @SerialName("sleep_minutes") val sleepMinutes: VaultMetricBaselineWire? = null,
    val strain: VaultMetricBaselineWire? = null,
    @SerialName("resting_bpm") val restingBpm: VaultMetricBaselineWire? = null,
    val hrv: List<VaultHrvBaselineWire> = emptyList(),
)

@Serializable
private data class VaultMetricBaselineWire(
    val median: Double? = null,
    @SerialName("days_count") val daysCount: Int = 0,
    @SerialName("min_days") val minDays: Int = 7,
    @SerialName("days_needed") val daysNeeded: Int? = null,
)

@Serializable
private data class VaultHrvBaselineWire(
    @SerialName("device_id") val deviceId: String,
    val method: String,
    @SerialName("source_label") val sourceLabel: String = "",
    @SerialName("median_ms") val medianMs: Double? = null,
    @SerialName("days_count") val daysCount: Int = 0,
    @SerialName("min_days") val minDays: Int = 7,
    @SerialName("days_needed") val daysNeeded: Int? = null,
)

@Serializable
private data class VaultTrendDayWire(
    val date: String,
    val readiness: Int? = null,
    @SerialName("sleep_minutes") val sleepMinutes: Int? = null,
    val strain: Double? = null,
    val hrv: List<VaultTrendHrvWire> = emptyList(),
    @SerialName("resting_bpm") val restingBpm: Double? = null,
    val steps: Long? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("active_kcal") val activeKcal: Double? = null,
)

@Serializable
private data class VaultTrendHrvWire(
    @SerialName("device_id") val deviceId: String,
    val method: String,
    @SerialName("value_ms") val valueMs: Double,
    @SerialName("source_label") val sourceLabel: String = "",
)

@Serializable
private data class VaultTrendsErrorWire(
    val error: String? = null,
    val code: String? = null,
    val message: String? = null,
)

internal class VaultTrendsHttpException(
    val statusCode: Int,
    val errorCode: String?,
    override val message: String,
) : IOException(message)

/**
 * Parses a decrypted `GET /api/v1/sync/canonical/trends` JSON payload into a date-keyed map.
 *
 * Semantics:
 * - Only dates within `from..through` are included.
 * - Sparse/gap days (all scalar fields null and `hrv` empty) are omitted so `trends90` leaves
 *   `TrendPoint(date, null)`.
 * - Measured zeros (`steps = 0`, `strain = 0.0`, `distance_km = 0.0`, `active_kcal = 0.0`) are
 *   preserved as non-null zero values.
 * - HRV entries remain strictly separated by `(device_id, method)` (`sdnn` vs `rmssd`).
 */
internal fun parseVaultTrendsPayload(
    payloadJson: String,
    from: LocalDate,
    through: LocalDate,
): Map<LocalDate, VaultTrendDay> =
    parseVaultTrendsSnapshot(payloadJson, from = from, through = through).days

/**
 * Parses a decrypted `GET /api/v1/sync/canonical/trends` JSON payload into daily readings plus
 * Vault-computed 28-day median baselines (strictly excluding `through`, minimum 7 prior days).
 */
internal fun parseVaultTrendsSnapshot(
    payloadJson: String,
    from: LocalDate,
    through: LocalDate,
): VaultTrendsSnapshot {
    val response = vaultTrendsJson.decodeFromString<VaultTrendsResponseWire>(payloadJson)
    val result = LinkedHashMap<LocalDate, VaultTrendDay>(response.days.size)
    for (entry in response.days) {
        val date = runCatching { LocalDate.parse(entry.date.trim()) }.getOrNull() ?: continue
        if (date.isBefore(from) || date.isAfter(through)) continue

        val hrvMap = LinkedHashMap<HrvKey, Int>()
        val hrvLabels = LinkedHashMap<HrvKey, String>()
        for (reading in entry.hrv) {
            val deviceId = reading.deviceId.trim()
            if (deviceId.isEmpty()) continue
            val method = parseHrvMethod(reading.method) ?: continue
            if (!reading.valueMs.isFinite() || reading.valueMs <= 0.0) continue
            val roundedMs = reading.valueMs.roundToInt()
            if (roundedMs <= 0) continue
            val key = HrvKey(deviceId = deviceId, method = method)
            hrvMap[key] = roundedMs
            val cleanLabel = reading.sourceLabel.trim()
            if (cleanLabel.isNotEmpty()) {
                hrvLabels[key] = cleanLabel
            }
        }

        val readiness = entry.readiness?.takeIf { it in 0..100 }
        val sleepMinutes = entry.sleepMinutes?.takeIf { it > 0 }
        val strain = entry.strain?.takeIf { it.isFinite() && it >= 0.0 }
        val restingBpm = entry.restingBpm
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.roundToInt()
            ?.takeIf { it > 0 }
        val steps = entry.steps?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
        val distanceKm = entry.distanceKm?.takeIf { it.isFinite() && it >= 0.0 }
        val activeKcal = entry.activeKcal
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?.roundToInt()

        val hasAnySignal = readiness != null ||
            sleepMinutes != null ||
            strain != null ||
            hrvMap.isNotEmpty() ||
            restingBpm != null ||
            steps != null ||
            distanceKm != null ||
            activeKcal != null
        if (!hasAnySignal) continue

        result[date] = VaultTrendDay(
            readiness = readiness,
            sleepMinutes = sleepMinutes,
            strain = strain,
            hrv = hrvMap,
            restingBpm = restingBpm,
            steps = steps,
            distanceKm = distanceKm,
            activeKcal = activeKcal,
            hrvSourceLabels = hrvLabels,
        )
    }
    val baselines = response.baselines?.let(::parseVaultTrendBaselines)
    return VaultTrendsSnapshot(days = result, baselines = baselines)
}

private fun parseVaultTrendBaselines(wire: VaultTrendsBaselinesWire): VaultTrendBaselines {
    val windowDays = wire.windowDays.coerceAtLeast(1)
    val defaultMinDays = wire.minDays.coerceAtLeast(1)
    val hrvBaselines = LinkedHashMap<HrvKey, VaultHrvBaseline>(wire.hrv.size)
    for (entry in wire.hrv) {
        val deviceId = entry.deviceId.trim()
        if (deviceId.isEmpty()) continue
        val method = parseHrvMethod(entry.method) ?: continue
        val key = HrvKey(deviceId = deviceId, method = method)
        val minDays = entry.minDays.coerceAtLeast(1)
        val daysCount = entry.daysCount.coerceAtLeast(0)
        val daysNeeded = entry.daysNeeded?.coerceAtLeast(0) ?: (minDays - daysCount).coerceAtLeast(0)
        val median = if (daysCount >= minDays) {
            entry.medianMs?.takeIf { it.isFinite() && it > 0.0 }
        } else {
            null
        }
        hrvBaselines[key] = VaultHrvBaseline(
            key = key,
            sourceLabel = entry.sourceLabel.trim(),
            baseline = VaultMetricBaseline(
                median = median,
                daysCount = daysCount,
                minDays = minDays,
                daysNeeded = if (median != null) 0 else maxOf(daysNeeded, (minDays - daysCount).coerceAtLeast(1)),
            ),
        )
    }
    return VaultTrendBaselines(
        windowDays = windowDays,
        minDays = defaultMinDays,
        from = wire.from?.trim()?.takeIf(String::isNotEmpty)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        through = wire.through?.trim()?.takeIf(String::isNotEmpty)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        readiness = parseMetricBaseline(wire.readiness, defaultMinDays) { it in 0.0..100.0 },
        sleepMinutes = parseMetricBaseline(wire.sleepMinutes, defaultMinDays) { it > 0.0 },
        strain = parseMetricBaseline(wire.strain, defaultMinDays) { it >= 0.0 },
        restingBpm = parseMetricBaseline(wire.restingBpm, defaultMinDays) { it > 0.0 },
        hrv = hrvBaselines,
    )
}

private fun parseMetricBaseline(
    wire: VaultMetricBaselineWire?,
    defaultMinDays: Int,
    validMedian: (Double) -> Boolean,
): VaultMetricBaseline {
    val minDays = (wire?.minDays ?: defaultMinDays).coerceAtLeast(1)
    val daysCount = (wire?.daysCount ?: 0).coerceAtLeast(0)
    val daysNeeded = wire?.daysNeeded?.coerceAtLeast(0) ?: (minDays - daysCount).coerceAtLeast(0)
    val median = if (daysCount >= minDays) {
        wire?.median?.takeIf { it.isFinite() && validMedian(it) }
    } else {
        null
    }
    return VaultMetricBaseline(
        median = median,
        daysCount = daysCount,
        minDays = minDays,
        daysNeeded = if (median != null) 0 else maxOf(daysNeeded, (minDays - daysCount).coerceAtLeast(1)),
    )
}

private fun parseHrvMethod(raw: String): HrvMethod? = when (raw.trim().lowercase(Locale.ROOT)) {
    "sdnn" -> HrvMethod.SDNN
    "rmssd" -> HrvMethod.RMSSD
    else -> null
}

/**
 * Device-authenticated, mandatory v2 E2EE Vault trends repository backed by
 * `GET /api/v1/sync/canonical/trends`.
 *
 * Security invariants:
 * - Enforces HTTPS in all Release builds (debug loopback HTTP only when explicitly enabled in Debug).
 * - Disables HTTP/SSL redirects so bearer tokens are never forwarded.
 * - Always requests and enforces `application/vnd.pulsebridge.e2ee+json` responses sealed to
 *   `("GET", "/api/v1/sync/canonical/trends")` (canonical path without query string).
 * - Fails closed on HTTP, plaintext, or cryptographic errors — never substitutes phone logs or
 *   fabricated numbers.
 */
internal class VaultTrendsClient(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
    private val sleepGoalMinutesProvider: () -> Int = { DEFAULT_SLEEP_GOAL },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) : VaultHealthRepository {
    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        localKeypair: E2eeKeypair,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
        sleepGoalMinutesProvider: () -> Int = { DEFAULT_SLEEP_GOAL },
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        base = base,
        deviceToken = deviceToken,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            localKeypair = localKeypair,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
        sleepGoalMinutesProvider = sleepGoalMinutesProvider,
        zoneIdProvider = zoneIdProvider,
    )

    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        keyStore: PhoneE2eeKeyStore,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
        sleepGoalMinutesProvider: () -> Int = { DEFAULT_SLEEP_GOAL },
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        base = base,
        deviceToken = deviceToken,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            keyStore = keyStore,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
        sleepGoalMinutesProvider = sleepGoalMinutesProvider,
        zoneIdProvider = zoneIdProvider,
    )

    init {
        validateVaultBaseUrl(
            base = base,
            allowDebugLoopbackHttp = allowDebugLoopbackHttp,
            label = "Vault trends endpoint",
        )
    }

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val trendsEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/trends")
        .build()

    override suspend fun history(
        from: LocalDate,
        through: LocalDate,
    ): Map<LocalDate, VaultTrendDay> = historyWithBaselines(from, through).days

    override suspend fun historyWithBaselines(
        from: LocalDate,
        through: LocalDate,
    ): VaultTrendsSnapshot = withContext(Dispatchers.IO) {
        require(!from.isAfter(through)) { "from ($from) must not be after through ($through)" }
        val spanDays = ChronoUnit.DAYS.between(from, through) + 1L
        require(spanDays in 1L..MAX_VAULT_TREND_SPAN_DAYS) {
            "Vault trends span must be 1..$MAX_VAULT_TREND_SPAN_DAYS days (got $spanDays)"
        }

        val tzOffsetMinutes = (through.atStartOfDay(zoneIdProvider()).offset.totalSeconds / 60)
            .coerceIn(-840, 840)
        val goalMinutes = sleepGoalMinutesProvider().takeIf { validGoal(it) } ?: DEFAULT_SLEEP_GOAL
        val sleepGoalHours = goalMinutes / 60.0

        val url = trendsEndpoint.newBuilder()
            .addQueryParameter("from", from.toString())
            .addQueryParameter("through", through.toString())
            .addQueryParameter("tz_offset_minutes", tzOffsetMinutes.toString())
            .addQueryParameter("sleep_goal_hours", formatSleepGoalHoursParam(sleepGoalHours))
            .build()

        val token = deviceToken().also {
            require(it.isNotBlank()) { "Device token must not be blank" }
        }
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()

        http.newCall(request).execute().use { response ->
            val rawBody = response.body?.bytes()
            if (!response.isSuccessful) {
                val parsed = rawBody?.let { bytes ->
                    runCatching {
                        vaultTrendsJson.decodeFromString<VaultTrendsErrorWire>(bytes.decodeToString())
                    }.getOrNull()
                }
                val code = parsed?.code?.takeIf(String::isNotBlank)
                    ?: parsed?.error?.takeIf(String::isNotBlank)
                val friendly = formatTrendsHttpError(response.code, code, parsed?.message)
                throw VaultTrendsHttpException(
                    statusCode = response.code,
                    errorCode = code,
                    message = friendly,
                )
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true)) {
                throw IOException(
                    "Expected v2 E2EE response ($PULSEBRIDGE_E2EE_MEDIA_TYPE), got '$contentType'",
                )
            }
            val bodyBytes = rawBody ?: throw IOException("Missing vault trends response body")
            val decrypted = e2eeCodec.open("GET", VAULT_CANONICAL_TRENDS_PATH, bodyBytes).decodeToString()
            parseVaultTrendsSnapshot(decrypted, from = from, through = through)
        }
    }

    private fun formatSleepGoalHoursParam(hours: Double): String {
        val formatted = String.format(Locale.US, "%.2f", hours)
        return when {
            formatted.endsWith("00") -> String.format(Locale.US, "%.1f", hours)
            formatted.endsWith("0") -> formatted.dropLast(1)
            else -> formatted
        }
    }

    private fun formatTrendsHttpError(statusCode: Int, code: String?, message: String?): String =
        when (statusCode) {
            401 -> "Vault pairing token rejected ($statusCode). Re-pair this device to load trends."
            403 -> "Vault access denied (${code ?: statusCode}). Check device pairing status."
            415 -> "Vault requires encrypted v2 E2EE transport (415)."
            503 -> "Local Vault is temporarily paused or unavailable (503)."
            else -> {
                val detail = listOfNotNull(code, message?.takeIf(String::isNotBlank)).distinct().joinToString(": ")
                if (detail.isNotBlank()) "Couldn't load vault trends ($statusCode: $detail)."
                else "Couldn't load vault trends ($statusCode)."
            }
        }
}

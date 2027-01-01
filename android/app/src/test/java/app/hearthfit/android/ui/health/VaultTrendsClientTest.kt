package app.hearthfit.android.ui.health

import app.hearthfit.android.resolveRootTrendRepository
import app.hearthfit.android.ui.reloadTrends
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultTrendsClientTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val throughDate: LocalDate = LocalDate.of(2026, 12, 30)
    private val fromDate: LocalDate = throughDate.minusDays(89) // 2026-10-02
    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
    private val jsonMediaType = "application/json".toMediaType()

    private fun seededStore(name: String): WorkoutStore {
        val store = WorkoutStore(
            file = LocalLog(File(folder.root, "$name.json")),
            now = { Instant.parse("2026-12-30T12:00:00Z") },
        )
        assertTrue(
            store.finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            ),
        )
        return store
    }

    @Test
    fun authenticatedV2E2eeRoundTripParses90DaysSparseGapsZeroesAndSeparateHrv() = runBlocking {
        val deviceId = "android-test-device"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)

        val sdnnKey = HrvKey("apple_watch_ultra_3", HrvMethod.SDNN)
        val rmssdKey = HrvKey("pixel_watch_3", HrvMethod.RMSSD)
        val yesterday = throughDate.minusDays(1)
        val zeroDay = throughDate.minusDays(10)

        var capturedFrom: String? = null
        var capturedThrough: String? = null
        var capturedTzOffset: String? = null
        var capturedSleepGoal: String? = null

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals(VAULT_CANONICAL_TRENDS_PATH, request.url.encodedPath)
            assertEquals("Bearer test-device-token", request.header("Authorization"))
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            assertEquals(PULSEBRIDGE_E2EE_MEDIA_TYPE, request.header("Accept"))

            capturedFrom = request.url.queryParameter("from")
            capturedThrough = request.url.queryParameter("through")
            capturedTzOffset = request.url.queryParameter("tz_offset_minutes")
            capturedSleepGoal = request.url.queryParameter("sleep_goal_hours")

            val daysJson = buildString {
                append('[')
                for (i in 0 until 90) {
                    if (i > 0) append(',')
                    val d = fromDate.plusDays(i.toLong())
                    when (d) {
                        zeroDay -> append(
                            """
                            {
                              "date": "$d",
                              "readiness": null,
                              "sleep_minutes": null,
                              "strain": 0.0,
                              "hrv": [],
                              "resting_bpm": null,
                              "steps": 0,
                              "distance_km": 0.0,
                              "active_kcal": 0.0
                            }
                            """.trimIndent(),
                        )
                        yesterday -> append(
                            """
                            {
                              "date": "$d",
                              "readiness": 81,
                              "sleep_minutes": 452,
                              "strain": 74.25,
                              "hrv": [
                                { "device_id": "apple_watch_ultra_3", "method": "sdnn", "value_ms": 62.5, "source_label": "Apple Watch Ultra 3" },
                                { "device_id": "pixel_watch_3", "method": "rmssd", "value_ms": 71.2, "source_label": "Pixel Watch 3" }
                              ],
                              "resting_bpm": 52.4,
                              "steps": 8420,
                              "distance_km": 6.31,
                              "active_kcal": 540.0
                            }
                            """.trimIndent(),
                        )
                        else -> append(
                            """
                            {
                              "date": "$d",
                              "readiness": null,
                              "sleep_minutes": null,
                              "strain": null,
                              "hrv": [],
                              "resting_bpm": null,
                              "steps": null,
                              "distance_km": null,
                              "active_kcal": null
                            }
                            """.trimIndent(),
                        )
                    }
                }
                append(']')
            }

            val plainBody = """
                {
                  "vault_revision": 42,
                  "read_only_health": true,
                  "from": "$fromDate",
                  "through": "$throughDate",
                  "tz_offset_minutes": -360,
                  "sleep_goal_hours": 7.5,
                  "is_estimate": true,
                  "days": $daysJson
                }
            """.trimIndent()

            // Sealed to canonical path WITHOUT query string per contract #9.
            val sealed = vaultCodec.seal("GET", VAULT_CANONICAL_TRENDS_PATH, plainBody.encodeToByteArray())
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(e2eeMediaType))
                .build()
        }.build()

        val client = VaultTrendsClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "test-device-token" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = httpClient,
            sleepGoalMinutesProvider = { 450 },
            zoneIdProvider = { ZoneOffset.ofHours(-6) },
        )

        val series = client.trends90(throughDate)
        assertEquals(fromDate.toString(), capturedFrom)
        assertEquals(throughDate.toString(), capturedThrough)
        assertEquals("-360", capturedTzOffset)
        assertEquals("7.5", capturedSleepGoal)

        assertEquals(90, series.size)
        assertEquals(fromDate, series.first().date)
        assertEquals(throughDate, series.last().date)

        // Sparse/gap days remain null (never filled with zeros)
        assertNull(series.first().day)
        assertNull(series.last().day) // Today has no readings yet

        // Measured 0 stays 0 / 0.0
        val zeroPoint = series.single { it.date == zeroDay }
        assertNotNull(zeroPoint.day)
        assertEquals(0, zeroPoint.day?.steps)
        assertEquals(0.0, zeroPoint.day?.strain)
        assertEquals(0.0, zeroPoint.day?.distanceKm)
        assertEquals(0, zeroPoint.day?.activeKcal)
        assertNull(zeroPoint.day?.readiness)

        // Yesterday's readings decoded with strict SDNN vs RMSSD separation and real source labels
        val yestDay = series.single { it.date == yesterday }.day
        assertNotNull(yestDay)
        assertEquals(81, yestDay?.readiness)
        assertEquals(452, yestDay?.sleepMinutes)
        assertEquals(74.25, yestDay?.strain)
        assertEquals(52, yestDay?.restingBpm)
        assertEquals(8420, yestDay?.steps)
        assertEquals(6.31, yestDay?.distanceKm)
        assertEquals(540, yestDay?.activeKcal)
        assertEquals(mapOf(sdnnKey to 63, rmssdKey to 71), yestDay?.hrv)
        assertEquals("Apple Watch Ultra 3", yestDay?.hrvSourceLabels?.get(sdnnKey))
        assertEquals("Pixel Watch 3", yestDay?.hrvSourceLabels?.get(rmssdKey))

        // Criterion 35 dated latest-reading fallback works in release with Vault-backed trends
        var releaseUi = HealthV5UiState(
            core = HealthViewState(),
            scoreDate = throughDate,
            vaultConnected = true,
        )
        assertTrue(reloadTrends(client, throughDate) { releaseUi = it(releaseUi) })

        val latestReadiness = releaseUi.latestReadinessReading()
        assertEquals(ResolvedReading(81, yesterday, isFallback = true), latestReadiness)
        assertEquals("Yesterday", HealthV5Copy.readinessDateLabel(latestReadiness!!.date, throughDate))

        val latestSleep = releaseUi.latestSleepReading()
        assertEquals(ResolvedReading(452, yesterday, isFallback = true), latestSleep)
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(latestSleep!!.date, throughDate))

        val latestSdnn = releaseUi.latestHrvReading(sdnnKey)
        val latestRmssd = releaseUi.latestHrvReading(rmssdKey)
        assertEquals(ResolvedReading(63, yesterday, isFallback = true), latestSdnn)
        assertEquals(ResolvedReading(71, yesterday, isFallback = true), latestRmssd)
        assertEquals("Apple Watch Ultra 3", releaseUi.sourceLabelFor(sdnnKey))
        assertEquals("Pixel Watch 3", releaseUi.sourceLabelFor(rmssdKey))

        val latestRhr = releaseUi.latestRhrReading()
        assertEquals(ResolvedReading(52, yesterday, isFallback = true), latestRhr)
        assertTrue(releaseUi.whyBreakdown(WhyTopic.Readiness).subtitle.startsWith("Yesterday"))
    }

    @Test
    fun emptyVaultResponseReturns90NullSlotsWithNoInventedNumbers() {
        val daysJson = (0 until 90).joinToString(",") { i ->
            val d = fromDate.plusDays(i.toLong())
            """{"date":"$d","readiness":null,"sleep_minutes":null,"strain":null,"hrv":[],"resting_bpm":null,"steps":null,"distance_km":null,"active_kcal":null}"""
        }
        val payload = """{"vault_revision":1,"read_only_health":true,"from":"$fromDate","through":"$throughDate","days":[$daysJson]}"""
        val parsed = parseVaultTrendsPayload(payload, fromDate, throughDate)
        assertTrue(parsed.isEmpty())

        val ui = HealthV5UiState(
            core = HealthViewState(),
            scoreDate = throughDate,
            vaultConnected = true,
            trendPoints = List(90) { i -> TrendPoint(fromDate.plusDays(i.toLong()), null) },
        )
        assertFalse(ui.hasAnyTrendData)
        assertNull(ui.latestReadinessReading())
        assertNull(ui.latestSleepReading())
        assertNull(ui.latestHrvReading())
        assertNull(ui.latestRhrReading())
        assertTrue(ui.emptyTrendsReason().contains("No health history recorded"))
    }

    @Test
    fun unpairedStateShowsCalmInlineReasonAndUnbindingClearsStaleTrends() = runBlocking {
        val unpaired = HealthV5UiState(
            core = HealthViewState(),
            scoreDate = throughDate,
            vaultConnected = false,
            trendPoints = emptyList(),
        )
        val reason = unpaired.emptyTrendsReason()
        assertTrue(reason.contains(HealthV5Copy.VITALS_NOT_LINKED))
        assertFalse(reason.contains("synced from vault", ignoreCase = true))
        assertFalse(unpaired.hasAnyTrendData)

        // Transitioning from paired -> unpaired clears stale cached trend points cleanly
        var pairedUi = HealthV5UiState(
            scoreDate = throughDate,
            vaultConnected = true,
            trendPoints = listOf(TrendPoint(throughDate, VaultTrendDay(readiness = 80))),
            trendError = "Transient error",
        )
        assertFalse(
            reloadTrends(
                repository = null,
                scoreDate = throughDate,
                clearWhenUnbound = true,
            ) { pairedUi = it(pairedUi) },
        )
        assertTrue(pairedUi.trendPoints.isEmpty())
        assertFalse(pairedUi.trendLoading)
        assertNull(pairedUi.trendError)
    }

    @Test
    fun clientFailsClosedOnPlaintextTamperedEnvelopeHttpErrorsAndNonHttps() = runBlocking {
        val deviceId = "android-security-test"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)

        // 1. Plaintext 200 JSON MUST fail closed
        val plaintextClient = VaultTrendsClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "tok" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .header("Content-Type", "application/json")
                    .body("""{"days":[]}""".toResponseBody(jsonMediaType))
                    .build()
            }.build(),
        )
        val plaintextErr = runCatching { plaintextClient.trends90(throughDate) }.exceptionOrNull()
        assertTrue(plaintextErr is IOException)
        assertTrue(plaintextErr!!.message.orEmpty().contains("Expected v2 E2EE response"))

        // 2. Envelope sealed to wrong path (including query string) MUST fail closed
        val wrongPathClient = VaultTrendsClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "tok" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = OkHttpClient.Builder().addInterceptor { chain ->
                val sealedWrong = vaultCodec.seal(
                    "GET",
                    "$VAULT_CANONICAL_TRENDS_PATH?days=90",
                    """{"days":[]}""".encodeToByteArray(),
                )
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                    .body(sealedWrong.toResponseBody(e2eeMediaType))
                    .build()
            }.build(),
        )
        assertTrue(runCatching { wrongPathClient.trends90(throughDate) }.isFailure)

        // 3. HTTP 401 / 503 surface calm VaultTrendsHttpException without inventing data
        for ((code, body, expectedSnippet) in listOf(
            Triple(401, """{"error":"invalid_token","code":"invalid_token"}""", "401"),
            Triple(403, """{"error":"device_revoked","code":"device_revoked"}""", "device_revoked"),
            Triple(503, """{"error":"vault_paused","code":"vault_paused"}""", "503"),
        )) {
            val errClient = VaultTrendsClient(
                base = "https://vault.invalid/".toHttpUrl(),
                deviceToken = { "tok" },
                localKeypair = phoneKeypair,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = deviceId,
                client = OkHttpClient.Builder().addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(code).message("Error")
                        .header("Content-Type", "application/json")
                        .body(body.toResponseBody(jsonMediaType))
                        .build()
                }.build(),
            )
            val err = runCatching { errClient.trends90(throughDate) }.exceptionOrNull()
            assertTrue("Expected VaultTrendsHttpException for $code, got $err", err is VaultTrendsHttpException)
            assertEquals(code, (err as VaultTrendsHttpException).statusCode)
            assertTrue(err.message.contains(expectedSnippet))
        }

        // 4. Remote HTTP base URL rejected
        val httpErr = runCatching {
            VaultTrendsClient(
                base = "http://vault.example.com:8787/".toHttpUrl(),
                deviceToken = { "tok" },
                localKeypair = phoneKeypair,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = deviceId,
                allowDebugLoopbackHttp = true,
            )
        }.exceptionOrNull()
        assertTrue(httpErr is IllegalArgumentException)

        // 5. Invalid date span (> 90 days or reversed) rejected
        assertTrue(runCatching { plaintextClient.history(throughDate.plusDays(1), throughDate) }.isFailure)
        assertTrue(runCatching { plaintextClient.history(throughDate.minusDays(90), throughDate) }.isFailure)
    }

    @Test
    fun releaseWiringAlwaysSelectsVaultTrendRepositoryAndNeverDebugFixtures() = runBlocking {
        val debugRepo = VaultHealthRepository { _, through ->
            mapOf(through to VaultTrendDay(readiness = 99))
        }
        val vaultRepo = VaultHealthRepository { _, through ->
            mapOf(through to VaultTrendDay(readiness = 77))
        }

        // Release builds MUST use vaultRepo even if debug override/repo were hypothetically passed
        assertSame(
            vaultRepo,
            resolveRootTrendRepository(
                isDebugBuild = false,
                hasDebugHealthOverride = false,
                debugTrendRepository = debugRepo,
                vaultTrendRepository = vaultRepo,
            ),
        )
        assertSame(
            vaultRepo,
            resolveRootTrendRepository(
                isDebugBuild = false,
                hasDebugHealthOverride = true,
                debugTrendRepository = debugRepo,
                vaultTrendRepository = vaultRepo,
            ),
        )
        // Release build when unpaired MUST be null (never debug fixtures)
        assertNull(
            resolveRootTrendRepository(
                isDebugBuild = false,
                hasDebugHealthOverride = true,
                debugTrendRepository = debugRepo,
                vaultTrendRepository = null,
            ),
        )

        // Debug builds use vaultRepo by default, and debugRepo ONLY with explicit override
        assertSame(
            vaultRepo,
            resolveRootTrendRepository(
                isDebugBuild = true,
                hasDebugHealthOverride = false,
                debugTrendRepository = debugRepo,
                vaultTrendRepository = vaultRepo,
            ),
        )
        assertSame(
            debugRepo,
            resolveRootTrendRepository(
                isDebugBuild = true,
                hasDebugHealthOverride = true,
                debugTrendRepository = debugRepo,
                vaultTrendRepository = vaultRepo,
            ),
        )
    }

    @Test
    fun trainingSyncControllerExposesRealVaultTrendsRepositoryWhenPairedAndNullWhenUnpaired() = runBlocking {
        val deviceId = "android-ctrl-trends"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)

        var trendsHits = 0
        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals(VAULT_CANONICAL_TRENDS_PATH, req.url.encodedPath)
            trendsHits += 1
            val resp = """
                {
                  "vault_revision": 7,
                  "read_only_health": true,
                  "from": "$fromDate",
                  "through": "$throughDate",
                  "days": [
                    {
                      "date": "$throughDate",
                      "readiness": 84,
                      "sleep_minutes": 470,
                      "strain": 55.5,
                      "hrv": [{"device_id": "watch-1", "method": "sdnn", "value_ms": 65.0, "source_label": "Watch"}],
                      "resting_bpm": 50.0,
                      "steps": 9200
                    }
                  ]
                }
            """.trimIndent()
            val sealed = vaultCodec.seal("GET", VAULT_CANONICAL_TRENDS_PATH, resp.encodeToByteArray())
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(e2eeMediaType))
                .build()
        }.build()

        val scope = CoroutineScope(SupervisorJob())
        try {
            val store = seededStore("ctrl-trends")
            val queueFile = File(folder.root, "ctrl-trends.queue.json")

            // Unpaired -> null trendRepository
            val unpairedCtrl = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = null,
                keyStoreProvider = { error("never called when unpaired") },
                scope = scope,
                httpClient = httpClient,
            )
            assertNull(unpairedCtrl.trendRepository)
            unpairedCtrl.close()

            // Paired -> live VaultTrendsClient wired through the same E2EE credentials
            val creds = VaultSyncCredentials(
                debugBaseUrl = "https://vault.invalid/",
                deviceId = deviceId,
                deviceToken = "pair-token",
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                debugPrivateKeyHex = phoneKeypair.copySecretBytes().joinToString("") { "%02x".format(it) },
            )
            val pairedCtrl = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = creds,
                keyStoreProvider = { error("debug key used") },
                scope = scope,
                httpClient = httpClient,
                sleepGoalMinutesProvider = { 480 },
                zoneIdProvider = { ZoneOffset.UTC },
            )
            assertNotNull(pairedCtrl.trendRepository)
            val points = pairedCtrl.trendRepository!!.trends90(throughDate)
            assertEquals(1, trendsHits)
            assertEquals(90, points.size)
            assertEquals(84, points.last().day?.readiness)
            assertEquals(470, points.last().day?.sleepMinutes)
            pairedCtrl.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun vaultBaselinesRenderExact28DayMedianWhenReadyAndNeverInventWindowMedianWhenUnder7Days() = runBlocking {
        val deviceId = "android-baselines-test"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)

        val sdnnKey = HrvKey("apple_watch_ultra_3", HrvMethod.SDNN)
        val rmssdKey = HrvKey("pixel_watch_3", HrvMethod.RMSSD)
        val oldRmssdKey = HrvKey("fitbit_old", HrvMethod.RMSSD)

        val baselineFrom = throughDate.minusDays(28)
        val baselineThrough = throughDate.minusDays(1)

        // Case A: >= 7 prior days ready for readiness, sleep, strain, rhr, sdnn;
        //         < 7 prior days (2 days, 5 needed) for pixel_watch_3 rmssd;
        //         today has skewed readings (readiness=99, sleep=600, rhr=42, sdnn=95) that MUST NOT affect usual median!
        val payloadReadyAndBuilding = """
            {
              "vault_revision": 88,
              "read_only_health": true,
              "from": "$fromDate",
              "through": "$throughDate",
              "tz_offset_minutes": 0,
              "sleep_goal_hours": 8.0,
              "is_estimate": true,
              "days": [
                {
                  "date": "${throughDate.minusDays(2)}",
                  "readiness": 70,
                  "sleep_minutes": 420,
                  "strain": 50.0,
                  "hrv": [
                    { "device_id": "apple_watch_ultra_3", "method": "sdnn", "value_ms": 58.0, "source_label": "Apple Watch Ultra 3" },
                    { "device_id": "pixel_watch_3", "method": "rmssd", "value_ms": 68.0, "source_label": "Pixel Watch 3" }
                  ],
                  "resting_bpm": 54.0,
                  "steps": 6000
                },
                {
                  "date": "$throughDate",
                  "readiness": 99,
                  "sleep_minutes": 600,
                  "strain": 120.0,
                  "hrv": [
                    { "device_id": "apple_watch_ultra_3", "method": "sdnn", "value_ms": 95.0, "source_label": "Apple Watch Ultra 3" },
                    { "device_id": "pixel_watch_3", "method": "rmssd", "value_ms": 90.0, "source_label": "Pixel Watch 3" }
                  ],
                  "resting_bpm": 42.0,
                  "steps": 18000
                }
              ],
              "baselines": {
                "window_days": 28,
                "min_days": 7,
                "from": "$baselineFrom",
                "through": "$baselineThrough",
                "readiness":     { "median": 82.5,  "days_count": 14, "min_days": 7, "days_needed": 0 },
                "sleep_minutes": { "median": 456.0, "days_count": 21, "min_days": 7, "days_needed": 0 },
                "strain":        { "median": 64.25, "days_count": 18, "min_days": 7, "days_needed": 0 },
                "resting_bpm":   { "median": 53.0,  "days_count": 28, "min_days": 7, "days_needed": 0 },
                "hrv": [
                  {
                    "device_id": "apple_watch_ultra_3",
                    "method": "sdnn",
                    "source_label": "Apple Watch Ultra 3",
                    "median_ms": 60.0,
                    "days_count": 28,
                    "min_days": 7,
                    "days_needed": 0
                  },
                  {
                    "device_id": "pixel_watch_3",
                    "method": "rmssd",
                    "source_label": "Pixel Watch 3",
                    "median_ms": null,
                    "days_count": 2,
                    "min_days": 7,
                    "days_needed": 5
                  }
                ]
              }
            }
        """.trimIndent()

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val sealed = vaultCodec.seal("GET", VAULT_CANONICAL_TRENDS_PATH, payloadReadyAndBuilding.encodeToByteArray())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(e2eeMediaType))
                .build()
        }.build()

        val client = VaultTrendsClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "tok" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = httpClient,
        )

        var ui = HealthV5UiState(scoreDate = throughDate, vaultConnected = true)
        assertTrue(reloadTrends(client, throughDate) { ui = it(ui) })
        assertNotNull(ui.trendBaselines)
        assertEquals(baselineFrom, ui.trendBaselines?.from)
        assertEquals(baselineThrough, ui.trendBaselines?.through)
        assertEquals(HealthV5Copy.TRENDS_SUBTITLE_BASELINES_READY, ui.trendsSubtitle())

        // Readiness: uses Vault's exact 28-day median (82.5, NOT window median of [70, 99] = 84.5), NO fake IQR band
        val readiness = ui.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days7)
        assertEquals(82.5, readiness.median!!, 0.001)
        assertNull(readiness.iqrLow)
        assertNull(readiness.iqrHigh)
        assertEquals("Usual 82.5 (28-day median)", readiness.directionalReadout)
        assertEquals(0, readiness.baselineDaysNeeded)

        // Sleep: converts 456.0 min -> 7.6h
        val sleep = ui.trendChartSeries(TrendMetricKey.Sleep, TrendWindow.Days30)
        assertEquals(7.6, sleep.median!!, 0.001)
        assertNull(sleep.iqrLow)
        assertNull(sleep.iqrHigh)
        assertEquals("Usual 7.6h (28-day median)", sleep.directionalReadout)

        // Activity load (strain)
        val strain = ui.trendChartSeries(TrendMetricKey.Strain, TrendWindow.Days90)
        assertEquals(64.25, strain.median!!, 0.001)
        assertNull(strain.iqrLow)
        assertNull(strain.iqrHigh)
        assertEquals("Usual 64.3 (28-day median)", strain.directionalReadout)

        // RHR
        val rhr = ui.trendChartSeries(TrendMetricKey.RestingHr, TrendWindow.Days7)
        assertEquals(53.0, rhr.median!!, 0.001)
        assertNull(rhr.iqrLow)
        assertNull(rhr.iqrHigh)
        assertEquals("Usual 53 bpm (28-day median)", rhr.directionalReadout)

        // HRV SDNN (28 days ready) -> Vault median 60.0 ms
        val sdnn = ui.trendChartSeries(TrendMetricKey.HrvSdnn, TrendWindow.Days7)
        assertEquals(60.0, sdnn.median!!, 0.001)
        assertNull(sdnn.iqrLow)
        assertNull(sdnn.iqrHigh)
        assertEquals("Usual 60 ms (28-day median)", sdnn.directionalReadout)

        // HRV RMSSD (only 2 prior days -> < 7) -> NO median, NO IQR, single-line "5 more days needed for usual baseline"
        val rmssd = ui.trendChartSeries(TrendMetricKey.HrvRmssd, TrendWindow.Days7)
        assertNull(rmssd.median)
        assertNull(rmssd.iqrLow)
        assertNull(rmssd.iqrHigh)
        assertEquals(5, rmssd.baselineDaysNeeded)
        assertEquals("5 more days needed for usual baseline", rmssd.directionalReadout)
        assertEquals(60.0, ui.trendBaselineMedianForHrv(sdnnKey)!!, 0.001)
        assertNull(ui.trendBaselineMedianForHrv(rmssdKey))

        // Device absent from baselines.hrv (only existed before through - 28) -> 7 more days needed, median null
        val oldRmssdSeries = ui.trendChartSeries(TrendMetricKey.HrvRmssd, TrendWindow.Days90, hrvKeyOverride = oldRmssdKey)
        assertNull(oldRmssdSeries.median)
        assertEquals(7, oldRmssdSeries.baselineDaysNeeded)
        assertEquals("7 more days needed for usual baseline", oldRmssdSeries.directionalReadout)

        // Case B: < 7 prior days across ALL metrics (including 6 prior days -> singular "1 more day" &
        //         0 prior days with today present -> "7 more days", NEVER treating today as usual!)
        //         Also tests defensive rejection if wire erroneously supplies a median when days_count < 7.
        val payloadUnder7 = """
            {
              "vault_revision": 89,
              "read_only_health": true,
              "from": "$fromDate",
              "through": "$throughDate",
              "days": [
                {
                  "date": "$throughDate",
                  "readiness": 88,
                  "sleep_minutes": 480,
                  "strain": 55.0,
                  "resting_bpm": 50.0,
                  "steps": 9000
                }
              ],
              "baselines": {
                "window_days": 28,
                "min_days": 7,
                "from": "$baselineFrom",
                "through": "$baselineThrough",
                "readiness":     { "median": 80.0, "days_count": 6, "min_days": 7, "days_needed": 1 },
                "sleep_minutes": { "median": null, "days_count": 0, "min_days": 7, "days_needed": 7 },
                "strain":        { "median": null, "days_count": 3, "min_days": 7, "days_needed": 4 },
                "resting_bpm":   { "median": null, "days_count": 1, "min_days": 7, "days_needed": 6 },
                "hrv": []
              }
            }
        """.trimIndent()

        val under7Snap = parseVaultTrendsSnapshot(payloadUnder7, fromDate, throughDate)
        val under7Ui = HealthV5UiState(
            scoreDate = throughDate,
            vaultConnected = true,
            trendPoints = listOf(TrendPoint(throughDate, under7Snap.days[throughDate])),
            trendBaselines = under7Snap.baselines,
        )
        assertEquals(HealthV5Copy.TRENDS_SUBTITLE_BUILDING, under7Ui.trendsSubtitle())

        val under7Readiness = under7Ui.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days7)
        assertNull(under7Readiness.median)
        assertNull(under7Readiness.iqrLow)
        assertNull(under7Readiness.iqrHigh)
        assertEquals("1 more day needed for usual baseline", under7Readiness.directionalReadout)
        // Readiness delta on today's score must NOT fabricate a usual median when < 7 prior days
        assertEquals("Personal baseline", readinessDeltaOrReasonText(under7Ui, ResolvedReading(88, throughDate, false)))

        val under7Sleep = under7Ui.trendChartSeries(TrendMetricKey.Sleep, TrendWindow.Days7)
        assertNull(under7Sleep.median)
        assertEquals("7 more days needed for usual baseline", under7Sleep.directionalReadout)

        val under7Strain = under7Ui.trendChartSeries(TrendMetricKey.Strain, TrendWindow.Days7)
        assertNull(under7Strain.median)
        assertEquals("4 more days needed for usual baseline", under7Strain.directionalReadout)

        val under7Rhr = under7Ui.trendChartSeries(TrendMetricKey.RestingHr, TrendWindow.Days7)
        assertNull(under7Rhr.median)
        assertEquals("6 more days needed for usual baseline", under7Rhr.directionalReadout)
    }

    @Test
    fun hrvDeviceSelectionPicksMostRecentlyUsedPerMethodWithDeterministicAscendingTieBreak() {
        val olderAlpha = HrvKey("apple_watch_old", HrvMethod.SDNN)
        val newerOmega = HrvKey("z_watch_new", HrvMethod.SDNN)
        val tieA = HrvKey("band_a", HrvMethod.RMSSD)
        val tieB = HrvKey("band_b", HrvMethod.RMSSD)

        val day15Ago = throughDate.minusDays(15)
        val day2Ago = throughDate.minusDays(2)
        val day1Ago = throughDate.minusDays(1)

        val baselines = VaultTrendBaselines(
            hrv = mapOf(
                olderAlpha to VaultHrvBaseline(olderAlpha, "Old Watch", VaultMetricBaseline(median = 52.0, daysCount = 10, minDays = 7, daysNeeded = 0)),
                newerOmega to VaultHrvBaseline(newerOmega, "New Watch", VaultMetricBaseline(median = 67.0, daysCount = 12, minDays = 7, daysNeeded = 0)),
                tieA to VaultHrvBaseline(tieA, "Band A", VaultMetricBaseline(median = 71.0, daysCount = 9, minDays = 7, daysNeeded = 0)),
                tieB to VaultHrvBaseline(tieB, "Band B", VaultMetricBaseline(median = 79.0, daysCount = 9, minDays = 7, daysNeeded = 0)),
            ),
        )

        val ui = HealthV5UiState(
            scoreDate = throughDate,
            vaultConnected = true,
            trendBaselines = baselines,
            trendPoints = listOf(
                TrendPoint(
                    date = day15Ago,
                    day = VaultTrendDay(
                        hrv = mapOf(olderAlpha to 50),
                        hrvSourceLabels = mapOf(olderAlpha to "Old Watch"),
                    ),
                ),
                TrendPoint(
                    date = day2Ago,
                    day = VaultTrendDay(
                        hrv = mapOf(newerOmega to 66, tieB to 78),
                        hrvSourceLabels = mapOf(newerOmega to "New Watch", tieB to "Band B"),
                    ),
                ),
                TrendPoint(
                    date = day1Ago,
                    day = VaultTrendDay(
                        hrv = mapOf(newerOmega to 68, tieA to 72, tieB to 80),
                        hrvSourceLabels = mapOf(newerOmega to "New Watch", tieA to "Band A", tieB to "Band B"),
                    ),
                ),
            ),
        )

        // SDNN: z_watch_new was used yesterday (day1Ago) vs apple_watch_old 15 days ago -> picks z_watch_new!
        assertEquals(newerOmega, ui.selectPrimaryHrvKey(HrvMethod.SDNN))
        val sdnnSeries = ui.trendChartSeries(TrendMetricKey.HrvSdnn, TrendWindow.Days30)
        assertEquals("New Watch", sdnnSeries.sourceLabel)
        assertEquals(67.0, sdnnSeries.median!!, 0.001)
        // Must NEVER mix olderAlpha's day15Ago value (50) into newerOmega's series!
        assertEquals(listOf(null, 66.0, 68.0), sdnnSeries.points.map { it.value })

        // RMSSD: tieA and tieB both have readings on day1Ago -> deterministic ascending device_id picks band_a!
        assertEquals(tieA, ui.selectPrimaryHrvKey(HrvMethod.RMSSD))
        val rmssdSeries = ui.trendChartSeries(TrendMetricKey.HrvRmssd, TrendWindow.Days30)
        assertEquals("Band A", rmssdSeries.sourceLabel)
        assertEquals(71.0, rmssdSeries.median!!, 0.001)
        // Must NEVER mix tieB's day2Ago value (78) into tieA's series!
        assertEquals(listOf(null, null, 72.0), rmssdSeries.points.map { it.value })
    }

    @Test
    fun trendsSubtitleCoversUnpairedOfflineBuildingAndBaselinesReady() {
        val unpaired = HealthV5UiState(scoreDate = throughDate, vaultConnected = false)
        assertEquals(HealthV5Copy.TRENDS_SUBTITLE_UNPAIRED, unpaired.trendsSubtitle())

        val offlineEmpty = HealthV5UiState(
            scoreDate = throughDate,
            vaultConnected = true,
            core = HealthViewState(offline = true),
        )
        assertEquals("Can't reach your Mac vault", offlineEmpty.trendsSubtitle())

        val offlineWithSaved = offlineEmpty.copy(
            trendPoints = listOf(TrendPoint(throughDate.minusDays(1), VaultTrendDay(readiness = 80))),
        )
        assertEquals("Can't reach your Mac vault · showing saved history", offlineWithSaved.trendsSubtitle())

        val building = HealthV5UiState(
            scoreDate = throughDate,
            vaultConnected = true,
            trendBaselines = VaultTrendBaselines(
                readiness = VaultMetricBaseline(median = null, daysCount = 4, minDays = 7, daysNeeded = 3),
            ),
        )
        assertEquals("7D, 30D, and 90D history from your Mac vault", building.trendsSubtitle())
    }
}

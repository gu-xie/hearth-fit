package app.hearthfit.android.ui.health

import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CanonicalVaultBindingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val testDate = LocalDate.of(2028, 1, 10)
    private val json = Json { ignoreUnknownKeys = true }

    private fun buildCanonicalFeedJson(
        date: LocalDate = testDate,
        readinessStatus: String = "ready",
        readinessScore: String = "82.0",
        sleepGoalHours: Double = 8.0,
        missingReasons: List<String> = emptyList(),
        baselineDays: Int = 28,
        includeRmssd: Boolean = true,
        sdnnMs: Int = 64,
        rmssdMs: Int = 58,
        rhrBpm: Int = 51,
        steps: Int = 9420,
        triageItemsJson: String = "[]",
        triageConflictsJson: String = "[]",
    ): String {
        val dayStartMs = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        val missingJson = missingReasons.joinToString(",") { "\"$it\"" }
        val historyCount = minOf(baselineDays, 7)
        val historyDates = (historyCount downTo 1).map { date.minusDays(it.toLong()).toString() }
        val sleepHist = historyDates.joinToString(",") { """{"date":"$it","asleep_duration_ms":27720000}""" }
        val sdnnHist = historyDates.joinToString(",") { """{"date":"$it","value":60.0}""" }
        val rmssdHist = historyDates.joinToString(",") { """{"date":"$it","value":54.0}""" }
        val rhrHist = historyDates.joinToString(",") { """{"date":"$it","value":53.0}""" }
        val baselines = buildList {
            add(
                """{"method":"sdnn","device_id":"watch-ultra-3","source_label":"Apple Watch Ultra 3","latest_value_ms":$sdnnMs.0,"baseline_median_ms":58.0,"baseline_days":$baselineDays,"history_7d":[$sdnnHist]}""",
            )
            if (includeRmssd) {
                add(
                    """{"method":"rmssd","device_id":"fitbit-air","source_label":"Fitbit Air","latest_value_ms":$rmssdMs.0,"baseline_median_ms":54.0,"baseline_days":$baselineDays,"history_7d":[$rmssdHist]}""",
                )
            }
        }.joinToString(",")
        val hrvScoresJson = if (readinessStatus == "ready") {
            """[{"device_id":"watch-ultra-3","method":"sdnn","score":80},{"device_id":"fitbit-air","method":"rmssd","score":78}]"""
        } else {
            "[]"
        }
        return """
        {
          "vault_revision": 12,
          "read_only_health": true,
          "canonical_workouts": [
            {
              "id": "cw-push",
              "primary_key": {"ecosystem":"apple_health","origin_record_id":"push-watch"},
              "primary_source_label": "Apple Watch Ultra 3",
              "source_keys": [
                {"ecosystem":"apple_health","origin_record_id":"push-watch"},
                {"ecosystem":"hearth_fit","origin_record_id":"push-sets"}
              ],
              "title": "Push A",
              "subtype": "traditional_strength_training",
              "start_ms": ${dayStartMs + 378 * 60_000L},
              "end_ms": ${dayStartMs + 430 * 60_000L},
              "duration_ms": 3120000,
              "richness_breakdown": {
                "hearth_fit_sets_pts": 0,
                "hr_series_pts": 3,
                "active_energy_pts": 1,
                "extras_pts": 1,
                "total": 5
              },
              "avg_hr_bpm": {"value":128.0,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-watch"},"source_label":"Apple Watch Ultra 3"},
              "active_energy_kcal": {"value":342.0,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-watch"},"source_label":"Apple Watch Ultra 3"},
              "attached_sets": [{"set_id":"s1","exercise":"Bench","reps":5,"weight_kg":84.0}],
              "attached_reviews": []
            },
            {
              "id": "cw-ride",
              "primary_key": {"ecosystem":"health_connect","origin_record_id":"ride-peloton"},
              "primary_source_label": "Peloton",
              "source_keys": [
                {"ecosystem":"health_connect","origin_record_id":"ride-peloton"},
                {"ecosystem":"health_connect","origin_record_id":"ride-pixel"}
              ],
              "title": "30 min HIIT Ride",
              "subtype": "cycling",
              "start_ms": ${dayStartMs + 735 * 60_000L},
              "end_ms": ${dayStartMs + 765 * 60_000L},
              "duration_ms": 1800000,
              "richness_breakdown": {"hr_series_pts":3,"distance_pts":2,"active_energy_pts":1,"total":6},
              "distance_meters": {"value":14200.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "active_energy_kcal": {"value":338.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "attached_sets": [],
              "attached_reviews": []
            }
          ],
          "health_summary": {
            "date": "$date",
            "readiness": {
              "status": "$readinessStatus",
              "score": $readinessScore,
              "components": {
                "hrv_score": ${if (readinessStatus == "ready") "80.0" else "null"},
                "rhr_score": ${if (readinessStatus == "ready") "70.0" else "null"},
                "sleep_score": ${if (readinessStatus == "ready") "97.0" else "null"}
              },
              "inputs": {
                "sleep_goal_hours": $sleepGoalHours,
                "hrv_device_id": "watch-ultra-3",
                "hrv_method": "sdnn",
                "hrv_baseline_days": $baselineDays,
                "rhr_baseline_days": $baselineDays,
                "rhr_baseline_bpm": 53.0
              },
              "missing_reasons": [$missingJson]
            },
            "readiness_components": {"hrv_scores": $hrvScoresJson},
            "sleep": {
              "last_night": {
                "date": "$date",
                "start_ms": ${dayStartMs - 44 * 60_000L},
                "end_ms": ${dayStartMs + 458 * 60_000L},
                "asleep_duration_ms": 27720000,
                "in_bed_duration_ms": 30120000,
                "efficiency": 0.92,
                "stages": [],
                "stage_totals_ms": {"awake_ms":1380000,"rem_ms":6120000,"core_ms":14700000,"deep_ms":5520000,"unspecified_ms":0},
                "sources": ["Apple Watch Ultra 3", "Fitbit Air"]
              },
              "naps": [
                {"date":"$date","start_ms":${dayStartMs + 852 * 60_000L},"end_ms":${dayStartMs + 880 * 60_000L},"asleep_duration_ms":1680000,"stages":[],"sources":["Apple Watch Ultra 3"]}
              ],
              "history_7d": [$sleepHist],
              "seven_day_average_asleep_ms": 27720000,
              "sources": ["Apple Watch Ultra 3", "Fitbit Air"]
            },
            "hrv": {
              "selected": {"method":"sdnn","device_id":"watch-ultra-3","value_ms":$sdnnMs.0},
              "baselines": [$baselines]
            },
            "resting_hr": {
              "latest_bpm": $rhrBpm.0,
              "baseline_median_bpm": 53.0,
              "baseline_days": $baselineDays,
              "selected_source_label": "Apple Watch Ultra 3",
              "history_7d": [$rhrHist],
              "sources": ["Apple Watch Ultra 3"]
            },
            "strain": {
              "daily_load": 91.4,
              "contributors": [
                {"kind":"workout","id":"cw-push","label":"Push A","load":52.0,"active_minutes":52.0,"effort_used":5.0,"used_default_effort":true},
                {"kind":"workout","id":"cw-ride","label":"30 min HIIT Ride","load":30.0,"active_minutes":30.0,"effort_used":5.0,"used_default_effort":true},
                {"kind":"daily_steps","label":"Daily Steps","load":9.4,"used_default_effort":false,"steps":$steps}
              ],
              "seven_day_average": 84.0,
              "history_7d": []
            },
            "daily_activity": {
              "steps": $steps,
              "distance_meters": 7200.0,
              "active_energy_kcal": 680.0,
              "may_include_duplicates": false
            }
          },
          "triage_items": $triageItemsJson,
          "triage_conflicts": $triageConflictsJson
        }
        """.trimIndent()
    }

    @Test
    fun canonicalFeedCoordinatorDecodesReadyAndNotEnoughDataReadiness() = runBlocking {
        val readySession = HealthSession(File(folder.root, "ready.json"))
        val readyCoordinator = HealthV2VaultCoordinator(
            session = readySession,
            feedSource = CanonicalFeedSource { d, _ -> buildCanonicalFeedJson(date = d) },
        )
        val (readyCore, readyMeta) = requireNotNull(readyCoordinator.refreshCanonicalFeed(testDate))
        val readyUi = HealthV2UiState(core = readyCore, scoreDate = testDate, feedMeta = readyMeta)
        assertEquals(82, readyUi.readinessScore)
        assertEquals("82", readyUi.readinessText)
        assertTrue(readyUi.canExplain(WhyTopic.Readiness))
        assertEquals(91.4, readyCore.metrics?.strain ?: 0.0, 0.05)
        assertEquals(2, readyCore.day?.sleepTimeline?.size)
        assertEquals(92, readyMeta.sleepStages?.deepMinutes)
        assertEquals(64, readyCore.day?.hrvMs?.get(HrvKey("watch-ultra-3", HrvMethod.SDNN)))
        assertEquals(58, readyCore.day?.hrvMs?.get(HrvKey("fitbit-air", HrvMethod.RMSSD)))

        // Absent / not_enough_data readiness stays null -> "—" + reason AND canExplain(Readiness) == false
        val missingSession = HealthSession(File(folder.root, "missing.json"))
        val missingCoordinator = HealthV2VaultCoordinator(
            session = missingSession,
            feedSource = CanonicalFeedSource { d, _ ->
                buildCanonicalFeedJson(
                    date = d,
                    readinessStatus = "not_enough_data",
                    readinessScore = "null",
                    missingReasons = listOf("hrv_baseline_insufficient", "sleep_missing"),
                    baselineDays = 5,
                )
            },
        )
        val (missingCore, missingMeta) = requireNotNull(missingCoordinator.refreshCanonicalFeed(testDate))
        val missingUi = HealthV2UiState(core = missingCore, scoreDate = testDate, feedMeta = missingMeta)
        assertNull(missingUi.readinessScore)
        assertEquals("—", missingUi.readinessText)
        assertEquals("Not enough HRV baseline data · Missing sleep", missingUi.readinessMissingReason)
        assertFalse(missingUi.canExplain(WhyTopic.Readiness))
    }

    @Test
    fun sleepGoalMismatchWaitsForUpdatedVaultSnapshot() {
        val snapshot = CanonicalVaultFeedParser.parse(buildCanonicalFeedJson(sleepGoalHours = 8.0), testDate)
        val core = HealthViewState(day = snapshot.day, goalMinutes = 480)
        assertEquals(82, core.metrics?.readiness)

        val changed = core.setGoal(510)
        assertNull(changed.metrics?.readiness)
        assertEquals("—", changed.readinessText)
        assertEquals("Waiting for updated sleep goal", changed.missingReason(Metric.Readiness))

        val uiState = HealthV2UiState(core = changed, scoreDate = testDate, feedMeta = snapshot.meta)
        assertEquals("8.5h", uiState.sleepGoalHoursLabel)
        assertEquals("Waiting for updated sleep goal", uiState.readinessMissingReason)
        assertFalse(uiState.canExplain(WhyTopic.Readiness))
    }

    @Test
    fun canonicalVaultHealthRepositoryReturns90SlotsPreservesGapsAndSeparatesHrvMethods() = runBlocking {
        val dayA = testDate.minusDays(89)
        val dayB = testDate.minusDays(10)
        val dayC = testDate
        val payloads = mapOf(
            dayA to buildCanonicalFeedJson(date = dayA, sdnnMs = 56, rmssdMs = 62, rhrBpm = 54, steps = 7000),
            dayB to buildCanonicalFeedJson(date = dayB, sdnnMs = 60, rmssdMs = 65, rhrBpm = 52, steps = 8200),
            dayC to buildCanonicalFeedJson(date = dayC, sdnnMs = 64, rmssdMs = 58, rhrBpm = 51, steps = 9420),
        )
        val repo = CanonicalVaultHealthRepository(
            source = CanonicalFeedSource { date, _ -> payloads[date] },
            sleepGoalProvider = { 480 },
        )
        val coordinator = HealthV2VaultCoordinator(
            session = HealthSession(File(folder.root, "trends.json")),
            vaultRepository = repo,
        )

        val points = coordinator.loadTrends90(testDate)
        assertEquals(90, points.size)
        assertNotNull(points.first().day)
        assertNull(points[1].day)
        assertNull(points[88].day)
        assertNotNull(points.last().day)

        val uiState = HealthV2UiState(scoreDate = testDate, trendPoints = points)
        val sdnn90 = uiState.trendChartSeries(TrendMetricKey.HrvSdnn, TrendWindow.Days90)
        val rmssd90 = uiState.trendChartSeries(TrendMetricKey.HrvRmssd, TrendWindow.Days90)
        assertEquals(90, sdnn90.points.size)
        assertEquals(90, rmssd90.points.size)
        assertEquals(87, sdnn90.points.count { it.value == null })
        assertEquals(64.0, sdnn90.latestValue ?: 0.0, 0.01)
        assertEquals(58.0, rmssd90.latestValue ?: 0.0, 0.01)
        assertEquals(60.0, sdnn90.median ?: 0.0, 0.01)
        assertEquals(62.0, rmssd90.median ?: 0.0, 0.01)
        assertTrue(sdnn90.disclaimer.contains("Not medical advice"))
    }

    @Test
    fun unifiedConflictCoordinatorListsBothKindsRetainsOnFailureAndRoutesEachToOwnEndpoint() = runBlocking {
        val syncJson = """{"conflict_id":"sync-conflict-24","entity_id":"a|b","accepted_value":"pair","incoming_value":"keep_separate","accepted_by_device_id":"iPhone","incoming_by_device_id":"Pixel","status":"open"}"""
        var syncOpen = true
        var syncResolveAttempts = 0
        val syncPaths = mutableListOf<String>()

        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            syncPaths.add("${req.method} ${req.url.encodedPath}")
            if (req.method == "GET") {
                val list = if (syncOpen) "[$syncJson]" else "[]"
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("""{"open_count":${if (syncOpen) 1 else 0},"conflicts":$list}""".toResponseBody()).build()
            } else {
                syncResolveAttempts++
                val buf = Buffer()
                req.body!!.writeTo(buf)
                val body = buf.readUtf8()
                if (syncResolveAttempts == 1) {
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                        .code(500).message("Failure").body("{}".toResponseBody()).build()
                } else {
                    assertEquals("""{"choice":"apply_incoming"}""", body)
                    syncOpen = false
                    val resolved = syncJson.replace("open", "resolved_apply_incoming")
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body("""{"ok":true,"conflict":$resolved}""".toResponseBody()).build()
                }
            }
        }.build()

        val e2eeCodec = object : CanonicalE2eeCodec {
            override fun seal(method: String, path: String, plaintext: ByteArray): ByteArray {
                val env = E2eeEnvelopeWire(
                    version = 2,
                    deviceId = "pixel-test",
                    ephemeralPubkeyB64 = Base64.getEncoder().encodeToString("$method:$path".encodeToByteArray()),
                    nonceB64 = Base64.getEncoder().encodeToString("nonce".encodeToByteArray()),
                    ciphertextB64 = Base64.getEncoder().encodeToString(plaintext),
                )
                return json.encodeToString(env).encodeToByteArray()
            }

            override fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray {
                val env = json.decodeFromString<E2eeEnvelopeWire>(envelopeBytes.decodeToString())
                assertEquals(2, env.version)
                return Base64.getDecoder().decode(env.ciphertextB64)
            }
        }

        val canonicalConflictJson = """
            {
              "conflict_id": "triage-conflict-32",
              "target_key": "health_connect:c1-peloton|apple_health:c1-ultra3",
              "base_revision": 41,
              "proposal_a": {
                "device_id": "iPhone",
                "mutation_id": "m-1",
                "action": {"Merge":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}]}},
                "decided_at": "08:14"
              },
              "proposal_b": {
                "device_id": "Pixel",
                "mutation_id": "m-2",
                "action": {"KeepSeparate":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}]}},
                "decided_at": "08:19"
              },
              "status": "open",
              "created_revision": 42,
              "created_at": "2028-01-10T08:20:00Z"
            }
        """.trimIndent()
        var canonicalOpen = true
        var canonicalResolveAttempts = 0
        val canonicalPaths = mutableListOf<String>()
        val e2eeMedia = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        val canonicalClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            canonicalPaths.add("${req.method} $path")
            if (req.method == "GET") {
                val list = if (canonicalOpen) "[$canonicalConflictJson]" else "[]"
                val sealed = e2eeCodec.seal("GET", path, """{"vault_revision":42,"triage_conflicts":$list}""".encodeToByteArray())
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                    .body(sealed.toResponseBody(e2eeMedia)).build()
            } else {
                canonicalResolveAttempts++
                assertTrue(req.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE))
                val buf = Buffer()
                req.body!!.writeTo(buf)
                val opened = e2eeCodec.open("POST", path, buf.readByteArray()).decodeToString()
                val obj = Json.parseToJsonElement(opened) as JsonObject
                assertEquals("apply_first", obj["resolution"]?.jsonPrimitive?.content)
                assertTrue(!obj["mutation_id"]?.jsonPrimitive?.content.isNullOrBlank())
                if (canonicalResolveAttempts == 1) {
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                        .code(503).message("Unavailable").body("""{"error":"unavailable"}""".toResponseBody()).build()
                } else {
                    canonicalOpen = false
                    val resolved = canonicalConflictJson.replace("\"status\": \"open\"", "\"status\": \"resolved_first\"")
                    val sealed = e2eeCodec.seal("POST", path, """{"vault_revision":43,"conflict":$resolved}""".encodeToByteArray())
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMedia)).build()
                }
            }
        }.build()

        val unifiedInbox = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox("https://vault.invalid/".toHttpUrl(), { "device-token" }, syncClient),
            canonicalTransport = HttpCanonicalTriageConflictTransport(
                base = "https://vault.invalid/".toHttpUrl(),
                deviceToken = { "device-token" },
                e2eeCodec = e2eeCodec,
                client = canonicalClient,
            ),
        )
        val coordinator = HealthV2VaultCoordinator(
            session = HealthSession(File(folder.root, "unified.json")),
            feedSource = CanonicalFeedSource { d, _ -> buildCanonicalFeedJson(date = d) },
            unifiedConflictInbox = unifiedInbox,
        )

        val listed = coordinator.refreshUnifiedConflicts()
        assertEquals(2, listed.size)
        val syncItem = listed.single { it.kind == ConflictKind.SyncConflict }
        val canonicalItem = listed.single { it.kind == ConflictKind.CanonicalTriage }

        val uiWithConflicts = HealthV2UiState(unifiedConflicts = listed)
        assertTrue(uiWithConflicts.hasAnyConflict)
        assertEquals(2, uiWithConflicts.openConflictCount)
        assertEquals("!", uiWithConflicts.badgeText)

        // Failed resolve on #24 retains BOTH conflicts untouched
        val failedSync = coordinator.resolveUnifiedConflict(syncItem, UnifiedConflictChoice.Second, testDate)
        assertFalse(failedSync.isSuccess)
        assertNotNull(failedSync.error)
        assertEquals(2, failedSync.remainingConflicts.size)

        // Successful resolve on #24 routes strictly to /api/v1/sync/conflicts/sync-conflict-24/resolve and refreshes feed
        val resolvedSync = coordinator.resolveUnifiedConflict(syncItem, UnifiedConflictChoice.Second, testDate)
        assertTrue(resolvedSync.isSuccess)
        assertEquals(1, resolvedSync.remainingConflicts.size)
        assertEquals(ConflictKind.CanonicalTriage, resolvedSync.remainingConflicts.single().kind)
        assertEquals(82, resolvedSync.refreshedState?.metrics?.readiness)
        assertTrue("POST /api/v1/sync/conflicts/sync-conflict-24/resolve" in syncPaths)

        // Failed resolve on #32 retains #32 conflict untouched
        val failedCanonical = coordinator.resolveUnifiedConflict(canonicalItem, UnifiedConflictChoice.First, testDate)
        assertFalse(failedCanonical.isSuccess)
        assertEquals(1, failedCanonical.remainingConflicts.size)

        // Successful resolve on #32 routes strictly to /api/v1/sync/canonical/triage/conflicts/triage-conflict-32/resolve
        val resolvedCanonical = coordinator.resolveUnifiedConflict(canonicalItem, UnifiedConflictChoice.First, testDate)
        assertTrue(resolvedCanonical.isSuccess)
        assertTrue(resolvedCanonical.remainingConflicts.isEmpty())
        assertEquals("resolved_first", resolvedCanonical.resolved?.canonicalConflict?.status)
        assertTrue("POST /api/v1/sync/canonical/triage/conflicts/triage-conflict-32/resolve" in canonicalPaths)
    }

    @Test
    fun selectionScopedReducersPersistEditsAndPreserveInlineNavigationOnUndo() {
        val watch = Recording("w1", "Apple Watch Ultra 3", "07:12–07:42", richness = 6, activeMinutes = 30, watch = true)
        val bike = Recording("b1", "Peloton", "07:14–07:44", richness = 5, activeMinutes = 30)
        val conflict = Conflict(
            listOf(
                DeviceChoice("iPhone", "08:14", Decision.Merge("b1")),
                DeviceChoice("Pixel", "08:19", Decision.Separate),
            ),
        )
        val duplicate = UnifiedWorkout("Indoor Cycling", listOf(watch, bike), needsReview = true, reason = "Start times differ")
        val conflicted = duplicate.copy(conflict = conflict)
        val canonical = UnifiedWorkout("Push A", listOf(watch.copy(id = "p1", activeMinutes = 52)))

        val strainPage = HealthViewState(route = WorkoutRoute(listOf(canonical, duplicate))).navigate(HealthPage.Strain)
        val reviewed = strainPage.reviewWorkout(canonical.ids, 8)
        assertNull(reviewed.route.selected)
        assertEquals(8, reviewed.route.workouts.first().reviewedEffort)
        val undoneReview = reviewed.undo()
        assertEquals(HealthPage.Strain, undoneReview.route.page)
        assertNull(undoneReview.route.selected)
        assertNull(undoneReview.route.workouts.first().reviewedEffort)

        val merged = strainPage.mergeWorkout(duplicate.ids, primary = bike)
        assertEquals(0, merged.unresolved)
        val mergedItem = merged.route.workouts.last()
        assertEquals(bike, mergedItem.primary)
        assertTrue(mergedItem.manualPrimary)
        assertNull(merged.undo().route.selected)

        val repicked = merged.pickPrimaryFor(mergedItem.ids, watch)
        assertEquals(watch, repicked.route.workouts.last().primary)
        assertEquals(bike, repicked.undo().route.workouts.last().primary)

        val separated = merged.separateWorkout(mergedItem.ids)
        assertEquals(3, separated.route.workouts.size)
        assertEquals(2, separated.undo().route.workouts.size)

        val conflictBase = HealthViewState(route = WorkoutRoute(listOf(canonical, conflicted))).navigate(HealthPage.Inbox)
        val resolved = conflictBase.resolveLocalConflict(conflicted.ids, conflict.choices.first())
        assertTrue(resolved.conflicts.isEmpty())
        assertNull(resolved.undo().route.selected)
        assertEquals(1, resolved.undo().conflicts.size)
    }
}

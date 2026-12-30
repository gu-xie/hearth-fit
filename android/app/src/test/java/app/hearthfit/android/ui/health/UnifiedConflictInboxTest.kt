package app.hearthfit.android.ui.health

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedConflictInboxTest {
    private val testJson = Json { ignoreUnknownKeys = true }

    /**
     * Test codec verifying mandatory v2 `E2eeEnvelopeWire` framing and `(method, path)` binding
     * without requiring native X25519 keys in unit tests.
     */
    private class LoopbackV2E2eeCodec(
        private val deviceId: String = "phone_alpha",
    ) : CanonicalE2eeCodec {
        private val json = Json { ignoreUnknownKeys = true }
        val sealedOperations = mutableListOf<Pair<String, String>>()
        val openedOperations = mutableListOf<Pair<String, String>>()

        override fun seal(method: String, path: String, plaintext: ByteArray): ByteArray {
            sealedOperations += method to path
            val envelope = E2eeEnvelopeWire(
                version = 2,
                deviceId = deviceId,
                ephemeralPubkeyB64 = Base64.getEncoder().encodeToString("eph-$method-$path".encodeToByteArray()),
                nonceB64 = Base64.getEncoder().encodeToString("nonce-24-bytes-fixture!!".encodeToByteArray()),
                ciphertextB64 = Base64.getEncoder().encodeToString(plaintext),
            )
            return json.encodeToString(envelope).encodeToByteArray()
        }

        override fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray {
            openedOperations += method to path
            val envelope = json.decodeFromString<E2eeEnvelopeWire>(envelopeBytes.decodeToString())
            check(envelope.version == 2) { "Expected E2EE v2 envelope, got v${envelope.version}" }
            check(envelope.deviceId == deviceId) { "Unexpected envelope device_id: ${envelope.deviceId}" }
            return Base64.getDecoder().decode(envelope.ciphertextB64)
        }
    }

    private fun sealServerPayload(
        codec: LoopbackV2E2eeCodec,
        method: String,
        path: String,
        plaintextJson: String,
    ): ByteArray = codec.seal(method, path, plaintextJson.encodeToByteArray())

    private val sampleSyncConflictJson = """
        {
          "conflict_id": "sync-conflict-1",
          "entity_id": "apple_health:wk_101|health_connect:wk_102",
          "accepted_value": "pair",
          "incoming_value": "keep_separate",
          "accepted_by_device_id": "phone_alpha",
          "incoming_by_device_id": "phone_beta",
          "status": "open"
        }
    """.trimIndent()

    private val sampleCanonicalConflictJson = """
        {
          "conflict_id": "triage_conflict_202",
          "target_key": "pair:apple_health:wk_201|health_connect:wk_202",
          "base_revision": 12,
          "proposal_a": {
            "device_id": "phone_alpha",
            "mutation_id": "mut-a-1",
            "action": {
              "Merge": {
                "keys": [
                  {"ecosystem": "apple_health", "origin_record_id": "wk_201"},
                  {"ecosystem": "health_connect", "origin_record_id": "wk_202"}
                ],
                "manual_primary": null
              }
            },
            "decided_at": "2026-12-30T19:00:00Z"
          },
          "proposal_b": {
            "device_id": "phone_beta",
            "mutation_id": "mut-b-1",
            "action": {
              "KeepSeparate": {
                "keys": [
                  {"ecosystem": "apple_health", "origin_record_id": "wk_201"},
                  {"ecosystem": "health_connect", "origin_record_id": "wk_202"}
                ]
              }
            },
            "decided_at": "2026-12-30T19:01:00Z"
          },
          "status": "open",
          "resolved_action": null,
          "resolved_by_device_id": null,
          "created_revision": 13,
          "resolved_revision": null,
          "created_at": "2026-12-30T19:02:00Z",
          "resolved_at": null
        }
    """.trimIndent()

    @Test
    fun refreshLoadsBothKindsAndResolvesEachViaItsOwnEndpoint() = runBlocking {
        val codec = LoopbackV2E2eeCodec("phone_alpha")
        val observedRequests = mutableListOf<String>()
        var capturedCanonicalResolveBody: JsonObject? = null
        var capturedSyncResolveBody: String? = null

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer device-fixture-token", request.header("Authorization"))
            assertNull(request.header("x-pulsebridge-owner-token"))
            observedRequests += "${request.method} ${request.url.encodedPath}"

            when {
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/conflicts" -> {
                    assertEquals("open", request.url.queryParameter("status"))
                    assertEquals("triage_decision", request.url.queryParameter("entity_type"))
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }

                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/canonical/feed" -> {
                    val feedPlaintext = """
                        {
                          "vault_revision": 13,
                          "read_only_health": true,
                          "triage_conflicts": [$sampleCanonicalConflictJson]
                        }
                    """.trimIndent()
                    val sealed = sealServerPayload(codec, "GET", "/api/v1/sync/canonical/feed", feedPlaintext)
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                request.method == "POST" && request.url.encodedPath == "/api/v1/sync/conflicts/sync-conflict-1/resolve" -> {
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    capturedSyncResolveBody = buffer.readUtf8()
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"ok":true,"conflict":${sampleSyncConflictJson.replace("\"open\"", "\"resolved_apply_incoming\"")}}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }

                request.method == "POST" &&
                    request.url.encodedPath == "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve" -> {
                    assertTrue(
                        request.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE),
                    )
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val opened = codec.open(
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        buffer.readByteArray(),
                    )
                    capturedCanonicalResolveBody = testJson.parseToJsonElement(opened.decodeToString()).jsonObject

                    val resolvedJson = sampleCanonicalConflictJson.replace("\"open\"", "\"resolved_first\"")
                    val responsePlaintext = """
                        {
                          "vault_revision": 14,
                          "conflict": $resolvedJson,
                          "applied_decision_id": "dec-55"
                        }
                    """.trimIndent()
                    val sealed = sealServerPayload(
                        codec,
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        responsePlaintext,
                    )
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        }.build()

        val base = "https://vault.invalid/".toHttpUrl()
        val syncInbox = VaultConflictInbox(base, { "device-fixture-token" }, client)
        val canonicalTransport = HttpCanonicalTriageConflictTransport(
            base = base,
            deviceToken = { "device-fixture-token" },
            e2eeCodec = codec,
            client = client,
        )
        val unified = UnifiedConflictInbox(
            syncInbox = syncInbox,
            canonicalTransport = canonicalTransport,
            mutationIdGenerator = { "resolve-mut-fixed-1" },
            decidedAtProvider = { "2026-12-30T20:00:00Z" },
        )

        unified.refresh()
        assertTrue(unified.lastRefreshErrors.value.isEmpty())
        assertEquals(2, unified.conflicts.value.size)

        val syncItem = unified.conflicts.value[0]
        assertEquals(ConflictKind.SyncConflict, syncItem.kind)
        assertEquals("sync-conflict-1", syncItem.id)
        assertEquals("phone_alpha", syncItem.first.deviceId)
        assertEquals("Pair workouts", syncItem.first.label)
        assertEquals("pair", syncItem.first.rawSummary)
        assertEquals("phone_beta", syncItem.second.deviceId)
        assertEquals("Keep separate", syncItem.second.label)
        assertEquals("keep_separate", syncItem.second.rawSummary)

        val canonicalItem = unified.conflicts.value[1]
        assertEquals(ConflictKind.CanonicalTriage, canonicalItem.kind)
        assertEquals("triage_conflict_202", canonicalItem.id)
        assertEquals("phone_alpha", canonicalItem.first.deviceId)
        assertEquals("Merge workouts", canonicalItem.first.label)
        assertEquals("2026-12-30T19:00:00Z", canonicalItem.first.timestamp)
        assertTrue(canonicalItem.first.rawSummary.contains("apple_health:wk_201"))
        assertEquals("phone_beta", canonicalItem.second.deviceId)
        assertEquals("Keep separate", canonicalItem.second.label)
        assertEquals("2026-12-30T19:01:00Z", canonicalItem.second.timestamp)
        assertTrue(canonicalItem.second.rawSummary.contains("health_connect:wk_202"))

        // Resolve #24 SyncConflict -> hits ONLY /api/v1/sync/conflicts/{id}/resolve and keeps #32 open
        val resolvedSync = unified.resolve(syncItem, UnifiedConflictChoice.Second)
        assertEquals("resolved_apply_incoming", resolvedSync.syncConflict?.status)
        assertEquals("""{"choice":"apply_incoming"}""", capturedSyncResolveBody)
        assertEquals(listOf(canonicalItem), unified.conflicts.value)

        // Resolve #32 CanonicalTriage -> hits ONLY /api/v1/sync/canonical/triage/conflicts/{id}/resolve
        val resolvedCanonical = unified.resolve(canonicalItem, UnifiedConflictChoice.First)
        assertEquals("resolved_first", resolvedCanonical.canonicalConflict?.status)
        assertEquals("resolve-mut-fixed-1", capturedCanonicalResolveBody?.get("mutation_id")?.jsonPrimitive?.content)
        assertEquals("apply_first", capturedCanonicalResolveBody?.get("resolution")?.jsonPrimitive?.content)
        assertEquals("2026-12-30T20:00:00Z", capturedCanonicalResolveBody?.get("decided_at")?.jsonPrimitive?.content)
        assertTrue(unified.conflicts.value.isEmpty())

        assertEquals(
            listOf(
                "GET /api/v1/sync/conflicts",
                "GET /api/v1/sync/canonical/feed",
                "POST /api/v1/sync/conflicts/sync-conflict-1/resolve",
                "POST /api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
            ),
            observedRequests,
        )
    }

    @Test
    fun failedResolveOnEitherKindRetainsBothDecisionsUntouched() = runBlocking {
        val codec = LoopbackV2E2eeCodec("phone_alpha")
        var canonicalResolveAttempts = 0

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/conflicts" ->
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()

                request.method == "POST" && request.url.encodedPath == "/api/v1/sync/conflicts/sync-conflict-1/resolve" ->
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(500)
                        .message("Server Error")
                        .body("""{"error":"internal_error"}""".toResponseBody("application/json".toMediaType()))
                        .build()

                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/canonical/feed" -> {
                    val sealed = sealServerPayload(
                        codec,
                        "GET",
                        "/api/v1/sync/canonical/feed",
                        """{"vault_revision":13,"triage_conflicts":[$sampleCanonicalConflictJson]}""",
                    )
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                request.method == "POST" &&
                    request.url.encodedPath == "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve" -> {
                    canonicalResolveAttempts++
                    if (canonicalResolveAttempts == 1) {
                        Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(500)
                            .message("Server Error")
                            .body("""{"error":"vault_error"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    } else {
                        // Return mismatched status (resolved_first when apply_second was requested)
                        val mismatched = sampleCanonicalConflictJson.replace("\"open\"", "\"resolved_first\"")
                        val sealed = sealServerPayload(
                            codec,
                            "POST",
                            "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                            """{"vault_revision":14,"conflict":$mismatched,"applied_decision_id":"dec-99"}""",
                        )
                        Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                            .build()
                    }
                }

                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        }.build()

        val base = "https://vault.invalid/".toHttpUrl()
        val unified = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox(base, { "device-fixture-token" }, client),
            canonicalTransport = HttpCanonicalTriageConflictTransport(base, { "device-fixture-token" }, codec, client),
        )
        unified.refresh()
        val syncItem = unified.conflicts.value.first { it.kind == ConflictKind.SyncConflict }
        val canonicalItem = unified.conflicts.value.first { it.kind == ConflictKind.CanonicalTriage }

        // HTTP 500 on #24 sync conflict leaves both items and both decisions intact
        assertTrue(runCatching { unified.resolve(syncItem, UnifiedConflictChoice.First) }.exceptionOrNull() is IOException)
        assertEquals(2, unified.conflicts.value.size)

        // HTTP 500 on #32 canonical conflict leaves both items and both decisions intact
        assertTrue(
            runCatching { unified.resolve(canonicalItem, UnifiedConflictChoice.Second) }.exceptionOrNull() is IOException,
        )
        assertEquals(2, unified.conflicts.value.size)

        // Mismatched resolution status on #32 canonical conflict ALSO leaves both items intact
        assertTrue(
            runCatching { unified.resolve(canonicalItem, UnifiedConflictChoice.Second) }.exceptionOrNull() is IllegalStateException,
        )
        assertEquals(2, unified.conflicts.value.size)
        val stillOpenCanonical = unified.conflicts.value.first { it.kind == ConflictKind.CanonicalTriage }
        assertEquals("Merge workouts", stillOpenCanonical.first.label)
        assertEquals("Keep separate", stillOpenCanonical.second.label)
    }

    @Test
    fun rejectsNonHttpsUrlsInvalidConflictIdsPlaintextResponsesAndOwnerForbidden() = runBlocking {
        val codec = LoopbackV2E2eeCodec("phone_alpha")

        // 1. Non-HTTPS URL rejected
        val httpError = runCatching {
            HttpCanonicalTriageConflictTransport(
                base = "http://vault.invalid/".toHttpUrl(),
                deviceToken = { "device-fixture-token" },
                e2eeCodec = codec,
            )
        }.exceptionOrNull()
        assertTrue(httpError is IllegalArgumentException)

        // 2. Invalid conflict_id rejected before network call
        var networkCalls = 0
        val forbiddenClient = OkHttpClient.Builder().addInterceptor { chain ->
            networkCalls++
            val request = chain.request()
            if (request.url.encodedPath == "/api/v1/sync/canonical/feed") {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .body(
                        """{"error":"dashboard_path_forbidden","message":"Owner credentials rejected"}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            } else {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body("""{"vault_revision":1,"triage_conflicts":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val transport = HttpCanonicalTriageConflictTransport(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "device-fixture-token" },
            e2eeCodec = codec,
            client = forbiddenClient,
        )

        val badIdErr = runCatching {
            transport.resolveConflict(
                conflictId = "../escape",
                resolution = CanonicalTriageResolution.ApplyFirst,
                mutationId = "mut-1",
            )
        }.exceptionOrNull()
        assertTrue(badIdErr is IllegalArgumentException)
        assertEquals(0, networkCalls)

        // 3. Owner-forbidden 403 surfaces structured CanonicalTriageHttpException
        val ownerErr = runCatching { transport.fetchOpenConflicts() }.exceptionOrNull()
        assertTrue(ownerErr is CanonicalTriageHttpException)
        val httpEx = ownerErr as CanonicalTriageHttpException
        assertEquals(403, httpEx.statusCode)
        assertEquals("dashboard_path_forbidden", httpEx.errorCode)

        // 4. Blank device token rejected before network call
        val blankTokenTransport = HttpCanonicalTriageConflictTransport(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "   " },
            e2eeCodec = codec,
            client = forbiddenClient,
        )
        assertTrue(runCatching { blankTokenTransport.fetchOpenConflicts() }.exceptionOrNull() is IllegalArgumentException)

        // 5. Plaintext 200 OK response on canonical feed rejected (mandatory v2 E2EE!)
        val plaintextClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .body("""{"vault_revision":1,"triage_conflicts":[]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val plaintextTransport = HttpCanonicalTriageConflictTransport(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "device-fixture-token" },
            e2eeCodec = codec,
            client = plaintextClient,
        )
        val e2eeErr = runCatching { plaintextTransport.fetchOpenConflicts() }.exceptionOrNull()
        assertTrue(e2eeErr is IOException)
        assertTrue(e2eeErr!!.message!!.contains(PULSEBRIDGE_E2EE_MEDIA_TYPE))
    }

    @Test
    fun partialSourceAvailabilityAndPartialRefreshFailurePreserveHealthySource() = runBlocking {
        // 1. Canonical-only inbox works cleanly without a #24 SyncConflict source
        val canonicalWire = testJson.decodeFromString<CanonicalTriageConflictWire>(sampleCanonicalConflictJson)
        val fakeCanonical = object : CanonicalTriageConflictTransport {
            var shouldFailFetch = false
            override suspend fun fetchOpenConflicts(): List<CanonicalTriageConflictWire> {
                if (shouldFailFetch) throw IOException("canonical offline")
                return listOf(canonicalWire)
            }

            override suspend fun resolveConflict(
                conflictId: String,
                resolution: CanonicalTriageResolution,
                mutationId: String,
                decidedAt: String?,
            ): ResolveCanonicalTriageConflictResponseWire = ResolveCanonicalTriageConflictResponseWire(
                vaultRevision = 15,
                conflict = canonicalWire.copy(status = resolution.expectedStatus),
                appliedDecisionId = "dec-77",
            )
        }
        val canonicalOnly = UnifiedConflictInbox(canonicalTransport = fakeCanonical)
        canonicalOnly.refresh()
        assertEquals(1, canonicalOnly.conflicts.value.size)
        assertEquals(ConflictKind.CanonicalTriage, canonicalOnly.conflicts.value.single().kind)

        // 2. Sync-only inbox works cleanly without a #32 CanonicalTriage source
        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}"""
                        .toResponseBody("application/json".toMediaType()),
                )
                .build()
        }.build()
        val syncOnly = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox("https://vault.invalid/".toHttpUrl(), { "device-fixture-token" }, syncClient),
        )
        syncOnly.refresh()
        assertEquals(1, syncOnly.conflicts.value.size)
        assertEquals(ConflictKind.SyncConflict, syncOnly.conflicts.value.single().kind)

        // 3. When both are configured and one fails during refresh, the other's open conflicts are still published
        val dualInbox = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox("https://vault.invalid/".toHttpUrl(), { "device-fixture-token" }, syncClient),
            canonicalTransport = fakeCanonical,
        )
        dualInbox.refresh()
        assertEquals(2, dualInbox.conflicts.value.size)

        fakeCanonical.shouldFailFetch = true
        val refreshErr = runCatching { dualInbox.refresh() }.exceptionOrNull()
        assertTrue(refreshErr is UnifiedConflictRefreshException)
        val partialEx = refreshErr as UnifiedConflictRefreshException
        assertEquals(setOf(ConflictKind.CanonicalTriage), partialEx.errors.keys)
        assertEquals(setOf(ConflictKind.CanonicalTriage), dualInbox.lastRefreshErrors.value.keys)
        // Both previously open canonical conflict and freshly loaded sync conflict remain visible!
        assertEquals(2, dualInbox.conflicts.value.size)
    }

    @Test
    fun sameIdAcrossDifferentKindsIsNotDeduplicated() = runBlocking {
        val sharedId = "shared-conflict-42"
        val syncWithSharedId = sampleSyncConflictJson.replace("sync-conflict-1", sharedId)
        val canonicalWithSharedId = testJson.decodeFromString<CanonicalTriageConflictWire>(
            sampleCanonicalConflictJson.replace("triage_conflict_202", sharedId),
        )

        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"open_count":2,"conflicts":[$syncWithSharedId,$syncWithSharedId]}"""
                        .toResponseBody("application/json".toMediaType()),
                )
                .build()
        }.build()

        val fakeCanonical = object : CanonicalTriageConflictTransport {
            override suspend fun fetchOpenConflicts(): List<CanonicalTriageConflictWire> =
                listOf(canonicalWithSharedId, canonicalWithSharedId)

            override suspend fun resolveConflict(
                conflictId: String,
                resolution: CanonicalTriageResolution,
                mutationId: String,
                decidedAt: String?,
            ): ResolveCanonicalTriageConflictResponseWire = error("not used")
        }

        val inbox = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox("https://vault.invalid/".toHttpUrl(), { "device-fixture-token" }, syncClient),
            canonicalTransport = fakeCanonical,
        )
        inbox.refresh()
        assertEquals(2, inbox.conflicts.value.size)
        assertEquals(
            listOf(ConflictKind.SyncConflict to sharedId, ConflictKind.CanonicalTriage to sharedId),
            inbox.conflicts.value.map { it.kind to it.id },
        )
    }

    @Test
    fun resolveFirstOnSyncAndSecondOnCanonicalUsesExactWireChoicesAndFiltersNonOpen() = runBlocking {
        val codec = LoopbackV2E2eeCodec("phone_beta")
        var capturedSyncBody: String? = null
        var capturedCanonicalBody: JsonObject? = null

        val closedCanonicalJson = sampleCanonicalConflictJson
            .replace("triage_conflict_202", "triage_conflict_closed")
            .replace("\"open\"", "\"resolved_first\"")

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/conflicts" ->
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()

                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/canonical/feed" -> {
                    val sealed = sealServerPayload(
                        codec,
                        "GET",
                        "/api/v1/sync/canonical/feed",
                        """{"vault_revision":14,"triage_conflicts":[$sampleCanonicalConflictJson,$closedCanonicalJson]}""",
                    )
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                request.method == "POST" && request.url.encodedPath == "/api/v1/sync/conflicts/sync-conflict-1/resolve" -> {
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    capturedSyncBody = buffer.readUtf8()
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"ok":true,"conflict":${sampleSyncConflictJson.replace("\"open\"", "\"resolved_keep_accepted\"")}}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }

                request.method == "POST" &&
                    request.url.encodedPath == "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve" -> {
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val opened = codec.open(
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        buffer.readByteArray(),
                    )
                    capturedCanonicalBody = testJson.parseToJsonElement(opened.decodeToString()).jsonObject
                    val resolvedJson = sampleCanonicalConflictJson.replace("\"open\"", "\"resolved_second\"")
                    val sealed = sealServerPayload(
                        codec,
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        """{"vault_revision":15,"conflict":$resolvedJson,"applied_decision_id":"dec-88"}""",
                    )
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                else -> error("Unexpected request: ${request.method} ${request.url}")
            }
        }.build()

        val base = "https://vault.invalid/".toHttpUrl()
        val unified = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox(base, { "device-fixture-token" }, client),
            canonicalTransport = HttpCanonicalTriageConflictTransport(base, { "device-fixture-token" }, codec, client),
            mutationIdGenerator = { "resolve-second-1" },
        )

        unified.refresh()
        assertEquals(2, unified.conflicts.value.size)

        val syncItem = unified.conflicts.value.first { it.kind == ConflictKind.SyncConflict }
        val canonicalItem = unified.conflicts.value.first { it.kind == ConflictKind.CanonicalTriage }

        unified.resolve(canonicalItem, UnifiedConflictChoice.Second)
        assertEquals("apply_second", capturedCanonicalBody?.get("resolution")?.jsonPrimitive?.content)
        assertEquals("resolve-second-1", capturedCanonicalBody?.get("mutation_id")?.jsonPrimitive?.content)
        assertEquals(listOf(syncItem), unified.conflicts.value)

        unified.resolve(syncItem, UnifiedConflictChoice.First)
        assertEquals("""{"choice":"keep_accepted"}""", capturedSyncBody)
        assertTrue(unified.conflicts.value.isEmpty())
    }

    @Test
    fun rejectsRedirectsAndInvalidUnifiedConflictIds() = runBlocking {
        val codec = LoopbackV2E2eeCodec("phone_alpha")
        var callCount = 0
        val redirectClient = OkHttpClient.Builder().addInterceptor { chain ->
            callCount++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "https://redirect.invalid/steal-token")
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()

        val transport = HttpCanonicalTriageConflictTransport(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "device-fixture-token" },
            e2eeCodec = codec,
            client = redirectClient,
        )

        val redirectErr = runCatching { transport.fetchOpenConflicts() }.exceptionOrNull()
        assertTrue(redirectErr is CanonicalTriageHttpException)
        assertEquals(302, (redirectErr as CanonicalTriageHttpException).statusCode)
        assertEquals(1, callCount)

        val inbox = UnifiedConflictInbox(canonicalTransport = transport)
        val bogusItem = UnifiedConflict(
            id = "../escape",
            kind = ConflictKind.CanonicalTriage,
            targetKey = "pair:a|b",
            first = ConflictOption("phone_alpha", "Merge workouts", "Merge"),
            second = ConflictOption("phone_beta", "Keep separate", "KeepSeparate"),
        )
        val invalidErr = runCatching { inbox.resolve(bogusItem, UnifiedConflictChoice.First) }.exceptionOrNull()
        assertTrue(invalidErr is IllegalArgumentException)
        assertEquals(1, callCount)
    }

    @Test
    fun formatsAllCanonicalTriageActionVariants() = runBlocking {
        val actionsConflictJson = """
            {
              "conflict_id": "triage_conflict_variants",
              "target_key": "canonical:cw_10",
              "base_revision": 20,
              "proposal_a": {
                "device_id": "phone_alpha",
                "mutation_id": "mut-v1",
                "action": {
                  "SetManualPrimary": {
                    "canonical_id": "cw_10",
                    "primary_key": {"ecosystem": "apple_health", "origin_record_id": "wk_a"}
                  }
                },
                "decided_at": "2026-12-30T21:00:00Z"
              },
              "proposal_b": {
                "device_id": "phone_beta",
                "mutation_id": "mut-v2",
                "action": {
                  "Split": {
                    "canonical_id": "cw_10"
                  }
                },
                "decided_at": "2026-12-30T21:01:00Z"
              },
              "status": "open",
              "created_revision": 21,
              "created_at": "2026-12-30T21:02:00Z"
            }
        """.trimIndent()
        val wire = testJson.decodeFromString<CanonicalTriageConflictWire>(actionsConflictJson)
        val transport = object : CanonicalTriageConflictTransport {
            override suspend fun fetchOpenConflicts(): List<CanonicalTriageConflictWire> = listOf(wire)
            override suspend fun resolveConflict(
                conflictId: String,
                resolution: CanonicalTriageResolution,
                mutationId: String,
                decidedAt: String?,
            ): ResolveCanonicalTriageConflictResponseWire = error("not used")
        }

        val inbox = UnifiedConflictInbox(canonicalTransport = transport)
        inbox.refresh()
        val item = inbox.conflicts.value.single()
        assertEquals("Set primary source", item.first.label)
        assertEquals("SetManualPrimary (cw_10 -> apple_health:wk_a)", item.first.rawSummary)
        assertEquals("Split workout", item.second.label)
        assertEquals("Split (cw_10)", item.second.rawSummary)
    }
}

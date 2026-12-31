package app.hearthfit.android.ui.health

import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnifiedConflictInboxTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testJson = Json { ignoreUnknownKeys = true }

    private fun newTestKeyStore(alias: String = "unified_test_kek"): PhoneE2eeKeyStore {
        val rng = SecureRandom()
        val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256, rng) }.generateKey()
        val backend = object : KeystoreAeadBackend {
            override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
                val iv = ByteArray(12).also { rng.nextBytes(it) }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(aad)
                val ct = cipher.doFinal(plaintext)
                return ByteArray(1 + 12 + ct.size).apply {
                    this[0] = 0x01
                    System.arraycopy(iv, 0, this, 1, 12)
                    System.arraycopy(ct, 0, this, 13, ct.size)
                }
            }

            override fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray {
                val iv = sealed.copyOfRange(1, 13)
                val ct = sealed.copyOfRange(13, sealed.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(aad)
                return cipher.doFinal(ct)
            }

            override fun deleteKey() = Unit
        }
        return PhoneE2eeKeyStore(File(tempFolder.root, "$alias.bin"), backend, aadContext = alias)
    }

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

    private data class RealE2eePair(
        val deviceId: String,
        val phoneKeypair: E2eeKeypair,
        val vaultKeypair: E2eeKeypair,
        val vaultCodec: PulseBridgeE2eeV2Codec,
    )

    private fun newRealE2eePair(deviceId: String = "phone_alpha"): RealE2eePair {
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        return RealE2eePair(
            deviceId = deviceId,
            phoneKeypair = phoneKeypair,
            vaultKeypair = vaultKeypair,
            vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId),
        )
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
        val syncE2ee = newRealE2eePair("phone_alpha")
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
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    val sealed = syncE2ee.vaultCodec.seal(
                        "GET",
                        "/api/v1/sync/conflicts",
                        """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}""".encodeToByteArray(),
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
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    assertTrue(request.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE))
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    capturedSyncResolveBody = syncE2ee.vaultCodec.open(
                        "POST",
                        "/api/v1/sync/conflicts/sync-conflict-1/resolve",
                        wireBytes,
                    ).decodeToString()
                    val sealed = syncE2ee.vaultCodec.seal(
                        "POST",
                        "/api/v1/sync/conflicts/sync-conflict-1/resolve",
                        """{"ok":true,"conflict":${sampleSyncConflictJson.replace("\"open\"", "\"resolved_apply_incoming\"")}}"""
                            .encodeToByteArray(),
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
        val syncInbox = VaultConflictInbox(
            base = base,
            deviceToken = { "device-fixture-token" },
            localKeypair = syncE2ee.phoneKeypair,
            vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
            deviceId = syncE2ee.deviceId,
            client = client,
        )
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
        val syncE2ee = newRealE2eePair("phone_alpha")
        var canonicalResolveAttempts = 0

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/conflicts" -> {
                    val sealed = syncE2ee.vaultCodec.seal(
                        "GET",
                        "/api/v1/sync/conflicts",
                        """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}""".encodeToByteArray(),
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
            syncInbox = VaultConflictInbox(
                base = base,
                deviceToken = { "device-fixture-token" },
                localKeypair = syncE2ee.phoneKeypair,
                vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
                deviceId = syncE2ee.deviceId,
                client = client,
            ),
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
        val syncE2ee = newRealE2eePair("phone_alpha")
        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            val sealed = syncE2ee.vaultCodec.seal(
                "GET",
                "/api/v1/sync/conflicts",
                """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}""".encodeToByteArray(),
            )
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                .build()
        }.build()
        val syncOnly = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox(
                base = "https://vault.invalid/".toHttpUrl(),
                deviceToken = { "device-fixture-token" },
                localKeypair = syncE2ee.phoneKeypair,
                vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
                deviceId = syncE2ee.deviceId,
                client = syncClient,
            ),
        )
        syncOnly.refresh()
        assertEquals(1, syncOnly.conflicts.value.size)
        assertEquals(ConflictKind.SyncConflict, syncOnly.conflicts.value.single().kind)

        // 3. When both are configured and one fails during refresh, the other's open conflicts are still published
        val dualInbox = UnifiedConflictInbox(
            syncInbox = VaultConflictInbox(
                base = "https://vault.invalid/".toHttpUrl(),
                deviceToken = { "device-fixture-token" },
                localKeypair = syncE2ee.phoneKeypair,
                vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
                deviceId = syncE2ee.deviceId,
                client = syncClient,
            ),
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

        val syncE2ee = newRealE2eePair("phone_alpha")
        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            val sealed = syncE2ee.vaultCodec.seal(
                "GET",
                "/api/v1/sync/conflicts",
                """{"open_count":2,"conflicts":[$syncWithSharedId,$syncWithSharedId]}""".encodeToByteArray(),
            )
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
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
            syncInbox = VaultConflictInbox(
                base = "https://vault.invalid/".toHttpUrl(),
                deviceToken = { "device-fixture-token" },
                localKeypair = syncE2ee.phoneKeypair,
                vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
                deviceId = syncE2ee.deviceId,
                client = syncClient,
            ),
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
        val syncE2ee = newRealE2eePair("phone_beta")
        var capturedSyncBody: String? = null
        var capturedCanonicalBody: JsonObject? = null

        val closedCanonicalJson = sampleCanonicalConflictJson
            .replace("triage_conflict_202", "triage_conflict_closed")
            .replace("\"open\"", "\"resolved_first\"")

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/conflicts" -> {
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    val sealed = syncE2ee.vaultCodec.seal(
                        "GET",
                        "/api/v1/sync/conflicts",
                        """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}""".encodeToByteArray(),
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
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    assertTrue(request.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE))
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    capturedSyncBody = syncE2ee.vaultCodec.open(
                        "POST",
                        "/api/v1/sync/conflicts/sync-conflict-1/resolve",
                        buffer.readByteArray(),
                    ).decodeToString()
                    val sealed = syncE2ee.vaultCodec.seal(
                        "POST",
                        "/api/v1/sync/conflicts/sync-conflict-1/resolve",
                        """{"ok":true,"conflict":${sampleSyncConflictJson.replace("\"open\"", "\"resolved_keep_accepted\"")}}"""
                            .encodeToByteArray(),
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
            syncInbox = VaultConflictInbox(
                base = base,
                deviceToken = { "device-fixture-token" },
                localKeypair = syncE2ee.phoneKeypair,
                vaultPublicKeyHex = syncE2ee.vaultKeypair.publicHex(),
                deviceId = syncE2ee.deviceId,
                client = client,
            ),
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

    private val sampleTrainingWeightConflictJson = """
        {
          "conflict_id": "train-conflict-weight-1",
          "entity_type": "set",
          "entity_id": "set-42",
          "field_name": "weight_lb",
          "conflict_kind": "concurrent_field_edit",
          "base_revision": 5,
          "accepted_revision": 6,
          "accepted_value": 185.0,
          "accepted_by_device_id": "phone_alpha",
          "incoming_value": 195.0,
          "incoming_by_device_id": "phone_beta",
          "incoming_mutation_id": "mut-set-9",
          "status": "open",
          "resolved_value": null,
          "resolved_by_device_id": null,
          "resolved_revision": null,
          "created_at": "2026-12-30T18:30:00Z",
          "resolved_at": null
        }
    """.trimIndent()

    private val sampleTrainingDeletedConflictJson = """
        {
          "conflict_id": "train-conflict-deleted-2",
          "entity_type": "workout",
          "entity_id": "wk-88",
          "field_name": "notes",
          "conflict_kind": "stale_update_on_deleted_entity",
          "base_revision": 7,
          "accepted_revision": 8,
          "accepted_value": null,
          "accepted_by_device_id": "phone_alpha",
          "incoming_value": "Updated notes offline",
          "incoming_by_device_id": "phone_beta",
          "incoming_mutation_id": "mut-wk-10",
          "status": "open",
          "resolved_value": null,
          "resolved_by_device_id": null,
          "resolved_revision": null,
          "created_at": "2026-12-30T18:45:00Z",
          "resolved_at": null
        }
    """.trimIndent()

    @Test
    fun allThreeConflictKindsLoadWithoutDuplicatesAndUseRealPulseBridgeE2eeV2Codec() = runBlocking {
        // Real PhoneE2eeKeyStore + PulseBridgeE2eeV2Codec end-to-end verification
        val phoneKeyStore = newTestKeyStore("all_three_kek")
        val phonePublicHex = phoneKeyStore.publicKeyHex()
        val vaultKeypair = E2eeKeypair.fromSecretHex(
            "2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40",
        )
        val vaultSideCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phonePublicHex, "phone_alpha")

        val observedRequests = mutableListOf<String>()
        var capturedTrainingResolveChoice: String? = null
        var capturedCanonicalResolveResolution: String? = null

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer device-fixture-token", request.header("Authorization"))
            assertNull(request.header("x-pulsebridge-owner-token"))
            observedRequests += "${request.method} ${request.url.encodedPath}?${request.url.encodedQuery.orEmpty()}"

            when {
                // #24 VaultConflictInbox query (entity_type=triage_decision, real v2 E2EE!)
                request.method == "GET" &&
                    request.url.encodedPath == "/api/v1/sync/conflicts" &&
                    request.url.queryParameter("entity_type") == "triage_decision" -> {
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    val sealed = vaultSideCodec.seal(
                        "GET",
                        "/api/v1/sync/conflicts",
                        """{"open_count":1,"conflicts":[$sampleSyncConflictJson]}""".encodeToByteArray(),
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

                // #24 TrainingField query (status=open, no entity_type filter, mandatory v2 E2EE!)
                // Server returns triage_decision + training conflicts; client must filter out triage_decision!
                request.method == "GET" &&
                    request.url.encodedPath == "/api/v1/sync/conflicts" &&
                    request.url.queryParameter("entity_type") == null -> {
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    assertEquals(PULSEBRIDGE_E2EE_MEDIA_TYPE, request.header("Accept"))
                    val rawTriageWithEntityType = """
                        {
                          "conflict_id": "sync-conflict-1",
                          "entity_type": "triage_decision",
                          "entity_id": "apple_health:wk_101|health_connect:wk_102",
                          "field_name": "decision",
                          "conflict_kind": "concurrent_field_edit",
                          "accepted_value": "pair",
                          "accepted_by_device_id": "phone_alpha",
                          "incoming_value": "keep_separate",
                          "incoming_by_device_id": "phone_beta",
                          "status": "open"
                        }
                    """.trimIndent()
                    val plain = """
                        {
                          "current_revision": 9,
                          "open_count": 3,
                          "conflicts": [
                            $rawTriageWithEntityType,
                            $sampleTrainingWeightConflictJson,
                            $sampleTrainingDeletedConflictJson
                          ]
                        }
                    """.trimIndent()
                    val sealed = vaultSideCodec.seal("GET", "/api/v1/sync/conflicts", plain.encodeToByteArray())
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                // #24 TrainingField resolve (mandatory v2 E2EE — zero plaintext choice on the wire!)
                request.method == "POST" &&
                    request.url.encodedPath == "/api/v1/sync/conflicts/train-conflict-weight-1/resolve" -> {
                    assertEquals("1", request.header("x-pulsebridge-e2ee"))
                    assertTrue(request.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE))
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    val wireText = wireBytes.decodeToString()
                    assertFalse(wireText.contains("apply_incoming"))
                    val decryptedReq = vaultSideCodec.open(
                        "POST",
                        "/api/v1/sync/conflicts/train-conflict-weight-1/resolve",
                        wireBytes,
                    ).decodeToString()
                    capturedTrainingResolveChoice = testJson.parseToJsonElement(decryptedReq)
                        .jsonObject["choice"]?.jsonPrimitive?.content

                    val resolvedJson = sampleTrainingWeightConflictJson.replace("\"open\"", "\"resolved_apply_incoming\"")
                    val responsePlain = """{"ok":true,"vault_revision":10,"conflict":$resolvedJson}"""
                    val sealed = vaultSideCodec.seal(
                        "POST",
                        "/api/v1/sync/conflicts/train-conflict-weight-1/resolve",
                        responsePlain.encodeToByteArray(),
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

                // #32 Canonical feed (mandatory v2 E2EE!)
                request.method == "GET" && request.url.encodedPath == "/api/v1/sync/canonical/feed" -> {
                    val plain = """{"vault_revision":13,"read_only_health":true,"triage_conflicts":[$sampleCanonicalConflictJson]}"""
                    val sealed = vaultSideCodec.seal("GET", "/api/v1/sync/canonical/feed", plain.encodeToByteArray())
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                        .build()
                }

                // #32 Canonical triage conflict resolve (mandatory v2 E2EE!)
                request.method == "POST" &&
                    request.url.encodedPath == "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve" -> {
                    assertTrue(request.body!!.contentType().toString().startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE))
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    assertFalse(wireBytes.decodeToString().contains("apply_second"))
                    val decryptedReq = vaultSideCodec.open(
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        wireBytes,
                    ).decodeToString()
                    capturedCanonicalResolveResolution = testJson.parseToJsonElement(decryptedReq)
                        .jsonObject["resolution"]?.jsonPrimitive?.content

                    val resolvedJson = sampleCanonicalConflictJson.replace("\"open\"", "\"resolved_second\"")
                    val responsePlain = """{"vault_revision":14,"conflict":$resolvedJson,"applied_decision_id":"dec-e2ee-1"}"""
                    val sealed = vaultSideCodec.seal(
                        "POST",
                        "/api/v1/sync/canonical/triage/conflicts/triage_conflict_202/resolve",
                        responsePlain.encodeToByteArray(),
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
            syncInbox = VaultConflictInbox(
                base = base,
                deviceToken = { "device-fixture-token" },
                keyStore = phoneKeyStore,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_alpha",
                client = client,
            ),
            trainingTransport = HttpTrainingFieldConflictTransport(
                base = base,
                deviceToken = { "device-fixture-token" },
                keyStore = phoneKeyStore,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_alpha",
                client = client,
            ),
            canonicalTransport = HttpCanonicalTriageConflictTransport(
                base = base,
                deviceToken = { "device-fixture-token" },
                keyStore = phoneKeyStore,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_alpha",
                client = client,
            ),
            mutationIdGenerator = { "mut-real-e2ee-1" },
        )

        unified.refresh()
        // 1 SyncConflict + 2 TrainingField (triage_decision filtered out!) + 1 CanonicalTriage = 4 total
        assertEquals(4, unified.conflicts.value.size)
        assertEquals(1, unified.conflicts.value.count { it.kind == ConflictKind.SyncConflict })
        assertEquals(2, unified.conflicts.value.count { it.kind == ConflictKind.TrainingField })
        assertEquals(1, unified.conflicts.value.count { it.kind == ConflictKind.CanonicalTriage })

        val weightItem = unified.conflicts.value.first { it.id == "train-conflict-weight-1" }
        assertEquals("set", weightItem.entityType)
        assertEquals("weight_lb", weightItem.fieldName)
        assertEquals("concurrent_field_edit", weightItem.conflictReason)
        assertEquals("Weight Lb: 185.0", weightItem.first.label)
        assertEquals("Weight Lb: 195.0", weightItem.second.label)

        val deletedItem = unified.conflicts.value.first { it.id == "train-conflict-deleted-2" }
        assertEquals("workout", deletedItem.entityType)
        assertEquals("notes", deletedItem.fieldName)
        assertEquals("stale_update_on_deleted_entity", deletedItem.conflictReason)
        assertEquals("Keep deleted", deletedItem.first.label)
        assertEquals("Restore edit (Updated notes offline)", deletedItem.second.label)

        // Resolve TrainingField conflict -> leaves SyncConflict, other TrainingField, and CanonicalTriage intact
        val resolvedWeight = unified.resolve(weightItem, UnifiedConflictChoice.Second)
        assertEquals("apply_incoming", capturedTrainingResolveChoice)
        assertEquals("resolved_apply_incoming", resolvedWeight.trainingConflict?.status)
        assertEquals(3, unified.conflicts.value.size)
        assertTrue(unified.conflicts.value.any { it.kind == ConflictKind.SyncConflict })
        assertTrue(unified.conflicts.value.any { it.kind == ConflictKind.CanonicalTriage })

        // Resolve CanonicalTriage conflict through REAL PulseBridgeE2eeV2Codec
        val canonicalItem = unified.conflicts.value.first { it.kind == ConflictKind.CanonicalTriage }
        val resolvedCanonical = unified.resolve(canonicalItem, UnifiedConflictChoice.Second)
        assertEquals("apply_second", capturedCanonicalResolveResolution)
        assertEquals("resolved_second", resolvedCanonical.canonicalConflict?.status)
        assertEquals(2, unified.conflicts.value.size)
        assertEquals(
            listOf(ConflictKind.SyncConflict, ConflictKind.TrainingField),
            unified.conflicts.value.map { it.kind },
        )
    }

    @Test
    fun failedTrainingFieldResolveRetainsBothChoicesUntouched() = runBlocking {
        val trainingWire = testJson.decodeFromString<TrainingFieldConflictWire>(sampleTrainingWeightConflictJson)
        var attempts = 0
        val failingTrainingTransport = object : TrainingFieldConflictTransport {
            override suspend fun fetchOpenConflicts(): List<TrainingFieldConflictWire> = listOf(trainingWire)

            override suspend fun resolveConflict(
                conflictId: String,
                choice: VaultChoice,
            ): ResolveTrainingConflictResponseWire {
                attempts++
                if (attempts == 1) {
                    throw IOException("HTTP 500 from vault")
                }
                // Return mismatched status on second attempt
                return ResolveTrainingConflictResponseWire(
                    ok = true,
                    vaultRevision = 10,
                    conflict = trainingWire.copy(status = "resolved_apply_incoming"),
                )
            }
        }

        val inbox = UnifiedConflictInbox(trainingTransport = failingTrainingTransport)
        inbox.refresh()
        val item = inbox.conflicts.value.single()

        // HTTP/IO failure retains both choices
        assertTrue(runCatching { inbox.resolve(item, UnifiedConflictChoice.First) }.exceptionOrNull() is IOException)
        assertEquals(1, inbox.conflicts.value.size)
        assertEquals("185.0", inbox.conflicts.value.single().first.rawSummary)
        assertEquals("195.0", inbox.conflicts.value.single().second.rawSummary)

        // Mismatched resolution status retains both choices
        assertTrue(
            runCatching { inbox.resolve(item, UnifiedConflictChoice.First) }.exceptionOrNull() is IllegalStateException,
        )
        assertEquals(1, inbox.conflicts.value.size)
    }

    @Test
    fun failsClosedOnPlaintextResponsesForBothTrainingFieldAndCanonicalEndpoints() = runBlocking {
        val phoneKeyStore = newTestKeyStore("fail_closed_kek")
        val vaultKeypair = E2eeKeypair.generate()
        val vaultSideCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeyStore.publicKeyHex(), "phone_alpha")
        val base = "https://vault.invalid/".toHttpUrl()

        // 1. Plaintext application/json on GET /api/v1/sync/conflicts fails closed
        val plaintextTrainingGetClient = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("1", chain.request().header("x-pulsebridge-e2ee"))
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .body(
                    """{"current_revision":1,"open_count":1,"conflicts":[$sampleTrainingWeightConflictJson]}"""
                        .toResponseBody("application/json".toMediaType()),
                )
                .build()
        }.build()

        val plaintextGetTransport = HttpTrainingFieldConflictTransport(
            base = base,
            deviceToken = { "device-fixture-token" },
            keyStore = phoneKeyStore,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = "phone_alpha",
            client = plaintextTrainingGetClient,
        )
        val getErr = runCatching { plaintextGetTransport.fetchOpenConflicts() }.exceptionOrNull()
        assertTrue(getErr is IOException)
        assertTrue(getErr!!.message!!.contains(PULSEBRIDGE_E2EE_MEDIA_TYPE))

        // 2. Plaintext application/json on POST /api/v1/sync/conflicts/{id}/resolve fails closed AND retains both choices
        val plaintextTrainingPostClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            if (request.method == "GET") {
                val plain = """{"current_revision":5,"open_count":1,"conflicts":[$sampleTrainingWeightConflictJson]}"""
                val sealed = vaultSideCodec.seal("GET", "/api/v1/sync/conflicts", plain.encodeToByteArray())
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                    .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                    .build()
            } else {
                // Server attempts plaintext downgrade on POST resolve
                val resolvedJson = sampleTrainingWeightConflictJson.replace("\"open\"", "\"resolved_keep_accepted\"")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body("""{"ok":true,"vault_revision":6,"conflict":$resolvedJson}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val trainingInbox = UnifiedConflictInbox(
            trainingTransport = HttpTrainingFieldConflictTransport(
                base = base,
                deviceToken = { "device-fixture-token" },
                keyStore = phoneKeyStore,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_alpha",
                client = plaintextTrainingPostClient,
            ),
        )
        trainingInbox.refresh()
        val trainingItem = trainingInbox.conflicts.value.single()
        val postErr = runCatching { trainingInbox.resolve(trainingItem, UnifiedConflictChoice.First) }.exceptionOrNull()
        assertTrue(postErr is IOException)
        assertTrue(postErr!!.message!!.contains(PULSEBRIDGE_E2EE_MEDIA_TYPE))
        assertEquals(1, trainingInbox.conflicts.value.size)
        assertEquals("185.0", trainingInbox.conflicts.value.single().first.rawSummary)
        assertEquals("195.0", trainingInbox.conflicts.value.single().second.rawSummary)

        // 3. Plaintext application/json on POST /api/v1/sync/canonical/triage/conflicts/{id}/resolve fails closed AND retains both choices
        val plaintextCanonicalPostClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.method == "GET") {
                val plain = """{"vault_revision":13,"triage_conflicts":[$sampleCanonicalConflictJson]}"""
                val sealed = vaultSideCodec.seal("GET", "/api/v1/sync/canonical/feed", plain.encodeToByteArray())
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                    .body(sealed.toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                    .build()
            } else {
                val resolvedJson = sampleCanonicalConflictJson.replace("\"open\"", "\"resolved_first\"")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body("""{"vault_revision":14,"conflict":$resolvedJson}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val canonicalInbox = UnifiedConflictInbox(
            canonicalTransport = HttpCanonicalTriageConflictTransport(
                base = base,
                deviceToken = { "device-fixture-token" },
                keyStore = phoneKeyStore,
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_alpha",
                client = plaintextCanonicalPostClient,
            ),
        )
        canonicalInbox.refresh()
        val canonicalItem = canonicalInbox.conflicts.value.single()
        val canonicalPostErr = runCatching { canonicalInbox.resolve(canonicalItem, UnifiedConflictChoice.First) }.exceptionOrNull()
        assertTrue(canonicalPostErr is IOException)
        assertTrue(canonicalPostErr!!.message!!.contains(PULSEBRIDGE_E2EE_MEDIA_TYPE))
        assertEquals(1, canonicalInbox.conflicts.value.size)
        assertEquals("Merge workouts", canonicalInbox.conflicts.value.single().first.label)
        assertEquals("Keep separate", canonicalInbox.conflicts.value.single().second.label)
    }
}

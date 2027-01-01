package app.hearthfit.android.live

import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.PULSEBRIDGE_E2EE_MEDIA_TYPE
import app.hearthfit.android.ui.health.PulseBridgeE2eeV2Codec
import app.hearthfit.android.ui.health.VaultSyncCredentials
import app.hearthfit.core.LiveError
import app.hearthfit.core.LiveException
import app.hearthfit.core.LocalLog
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultAiKeySyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        private const val FAKE_LOCAL_KEY = "FAKE_TEST_GEMINI_KEY_AND_LOCAL_1111"
        private const val FAKE_VAULT_KEY = "FAKE_TEST_GEMINI_KEY_VAULT_SRC_2222"
        private const val FAKE_ROTATED_KEY = "FAKE_TEST_GEMINI_KEY_ROTATED_3333"
        private const val FAKE_ENTERED_KEY = "FAKE_TEST_GEMINI_KEY_ENTERED_4444"
    }

    private class InMemoryLiveKeyStorage : LiveKeySecretStorage {
        private var localKey: String? = null
        private var cacheKey: String? = null
        private var metadata: AiProviderKeyMetadata = AiProviderKeyMetadata.unconfigured()

        override fun hasLocalKey(): Boolean = localKey != null
        override fun readLocalKey(): String? = localKey
        override fun saveLocalKey(key: String, updatedAtIso: String): Boolean {
            localKey = key
            metadata = AiProviderKeyMetadata(
                provider = DEFAULT_AI_PROVIDER,
                displayName = "Google Gemini",
                configured = true,
                last4 = key.takeLast(4),
                updatedAtIso = updatedAtIso,
                lastSyncedAtEpochMs = null,
                revision = 0L,
                source = AiKeySource.LOCAL,
            )
            return true
        }

        override fun deleteLocalKey(): Boolean {
            localKey = null
            if (metadata.source == AiKeySource.LOCAL && cacheKey == null) {
                metadata = AiProviderKeyMetadata.unconfigured()
            }
            return true
        }

        override fun hasVaultCachedKey(): Boolean = cacheKey != null
        override fun readVaultCachedKey(): String? = cacheKey
        override fun saveVaultCachedKey(key: String, metadata: AiProviderKeyMetadata): Boolean {
            cacheKey = key
            this.metadata = metadata.copy(
                configured = true,
                source = AiKeySource.VAULT_CACHE,
                last4 = metadata.last4 ?: key.takeLast(4),
            )
            return true
        }

        override fun deleteVaultCachedKey(): Boolean {
            cacheKey = null
            if (localKey == null) {
                metadata = AiProviderKeyMetadata.unconfigured()
            } else if (metadata.source == AiKeySource.VAULT_CACHE) {
                metadata = AiProviderKeyMetadata(
                    provider = DEFAULT_AI_PROVIDER,
                    displayName = "Google Gemini",
                    configured = true,
                    last4 = localKey!!.takeLast(4),
                    source = AiKeySource.LOCAL,
                )
            }
            return true
        }

        override fun readMetadata(): AiProviderKeyMetadata = metadata
        override fun deleteAll(): Boolean {
            localKey = null
            cacheKey = null
            metadata = AiProviderKeyMetadata.unconfigured()
            return true
        }
    }

    /**
     * Real sender-authenticated E2EE v2 mock Mac Vault server backed by OkHttp interceptor.
     * Captures every raw wire request/response body so tests verify zero plaintext key leakage.
     */
    private class MockE2eeVaultServer(initialGeminiKey: String? = null) {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
        private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        val vaultKeypair = E2eeKeypair.generate()
        val vaultPubHex: String = vaultKeypair.publicHex()

        private data class DeviceRecord(
            val deviceId: String,
            val token: String,
            val keypair: E2eeKeypair,
            var revoked: Boolean = false,
        )

        private val devices = LinkedHashMap<String, DeviceRecord>()
        var storedGeminiKey: String? = initialGeminiKey
        var revision: Long = if (initialGeminiKey != null) 1L else 0L
        var updatedAtIso: String? = if (initialGeminiKey != null) "2026-12-31T18:00:00Z" else null
        var failNextRequest: Boolean = false
        val capturedWirePayloads = mutableListOf<String>()

        fun enrollPhone(deviceId: String): Pair<VaultSyncCredentials, E2eeKeypair> {
            val kp = E2eeKeypair.generate()
            val token = "tok_${deviceId}_synthetic"
            devices[deviceId] = DeviceRecord(deviceId = deviceId, token = token, keypair = kp)
            val creds = VaultSyncCredentials(
                debugBaseUrl = "https://relay.example.com",
                deviceId = deviceId,
                deviceToken = token,
                vaultPublicKeyHex = vaultPubHex,
            )
            return creds to kp
        }

        fun revokePhone(deviceId: String) {
            devices[deviceId]?.revoked = true
        }

        fun rotateKeyDirectly(newKey: String?, updatedAt: String = "2026-12-31T19:00:00Z") {
            revision += 1L
            storedGeminiKey = newKey
            updatedAtIso = updatedAt
        }

        fun clientFor(creds: VaultSyncCredentials, phoneKeypair: E2eeKeypair): VaultAiKeysClient {
            val codec = PulseBridgeE2eeV2Codec(
                localKeypair = phoneKeypair,
                peerPublicKeyHex = vaultPubHex,
                deviceId = creds.deviceId,
            )
            val okHttp = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val method = req.method
                    val path = req.url.encodedPath
                    val reqBodyBytes = req.body?.let { body ->
                        val buf = Buffer()
                        body.writeTo(buf)
                        buf.readByteArray()
                    } ?: ByteArray(0)
                    if (reqBodyBytes.isNotEmpty()) {
                        capturedWirePayloads += reqBodyBytes.decodeToString()
                    }

                    if (failNextRequest) {
                        failNextRequest = false
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(503)
                            .message("Service Unavailable")
                            .body("""{"error":"vault offline","code":"vault_offline"}""".toResponseBody(jsonMediaType))
                            .build()
                    }

                    val bearer = req.header("Authorization")?.removePrefix("Bearer ")
                    val dev = devices.values.firstOrNull { it.token == bearer }
                    if (dev == null) {
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(401)
                            .message("Unauthorized")
                            .body("""{"error":"invalid token","code":"invalid_token"}""".toResponseBody(jsonMediaType))
                            .build()
                    }
                    if (dev.revoked) {
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
                            .message("Forbidden")
                            .body("""{"error":"revoked","code":"device_revoked"}""".toResponseBody(jsonMediaType))
                            .build()
                    }

                    val serverCodec = PulseBridgeE2eeV2Codec(
                        localKeypair = vaultKeypair,
                        peerPublicKeyHex = dev.keypair.publicHex(),
                        deviceId = dev.deviceId,
                    )

                    val responsePlain: String = when {
                        method == "GET" && path == "/api/v1/sync/ai-keys" -> {
                            val current = storedGeminiKey
                            val item = VaultAiKeyDeviceItem(
                                provider = DEFAULT_AI_PROVIDER,
                                displayName = "Google Gemini",
                                configured = current != null,
                                apiKey = current,
                                last4 = current?.takeLast(4),
                                updatedAt = updatedAtIso,
                                revision = revision,
                            )
                            json.encodeToString(
                                VaultAiKeysFetchResponse(
                                    vaultPubkeyX25519 = vaultPubHex,
                                    syncedAt = "2026-12-31T18:30:00Z",
                                    providers = listOf(item),
                                ),
                            )
                        }

                        method == "POST" && path == "/api/v1/sync/ai-keys/gemini" -> {
                            val opened = serverCodec.open(method, path, reqBodyBytes).decodeToString()
                            val parsed = json.decodeFromString<VaultAiKeySaveRequest>(opened)
                            val outcome: String
                            val finalKey: String
                            if (parsed.ifAbsent && storedGeminiKey != null) {
                                outcome = "vault_wins"
                                finalKey = storedGeminiKey!!
                            } else {
                                outcome = "stored"
                                revision += 1L
                                storedGeminiKey = parsed.apiKey
                                updatedAtIso = "2026-12-31T18:30:00Z"
                                finalKey = parsed.apiKey
                            }
                            json.encodeToString(
                                VaultAiKeySaveResponse(
                                    outcome = outcome,
                                    provider = DEFAULT_AI_PROVIDER,
                                    displayName = "Google Gemini",
                                    configured = true,
                                    apiKey = finalKey,
                                    last4 = finalKey.takeLast(4),
                                    updatedAt = updatedAtIso,
                                    revision = revision,
                                    syncedAt = "2026-12-31T18:30:00Z",
                                ),
                            )
                        }

                        method == "POST" && path == "/api/v1/sync/ai-keys/gemini/delete" -> {
                            // Verify authenticated v2 E2EE request envelope
                            serverCodec.open(method, path, reqBodyBytes)
                            revision += 1L
                            storedGeminiKey = null
                            updatedAtIso = "2026-12-31T18:45:00Z"
                            json.encodeToString(
                                VaultAiKeyDeleteResponse(
                                    outcome = "deleted",
                                    provider = DEFAULT_AI_PROVIDER,
                                    displayName = "Google Gemini",
                                    configured = false,
                                    last4 = null,
                                    updatedAt = updatedAtIso,
                                    revision = revision,
                                    syncedAt = updatedAtIso!!,
                                ),
                            )
                        }

                        else -> {
                            return@addInterceptor Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(404)
                                .message("Not Found")
                                .body("""{"error":"not found"}""".toResponseBody(jsonMediaType))
                                .build()
                        }
                    }

                    val sealedResp = serverCodec.seal(method, path, responsePlain.encodeToByteArray())
                    capturedWirePayloads += sealedResp.decodeToString()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealedResp.toResponseBody(e2eeMediaType))
                        .build()
                }
                .build()

            return VaultAiKeysClient(
                base = creds.baseUrl.toHttpUrl(),
                expectedVaultPubkeyHex = vaultPubHex,
                deviceToken = { creds.deviceToken },
                e2eeCodec = codec,
                client = okHttp,
            )
        }
    }

    @Test
    fun rule2Case1_phoneHasKeyVaultHasNone_uploadsConfirmsAndDeletesLocalCopy() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val server = MockE2eeVaultServer(initialGeminiKey = null)
        val (creds, phoneKp) = server.enrollPhone("pixel-case1")
        var activeCreds: VaultSyncCredentials? = null

        val liveAccess = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { activeCreds },
            transportFactory = { c -> server.clientFor(c, phoneKp) },
            nowMs = { clock.get() },
        )

        // Start in offline mode with a local key.
        assertTrue(liveAccess.save(FAKE_LOCAL_KEY))
        assertTrue(liveAccess.hasLocalKey)
        assertFalse(liveAccess.hasVaultCache)
        assertEquals(FAKE_LOCAL_KEY, liveAccess.credential())

        // If vault fails before confirming, phone MUST preserve its local key!
        server.failNextRequest = true
        activeCreds = creds
        val failedOutcome = liveAccess.onVaultLinked(creds)
        assertEquals(AiKeyLinkOutcome.VaultUnreachableKeptLocal, failedOutcome)
        assertTrue(liveAccess.hasLocalKey)
        assertFalse(liveAccess.hasVaultCache)
        assertNull(server.storedGeminiKey)

        // Now link succeeds: vault confirms -> phone deletes local copy and keeps only cache.
        val outcome = liveAccess.onVaultLinked(creds)
        assertTrue(outcome is AiKeyLinkOutcome.UploadedLocalToVault)
        assertEquals(FAKE_LOCAL_KEY, server.storedGeminiKey)
        assertFalse("Phone's own local copy MUST be deleted after vault confirms", liveAccess.hasLocalKey)
        assertTrue(liveAccess.hasVaultCache)
        assertNull(liveAccess.linkNotice)
        assertEquals("1111", liveAccess.metadata.last4)
        assertEquals(FAKE_LOCAL_KEY, liveAccess.credential())

        // E2EE wire traffic never contains raw key in plaintext.
        assertTrue(server.capturedWirePayloads.isNotEmpty())
        for (wire in server.capturedWirePayloads) {
            assertFalse(wire.contains(FAKE_LOCAL_KEY))
        }
    }

    @Test
    fun rule2Case2_bothHaveKey_vaultWinsDeletesLocalCopyAndShowsOneLineNotice() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val server = MockE2eeVaultServer(initialGeminiKey = FAKE_VAULT_KEY)
        val (creds, phoneKp) = server.enrollPhone("pixel-case2")
        var activeCreds: VaultSyncCredentials? = null

        val liveAccess = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { activeCreds },
            transportFactory = { c -> server.clientFor(c, phoneKp) },
            nowMs = { clock.get() },
        )

        assertTrue(liveAccess.save(FAKE_LOCAL_KEY))
        assertTrue(liveAccess.hasLocalKey)

        activeCreds = creds
        val outcome = liveAccess.onVaultLinked(creds)
        assertTrue(outcome is AiKeyLinkOutcome.VaultWonReplacedLocal)
        assertEquals(FAKE_VAULT_KEY, server.storedGeminiKey)
        assertFalse("Phone's own local copy MUST be deleted when vault wins", liveAccess.hasLocalKey)
        assertTrue(liveAccess.hasVaultCache)
        assertEquals("Using the AI key saved on your Mac vault.", liveAccess.linkNotice)
        assertEquals("2222", liveAccess.metadata.last4)
        assertEquals(FAKE_VAULT_KEY, liveAccess.credential())

        for (wire in server.capturedWirePayloads) {
            assertFalse(wire.contains(FAKE_LOCAL_KEY))
            assertFalse(wire.contains(FAKE_VAULT_KEY))
        }
    }

    @Test
    fun rule2Case3_neitherHasKey_enterOnPairedPhoneSavesToVault_andFreshPhoneGetsIt() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val server = MockE2eeVaultServer(initialGeminiKey = null)
        val (creds1, kp1) = server.enrollPhone("pixel-case3-a")
        val (creds2, kp2) = server.enrollPhone("pixel-case3-b")

        val phone1 = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { creds1 },
            transportFactory = { c -> server.clientFor(c, kp1) },
            nowMs = { clock.get() },
        )
        assertEquals(AiKeyLinkOutcome.NeitherConfigured, phone1.onVaultLinked(creds1))
        assertFalse(phone1.configured)

        // Enter key on paired Phone 1 -> saved to vault and cached (no local copy).
        assertTrue(phone1.saveKey(FAKE_ENTERED_KEY))
        assertEquals(FAKE_ENTERED_KEY, server.storedGeminiKey)
        assertFalse(phone1.hasLocalKey)
        assertTrue(phone1.hasVaultCache)
        assertEquals(FAKE_ENTERED_KEY, phone1.credential())

        // Fresh Phone 2 links with no local key -> receives key immediately via onPaired hook.
        val phone2 = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { creds2 },
            transportFactory = { c -> server.clientFor(c, kp2) },
            nowMs = { clock.get() },
        )
        val freshOutcome = phone2.onPaired(creds2)
        assertTrue(freshOutcome is AiKeyLinkOutcome.SyncedFromVault)
        assertTrue(phone2.configured)
        assertFalse(phone2.hasLocalKey)
        assertTrue(phone2.hasVaultCache)
        assertEquals(FAKE_ENTERED_KEY, phone2.credential())
    }

    @Test
    fun rule3_cacheExpiresAt7DaysWithFakeClock_andRefreshesOnVaultSync() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val server = MockE2eeVaultServer(initialGeminiKey = FAKE_VAULT_KEY)
        val (creds, phoneKp) = server.enrollPhone("pixel-expiry")

        val liveAccess = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { creds },
            transportFactory = { c -> server.clientFor(c, phoneKp) },
            nowMs = { clock.get() },
        )

        liveAccess.onVaultLinked(creds)
        assertTrue(liveAccess.configured)
        assertFalse(liveAccess.isCacheExpired)

        // 7 days minus 1 ms -> still valid offline.
        clock.addAndGet(VAULT_CACHE_TTL_MS - 1L)
        liveAccess.refresh()
        assertTrue(liveAccess.configured)
        assertFalse(liveAccess.isCacheExpired)
        assertEquals(FAKE_VAULT_KEY, liveAccess.credential())

        // Exactly 7 days -> expired!
        clock.addAndGet(1L)
        liveAccess.refresh()
        assertTrue(liveAccess.isCacheExpired)
        assertFalse(liveAccess.configured)
        assertTrue(liveAccess.hasKeyOrExpiredCache)
        try {
            liveAccess.credential()
            fail("Expected LiveException(LiveError.vaultCacheExpired)")
        } catch (e: LiveException) {
            assertEquals(LiveError.vaultCacheExpired, e.error)
            assertEquals("Reconnect to your Mac vault to use Live Coach.", e.message)
        }

        // Sync refreshes cache for another 7 days.
        liveAccess.syncWithVault()
        assertFalse(liveAccess.isCacheExpired)
        assertTrue(liveAccess.configured)
        assertEquals(FAKE_VAULT_KEY, liveAccess.credential())
    }

    @Test
    fun rules4And5_rotationUpdatesSecondPhone_removalAndRevocationClearCacheImmediately() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val server = MockE2eeVaultServer(initialGeminiKey = FAKE_VAULT_KEY)
        val (creds1, kp1) = server.enrollPhone("pixel-rot-1")
        val (creds2, kp2) = server.enrollPhone("pixel-rot-2")

        val phone1 = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { creds1 },
            transportFactory = { c -> server.clientFor(c, kp1) },
            nowMs = { clock.get() },
        )
        val phone2 = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { creds2 },
            transportFactory = { c -> server.clientFor(c, kp2) },
            nowMs = { clock.get() },
        )

        phone1.onVaultLinked(creds1)
        phone2.onVaultLinked(creds2)
        assertEquals(FAKE_VAULT_KEY, phone2.credential())

        // Rotating key on vault updates Phone 2 on next sync.
        server.rotateKeyDirectly(FAKE_ROTATED_KEY)
        phone2.syncWithVault()
        assertEquals(FAKE_ROTATED_KEY, phone2.credential())
        assertEquals("3333", phone2.metadata.last4)

        // Revoking Phone 2 clears its cache immediately on next sync.
        var revokedCallbackFired = false
        phone2.bindVaultSync(
            credentialsProvider = { creds2 },
            transportFactory = { c -> server.clientFor(c, kp2) },
            onDeviceRevoked = { revokedCallbackFired = true },
        )
        server.revokePhone("pixel-rot-2")
        val revokedOutcome = phone2.syncWithVault()
        assertEquals(AiKeyLinkOutcome.DeviceRevoked, revokedOutcome)
        assertTrue(revokedCallbackFired)
        assertFalse(phone2.hasVaultCache)
        assertFalse(phone2.configured)

        // Removing key on vault clears Phone 1's cache on next sync.
        server.rotateKeyDirectly(null)
        phone1.syncWithVault()
        assertFalse(phone1.hasVaultCache)
        assertFalse(phone1.configured)
    }

    @Test
    fun rule6AndNonGoals_offlineKeyNeverExpires_andExportsNeverContainAiKey() = runBlocking {
        val clock = AtomicLong(1_798_700_000_000L)
        val liveAccess = LiveAccess(
            storage = InMemoryLiveKeyStorage(),
            credentialsProvider = { null },
            transportFactory = { error("Offline mode must never make network calls") },
            nowMs = { clock.get() },
        )

        assertTrue(liveAccess.saveKey(FAKE_LOCAL_KEY))
        clock.addAndGet(30L * 24L * 60L * 60L * 1000L)
        liveAccess.refresh()
        assertFalse(liveAccess.isCacheExpired)
        assertTrue(liveAccess.configured)
        assertEquals(FAKE_LOCAL_KEY, liveAccess.credential())

        // Verify WorkoutStore JSON and CSV exports never contain the AI key.
        val logFile = File(tempFolder.root, "training.json")
        val store = WorkoutStore(file = LocalLog(logFile))
        assertFalse(store.jsonExport.contains(FAKE_LOCAL_KEY))
        assertFalse(store.csvExport.contains(FAKE_LOCAL_KEY))
    }
}

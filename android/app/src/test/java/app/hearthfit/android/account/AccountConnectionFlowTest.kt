package app.hearthfit.android.account

import android.net.Uri
import app.hearthfit.android.ui.health.E2eeEnvelopeWire
import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.PULSEBRIDGE_E2EE_MEDIA_TYPE
import app.hearthfit.android.ui.health.PhoneE2eeKeyStore
import app.hearthfit.android.ui.health.PulseBridgeE2eeV2Codec
import app.hearthfit.android.ui.health.VaultSyncCredentials
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountConnectionFlowTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private class MockHarness(
        folder: File,
        val scope: CoroutineScope,
    ) {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
        val sessionStore = AccountSessionStore(
            sessionFile = File(folder, "session.bin"),
            pendingAuthFile = File(folder, "pending.bin"),
            deviceIdFile = File(folder, "device-id.txt"),
            backend = InMemoryKeystoreAeadBackend(),
        )
        val phoneKeyStore = PhoneE2eeKeyStore(
            storageFile = File(folder, "phone-e2ee.bin"),
            backend = InMemoryKeystoreAeadBackend(),
        )

        var currentVaultCreds: VaultSyncCredentials? = null
        var syncPausedKeepingKeys: Boolean = false
        var unsyncedCount: Int = 0
        val linkedHookDeviceIds = mutableListOf<String>()
        var unlinkedHookCount: Int = 0

        val vaultKeypair = E2eeKeypair.generate()
        val vaultPubB64: String = Base64.getEncoder().encodeToString(vaultKeypair.publicBytes())
        val vaultPubHex: String = vaultKeypair.publicHex()
        val vaultSummary = VaultSummary(
            id = "vault-primary-1",
            deviceName = "Home Mac mini",
            vaultPubkeyX25519 = vaultPubB64,
            vaultPubkeyFingerprint = AccountCrypto.computePublicKeyFingerprint(vaultPubB64),
            relayUrl = "https://relay.hearthfit.app",
            isPrimary = true,
            online = true,
        )

        val user = AccountUserView(
            id = "usr-synthetic-1",
            googleSub = "google-sub-synthetic-001",
            email = "owner@example.com",
            displayName = "Hearth Owner",
        )

        // Captured control-plane traffic for Criterion 9 & 16 zero-leak assertions.
        val capturedControlPlaneTraffic = mutableListOf<String>()

        var primaryVaultProvider: () -> VaultSummary? = { vaultSummary }
        var sessionValid: Boolean = true
        var expectedCodeChallenge: String? = null
        var activeMobileCode: String = "single-use-code-123456"
        var codeConsumed: Boolean = false
        var approvalStatus: String = "pending"
        var approvalRequestId: String = "par-android-flow-001"
        var lastApprovalDeviceId: String? = null
        var lastApprovalDevicePubB64: String? = null
        var customSealedEnrollment: SealedEnrollmentWire? = null
        var rawDeviceTokenToMint: String = "devtok_256bit_secret_never_on_control_plane"
        var attachCalls: Int = 0
        var ackCalls: Int = 0
        var logoutCalls: Int = 0
        var logoutEverywhereCalls: Int = 0
        var unlinkCalls: Int = 0
        var controlPlaneRevokeCalls = mutableListOf<String>()
        var controlPlaneOffline: Boolean = false

        var vaultOffline: Boolean = false
        var vaultDeviceRevoked: Boolean = false
        var vaultAttachCalls: Int = 0
        var vaultPeerDecisions = mutableListOf<Pair<String, String>>()
        var vaultRevokedDevices = mutableListOf<String>()
        var pendingPeerRequests = mutableListOf<VaultPendingEnrollmentView>()
        var accountDevicesList = mutableListOf<AccountDeviceView>()

        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
        private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        val controlPlaneHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (controlPlaneOffline) {
                throw java.io.IOException("Control plane offline")
            }
            val reqBody = req.body?.let { body ->
                Buffer().also { body.writeTo(it) }.readUtf8()
            }.orEmpty()
            capturedControlPlaneTraffic += "${req.method} ${req.url} $reqBody"

            fun jsonResp(code: Int, body: String): Response {
                capturedControlPlaneTraffic += "RESP $code $body"
                return Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .header("Content-Type", "application/json")
                    .body(body.toResponseBody(jsonMediaType))
                    .build()
            }

            val path = req.url.encodedPath
            when {
                req.method == "POST" && path == "/api/v1/auth/mobile/exchange" -> {
                    val body = json.decodeFromString<MobileExchangeRequest>(reqBody)
                    val computedChallenge = AccountCrypto.computePkceS256Challenge(body.codeVerifier)
                    if (body.code != activeMobileCode || codeConsumed) {
                        return@addInterceptor jsonResp(400, """{"error":"invalid or used code","code":"invalid_grant"}""")
                    }
                    if (expectedCodeChallenge != null && computedChallenge != expectedCodeChallenge) {
                        return@addInterceptor jsonResp(400, """{"error":"PKCE mismatch","code":"invalid_grant"}""")
                    }
                    codeConsumed = true
                    jsonResp(
                        200,
                        json.encodeToString(
                            MobileExchangeResponse(
                                sessionToken = "hfs_session_token_valid",
                                sessionId = "ses-android-1",
                                expiresAt = "2027-01-14T20:00:00Z",
                                user = user,
                            ),
                        ),
                    )
                }

                !sessionValid -> jsonResp(401, """{"error":"authentication required","code":"authentication_required"}""")

                req.method == "GET" && path == "/api/v1/vaults/primary" -> {
                    val v = primaryVaultProvider()
                    jsonResp(
                        200,
                        json.encodeToString(
                            PrimaryVaultResponse(
                                vault = v,
                                reason = if (v == null) "no_vault_linked" else null,
                            ),
                        ),
                    )
                }

                req.method == "POST" && path == "/api/v1/devices/approval-requests" -> {
                    val body = json.decodeFromString<CreateApprovalRequestBody>(reqBody)
                    val v = primaryVaultProvider()
                        ?: return@addInterceptor jsonResp(409, """{"error":"Link your Mac vault first","code":"no_vault_linked"}""")
                    lastApprovalDeviceId = body.deviceId
                    lastApprovalDevicePubB64 = body.devicePubkeyX25519
                    val matchCode = AccountCrypto.computePairingMatchCode(
                        requestId = approvalRequestId,
                        deviceId = body.deviceId,
                        devicePubkey = body.devicePubkeyX25519,
                        vaultPubkey = v.vaultPubkeyX25519,
                    )
                    jsonResp(
                        201,
                        json.encodeToString(
                            CreateApprovalRequestResponse(
                                requestId = approvalRequestId,
                                vaultId = v.id,
                                vaultPubkeyX25519 = v.vaultPubkeyX25519,
                                status = "pending",
                                matchCode = matchCode,
                                expiresAt = "2026-12-31T20:10:00Z",
                                pollIntervalSeconds = 2,
                            ),
                        ),
                    )
                }

                req.method == "GET" && path == "/api/v1/devices/approval-requests/$approvalRequestId" -> {
                    val v = primaryVaultProvider() ?: vaultSummary
                    val devId = lastApprovalDeviceId ?: "android-test"
                    val devPub = lastApprovalDevicePubB64 ?: AccountCrypto.encodeX25519PubkeyBase64(phoneKeyStore.publicKeyHex())
                    val matchCode = AccountCrypto.computePairingMatchCode(
                        requestId = approvalRequestId,
                        deviceId = devId,
                        devicePubkey = devPub,
                        vaultPubkey = v.vaultPubkeyX25519,
                    )
                    val sealed = if (approvalStatus == "approved") {
                        customSealedEnrollment ?: sealEnrollment(
                            requestId = approvalRequestId,
                            deviceId = devId,
                            devicePubB64 = devPub,
                            matchCode = matchCode,
                            vault = v,
                        )
                    } else {
                        null
                    }
                    jsonResp(
                        200,
                        json.encodeToString(
                            PollApprovalRequestResponse(
                                requestId = approvalRequestId,
                                vaultId = v.id,
                                status = approvalStatus,
                                matchCode = matchCode,
                                expiresAt = "2026-12-31T20:10:00Z",
                                approvedAt = if (approvalStatus == "approved") "2026-12-31T20:01:00Z" else null,
                                approvedBy = if (approvalStatus == "approved") "vault" else null,
                                sealedEnrollment = sealed,
                            ),
                        ),
                    )
                }

                req.method == "POST" && path == "/api/v1/devices/approval-requests/$approvalRequestId/ack" -> {
                    ackCalls += 1
                    jsonResp(200, json.encodeToString(AckApprovalRequestResponse(ok = true, requestId = approvalRequestId)))
                }

                req.method == "POST" && path == "/api/v1/devices/attach" -> {
                    attachCalls += 1
                    val body = json.decodeFromString<AttachExistingDeviceRequest>(reqBody)
                    jsonResp(
                        200,
                        json.encodeToString(
                            AttachExistingDeviceResponse(
                                ok = true,
                                device = AccountDeviceView(
                                    id = "adev-1",
                                    vaultId = body.vaultId,
                                    deviceId = body.deviceId,
                                    ecosystem = body.ecosystem,
                                    displayName = body.displayName,
                                    devicePubkeyX25519 = body.devicePubkeyX25519,
                                    devicePubkeyFingerprint = AccountCrypto.computePublicKeyFingerprint(body.devicePubkeyX25519),
                                    enrollmentMode = "attached_existing",
                                    status = "active",
                                ),
                            ),
                        ),
                    )
                }

                req.method == "GET" && path == "/api/v1/devices" -> {
                    jsonResp(200, json.encodeToString(ListDevicesResponse(devices = accountDevicesList)))
                }

                req.method == "POST" && path.startsWith("/api/v1/devices/") && path.endsWith("/revoke") -> {
                    val devId = path.removePrefix("/api/v1/devices/").removeSuffix("/revoke")
                    controlPlaneRevokeCalls += devId
                    jsonResp(200, json.encodeToString(RevokeDeviceResponse(ok = true, deviceId = devId, revokedSessions = 1)))
                }

                req.method == "POST" && path == "/api/v1/auth/logout" -> {
                    logoutCalls += 1
                    jsonResp(200, json.encodeToString(LogoutResponse(ok = true)))
                }

                req.method == "POST" && path == "/api/v1/auth/logout-everywhere" -> {
                    logoutEverywhereCalls += 1
                    jsonResp(
                        200,
                        json.encodeToString(LogoutEverywhereResponse(ok = true, revokedSessions = 3, revokedDevices = 2)),
                    )
                }

                req.method == "DELETE" && path.startsWith("/api/v1/vaults/") -> {
                    unlinkCalls += 1
                    val vid = path.removePrefix("/api/v1/vaults/")
                    primaryVaultProvider = { null }
                    jsonResp(200, json.encodeToString(VaultUnlinkResponse(ok = true, unlinkedVaultId = vid, revokedDevices = 1)))
                }

                else -> jsonResp(404, """{"error":"not found","code":"not_found"}""")
            }
        }.build()

        val vaultHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (vaultOffline) {
                throw java.io.IOException("Mac Vault offline")
            }
            val path = req.url.encodedPath.removePrefix("/phone")

            if (req.url.encodedPath.startsWith("/phone/")) {
                check(req.header("Authorization") == "Bearer ${currentVaultCreds?.relayBearer}")
                check(req.header("Authorization") != "Bearer $rawDeviceTokenToMint")
            }
            if (vaultDeviceRevoked) {
                return@addInterceptor Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .header("Content-Type", "application/json")
                    .body("""{"error":"Device revoked","code":"device_revoked"}""".toResponseBody(jsonMediaType))
                    .build()
            }

            val creds = checkNotNull(currentVaultCreds) { "No vault creds configured" }
            val phonePubHex = phoneKeyStore.publicKeyHex()
            val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phonePubHex, creds.deviceId)

            fun e2eeResp(payloadJson: String): Response {
                val sealed = vaultCodec.seal(req.method, path, payloadJson.encodeToByteArray())
                return Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                    .body(sealed.toResponseBody(e2eeMediaType))
                    .build()
            }

            when {
                req.method == "POST" && path == "/api/v1/sync/account/attach" -> {
                    val rawBytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                    vaultCodec.open("POST", path, rawBytes)
                    vaultAttachCalls += 1
                    e2eeResp(
                        json.encodeToString(
                            VaultAttachAccountOutcome(
                                ok = true,
                                alreadyPaired = true,
                                deviceId = creds.deviceId,
                                vaultId = vaultSummary.id,
                                vaultPubkeyX25519 = vaultPubHex,
                                accountAttached = true,
                            ),
                        ),
                    )
                }

                req.method == "GET" && path == "/api/v1/sync/account/pending-enrollments" -> {
                    e2eeResp(
                        json.encodeToString(
                            VaultPendingEnrollmentsResponse(
                                pendingEnrollments = pendingPeerRequests,
                                vaultPubkeyX25519 = vaultPubHex,
                            ),
                        ),
                    )
                }

                req.method == "POST" && path.startsWith("/api/v1/sync/account/enrollments/") && path.endsWith("/decision") -> {
                    val rawBytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                    val decrypted = vaultCodec.open("POST", path, rawBytes).decodeToString()
                    val body = json.decodeFromString<PairedPhoneDecisionRequest>(decrypted)
                    val reqId = path.removePrefix("/api/v1/sync/account/enrollments/").removeSuffix("/decision")
                    vaultPeerDecisions += (reqId to body.decision)
                    pendingPeerRequests.removeAll { it.requestId == reqId }
                    e2eeResp(
                        json.encodeToString(
                            PairedPhoneDecisionOutcome(
                                requestId = reqId,
                                deviceId = "peer-phone-1",
                                matchingCode = body.matchingCode,
                                controlPlaneNotified = true,
                            ),
                        ),
                    )
                }

                req.method == "POST" && path.startsWith("/api/v1/sync/account/devices/") && path.endsWith("/revoke") -> {
                    val rawBytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                    vaultCodec.open("POST", path, rawBytes)
                    val targetId = path.removePrefix("/api/v1/sync/account/devices/").removeSuffix("/revoke")
                    vaultRevokedDevices += targetId
                    e2eeResp(
                        json.encodeToString(
                            PairedPhoneRevokeOutcome(
                                ok = true,
                                deviceId = targetId,
                                wasAccountLinked = true,
                                controlPlaneNotified = true,
                            ),
                        ),
                    )
                }

                else -> Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("{}".toResponseBody(jsonMediaType))
                    .build()
            }
        }.build()

        fun sealEnrollment(
            requestId: String,
            deviceId: String,
            devicePubB64: String,
            matchCode: String,
            vault: VaultSummary,
            signingKeypair: E2eeKeypair = vaultKeypair,
        ): SealedEnrollmentWire {
            val payload = SealedEnrollmentPayload(
                requestId = requestId,
                deviceId = deviceId,
                deviceToken = rawDeviceTokenToMint,
                vaultPubkeyX25519 = vault.vaultPubkeyX25519,
                relayUrl = vault.relayUrl,
                vaultId = vault.id,
                matchingCode = matchCode,
                approvedAt = "2026-12-31T20:01:00Z",
            )
            val codec = PulseBridgeE2eeV2Codec(
                localKeypair = signingKeypair,
                peerPublicKeyHex = AccountCrypto.normalizeX25519PubkeyHex(devicePubB64),
                deviceId = deviceId,
            )
            val sealedBytes = codec.seal(
                method = "POST",
                path = AccountCrypto.enrollmentCompletionPath(requestId),
                plaintext = json.encodeToString(payload).encodeToByteArray(),
            )
            val env = json.decodeFromString<E2eeEnvelopeWire>(sealedBytes.decodeToString())
            return SealedEnrollmentWire(
                version = env.version,
                vaultPubkeyX25519 = Base64.getEncoder().encodeToString(signingKeypair.publicBytes()),
                ephemeralPubkeyB64 = env.ephemeralPubkeyB64,
                nonceB64 = env.nonceB64,
                ciphertextB64 = env.ciphertextB64,
            )
        }

        val manager = AccountConnectionManager(
            sessionStore = sessionStore,
            keyStoreProvider = { phoneKeyStore },
            controlPlaneClient = AccountControlPlaneClient(
                baseUrl = "https://app.hearthfit.app".toHttpUrl(),
                client = controlPlaneHttp,
            ),
            vaultCredentialsProvider = { currentVaultCreds },
            applyVaultCredentials = { creds ->
                currentVaultCreds = creds
                syncPausedKeepingKeys = false
            },
            pauseVaultSyncWithoutDeletingKeys = {
                syncPausedKeepingKeys = true
            },
            unsyncedCountProvider = { unsyncedCount },
            scope = scope,
            vaultDeviceClientFactory = { creds ->
                VaultAccountDeviceClient.fromCredentials(
                    credentials = creds,
                    keyStoreProvider = { phoneKeyStore },
                    client = vaultHttp,
                )
            },
            deviceDisplayNameProvider = { "Pixel Test Phone" },
            onVaultLinked = { creds -> linkedHookDeviceIds += creds.deviceId },
            onVaultUnlinked = { unlinkedHookCount += 1 },
        )
    }

    @Test
    fun fullGoogleSignInDiscoveryApprovalAndE2eeV2EnrollmentWithZeroLeaks() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("full-flow"), testScope)

        // Cold launch makes zero network calls.
        assertTrue(h.capturedControlPlaneTraffic.isEmpty())

        var launchedUrl: String? = null
        val startUrl = h.manager.startGoogleSignIn { url ->
            launchedUrl = url
            true
        }
        assertNotNull(startUrl)
        assertEquals(startUrl, launchedUrl)

        val parsedStart = Uri.parse(startUrl!!)
        assertEquals("https", parsedStart.scheme)
        assertEquals("app.hearthfit.app", parsedStart.host)
        assertEquals("/api/v1/auth/mobile/start", parsedStart.path)
        assertEquals("S256", parsedStart.getQueryParameter("code_challenge_method"))
        assertEquals(ANDROID_AUTH_REDIRECT_URI, parsedStart.getQueryParameter("redirect_uri"))
        assertEquals("android", parsedStart.getQueryParameter("platform"))
        val state = parsedStart.getQueryParameter("state")!!
        h.expectedCodeChallenge = parsedStart.getQueryParameter("code_challenge")!!

        // Callback arrives -> exchanges single-use code + PKCE verifier -> discovers vault -> creates approval request.
        val callbackUri = Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")
        val handled = h.manager.handleAuthCallbackUri(callbackUri)
        assertTrue(handled)

        // Before approval: phone is awaiting approval with locally verified match code and ZERO device token.
        val awaiting = h.manager.state.value.phase as? AccountPairingPhase.AwaitingApproval
        assertNotNull(awaiting)
        assertNull(h.currentVaultCreds)
        val expectedLocalCode = AccountCrypto.computePairingMatchCode(
            requestId = awaiting!!.requestId,
            deviceId = h.manager.state.value.deviceId,
            devicePubkey = h.phoneKeyStore.publicKeyHex(),
            vaultPubkey = h.vaultPubB64,
        )
        assertEquals(expectedLocalCode, awaiting.matchCode)

        // Poll while still pending -> still no credentials.
        h.manager.pollApprovalOnce()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)
        assertNull(h.currentVaultCreds)

        // Mac Vault approves and posts E2EE v2 sealed enrollment -> phone unseals, verifies, pins key, acks.
        h.approvalStatus = "approved"
        h.manager.pollApprovalOnce()

        assertEquals(AccountPairingPhase.Paired, h.manager.state.value.phase)
        assertNotNull(h.currentVaultCreds)
        assertEquals(h.rawDeviceTokenToMint, h.currentVaultCreds!!.deviceToken)
        assertEquals(h.vaultPubHex, h.currentVaultCreds!!.vaultPublicKeyHex)
        assertEquals("${AccountControlPlaneConfig.resolveDefaultBaseUrl()}phone", h.currentVaultCreds!!.baseUrl)
        assertEquals(1, h.ackCalls)
        val file = tempFolder.newFile("credentials.json")
        val saved = app.hearthfit.android.ui.health.VaultSyncCredentialsStore(file)
        saved.save(h.currentVaultCreds!!)
        assertFalse(file.readText().contains("base_url"))
        assertFalse(file.readText().contains("https://"))
        assertEquals(h.currentVaultCreds, saved.loadOrNull())
        assertFalse(h.currentVaultCreds!!.copy(accountVaultId = "../different-route").isValid)

        // Criterion 9 & 16: Control-plane traffic contains ZERO raw device token, ZERO phone private key, ZERO health data.
        val allTraffic = h.capturedControlPlaneTraffic.joinToString("\n")
        assertFalse("Raw device token must never cross control plane", allTraffic.contains(h.rawDeviceTokenToMint))
        val phoneSecretHex = h.phoneKeyStore.loadKeypairOrNull()!!.let { kp ->
            try {
                kp.copySecretBytes().joinToString("") { "%02x".format(it) }
            } finally {
                kp.destroy()
            }
        }
        assertFalse("Phone private key must never cross control plane", allTraffic.contains(phoneSecretHex))
    }

    @Test
    fun rejectsBadStateRawTokenInRedirectAndDisallowedAccount() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("auth-guards"), testScope)

        // 1. Bad state fails sign-in and never calls /exchange.
        h.manager.startGoogleSignIn { true }
        val badStateResult = h.manager.handleAuthCallbackUri(
            Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=abc&state=wrong-state-value-12345"),
        )
        assertFalse(badStateResult)
        assertTrue(h.capturedControlPlaneTraffic.isEmpty())
        assertNull(h.manager.state.value.signedInUser)

        // 2. Raw session_token in redirect URL is rejected (Criterion 4).
        val start2 = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state2 = start2.getQueryParameter("state")!!
        val tokenInUrlResult = h.manager.handleAuthCallbackUri(
            Uri.parse("$ANDROID_AUTH_REDIRECT_URI?session_token=hfs_leaked&state=$state2"),
        )
        assertFalse(tokenInUrlResult)
        assertNull(h.manager.state.value.signedInUser)

        // 3. Disallowed Google account returns error=account_not_allowed (Criterion 2).
        val start3 = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state3 = start3.getQueryParameter("state")!!
        val disallowedResult = h.manager.handleAuthCallbackUri(
            Uri.parse("$ANDROID_AUTH_REDIRECT_URI?error=account_not_allowed&state=$state3"),
        )
        assertFalse(disallowedResult)
        assertNull(h.manager.state.value.signedInUser)
        assertTrue(h.manager.state.value.errorMessage.orEmpty().contains("isn’t allowed"))
    }

    @Test
    fun deniedAndExpiredApprovalsEnrollNothing() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("denied-expired"), testScope)
        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)

        // Denied
        h.approvalStatus = "denied"
        h.manager.pollApprovalOnce()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalDenied)
        assertNull(h.currentVaultCreds)

        // Retry creates a new request, then expires -> still enrolls nothing.
        h.approvalStatus = "pending"
        h.manager.requestApprovalForVault(h.vaultSummary)
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)
        h.approvalStatus = "expired"
        h.manager.pollApprovalOnce()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalExpired)
        assertNull(h.currentVaultCreds)
    }

    @Test
    fun upgradingAlreadyPairedPhoneKeepsExistingKeysDeviceIdAndQueuedChanges() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("existing-phone"), testScope)
        val file = tempFolder.newFile("legacy.json")
        file.writeText("""{"base_url":"https://vault.invalid","device_id":"android-legacy-paired-1","device_token":"synthetic","vault_public_key_hex":"${h.vaultPubHex}"}""")
        val queueFile = File(file.parent, "queue.json")
        val queue = app.hearthfit.core.TrainingSyncQueueStore(queueFile)
        queue.reconcileVaultIdentity("https://vault.invalid|android-legacy-paired-1")
        queue.markNeedsReseed()
        val saved = app.hearthfit.android.ui.health.VaultSyncCredentialsStore(file, queueFile)
        val legacyCreds = checkNotNull(saved.loadOrNull())
        assertFalse(file.readText().contains("base_url"))
        assertEquals("synthetic", legacyCreds.deviceToken)
        assertEquals("34f3dccb3bbef710cdaac53addb889ea0cc10175ed01316d143dcaf558ab8d01", legacyCreds.relayBearer)
        assertEquals("${AccountControlPlaneConfig.resolveDefaultBaseUrl()}phone", legacyCreds.baseUrl)
        assertEquals(queue.state.copy(vaultIdentity = legacyCreds.queueIdentity), app.hearthfit.core.TrainingSyncQueueStore(queueFile).state)
        h.currentVaultCreds = legacyCreds
        h.unsyncedCount = 4
        h.manager.restoreLocalState()

        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))

        assertEquals(AccountPairingPhase.Paired, h.manager.state.value.phase)
        assertEquals(1, h.attachCalls)
        assertEquals(1, h.vaultAttachCalls)
        // Exact same credentials, token, deviceId, and queued changes preserved (Criterion 10).
        assertEquals(legacyCreds.copy(accountVaultId = h.vaultSummary.id), h.currentVaultCreds)
        saved.save(legacyCreds.copy(syncPaused = true))
        assertNull(saved.loadOrNull())
        assertEquals(legacyCreds.copy(syncPaused = true), saved.loadOrNull(includePaused = true))
        assertEquals(4, h.manager.state.value.unsyncedLocalChangeCount)
    }

    @Test
    fun pairedPhoneApprovesDeniesAndRevokesOtherPhonesOverE2eeV2() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("peer-approve"), testScope)
        h.currentVaultCreds = VaultSyncCredentials(
            debugBaseUrl = "https://relay.hearthfit.app",
            deviceId = "android-approver-1",
            deviceToken = "approver_token",
            vaultPublicKeyHex = h.vaultPubHex,
        )
        h.pendingPeerRequests += VaultPendingEnrollmentView(
            requestId = "par-iphone-duo-1",
            deviceId = "iphone-duo-1",
            ecosystem = "ios",
            platform = "iphone_duo",
            displayName = "iPhone Duo",
            devicePubkeyFingerprint = "32AF-5AFE",
            matchingCode = "707-216",
            status = "pending",
        )
        h.accountDevicesList += AccountDeviceView(
            id = "dev-row-2",
            vaultId = h.vaultSummary.id,
            deviceId = "lost-phone-9",
            ecosystem = "ios",
            displayName = "Lost iPhone",
            devicePubkeyFingerprint = "0230-5F7B",
            status = "active",
        )
        h.manager.restoreLocalState()
        h.manager.refreshAccountStatus()

        assertEquals(1, h.manager.state.value.pendingPeerApprovals.size)
        val approved = h.manager.decidePeerEnrollment("par-iphone-duo-1", approve = true, matchingCode = "707-216")
        assertTrue(approved)
        assertEquals(listOf("par-iphone-duo-1" to "approve"), h.vaultPeerDecisions)

        assertFalse(h.manager.revokeOtherDevice("android-approver-1"))
        val revoked = h.manager.revokeOtherDevice("lost-phone-9")
        assertTrue(revoked)
        assertEquals(listOf("lost-phone-9"), h.vaultRevokedDevices)
    }

    @Test
    fun changedKeyForSameVaultRefusesSwitchAndSendsNoEnrollment() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("key-changed"), testScope)
        val original = VaultSyncCredentials(
            accountVaultId = h.vaultSummary.id,
            deviceId = "existing-android",
            deviceToken = "synthetic",
            vaultPublicKeyHex = E2eeKeypair.generate().publicHex(),
        )
        h.currentVaultCreds = original
        h.manager.restoreLocalState()
        val start = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = start.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))
        h.manager.confirmSwitchToNewVault()
        assertTrue(h.syncPausedKeepingKeys)
        assertTrue(h.manager.state.value.errorMessage.orEmpty().contains("security key changed"))
        assertEquals(original, h.currentVaultCreds)
        assertNull(h.lastApprovalDeviceId)
    }

    @Test
    fun changingVaultPausesOldSyncAndRequiresExplicitConfirmationBeforeSwitching() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("change-vault"), testScope)
        val oldVaultKeypair = E2eeKeypair.generate()
        val oldCreds = VaultSyncCredentials(
            debugBaseUrl = "https://old-relay.hearthfit.app",
            deviceId = "android-existing-1",
            deviceToken = "old_vault_token",
            vaultPublicKeyHex = oldVaultKeypair.publicHex(),
        )
        h.currentVaultCreds = oldCreds
        h.unsyncedCount = 3
        h.manager.restoreLocalState()

        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))

        // Criterion 14: Phone stops syncing to old vault, keeps pinned key, warns about unsynced data,
        // and does NOT switch or enroll until owner confirms.
        assertTrue(h.syncPausedKeepingKeys)
        assertEquals(oldCreds, h.currentVaultCreds)
        val confirmPhase = h.manager.state.value.phase as? AccountPairingPhase.VaultChangedConfirmation
        assertNotNull(confirmPhase)
        assertEquals(3, confirmPhase!!.unsyncedChangeCount)
        assertEquals(h.vaultSummary.id, confirmPhase.newVault.id)

        // Explicit confirmation clears old credentials and requests approval on the new vault.
        h.manager.confirmSwitchToNewVault()
        assertNull(h.currentVaultCreds)
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)
    }

    @Test
    fun signOutOnlineOfflineEverywhereSessionExpiryAndUnlink() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("lifecycle"), testScope)

        // Sign in and complete pairing first.
        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))
        h.approvalStatus = "approved"
        h.manager.pollApprovalOnce()
        assertEquals(AccountPairingPhase.Paired, h.manager.state.value.phase)
        val enrolledCreds = h.currentVaultCreds!!

        // Account session expiry (401) must NOT break encrypted vault sync (spec §8.4).
        h.sessionValid = false
        h.manager.discoverAndReconcileVault()
        assertTrue(h.manager.state.value.sessionExpired)
        assertEquals(enrolledCreds, h.currentVaultCreds)
        assertEquals(AccountPairingPhase.Paired, h.manager.state.value.phase)

        // Restore valid session -> test unlink vault (Criterion 15).
        h.sessionValid = true
        assertTrue(h.manager.unlinkVault())
        assertEquals(1, h.unlinkCalls)
        assertNull(h.currentVaultCreds)
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.NoVaultLinked)

        // Offline sign-out still clears local session and reminds owner to revoke on Mac (Criterion 13).
        h.controlPlaneOffline = true
        h.vaultOffline = true
        h.manager.signOut()
        assertNull(h.manager.state.value.signedInUser)
        assertNull(h.sessionStore.loadSessionOrNull())
        assertNull(h.currentVaultCreds)
        assertTrue(h.manager.state.value.statusMessage.orEmpty().contains("revoke this phone on your Mac"))

        // Sign-out everywhere (Criterion 13).
        h.controlPlaneOffline = false
        h.vaultOffline = false
        h.codeConsumed = false
        h.primaryVaultProvider = { null }
        val start2 = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        h.expectedCodeChallenge = start2.getQueryParameter("code_challenge")
        assertTrue(
            h.manager.handleAuthCallbackUri(
                Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=${start2.getQueryParameter("state")}"),
            ),
        )
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.NoVaultLinked)
        assertTrue(h.manager.signOutEverywhere())
        assertEquals(1, h.logoutEverywhereCalls)
        assertNull(h.manager.state.value.signedInUser)
    }

    @Test
    fun vaultRevocationRequiresExplicitReconnectEvenAfterRelaunchAndSignIn() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("vault-revoked"), testScope)
        h.currentVaultCreds = VaultSyncCredentials(
            debugBaseUrl = "https://relay.hearthfit.app",
            deviceId = "android-revoked-1",
            deviceToken = "revoked_token",
            vaultPublicKeyHex = h.vaultPubHex,
        )
        h.manager.restoreLocalState()

        h.vaultDeviceRevoked = true
        h.manager.refreshAccountStatus()

        assertNull(h.currentVaultCreds)
        assertEquals(AccountPairingPhase.Idle, h.manager.state.value.phase)
        assertTrue(h.manager.state.value.revokedNotice.orEmpty().contains("removed"))
        h.manager.restoreLocalState()
        assertNotNull(h.manager.state.value.revokedNotice)
        val start = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = start.getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))
        h.manager.refreshAccountStatus()
        assertNull(h.lastApprovalDeviceId)
        assertNotNull(h.manager.state.value.revokedNotice)
        h.manager.connectAgain()
        assertNotNull(h.lastApprovalDeviceId)
        assertNull(h.manager.state.value.revokedNotice)
    }

    @Test
    fun foregroundPhoneWithLocalDataJoinsWhenVaultAppearsWithoutUserInput() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("waiting-foreground"), testScope)
        h.unsyncedCount = 3
        h.primaryVaultProvider = { null }
        h.manager.onAppForegrounded()
        val state = Uri.parse(h.manager.startGoogleSignIn { true }!!).getQueryParameter("state")!!
        assertTrue(h.manager.handleAuthCallbackUri(Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state")))
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.NoVaultLinked)
        h.primaryVaultProvider = { h.vaultSummary.copy(relayUrl = null) }
        h.approvalStatus = "approved"
        withTimeout(15_000) { h.manager.state.first { it.isPaired } }
        assertEquals(1, h.ackCalls)
        assertEquals(3, h.manager.state.value.unsyncedLocalChangeCount)
        assertEquals(h.vaultSummary.id, h.currentVaultCreds?.accountVaultId)
        h.manager.handleVaultRoutingChange(410)
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.NoVaultLinked)
        assertTrue(h.manager.state.value.statusMessage.orEmpty().contains("unlinked"))
        assertNull(h.currentVaultCreds)
    }

    @Test
    fun autoLinksThroughAccountRouteWhenLegacyVaultHasNoRelayMetadata() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("lan-only"), testScope)
        h.primaryVaultProvider = { h.vaultSummary.copy(relayUrl = null) }

        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(
            h.manager.handleAuthCallbackUri(
                Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state"),
            ),
        )

        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)
        assertNull(h.currentVaultCreds)
        h.approvalStatus = "approved"
        h.manager.pollApprovalOnce()
        assertEquals(AccountPairingPhase.Paired, h.manager.state.value.phase)
        assertEquals("${AccountControlPlaneConfig.resolveDefaultBaseUrl()}phone", h.currentVaultCreds?.baseUrl)
        assertEquals(1, h.ackCalls)
    }

    @Test
    fun rejectsImpostorSealedEnrollmentSignedByDifferentVaultKey() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("impostor-vault"), testScope)
        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(
            h.manager.handleAuthCallbackUri(
                Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state"),
            ),
        )

        val awaiting = h.manager.state.value.phase as AccountPairingPhase.AwaitingApproval
        val impostorKeypair = E2eeKeypair.generate()
        h.customSealedEnrollment = h.sealEnrollment(
            requestId = awaiting.requestId,
            deviceId = h.lastApprovalDeviceId!!,
            devicePubB64 = h.lastApprovalDevicePubB64!!,
            matchCode = awaiting.matchCode,
            vault = h.vaultSummary,
            signingKeypair = impostorKeypair,
        )
        h.approvalStatus = "approved"
        h.manager.pollApprovalOnce()

        assertNull(h.currentVaultCreds)
        assertEquals(0, h.ackCalls)
        assertTrue(h.manager.state.value.errorMessage.orEmpty().contains("Rejected vault enrollment"))
    }

    @Test
    fun discoveryRetriesWithBackoffOnForegroundAndReconnectReusesCodeCapsRenewalsAndStopsOnDenial() = runBlocking {
        // 1. Exponential backoff schedule: 2, 4, 8, 16, 32, 60, 60
        assertEquals(2, AccountDiscoveryRetryPolicy.backoffSeconds(1))
        assertEquals(4, AccountDiscoveryRetryPolicy.backoffSeconds(2))
        assertEquals(8, AccountDiscoveryRetryPolicy.backoffSeconds(3))
        assertEquals(16, AccountDiscoveryRetryPolicy.backoffSeconds(4))
        assertEquals(32, AccountDiscoveryRetryPolicy.backoffSeconds(5))
        assertEquals(60, AccountDiscoveryRetryPolicy.backoffSeconds(6))
        assertEquals(60, AccountDiscoveryRetryPolicy.backoffSeconds(12))

        val h = MockHarness(tempFolder.newFolder("discovery-retries"), testScope)
        // Start signed in with no vault linked yet.
        h.primaryVaultProvider = { null }
        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(
            h.manager.handleAuthCallbackUri(
                Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state"),
            ),
        )
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.NoVaultLinked)

        // 2. Network drops then returns while app is in foreground, and vault is now linked.
        h.primaryVaultProvider = { h.vaultSummary }
        h.manager.onAppForegrounded()
        h.manager.waitForDiscoveryRetry()
        val firstWaiting = h.manager.state.value.phase as? AccountPairingPhase.AwaitingApproval
        assertNotNull("Expected foreground discovery to create approval request", firstWaiting)

        // 3. Background -> foreground -> reconnect MUST reuse the exact same unexpired requestId & matchCode.
        h.manager.onAppBackgrounded()
        h.manager.onAppForegrounded()
        h.manager.onNetworkLost()
        h.manager.onNetworkAvailable()
        val reusedWaiting = h.manager.state.value.phase as? AccountPairingPhase.AwaitingApproval
        assertNotNull(reusedWaiting)
        assertEquals(firstWaiting!!.requestId, reusedWaiting!!.requestId)
        assertEquals(firstWaiting.matchCode, reusedWaiting.matchCode)
        // Drain any in-flight poll triggered by reconnect while status is still pending.
        h.manager.pollApprovalOnce()

        // 4. Expiry renews automatically at most 3 times in foreground, then stops at ApprovalExpired.
        for (expectedRenewal in 1..3) {
            h.approvalStatus = "expired"
            h.manager.pollApprovalOnce()
            h.approvalStatus = "pending"
            assertEquals(expectedRenewal, h.manager.automaticRenewalCount)
            assertTrue(
                "Expected AwaitingApproval on renewal $expectedRenewal, got phase=${h.manager.state.value.phase}, err=${h.manager.state.value.errorMessage}",
                h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval,
            )
        }
        // 4th expiry pauses immediate renewals for a fresh discovery with backoff.
        h.approvalStatus = "expired"
        h.manager.pollApprovalOnce()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalExpired)
        h.manager.onAppBackgrounded()
        h.manager.onAppForegrounded()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalExpired)
        assertEquals(3, h.manager.automaticRenewalCount)

        // 5. Explicit user retry resets renewal count; denial permanently stops automatic retries.
        h.approvalStatus = "pending"
        h.manager.requestApprovalForVault(h.vaultSummary)
        assertEquals(0, h.manager.automaticRenewalCount)
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.AwaitingApproval)

        h.approvalStatus = "denied"
        h.manager.pollApprovalOnce()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalDenied)
        h.manager.onAppBackgrounded()
        h.manager.onAppForegrounded()
        h.manager.onNetworkLost()
        h.manager.onNetworkAvailable()
        h.manager.waitForDiscoveryRetry()
        assertTrue(h.manager.state.value.phase is AccountPairingPhase.ApprovalDenied)
    }

    @Test
    fun accountControlPlaneConfigHonorsHttpsOverrideOnlyInDebugBuilds() {
        assertEquals(
            "https://staging-app.hearthfit.app/",
            AccountControlPlaneConfig.resolveDefaultBaseUrl(
                overrideRaw = "https://staging-app.hearthfit.app",
                buildConfigUrl = DEFAULT_ACCOUNT_CONTROL_PLANE_URL,
                isDebug = true,
            ).toString(),
        )
        assertEquals(
            "https://staging-app.hearthfit.app/",
            AccountControlPlaneConfig.resolveDefaultBaseUrl(
                overrideRaw = null,
                buildConfigUrl = "https://staging-app.hearthfit.app",
                isDebug = true,
            ).toString(),
        )
        assertEquals(
            "https://app.hearthfit.app/",
            AccountControlPlaneConfig.resolveDefaultBaseUrl(
                overrideRaw = "http://insecure.example.com",
                buildConfigUrl = "http://insecure.example.com",
                isDebug = true,
            ).toString(),
        )
        assertEquals(
            "https://app.hearthfit.app/",
            AccountControlPlaneConfig.resolveDefaultBaseUrl(
                overrideRaw = "https://staging-app.hearthfit.app",
                buildConfigUrl = "https://staging-app.hearthfit.app",
                isDebug = false,
            ).toString(),
        )
    }

    @Test
    fun invokesAiKeyLinkAndUnlinkHooksOnPairRevokeSignOutAndUnlink() = runBlocking {
        val h = MockHarness(tempFolder.newFolder("ai-hooks"), testScope)

        // Complete Google approval link -> onVaultLinked hook fires.
        val startUrl = Uri.parse(h.manager.startGoogleSignIn { true }!!)
        val state = startUrl.getQueryParameter("state")!!
        assertTrue(
            h.manager.handleAuthCallbackUri(
                Uri.parse("$ANDROID_AUTH_REDIRECT_URI?code=${h.activeMobileCode}&state=$state"),
            ),
        )
        h.approvalStatus = "approved"
        h.manager.pollApprovalOnce()
        assertEquals(1, h.linkedHookDeviceIds.size)

        // Revocation -> onVaultUnlinked hook fires immediately.
        h.manager.handleRevokedByVault()
        assertEquals(1, h.unlinkedHookCount)

        // Onboarding v2 (#84) hook entry points invoke onVaultLinked cleanly.
        val dummyCreds = VaultSyncCredentials(
            debugBaseUrl = "https://relay.hearthfit.app",
            deviceId = "pixel-onboard-hook",
            deviceToken = "tok-onboard",
            vaultPublicKeyHex = h.vaultPubHex,
        )
        h.manager.onPaired(dummyCreds)
        assertEquals("pixel-onboard-hook", h.linkedHookDeviceIds.last())

        // Sign out -> onVaultUnlinked hook fires immediately.
        h.manager.signOut()
        assertEquals(2, h.unlinkedHookCount)
    }
}

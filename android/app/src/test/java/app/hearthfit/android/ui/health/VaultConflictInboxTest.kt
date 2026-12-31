package app.hearthfit.android.ui.health

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class VaultConflictInboxTest {
    private val sampleItem = """{"conflict_id":"c-1","entity_id":"a|b","accepted_value":"pair","incoming_value":"keep_separate",
            "accepted_by_device_id":"a","incoming_by_device_id":"b","status":"open"}"""

    @Test fun deviceEndpointEnforcesV2E2eeAndKeepsBothChoicesUntilAcknowledged() = runBlocking {
        val deviceId = "phone_alpha"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
        var requests = 0

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer fixture", request.header("Authorization"))
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            requests++
            when (requests) {
                1 -> {
                    assertEquals("GET", request.method)
                    assertEquals("/api/v1/sync/conflicts", request.url.encodedPath)
                    assertEquals("triage_decision", request.url.queryParameter("entity_type"))
                    val plain = """{"open_count":1,"conflicts":[$sampleItem]}"""
                    val sealed = vaultCodec.seal("GET", "/api/v1/sync/conflicts", plain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }
                else -> {
                    assertEquals("POST", request.method)
                    assertEquals("/api/v1/sync/conflicts/c-1/resolve", request.url.encodedPath)
                    assertTrue(
                        request.body!!.contentType().toString()
                            .startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true),
                    )
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    val wireString = wireBytes.decodeToString()
                    assertFalse("Wire payload must not leak plaintext apply_incoming", wireString.contains("apply_incoming"))
                    assertFalse("Wire payload must not leak plaintext keep_accepted", wireString.contains("keep_accepted"))
                    val opened = vaultCodec.open("POST", "/api/v1/sync/conflicts/c-1/resolve", wireBytes).decodeToString()
                    assertEquals("""{"choice":"apply_incoming"}""", opened)

                    if (requests == 2) {
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(409).message("Conflict")
                            .body("""{"error":"conflict"}""".toResponseBody("application/json".toMediaType())).build()
                    } else {
                        val plain = """{"ok":true,"conflict":${sampleItem.replace("open", "resolved_apply_incoming")}}"""
                        val sealed = vaultCodec.seal("POST", "/api/v1/sync/conflicts/c-1/resolve", plain.encodeToByteArray())
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", "Application/Vnd.Pulsebridge.E2ee+Json; charset=utf-8")
                            .body(sealed.toResponseBody(e2eeMediaType)).build()
                    }
                }
            }
        }.build()

        val inbox = VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "fixture" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = client,
        )
        inbox.refresh()
        val conflict = inbox.conflicts.value.single()
        assertEquals("pair", conflict.accepted)
        assertEquals("keep_separate", conflict.incoming)
        assertTrue(runCatching { inbox.resolve(conflict, VaultChoice.ApplyIncoming) }.exceptionOrNull() is IOException)
        assertEquals(conflict, inbox.conflicts.value.single())
        inbox.resolve(conflict, VaultChoice.ApplyIncoming)
        assertTrue(inbox.conflicts.value.isEmpty())
    }

    @Test fun refreshFailsClosedOnPlaintextJsonResponse() = runBlocking {
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .header("Content-Type", "application/json")
                .body("""{"open_count":1,"conflicts":[$sampleItem]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val inbox = VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "fixture" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = "phone_alpha",
            client = client,
        )

        val err = runCatching { inbox.refresh() }.exceptionOrNull()
        assertTrue("Expected IOException for plaintext refresh response, got: $err", err is IOException)
        assertTrue(err!!.message.orEmpty().contains("Expected v2 E2EE response"))
        assertTrue("Plaintext conflict response must never be parsed into pending conflicts", inbox.conflicts.value.isEmpty())
    }

    @Test fun resolveFailsClosedOnPlaintextJsonResponseAndRetainsBothChoices() = runBlocking {
        val deviceId = "phone_alpha"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("1", request.header("x-pulsebridge-e2ee"))
            when (request.method) {
                "GET" -> {
                    val plain = """{"open_count":1,"conflicts":[$sampleItem]}"""
                    val sealed = vaultCodec.seal("GET", "/api/v1/sync/conflicts", plain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }
                "POST" -> {
                    assertTrue(
                        request.body!!.contentType().toString()
                            .startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true),
                    )
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    val wireString = wireBytes.decodeToString()
                    assertFalse("Wire payload must not leak plaintext keep_accepted", wireString.contains("keep_accepted"))
                    assertFalse("Wire payload must not leak plaintext apply_incoming", wireString.contains("apply_incoming"))
                    val opened = vaultCodec.open("POST", "/api/v1/sync/conflicts/c-1/resolve", wireBytes).decodeToString()
                    assertEquals("""{"choice":"keep_accepted"}""", opened)

                    // Malicious or misconfigured relay returns plaintext JSON instead of v2 E2EE
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", "application/json")
                        .body(
                            """{"ok":true,"conflict":${sampleItem.replace("open", "resolved_keep_accepted")}}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }
                else -> error("Unexpected method ${request.method}")
            }
        }.build()

        val inbox = VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "fixture" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = client,
        )

        inbox.refresh()
        val conflict = inbox.conflicts.value.single()
        val err = runCatching { inbox.resolve(conflict, VaultChoice.KeepAccepted) }.exceptionOrNull()
        assertTrue("Expected IOException for plaintext resolve response, got: $err", err is IOException)
        assertTrue(err!!.message.orEmpty().contains("Expected v2 E2EE response"))

        val stillPending = inbox.conflicts.value.single()
        assertEquals(conflict, stillPending)
        assertEquals("pair", stillPending.accepted)
        assertEquals("keep_separate", stillPending.incoming)
    }
}

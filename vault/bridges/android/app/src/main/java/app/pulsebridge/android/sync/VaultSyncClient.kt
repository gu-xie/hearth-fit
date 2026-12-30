package app.pulsebridge.android.sync

import app.pulsebridge.android.crypto.E2eeCrypto
import app.pulsebridge.android.crypto.E2eeEnvelope
import app.pulsebridge.android.crypto.X25519Keypair
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class VaultCredentials(
    val baseUrl: String,
    val deviceId: String,
    val deviceToken: String,
    val vaultPubkeyHex: String,
    val keypair: X25519Keypair,
)

sealed class SyncCallOutcome {
    data class Ok(val plaintextJson: String) : SyncCallOutcome()
    data object DeviceRevoked : SyncCallOutcome()
    data object VaultOffline : SyncCallOutcome()
    data class Error(val status: Int, val message: String) : SyncCallOutcome()
}

/**
 * Genuine Android E2EE v2 HTTP client communicating with Mac mini PulseBridge Vault / Cloudflare Relay.
 */
class VaultSyncClient {
    fun postEncrypted(
        creds: VaultCredentials,
        path: String,
        plaintextJson: String,
    ): SyncCallOutcome {
        val env = E2eeCrypto.sealAuthenticated(
            sender = creds.keypair,
            recipientPubkeyHex = creds.vaultPubkeyHex,
            deviceId = creds.deviceId,
            method = "POST",
            path = path,
            plaintext = plaintextJson.toByteArray(Charsets.UTF_8),
        )
        val wireBody = JSONObject()
            .put("version", env.version)
            .put("device_id", env.deviceId)
            .put("ephemeral_pubkey_b64", env.ephemeralPubkeyB64)
            .put("nonce_b64", env.nonceB64)
            .put("ciphertext_b64", env.ciphertextB64)
            .toString()

        val conn = (URL("${creds.baseUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer ${creds.deviceToken}")
            setRequestProperty("Content-Type", "application/vnd.pulsebridge.e2ee+json")
        }
        return try {
            conn.outputStream.use { it.write(wireBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            when (code) {
                in 200..299 -> {
                    val raw = conn.inputStream.bufferedReader().use { it.readText() }
                    val j = JSONObject(raw)
                    val respEnv = E2eeEnvelope(
                        version = j.getInt("version"),
                        deviceId = j.getString("device_id"),
                        ephemeralPubkeyB64 = j.getString("ephemeral_pubkey_b64"),
                        nonceB64 = j.getString("nonce_b64"),
                        ciphertextB64 = j.getString("ciphertext_b64"),
                    )
                    val plain = E2eeCrypto.openAuthenticated(
                        recipient = creds.keypair,
                        expectedSenderPubkeyHex = creds.vaultPubkeyHex,
                        method = "POST",
                        path = path,
                        envelope = respEnv,
                    )
                    SyncCallOutcome.Ok(plain.toString(Charsets.UTF_8))
                }
                403 -> SyncCallOutcome.DeviceRevoked
                503 -> SyncCallOutcome.VaultOffline
                else -> SyncCallOutcome.Error(code, conn.responseMessage ?: "HTTP $code")
            }
        } catch (e: Exception) {
            SyncCallOutcome.Error(0, e.message ?: "network error")
        } finally {
            conn.disconnect()
        }
    }

    fun attachStage2Route(
        creds: VaultCredentials,
        originRecordId: String,
        routeRevision: Int,
        points: List<Triple<Double, Double, Double>>,
    ): SyncCallOutcome {
        val arr = JSONArray()
        points.forEachIndexed { idx, (lat, lon, alt) ->
            arr.put(
                JSONObject()
                    .put("offset_sec", idx * 5.0)
                    .put("lat", lat)
                    .put("lon", lon)
                    .put("alt_m", alt),
            )
        }
        val payload = JSONObject()
            .put("route_revision", routeRevision)
            .put("gps_points", arr)
            .toString()
        return postEncrypted(creds, "/api/v1/workouts/$originRecordId/route", payload)
    }
}

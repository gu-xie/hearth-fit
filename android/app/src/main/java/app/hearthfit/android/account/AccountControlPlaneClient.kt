package app.hearthfit.android.account

import app.hearthfit.android.BuildConfig
import app.hearthfit.android.ui.health.validateVaultBaseUrl
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val accountApiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

internal class AccountApiException(
    val statusCode: Int,
    val errorCode: String?,
    override val message: String,
) : IOException(message) {
    val isUnauthorized: Boolean get() = statusCode == 401
    val isNoVaultLinked: Boolean get() = errorCode == "no_vault_linked"
    val isVaultMismatch: Boolean get() = errorCode == "vault_mismatch"
    val isDevicePubkeyConflict: Boolean get() = errorCode == "device_pubkey_conflict"
}

/**
 * HTTPS client for the Hearth Fit Account Control Plane (`https://app.hearthfit.app`,
 * contract in `docs/ACCOUNT_API.md`).
 *
 * Security invariants:
 * - Enforces HTTPS in release builds (debug loopback HTTP permitted only when explicitly opted in).
 * - Disables automatic HTTP redirects on API calls so bearer tokens are never forwarded off-origin.
 * - Never sends or logs health data, phone private keys, or raw sync device tokens.
 */
internal object AccountControlPlaneConfig {
    fun resolveDefaultBaseUrl(
        overrideRaw: String? = null,
        buildConfigUrl: String = BuildConfig.ACCOUNT_CONTROL_PLANE_URL,
        isDebug: Boolean = BuildConfig.DEBUG,
    ): HttpUrl {
        if (isDebug) {
            val candidate = overrideRaw?.trim()?.takeIf { it.isNotEmpty() }
                ?: buildConfigUrl.trim().takeIf { it.isNotEmpty() }
            if (candidate != null) {
                val parsed = runCatching { candidate.toHttpUrl() }.getOrNull()
                if (parsed != null && parsed.isHttps) {
                    return parsed
                }
            }
        }
        return DEFAULT_ACCOUNT_CONTROL_PLANE_URL.toHttpUrl()
    }
}

internal class AccountControlPlaneClient(
    baseUrl: HttpUrl = AccountControlPlaneConfig.resolveDefaultBaseUrl(),
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) {
    init {
        validateVaultBaseUrl(
            base = baseUrl,
            allowDebugLoopbackHttp = BuildConfig.DEBUG && allowDebugLoopbackHttp,
            label = "Account control plane",
        )
    }

    val base: HttpUrl = baseUrl

    private val http: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * Builds the `GET /api/v1/auth/mobile/start` URL opened in Chrome Custom Tabs
     * (`docs/ACCOUNT_API.md` §4.4).
     */
    fun buildMobileStartUrl(
        codeChallenge: String,
        state: String,
        redirectUri: String = ANDROID_AUTH_REDIRECT_URI,
        deviceName: String? = null,
    ): HttpUrl {
        val builder = base.newBuilder()
            .addPathSegments("api/v1/auth/mobile/start")
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("platform", "android")
        val cleanName = deviceName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
        if (cleanName != null) {
            builder.addQueryParameter("device_name", cleanName)
        }
        return builder.build()
    }

    suspend fun exchangeMobileCode(
        request: MobileExchangeRequest,
    ): MobileExchangeResponse = postJson(
        pathSegments = "api/v1/auth/mobile/exchange",
        sessionToken = null,
        body = accountApiJson.encodeToString(request),
    )

    suspend fun getAuthStatus(
        sessionToken: String?,
    ): AuthStatusResponse = getJson(
        pathSegments = "api/v1/auth/status",
        sessionToken = sessionToken,
    )

    suspend fun getPrimaryVault(
        sessionToken: String,
    ): PrimaryVaultResponse = getJson(
        pathSegments = "api/v1/vaults/primary",
        sessionToken = sessionToken,
    )

    suspend fun unlinkVault(
        sessionToken: String,
        vaultId: String,
    ): VaultUnlinkResponse = deleteJson(
        pathSegments = listOf("api", "v1", "vaults", vaultId),
        sessionToken = sessionToken,
    )

    suspend fun createApprovalRequest(
        sessionToken: String,
        body: CreateApprovalRequestBody,
    ): CreateApprovalRequestResponse = postJson(
        pathSegments = "api/v1/devices/approval-requests",
        sessionToken = sessionToken,
        body = accountApiJson.encodeToString(body),
    )

    suspend fun pollApprovalRequest(
        sessionToken: String,
        requestId: String,
    ): PollApprovalRequestResponse = getJson(
        pathSegments = listOf("api", "v1", "devices", "approval-requests", requestId),
        sessionToken = sessionToken,
    )

    suspend fun ackApprovalRequest(
        sessionToken: String,
        requestId: String,
    ): AckApprovalRequestResponse = postJson(
        pathSegments = listOf("api", "v1", "devices", "approval-requests", requestId, "ack"),
        sessionToken = sessionToken,
        body = "{}",
    )

    suspend fun attachExistingDevice(
        sessionToken: String,
        body: AttachExistingDeviceRequest,
    ): AttachExistingDeviceResponse = postJson(
        pathSegments = "api/v1/devices/attach",
        sessionToken = sessionToken,
        body = accountApiJson.encodeToString(body),
    )

    suspend fun listDevices(
        sessionToken: String,
    ): ListDevicesResponse = getJson(
        pathSegments = "api/v1/devices",
        sessionToken = sessionToken,
    )

    suspend fun revokeDevice(
        sessionToken: String,
        deviceId: String,
        reason: String = "phone_sign_out",
    ): RevokeDeviceResponse = postJson(
        pathSegments = listOf("api", "v1", "devices", deviceId, "revoke"),
        sessionToken = sessionToken,
        body = accountApiJson.encodeToString(RevokeDeviceRequest(reason = reason)),
    )

    suspend fun logout(
        sessionToken: String,
    ): LogoutResponse = postJson(
        pathSegments = "api/v1/auth/logout",
        sessionToken = sessionToken,
        body = "{}",
    )

    suspend fun logoutEverywhere(
        sessionToken: String,
    ): LogoutEverywhereResponse = postJson(
        pathSegments = "api/v1/auth/logout-everywhere",
        sessionToken = sessionToken,
        body = accountApiJson.encodeToString(LogoutEverywhereRequest(confirm = true)),
    )

    private suspend inline fun <reified T> getJson(
        pathSegments: String,
        sessionToken: String?,
    ): T = getJson(pathSegments.split('/'), sessionToken)

    private suspend inline fun <reified T> getJson(
        pathSegments: List<String>,
        sessionToken: String?,
    ): T = withContext(Dispatchers.IO) {
        val url = buildUrl(pathSegments)
        val req = Request.Builder()
            .url(url)
            .get()
            .applySessionAuth(sessionToken)
            .header("Accept", "application/json")
            .build()
        executeAndDecode(req)
    }

    private suspend inline fun <reified T> postJson(
        pathSegments: String,
        sessionToken: String?,
        body: String,
    ): T = postJson(pathSegments.split('/'), sessionToken, body)

    private suspend inline fun <reified T> postJson(
        pathSegments: List<String>,
        sessionToken: String?,
        body: String,
    ): T = withContext(Dispatchers.IO) {
        val url = buildUrl(pathSegments)
        val req = Request.Builder()
            .url(url)
            .post(body.toRequestBody(jsonMediaType))
            .applySessionAuth(sessionToken)
            .header("Accept", "application/json")
            .build()
        executeAndDecode(req)
    }

    private suspend inline fun <reified T> deleteJson(
        pathSegments: List<String>,
        sessionToken: String?,
    ): T = withContext(Dispatchers.IO) {
        val url = buildUrl(pathSegments)
        val req = Request.Builder()
            .url(url)
            .delete()
            .applySessionAuth(sessionToken)
            .header("Accept", "application/json")
            .build()
        executeAndDecode(req)
    }

    private fun buildUrl(segments: List<String>): HttpUrl {
        val builder = base.newBuilder()
        for (segment in segments) {
            if (segment.isNotEmpty()) {
                builder.addPathSegment(segment)
            }
        }
        return builder.build()
    }

    private fun Request.Builder.applySessionAuth(sessionToken: String?): Request.Builder {
        if (!sessionToken.isNullOrBlank()) {
            header("Authorization", "Bearer $sessionToken")
        }
        return this
    }

    private inline fun <reified T> executeAndDecode(request: Request): T {
        http.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val parsedErr = runCatching {
                    accountApiJson.decodeFromString<ApiErrorEnvelope>(rawBody)
                }.getOrNull()
                val code = parsedErr?.code?.takeIf { it.isNotBlank() }
                val message = parsedErr?.error?.takeIf { it.isNotBlank() }
                    ?: "Account request failed (${response.code})"
                throw AccountApiException(
                    statusCode = response.code,
                    errorCode = code,
                    message = message,
                )
            }
            return accountApiJson.decodeFromString<T>(rawBody)
        }
    }
}

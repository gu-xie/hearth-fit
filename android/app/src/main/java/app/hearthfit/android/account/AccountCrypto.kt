package app.hearthfit.android.account

import app.hearthfit.android.ui.health.E2eeEnvelopeWire
import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.PulseBridgeE2eeV2Codec
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val X25519_KEY_BYTES = 32
private const val PUBKEY_FINGERPRINT_DOMAIN = "hearthfit-pubkey-fp-v1:"
private const val PAIR_MATCH_CODE_DOMAIN = "hearthfit-pair-match-v1\n"

private val accountCryptoJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

private val secureRandom = SecureRandom()

/**
 * Cryptographic helpers for Hearth Fit Google account sign-in, deterministic key
 * fingerprints, matching codes (`docs/ACCOUNT_API.md` §2), PKCE S256, and v2 E2EE
 * sealed enrollment verification (`vault/crates/server/src/account.rs`).
 */
internal object AccountCrypto {

    /**
     * Decodes a 32-byte X25519 public key from either 64-char hex or canonical standard Base64.
     */
    fun decodeX25519PubkeyBytes(raw: String): ByteArray {
        val trimmed = raw.trim()
        if (trimmed.length == X25519_KEY_BYTES * 2) {
            val hexResult = runCatching { E2eeKeypair.decodeKeyHex(trimmed, "X25519 public key") }
            if (hexResult.isSuccess) {
                return hexResult.getOrThrow()
            }
        }
        val b64 = runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull()
        if (b64 != null && b64.size == X25519_KEY_BYTES) {
            return b64
        }
        throw IllegalArgumentException(
            "X25519 public key must be 32 bytes encoded as 64-char hex or standard Base64",
        )
    }

    /** Returns canonical lowercase 64-char hex for a 32-byte X25519 key (hex or Base64 input). */
    fun normalizeX25519PubkeyHex(raw: String): String =
        decodeX25519PubkeyBytes(raw).toLowerHex()

    /** Returns canonical standard Base64 (44 chars) for a 32-byte X25519 key (hex or Base64 input). */
    fun encodeX25519PubkeyBase64(raw: String): String =
        Base64.getEncoder().encodeToString(decodeX25519PubkeyBytes(raw))

    /**
     * Deterministic public key fingerprint (`XXXX-XXXX`), matching `docs/ACCOUNT_API.md` §2.1:
     * `SHA-256(UTF8("hearthfit-pubkey-fp-v1:") || raw_bytes)[0..4]` uppercase hex split 4-4.
     */
    fun computePublicKeyFingerprint(pubkey: String): String {
        val raw = decodeX25519PubkeyBytes(pubkey)
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(PUBKEY_FINGERPRINT_DOMAIN.toByteArray(Charsets.UTF_8))
            update(raw)
        }.digest()
        val hex = digest.copyOfRange(0, 4).toUpperHex()
        return "${hex.substring(0, 4)}-${hex.substring(4, 8)}"
    }

    /**
     * Deterministic 6-digit matching code (`XXX-XXX`), matching `docs/ACCOUNT_API.md` §2.2:
     * `SHA-256("hearthfit-pair-match-v1\n<request_id>\n<device_id>\n<device_pubkey_b64>\n<vault_pubkey_b64>")`.
     * Changing any input (including either public key) changes the code.
     */
    fun computePairingMatchCode(
        requestId: String,
        deviceId: String,
        devicePubkey: String,
        vaultPubkey: String,
    ): String {
        val reqId = requestId.trim()
        val devId = deviceId.trim()
        require(reqId.isNotEmpty()) { "requestId must not be blank" }
        require(devId.isNotEmpty()) { "deviceId must not be blank" }
        val deviceB64 = encodeX25519PubkeyBase64(devicePubkey)
        val vaultB64 = encodeX25519PubkeyBase64(vaultPubkey)

        val payload = buildString {
            append(PAIR_MATCH_CODE_DOMAIN)
            append(reqId).append('\n')
            append(devId).append('\n')
            append(deviceB64).append('\n')
            append(vaultB64)
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        val value = (
            ((digest[0].toInt() and 0xFF) shl 16) or
                ((digest[1].toInt() and 0xFF) shl 8) or
                (digest[2].toInt() and 0xFF)
            ) % 1_000_000
        val hi = value / 1000
        val lo = value % 1000
        return String.format(java.util.Locale.US, "%03d-%03d", hi, lo)
    }

    /** Generates a 43-character RFC 7636 PKCE code verifier (32 random bytes, base64url no-pad). */
    fun generatePkceVerifier(): String = randomBase64Url(32)

    /** Computes the 43-character RFC 7636 PKCE S256 code challenge for [verifier]. */
    fun computePkceS256Challenge(verifier: String): String {
        require(verifier.length in 43..128) { "PKCE verifier must be 43..128 characters" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Generates a 32-character base64url CSRF state parameter (24 random bytes). */
    fun generateOAuthState(): String = randomBase64Url(24)

    fun constantTimeEquals(a: String, b: String): Boolean {
        val digestA = MessageDigest.getInstance("SHA-256").digest(a.toByteArray(Charsets.UTF_8))
        val digestB = MessageDigest.getInstance("SHA-256").digest(b.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(digestA, digestB) && a.length == b.length
    }

    fun normalizeCodeDigits(raw: String): String =
        raw.trim().uppercase(java.util.Locale.US).filter { it.isLetterOrDigit() }

    /**
     * Canonical vault path bound into AAD and HKDF info for sealed enrollment envelopes,
     * matching `vault/crates/server/src/account.rs::enrollment_completion_path`.
     */
    fun enrollmentCompletionPath(requestId: String): String =
        "/api/v1/account/enrollments/$requestId/complete"

    /**
     * Unseals a vault-sealed v2 E2EE enrollment envelope on the phone side and verifies:
     * 1. Envelope version is 2 and wire `vault_pubkey_x25519` matches [expectedVaultPubkey].
     * 2. Sender-authenticated Noise-IK X25519 + XChaCha20-Poly1305 decryption succeeds using
     *    the phone's static X25519 keypair and the vault's static X25519 public key.
     * 3. Decrypted `vault_pubkey_x25519` matches [expectedVaultPubkey] and recomputed
     *    `match_code` matches [expectedMatchCode].
     * 4. `request_id` and `device_id` match when present, and `device_token` is non-blank.
     */
    fun openSealedEnrollment(
        phoneKeypair: E2eeKeypair,
        expectedVaultPubkey: String,
        requestId: String,
        deviceId: String,
        expectedMatchCode: String,
        wire: SealedEnrollmentWire,
    ): SealedEnrollmentPayload {
        if (wire.version != 2) {
            throw GeneralSecurityException("Expected sealed enrollment v2, got v${wire.version}")
        }
        val expectedVaultHex = normalizeX25519PubkeyHex(expectedVaultPubkey)
        val wireVaultHex = try {
            normalizeX25519PubkeyHex(wire.vaultPubkeyX25519)
        } catch (ex: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid vault public key in sealed enrollment", ex)
        }
        if (!constantTimeEquals(wireVaultHex, expectedVaultHex)) {
            throw GeneralSecurityException("Sealed enrollment vault public key mismatch")
        }

        val envelope = E2eeEnvelopeWire(
            version = wire.version,
            deviceId = deviceId,
            ephemeralPubkeyB64 = wire.ephemeralPubkeyB64,
            nonceB64 = wire.nonceB64,
            ciphertextB64 = wire.ciphertextB64,
        )
        val envelopeBytes = accountCryptoJson.encodeToString(envelope).encodeToByteArray()
        val codec = PulseBridgeE2eeV2Codec(
            localKeypair = phoneKeypair,
            peerPublicKeyHex = expectedVaultHex,
            deviceId = deviceId,
        )
        val plaintext = codec.open("POST", enrollmentCompletionPath(requestId), envelopeBytes)
        val payload = try {
            accountCryptoJson.decodeFromString<SealedEnrollmentPayload>(plaintext.decodeToString())
        } catch (ex: Exception) {
            throw GeneralSecurityException("Invalid sealed enrollment payload JSON", ex)
        }

        if (payload.deviceToken.isBlank()) {
            throw GeneralSecurityException("Sealed enrollment is missing device_token")
        }
        val payloadVaultHex = try {
            normalizeX25519PubkeyHex(payload.vaultPubkeyX25519)
        } catch (ex: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid vault public key inside sealed enrollment", ex)
        }
        if (!constantTimeEquals(payloadVaultHex, expectedVaultHex)) {
            throw GeneralSecurityException("Decrypted vault public key does not match pinned vault key")
        }
        if (!payload.requestId.isNullOrBlank() && payload.requestId != requestId) {
            throw GeneralSecurityException("Decrypted request_id does not match pending request")
        }
        if (!payload.deviceId.isNullOrBlank() && payload.deviceId != deviceId) {
            throw GeneralSecurityException("Decrypted device_id does not match local device")
        }

        val recomputedMatchCode = computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = phoneKeypair.publicHex(),
            vaultPubkey = payloadVaultHex,
        )
        if (normalizeCodeDigits(recomputedMatchCode) != normalizeCodeDigits(expectedMatchCode)) {
            throw GeneralSecurityException("Vault key does not match the account connection request")
        }
        if (!payload.matchingCode.isNullOrBlank() &&
            normalizeCodeDigits(payload.matchingCode) != normalizeCodeDigits(expectedMatchCode)
        ) {
            throw GeneralSecurityException("The encrypted response does not match the account connection request")
        }
        return payload
    }

    private fun randomBase64Url(numBytes: Int): String {
        val buf = ByteArray(numBytes)
        secureRandom.nextBytes(buf)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
    }

    private fun ByteArray.toLowerHex(): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }

    private fun ByteArray.toUpperHex(): String {
        val digits = "0123456789ABCDEF"
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }
}

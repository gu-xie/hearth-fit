package app.hearthfit.android.ui.health

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import com.google.crypto.tink.subtle.XChaCha20Poly1305
import java.security.GeneralSecurityException
import java.util.Arrays
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val E2EE_V2_VERSION = 2
private const val X25519_KEY_BYTES = 32
private const val XCHACHA20_NONCE_BYTES = 24
private const val POLY1305_TAG_BYTES = 16
private const val HKDF_KEY_BYTES = 32

private val e2eeEnvelopeJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Static X25519 keypair matching `vault/crates/core/src/e2ee.rs` (`E2eeKeypair`).
 */
internal class E2eeKeypair private constructor(
    private val secretBytes: ByteArray,
    private val publicBytes: ByteArray,
) {
    @Volatile
    private var destroyed: Boolean = false

    fun publicHex(): String = publicBytes.toLowerHex()

    fun publicBytes(): ByteArray = publicBytes.copyOf()

    internal fun diffieHellman(peerPublicBytes: ByteArray): ByteArray {
        check(!destroyed) { "E2eeKeypair has been destroyed" }
        return computeSafeSharedSecret(secretBytes, peerPublicBytes)
    }

    internal fun copySecretBytes(): ByteArray {
        check(!destroyed) { "E2eeKeypair has been destroyed" }
        return secretBytes.copyOf()
    }

    fun destroy() {
        destroyed = true
        Arrays.fill(secretBytes, 0.toByte())
    }

    override fun toString(): String = "E2eeKeypair(publicHex=${publicHex()})"

    companion object {
        fun generate(): E2eeKeypair {
            val secret = X25519.generatePrivateKey()
            val public = X25519.publicFromPrivate(secret)
            return E2eeKeypair(secret, public)
        }

        fun fromSecretHex(hex: String): E2eeKeypair {
            val secret = decodeKeyHex(hex, "X25519 secret key")
            val public = X25519.publicFromPrivate(secret)
            return E2eeKeypair(secret, public)
        }

        fun fromSecretBytes(secret: ByteArray): E2eeKeypair {
            require(secret.size == X25519_KEY_BYTES) {
                "X25519 secret key must be $X25519_KEY_BYTES bytes"
            }
            val copy = secret.copyOf()
            val public = X25519.publicFromPrivate(copy)
            return E2eeKeypair(copy, public)
        }

        internal fun decodeKeyHex(hex: String, label: String): ByteArray {
            val trimmed = hex.trim()
            require(trimmed.length == X25519_KEY_BYTES * 2) {
                "$label must be ${X25519_KEY_BYTES * 2} hex characters"
            }
            val out = ByteArray(X25519_KEY_BYTES)
            for (i in 0 until X25519_KEY_BYTES) {
                val hi = hexNibble(trimmed[i * 2], label)
                val lo = hexNibble(trimmed[i * 2 + 1], label)
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        private fun hexNibble(ch: Char, label: String): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> throw IllegalArgumentException("Invalid hex character in $label")
        }
    }
}

/**
 * Production sender-authenticated v2 E2EE codec matching `vault/crates/core/src/e2ee.rs`
 * byte-for-byte:
 * - Noise-IK dual-DH over X25519: `IKM = DH(eph, recipient) || DH(sender_static, recipient)`
 * - HKDF-SHA256 with empty salt and `info = "pulsebridge-e2ee-v2:<device_id>:<method>:<path>"`
 * - XChaCha20-Poly1305 with 24-byte random nonce and `aad = "<device_id>|<method>|<path>|<sender_pub_hex>"`
 */
internal class PulseBridgeE2eeV2Codec(
    private val localKeypair: E2eeKeypair,
    peerPublicKeyHex: String,
    private val deviceId: String,
) : CanonicalE2eeCodec {
    constructor(
        keyStore: PhoneE2eeKeyStore,
        peerPublicKeyHex: String,
        deviceId: String,
    ) : this(
        localKeypair = keyStore.getOrCreateKeypair(),
        peerPublicKeyHex = peerPublicKeyHex,
        deviceId = deviceId,
    )

    private val peerPublicBytes: ByteArray
    private val peerPublicHexNormalized: String

    init {
        require(deviceId.isNotBlank()) { "deviceId must not be blank" }
        peerPublicBytes = E2eeKeypair.decodeKeyHex(peerPublicKeyHex, "peer public key")
        peerPublicHexNormalized = peerPublicBytes.toLowerHex()
    }

    override fun seal(method: String, path: String, plaintext: ByteArray): ByteArray {
        require(method.isNotBlank()) { "HTTP method must not be blank" }
        require(path.isNotBlank()) { "HTTP path must not be blank" }

        val ephPrivate = X25519.generatePrivateKey()
        var sharedEph: ByteArray? = null
        var sharedStatic: ByteArray? = null
        var ikm: ByteArray? = null
        var aeadKey: ByteArray? = null

        try {
            val ephPublic = X25519.publicFromPrivate(ephPrivate)
            sharedEph = computeSafeSharedSecret(ephPrivate, peerPublicBytes)
            sharedStatic = localKeypair.diffieHellman(peerPublicBytes)

            ikm = ByteArray(X25519_KEY_BYTES * 2)
            System.arraycopy(sharedEph, 0, ikm, 0, X25519_KEY_BYTES)
            System.arraycopy(sharedStatic, 0, ikm, X25519_KEY_BYTES, X25519_KEY_BYTES)

            val info = "pulsebridge-e2ee-v$E2EE_V2_VERSION:$deviceId:$method:$path".toByteArray(Charsets.UTF_8)
            aeadKey = Hkdf.computeHkdf("HMACSHA256", ikm, null, info, HKDF_KEY_BYTES)

            val aad = "$deviceId|$method|$path|${localKeypair.publicHex()}".toByteArray(Charsets.UTF_8)
            val encrypted = XChaCha20Poly1305(aeadKey).encrypt(plaintext, aad)
            if (encrypted.size < XCHACHA20_NONCE_BYTES + POLY1305_TAG_BYTES) {
                throw GeneralSecurityException("XChaCha20-Poly1305 output too short")
            }
            val nonce = encrypted.copyOfRange(0, XCHACHA20_NONCE_BYTES)
            val ciphertext = encrypted.copyOfRange(XCHACHA20_NONCE_BYTES, encrypted.size)

            val envelope = E2eeEnvelopeWire(
                version = E2EE_V2_VERSION,
                deviceId = deviceId,
                ephemeralPubkeyB64 = Base64.getEncoder().encodeToString(ephPublic),
                nonceB64 = Base64.getEncoder().encodeToString(nonce),
                ciphertextB64 = Base64.getEncoder().encodeToString(ciphertext),
            )
            return e2eeEnvelopeJson.encodeToString(envelope).encodeToByteArray()
        } finally {
            Arrays.fill(ephPrivate, 0.toByte())
            sharedEph?.let { Arrays.fill(it, 0.toByte()) }
            sharedStatic?.let { Arrays.fill(it, 0.toByte()) }
            ikm?.let { Arrays.fill(it, 0.toByte()) }
            aeadKey?.let { Arrays.fill(it, 0.toByte()) }
        }
    }

    override fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray {
        require(method.isNotBlank()) { "HTTP method must not be blank" }
        require(path.isNotBlank()) { "HTTP path must not be blank" }

        val envelope = try {
            e2eeEnvelopeJson.decodeFromString<E2eeEnvelopeWire>(envelopeBytes.decodeToString())
        } catch (ex: Exception) {
            throw GeneralSecurityException("Invalid E2EE v2 envelope JSON", ex)
        }

        if (envelope.version != E2EE_V2_VERSION) {
            throw GeneralSecurityException(
                "Expected sender-authenticated E2EE envelope v$E2EE_V2_VERSION, got v${envelope.version}",
            )
        }
        if (envelope.deviceId != deviceId) {
            throw GeneralSecurityException(
                "Envelope device_id '${envelope.deviceId}' does not match local device '$deviceId'",
            )
        }

        val ephPublic = decodeBase64Strict(envelope.ephemeralPubkeyB64, "ephemeral_pubkey_b64")
        if (ephPublic.size != X25519_KEY_BYTES) {
            throw GeneralSecurityException("Invalid ephemeral public key length: ${ephPublic.size}")
        }
        val nonce = decodeBase64Strict(envelope.nonceB64, "nonce_b64")
        if (nonce.size != XCHACHA20_NONCE_BYTES) {
            throw GeneralSecurityException("Invalid XChaCha20 nonce length: ${nonce.size}")
        }
        val ciphertext = decodeBase64Strict(envelope.ciphertextB64, "ciphertext_b64")
        if (ciphertext.size < POLY1305_TAG_BYTES) {
            throw GeneralSecurityException("Invalid ciphertext length: ${ciphertext.size}")
        }

        var sharedEph: ByteArray? = null
        var sharedStatic: ByteArray? = null
        var ikm: ByteArray? = null
        var aeadKey: ByteArray? = null

        try {
            sharedEph = localKeypair.diffieHellman(ephPublic)
            sharedStatic = localKeypair.diffieHellman(peerPublicBytes)

            ikm = ByteArray(X25519_KEY_BYTES * 2)
            System.arraycopy(sharedEph, 0, ikm, 0, X25519_KEY_BYTES)
            System.arraycopy(sharedStatic, 0, ikm, X25519_KEY_BYTES, X25519_KEY_BYTES)

            val info = "pulsebridge-e2ee-v$E2EE_V2_VERSION:${envelope.deviceId}:$method:$path"
                .toByteArray(Charsets.UTF_8)
            aeadKey = Hkdf.computeHkdf("HMACSHA256", ikm, null, info, HKDF_KEY_BYTES)

            val aad = "${envelope.deviceId}|$method|$path|$peerPublicHexNormalized"
                .toByteArray(Charsets.UTF_8)
            val combined = ByteArray(nonce.size + ciphertext.size)
            System.arraycopy(nonce, 0, combined, 0, nonce.size)
            System.arraycopy(ciphertext, 0, combined, nonce.size, ciphertext.size)

            return XChaCha20Poly1305(aeadKey).decrypt(combined, aad)
        } finally {
            sharedEph?.let { Arrays.fill(it, 0.toByte()) }
            sharedStatic?.let { Arrays.fill(it, 0.toByte()) }
            ikm?.let { Arrays.fill(it, 0.toByte()) }
            aeadKey?.let { Arrays.fill(it, 0.toByte()) }
        }
    }

    companion object {
        fun fromKeyStore(
            keyStore: PhoneE2eeKeyStore,
            peerPublicKeyHex: String,
            deviceId: String,
        ): PulseBridgeE2eeV2Codec = PulseBridgeE2eeV2Codec(
            keyStore = keyStore,
            peerPublicKeyHex = peerPublicKeyHex,
            deviceId = deviceId,
        )
    }
}

private fun computeSafeSharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
    if (privateKey.size != X25519_KEY_BYTES || peerPublicKey.size != X25519_KEY_BYTES) {
        throw GeneralSecurityException("X25519 keys must be $X25519_KEY_BYTES bytes")
    }
    val shared = X25519.computeSharedSecret(privateKey, peerPublicKey)
    var acc = 0
    for (b in shared) {
        acc = acc or (b.toInt() and 0xFF)
    }
    if (shared.size != X25519_KEY_BYTES || acc == 0) {
        Arrays.fill(shared, 0.toByte())
        throw GeneralSecurityException("Rejected low-order X25519 peer public key (all-zero shared secret)")
    }
    return shared
}

private fun decodeBase64Strict(encoded: String, field: String): ByteArray = try {
    Base64.getDecoder().decode(encoded)
} catch (ex: IllegalArgumentException) {
    throw GeneralSecurityException("Invalid Base64 in $field", ex)
}

private fun ByteArray.toLowerHex(): String {
    val chars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = digits[v ushr 4]
        chars[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(chars)
}

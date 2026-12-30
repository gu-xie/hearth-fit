package app.pulsebridge.android.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.SecureRandom
import java.util.Base64

data class E2eeEnvelope(
    val version: Int = 1,
    val deviceId: String,
    val ephemeralPubkeyB64: String,
    val nonceB64: String,
    val ciphertextB64: String,
)

data class X25519Keypair(
    val privateKey: X25519PrivateKeyParameters,
    val publicKey: X25519PublicKeyParameters,
) {
    fun publicHex(): String = publicKey.encoded.joinToString("") { "%02x".format(it) }
}

/**
 * Wire-compatible X25519 + HKDF-SHA256 + XChaCha20-Poly1305 implementation matching Rust `pulsebridge-core::e2ee`
 * and Swift `PulseBridgeKit.E2EECrypto`.
 */
object E2eeCrypto {
    private val rng = SecureRandom()

    fun generateKeypair(): X25519Keypair {
        val priv = X25519PrivateKeyParameters(rng)
        return X25519Keypair(priv, priv.generatePublicKey())
    }

    fun hexDecode(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex key length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun hchacha20(key32: ByteArray, nonce16: ByteArray): ByteArray {
        require(key32.size == 32 && nonce16.size == 16)
        val s = IntArray(16)
        s[0] = 0x61707865
        s[1] = 0x3320646e
        s[2] = 0x79622d32
        s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = loadLE32(key32, i * 4)
        for (i in 0 until 4) s[12 + i] = loadLE32(nonce16, i * 4)

        repeat(10) {
            quarterRound(s, 0, 4, 8, 12)
            quarterRound(s, 1, 5, 9, 13)
            quarterRound(s, 2, 6, 10, 14)
            quarterRound(s, 3, 7, 11, 15)
            quarterRound(s, 0, 5, 10, 15)
            quarterRound(s, 1, 6, 11, 12)
            quarterRound(s, 2, 7, 8, 13)
            quarterRound(s, 3, 4, 9, 14)
        }

        val out = ByteArray(32)
        val picks = intArrayOf(0, 1, 2, 3, 12, 13, 14, 15)
        for (idx in picks.indices) {
            storeLE32(out, idx * 4, s[picks[idx]])
        }
        return out
    }

    private fun loadLE32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or
            ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or
            ((b[o + 3].toInt() and 0xff) shl 24)

    private fun storeLE32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xff).toByte()
        b[o + 1] = ((v ushr 8) and 0xff).toByte()
        b[o + 2] = ((v ushr 16) and 0xff).toByte()
        b[o + 3] = ((v ushr 24) and 0xff).toByte()
    }

    private fun rotl(x: Int, n: Int): Int = (x shl n) or (x ushr (32 - n))

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 7)
    }

    private fun deriveAeadKey(
        ikm: ByteArray,
        version: Int,
        deviceId: String,
        method: String,
        path: String,
    ): ByteArray {
        val info = "pulsebridge-e2ee-v$version:$deviceId:$method:$path".toByteArray(Charsets.UTF_8)
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, null, info))
        val out = ByteArray(32)
        hkdf.generateBytes(out, 0, 32)
        return out
    }

    /**
     * Sender-authenticated v2 dual-DH envelope matching Rust `seal_authenticated_envelope`
     * and Swift `E2EECrypto.sealAuthenticated`.
     */
    fun sealAuthenticated(
        sender: X25519Keypair,
        recipientPubkeyHex: String,
        deviceId: String,
        method: String,
        path: String,
        plaintext: ByteArray,
    ): E2eeEnvelope {
        val peerPub = X25519PublicKeyParameters(hexDecode(recipientPubkeyHex), 0)
        val eph = generateKeypair()
        val sharedEph = ByteArray(32)
        val sharedStatic = ByteArray(32)
        eph.privateKey.generateSecret(peerPub, sharedEph, 0)
        sender.privateKey.generateSecret(peerPub, sharedStatic, 0)
        val ikm = ByteArray(64)
        System.arraycopy(sharedEph, 0, ikm, 0, 32)
        System.arraycopy(sharedStatic, 0, ikm, 32, 32)

        val aeadKey = deriveAeadKey(ikm, 2, deviceId, method, path)
        val nonce24 = ByteArray(24).also { rng.nextBytes(it) }
        val subkey = hchacha20(aeadKey, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val aad = "$deviceId|$method|$path|${sender.publicHex()}".toByteArray(Charsets.UTF_8)

        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)

        val b64 = Base64.getEncoder()
        return E2eeEnvelope(
            version = 2,
            deviceId = deviceId,
            ephemeralPubkeyB64 = b64.encodeToString(eph.publicKey.encoded),
            nonceB64 = b64.encodeToString(nonce24),
            ciphertextB64 = b64.encodeToString(out.copyOf(len)),
        )
    }

    fun openAuthenticated(
        recipient: X25519Keypair,
        expectedSenderPubkeyHex: String,
        method: String,
        path: String,
        envelope: E2eeEnvelope,
    ): ByteArray {
        require(envelope.version == 2) { "Expected authenticated E2EE v2, got v${envelope.version}" }
        val b64 = Base64.getDecoder()
        val senderBytes = hexDecode(expectedSenderPubkeyHex)
        val senderPub = X25519PublicKeyParameters(senderBytes, 0)
        val ephPub = X25519PublicKeyParameters(b64.decode(envelope.ephemeralPubkeyB64), 0)
        val nonce24 = b64.decode(envelope.nonceB64)
        require(nonce24.size == 24) { "Invalid XNonce length" }
        val ct = b64.decode(envelope.ciphertextB64)

        val sharedEph = ByteArray(32)
        val sharedStatic = ByteArray(32)
        recipient.privateKey.generateSecret(ephPub, sharedEph, 0)
        recipient.privateKey.generateSecret(senderPub, sharedStatic, 0)
        val ikm = ByteArray(64)
        System.arraycopy(sharedEph, 0, ikm, 0, 32)
        System.arraycopy(sharedStatic, 0, ikm, 32, 32)

        val aeadKey = deriveAeadKey(ikm, 2, envelope.deviceId, method, path)
        val subkey = hchacha20(aeadKey, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val normSenderHex = senderBytes.joinToString("") { "%02x".format(it) }
        val aad = "${envelope.deviceId}|$method|$path|$normSenderHex".toByteArray(Charsets.UTF_8)

        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(ct.size))
        var len = cipher.processBytes(ct, 0, ct.size, out, 0)
        len += cipher.doFinal(out, len)
        return out.copyOf(len)
    }

    fun seal(
        recipientPubkeyHex: String,
        deviceId: String,
        method: String,
        path: String,
        plaintext: ByteArray,
    ): E2eeEnvelope {
        val peerPub = X25519PublicKeyParameters(hexDecode(recipientPubkeyHex), 0)
        val eph = generateKeypair()
        val shared = ByteArray(32)
        eph.privateKey.generateSecret(peerPub, shared, 0)

        val aeadKey = deriveAeadKey(shared, 1, deviceId, method, path)
        val nonce24 = ByteArray(24).also { rng.nextBytes(it) }
        val subkey = hchacha20(aeadKey, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val aad = "$deviceId|$method|$path".toByteArray(Charsets.UTF_8)

        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)

        val b64 = Base64.getEncoder()
        return E2eeEnvelope(
            version = 1,
            deviceId = deviceId,
            ephemeralPubkeyB64 = b64.encodeToString(eph.publicKey.encoded),
            nonceB64 = b64.encodeToString(nonce24),
            ciphertextB64 = b64.encodeToString(out.copyOf(len)),
        )
    }

    fun open(
        recipient: X25519Keypair,
        method: String,
        path: String,
        envelope: E2eeEnvelope,
    ): ByteArray {
        require(envelope.version == 1) { "Unsupported E2EE version ${envelope.version}" }
        val b64 = Base64.getDecoder()
        val ephPub = X25519PublicKeyParameters(b64.decode(envelope.ephemeralPubkeyB64), 0)
        val nonce24 = b64.decode(envelope.nonceB64)
        require(nonce24.size == 24) { "Invalid XNonce length" }
        val ct = b64.decode(envelope.ciphertextB64)

        val shared = ByteArray(32)
        recipient.privateKey.generateSecret(ephPub, shared, 0)
        val aeadKey = deriveAeadKey(shared, 1, envelope.deviceId, method, path)
        val subkey = hchacha20(aeadKey, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val aad = "${envelope.deviceId}|$method|$path".toByteArray(Charsets.UTF_8)

        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(ct.size))
        var len = cipher.processBytes(ct, 0, ct.size, out, 0)
        len += cipher.doFinal(out, len)
        return out.copyOf(len)
    }
}

package app.hearthfit.android.account

import app.hearthfit.android.ui.health.E2eeEnvelopeWire
import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.PulseBridgeE2eeV2Codec
import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountCryptoAndContractTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun matchesAccountApiContractPubkeyFingerprintVectors() {
        val key11B64 = "ERERERERERERERERERERERERERERERERERERERERERE="
        val key22B64 = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="
        val key11Hex = "11".repeat(32)
        val key22Hex = "22".repeat(32)

        assertEquals("0230-5F7B", AccountCrypto.computePublicKeyFingerprint(key11B64))
        assertEquals("0230-5F7B", AccountCrypto.computePublicKeyFingerprint(key11Hex))
        assertEquals("32AF-5AFE", AccountCrypto.computePublicKeyFingerprint(key22B64))
        assertEquals("32AF-5AFE", AccountCrypto.computePublicKeyFingerprint(key22Hex))
    }

    @Test
    fun matchesAccountApiContractPairingMatchCodeVectorAndKeySensitivity() {
        val requestId = "par-000000000000000000000001"
        val deviceId = "iphone-test-1"
        val devicePubB64 = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="
        val vaultPubB64 = "ERERERERERERERERERERERERERERERERERERERERERE="

        val codeFromB64 = AccountCrypto.computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = devicePubB64,
            vaultPubkey = vaultPubB64,
        )
        assertEquals("707-216", codeFromB64)

        val codeFromHex = AccountCrypto.computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = "22".repeat(32),
            vaultPubkey = "11".repeat(32),
        )
        assertEquals("707-216", codeFromHex)

        // Criterion 8: Changing either public key must change the matching code.
        val changedDeviceKey = AccountCrypto.computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = "33".repeat(32),
            vaultPubkey = vaultPubB64,
        )
        val changedVaultKey = AccountCrypto.computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = devicePubB64,
            vaultPubkey = "44".repeat(32),
        )
        assertNotEquals(codeFromB64, changedDeviceKey)
        assertNotEquals(codeFromB64, changedVaultKey)
    }

    @Test
    fun generatesValidPkceS256VerifierAndChallenge() {
        val verifier = AccountCrypto.generatePkceVerifier()
        val challenge = AccountCrypto.computePkceS256Challenge(verifier)
        val state = AccountCrypto.generateOAuthState()

        assertEquals(43, verifier.length)
        assertEquals(43, challenge.length)
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(challenge))
        assertTrue(state.length in 16..256)
        assertNotEquals(verifier, challenge)
        assertEquals(challenge, AccountCrypto.computePkceS256Challenge(verifier))
    }

    @Test
    fun sealedEnrollmentRoundTripAndFailClosedTamperChecks() {
        val vaultKeypair = E2eeKeypair.generate()
        val phoneKeypair = E2eeKeypair.generate()
        val requestId = "par-android-test-001"
        val deviceId = "android-pixel-test-1"
        val rawDeviceToken = "tok_secret_256bit_enrollment_value_do_not_leak"

        val matchCode = AccountCrypto.computePairingMatchCode(
            requestId = requestId,
            deviceId = deviceId,
            devicePubkey = phoneKeypair.publicHex(),
            vaultPubkey = vaultKeypair.publicHex(),
        )
        val vaultPubB64 = Base64.getEncoder().encodeToString(vaultKeypair.publicBytes())

        val payload = SealedEnrollmentPayload(
            requestId = requestId,
            deviceId = deviceId,
            deviceToken = rawDeviceToken,
            vaultPubkeyX25519 = vaultPubB64,
            relayUrl = "https://relay.hearthfit.app",
            vaultId = "vault-1",
            matchingCode = matchCode,
            approvedAt = "2026-12-31T20:00:00Z",
        )
        val vaultCodec = PulseBridgeE2eeV2Codec(
            localKeypair = vaultKeypair,
            peerPublicKeyHex = phoneKeypair.publicHex(),
            deviceId = deviceId,
        )
        val sealedBytes = vaultCodec.seal(
            method = "POST",
            path = AccountCrypto.enrollmentCompletionPath(requestId),
            plaintext = json.encodeToString(payload).encodeToByteArray(),
        )
        val envelope = json.decodeFromString<E2eeEnvelopeWire>(sealedBytes.decodeToString())
        val wire = SealedEnrollmentWire(
            version = envelope.version,
            vaultPubkeyX25519 = vaultPubB64,
            ephemeralPubkeyB64 = envelope.ephemeralPubkeyB64,
            nonceB64 = envelope.nonceB64,
            ciphertextB64 = envelope.ciphertextB64,
        )

        // Criterion 9: Raw device token must never appear in ciphertext wire representation.
        val serializedWire = json.encodeToString(wire)
        assertFalse(serializedWire.contains(rawDeviceToken))

        // Valid unseal succeeds and returns exact token + relay URL.
        val opened = AccountCrypto.openSealedEnrollment(
            phoneKeypair = phoneKeypair,
            expectedVaultPubkey = vaultPubB64,
            requestId = requestId,
            deviceId = deviceId,
            expectedMatchCode = matchCode,
            wire = wire,
        )
        assertEquals(rawDeviceToken, opened.deviceToken)
        assertEquals("https://relay.hearthfit.app", opened.relayUrl)

        // Wrong vault key fails closed.
        val impostorVault = E2eeKeypair.generate()
        val impostorPubB64 = Base64.getEncoder().encodeToString(impostorVault.publicBytes())
        assertThrowsSecurity {
            AccountCrypto.openSealedEnrollment(
                phoneKeypair = phoneKeypair,
                expectedVaultPubkey = impostorPubB64,
                requestId = requestId,
                deviceId = deviceId,
                expectedMatchCode = matchCode,
                wire = wire,
            )
        }

        // Wrong matching code fails closed.
        assertThrowsSecurity {
            AccountCrypto.openSealedEnrollment(
                phoneKeypair = phoneKeypair,
                expectedVaultPubkey = vaultPubB64,
                requestId = requestId,
                deviceId = deviceId,
                expectedMatchCode = "000-000".takeIf { it != matchCode } ?: "999-999",
                wire = wire,
            )
        }

        // Wrong version fails closed.
        assertThrowsSecurity {
            AccountCrypto.openSealedEnrollment(
                phoneKeypair = phoneKeypair,
                expectedVaultPubkey = vaultPubB64,
                requestId = requestId,
                deviceId = deviceId,
                expectedMatchCode = matchCode,
                wire = wire.copy(version = 1),
            )
        }

        // Tampered ciphertext fails closed.
        val rawCipher = Base64.getDecoder().decode(wire.ciphertextB64)
        rawCipher[0] = (rawCipher[0].toInt() xor 0xFF).toByte()
        assertThrowsSecurity {
            AccountCrypto.openSealedEnrollment(
                phoneKeypair = phoneKeypair,
                expectedVaultPubkey = vaultPubB64,
                requestId = requestId,
                deviceId = deviceId,
                expectedMatchCode = matchCode,
                wire = wire.copy(ciphertextB64 = Base64.getEncoder().encodeToString(rawCipher)),
            )
        }
    }

    private fun assertThrowsSecurity(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: GeneralSecurityException) {
            threw = true
        }
        assertTrue("Expected GeneralSecurityException", threw)
    }
}

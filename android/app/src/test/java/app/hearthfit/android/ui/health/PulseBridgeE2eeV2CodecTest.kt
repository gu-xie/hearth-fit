package app.hearthfit.android.ui.health

import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cryptographic interoperability and fail-closed unit tests for [PulseBridgeE2eeV2Codec].
 *
 * All keys and ciphertexts below are SYNTHETIC TEST VECTORS generated deterministically
 * from `vault/crates/core/src/e2ee.rs` (`seal_authenticated_envelope` / `open_authenticated_envelope`).
 */
class PulseBridgeE2eeV2CodecTest {
    private val json = Json { ignoreUnknownKeys = true }

    // Synthetic test key material (NOT production keys)
    private val syntheticPhoneSecretHex = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"
    private val syntheticPhonePublicHex = "07a37cbc142093c8b755dc1b10e86cb426374ad16aa853ed0bdfc0b2b86d1c7c"
    private val syntheticVaultSecretHex = "2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40"
    private val syntheticVaultPublicHex = "5869aff450549732cbaaed5e5df9b30a6da31cb0e5742bad5ad4a1a768f1a67b"

    // Rust-generated v2 envelope for GET /api/v1/sync/canonical/feed
    private val rustSealedFeedEnvelopeJson =
        """{"version":2,"device_id":"phone_alpha","ephemeral_pubkey_b64":"XOJdLi8pPjtqxdnQdHwLmf/D0tB06inOy+EP6Au33HE=","nonce_b64":"wdAxfJTLkKLYHP+OjCnJgCmgRifYDcdZ","ciphertext_b64":"Dld02/qEirSeAIDzlzlRR6l2GlVSUkIycBDBa35+FakEgk1PScCM3Qb1Zmv93pIEM12a2RehWLM/Dkt1Bt/s46bRkzD/DRdh4+Eq+3MdrvwxKXDKktAa/XxNHBW+xQPcHt+r+BRjiko+V9uBJoEvu7KEDgVPC5kyX60XOtMFAfHib1fBjufo6BaFyDIY44BVLWcU0UrQf5cIXnG8Vr2SfhS+VOY308GPvnEvI+fAX78n7u2sGmvAGKDFWVw1ph7mmn97Jo7huvyZj9H52Mmp3uUth3h9g8PgHAK6rNUUECVqlVTtFYN6NoX8zotO9ViXnZfGXw4I6ZbwBMPUKXEULNtm/hoJ4US75yWQi1uSjIZ0tPtmsp7PqdrIHIWZHU2NJQJZbHFBZ/kscsFeL+reLOostxm1dcPL+gbouNz/NAIbgpRN+Yp/kvFk4Q5loGZpmBM25sAL5hCxgPm6Agoe3JqWpirQMCoH8Sb46KlscZLBnO+F1Y98jRWW8jSz6OVoiR/SymN/v/8D0yD3QJLgUc4wVzxVBGtdey+4wrrDWIv1yLDqzJFJ7m53lzvrDrbB4yT9r+IGUi7uKc3gjZP/Kflc4pb5UFQs7R8Q/zvY+YF4H3kKqnPGD9V/9tMuX2cIDrrvKh7tyCzb2TUO7dfH15JKYt3uP0DP6o210p9P/vXdV+/SQWhD1Wxb4mKD1QiU+NbUdKeU3aToFHpdbQqbwOicPB9z9WWIwEmZgOvwuGHubr44EsfK311W359cF9ss9MhiSZUn/X+Psr0X1ww6wiwvcPVXyG0+b/OJMGGOjy4XUvYjf5sfvHB3bYizdkztVJz6u900eGDuZeOhOzwW4BxcVr68bZsuiuvdp+8EcLn0HEx7vGbfSVZ1nN8nvN2H1o07CxgEd8vQRrzjKBQ5okWvtbUTlRXEn+e6nbBAea8y4E5uqys0tStUhNJC5DzRXBBPu+5rUViYiLPQTqkj287HWWjLGt2rdx0kDW+jMUh69J0ncGiWAMNhLNc44so8oFmvG89SPZQgWl8uLMxMuwT+YhGwAESRbgpX+WAnMUo1vri7UKiBKCAE+DfRj1Kc08bo1gQn1hDc/XYDC+iaguHVoEo01GRVY07H50PXJDulDW4efc+gvO5/ELK6keGMFuDZrGb7GCgze3TxpnFC8FzIQU8uPqd2yA=="}"""

    private val expectedFeedPlaintext =
        """{"vault_revision":13,"read_only_health":true,"triage_conflicts":[{"conflict_id":"triage_conflict_vec_1","target_key":"pair:apple_health:wk_10|health_connect:wk_20","base_revision":12,"proposal_a":{"device_id":"phone_alpha","mutation_id":"mut-a-1","action":{"Merge":{"keys":[{"ecosystem":"apple_health","origin_record_id":"wk_10"},{"ecosystem":"health_connect","origin_record_id":"wk_20"}],"manual_primary":null}},"decided_at":"2026-12-30T19:00:00Z"},"proposal_b":{"device_id":"phone_beta","mutation_id":"mut-b-1","action":{"KeepSeparate":{"keys":[{"ecosystem":"apple_health","origin_record_id":"wk_10"},{"ecosystem":"health_connect","origin_record_id":"wk_20"}]}},"decided_at":"2026-12-30T19:01:00Z"},"status":"open","resolved_action":null,"resolved_by_device_id":null,"created_revision":13,"resolved_revision":null,"created_at":"2026-12-30T19:02:00Z","resolved_at":null}]}"""

    // Rust-generated v2 envelope for POST /api/v1/sync/canonical/triage/conflicts/triage_conflict_vec_1/resolve
    private val rustSealedResolveEnvelopeJson =
        """{"version":2,"device_id":"phone_alpha","ephemeral_pubkey_b64":"beejhrw0o/GsexCZsD41HTc8deRj/I1U7d1bDBm0tVA=","nonce_b64":"nz5x1f253yI9SXh5r1QjxSKBPGCLCdw7","ciphertext_b64":"tUypibCAPxJPgrUVueTGnuXW4MOtpakdPRf+0E2RGg61zyLY3nm5ceeG3DOyza2QmuFm7nnoFmHG++5Q78vfWcgh/jxYmHt6+071aqyFChnGXnRyIyCwbdqW+eHXgGWOeuVYJ4fSPhUPHxRdjKltoMbEoPHPmF6U3JBokqZV+IfbVxXQDCrMreEm8vmC/ziG3N8AtBbdprOq9G4elh1lheplDlxVz8/2pnn+ph0CtOmAJaVnqe7FX5z0jSuUlULcnRVyYYlqQvrGnsnVA7nMDYRjk/ViYYBk7wQmoEEliwjnDp27p6T8cBfMS6IMmnWZ0Z8twLDBEDPGN/yM7aPRn9j8qTSif3P5s4LXNx5/DDy7DvMh4FN6PYVUdOd7aAPCCy8VzFqylmKRsC8OpCKthaw69gT0MSl+1RDuqNMnOIshLm0uaq8EbDc7/sAaY6bj4ajxWXKT27T6aap3Z7dY3FZxABw1cxpcmK76ld2QzEI5Oz8ZSa2egFh54HyDrPbNK9CkY9FChTUj61arcSLo67GSecZ2a5+1iuz3Yo8k3Cgo3gLUtvdS6yg5iCgBauzQ7gd6gMpDeiawbWiE4/kIoTfb2kTqhTtDjwNQomhtkupT/GSjBBFeWscxh1VAcE9vGmadso34Cf95Hbinar4PuDzHVeqYqR3bfgZaVkRDdkCIx220gjUGJuNOlaC4DfY1rWblqzx2vjea8oLM0P9o38b/NyigMP1fxpXSB8pUR12MjJ1FtCJezLzKN8xRPx1wPSe4yPLvTFli7bHTrgV1IYtANwisrKE7z9OaOgQaeeTMq732ytBqkWVShZXeTyEFX964PPJjep3za28lE2LuZajs6tP1kPtNyuSJhqptBEFTCv5O/r6WZSNX4KfXGI5DXk+PedfuCiD+WX5Ehl4nKSfIhb/o2p3/BjOPZBJInC49c1ITvY9YPTAhNEF8UEq5luEV7hc0culANPNoTl8kUz9NNX1QxBpXbt5Xs2jhg4CFz9hq+P11XKkn/iyWWnDtw9qUmb8EhjWHv+sf5sGFKmumKsqW4fner+g5pW7yr1VKBGTKdM5YhYYqPdcDomOoCV4BPAP3C9qLr2d+7A7gbIeRvOsQHkdvlUOp/2JF1dEW0AZLwuNJBLGcv3vWaLv6taZaXZVO2v2FA4y1viOMF12bpNTyUMbTy0FK0gFHL3EUvkEa8p7zXtAqMODC0+bEAAIvtr+wMCNx4XU8"}"""

    private val expectedResolvePlaintext =
        """{"vault_revision":14,"conflict":{"conflict_id":"triage_conflict_vec_1","target_key":"pair:apple_health:wk_10|health_connect:wk_20","base_revision":12,"proposal_a":{"device_id":"phone_alpha","mutation_id":"mut-a-1","action":{"Merge":{"keys":[{"ecosystem":"apple_health","origin_record_id":"wk_10"},{"ecosystem":"health_connect","origin_record_id":"wk_20"}],"manual_primary":null}},"decided_at":"2026-12-30T19:00:00Z"},"proposal_b":{"device_id":"phone_beta","mutation_id":"mut-b-1","action":{"KeepSeparate":{"keys":[{"ecosystem":"apple_health","origin_record_id":"wk_10"},{"ecosystem":"health_connect","origin_record_id":"wk_20"}]}},"decided_at":"2026-12-30T19:01:00Z"},"status":"resolved_first","resolved_action":null,"resolved_by_device_id":"phone_alpha","created_revision":13,"resolved_revision":14,"created_at":"2026-12-30T19:02:00Z","resolved_at":"2026-12-30T19:05:00Z"},"applied_decision_id":"dec-vec-1"}"""

    @Test
    fun derivesExactX25519PublicKeysMatchingRustVault() {
        val phone = E2eeKeypair.fromSecretHex(syntheticPhoneSecretHex)
        val vault = E2eeKeypair.fromSecretHex(syntheticVaultSecretHex)
        assertEquals(syntheticPhonePublicHex, phone.publicHex())
        assertEquals(syntheticVaultPublicHex, vault.publicHex())
        assertEquals(32, phone.publicBytes().size)
    }

    @Test
    fun opensRealRustSealedEnvelopesForFeedAndConflictResolve() {
        val phone = E2eeKeypair.fromSecretHex(syntheticPhoneSecretHex)
        val phoneCodec = PulseBridgeE2eeV2Codec(
            localKeypair = phone,
            peerPublicKeyHex = syntheticVaultPublicHex,
            deviceId = "phone_alpha",
        )

        val openedFeed = phoneCodec.open(
            method = "GET",
            path = "/api/v1/sync/canonical/feed",
            envelopeBytes = rustSealedFeedEnvelopeJson.encodeToByteArray(),
        ).decodeToString()
        assertEquals(expectedFeedPlaintext, openedFeed)

        val openedResolve = phoneCodec.open(
            method = "POST",
            path = "/api/v1/sync/canonical/triage/conflicts/triage_conflict_vec_1/resolve",
            envelopeBytes = rustSealedResolveEnvelopeJson.encodeToByteArray(),
        ).decodeToString()
        assertEquals(expectedResolvePlaintext, openedResolve)
    }

    @Test
    fun sealsAndOpensBidirectionalV2EnvelopesWithExactWireStructure() {
        val phone = E2eeKeypair.fromSecretHex(syntheticPhoneSecretHex)
        val vault = E2eeKeypair.fromSecretHex(syntheticVaultSecretHex)

        val phoneCodec = PulseBridgeE2eeV2Codec(phone, vault.publicHex(), "phone_alpha")
        val vaultCodec = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), "phone_alpha")

        val payload = """{"mutation_id":"mut-1","resolution":"apply_first"}"""
        val path = "/api/v1/sync/canonical/triage/conflicts/triage_conflict_vec_1/resolve"

        val sealedBytes = phoneCodec.seal("POST", path, payload.encodeToByteArray())
        val sealedBytes2 = phoneCodec.seal("POST", path, payload.encodeToByteArray())
        val env1 = json.decodeFromString<E2eeEnvelopeWire>(sealedBytes.decodeToString())
        val env2 = json.decodeFromString<E2eeEnvelopeWire>(sealedBytes2.decodeToString())

        assertEquals(2, env1.version)
        assertEquals("phone_alpha", env1.deviceId)
        assertEquals(32, Base64.getDecoder().decode(env1.ephemeralPubkeyB64).size)
        assertEquals(24, Base64.getDecoder().decode(env1.nonceB64).size)
        assertEquals(payload.encodeToByteArray().size + 16, Base64.getDecoder().decode(env1.ciphertextB64).size)
        assertNotEquals(env1.ephemeralPubkeyB64, env2.ephemeralPubkeyB64)
        assertNotEquals(env1.nonceB64, env2.nonceB64)

        val openedByVault = vaultCodec.open("POST", path, sealedBytes).decodeToString()
        assertEquals(payload, openedByVault)
    }

    @Test
    fun failsClosedOnWrongMethodPathSenderDeviceTamperingAndInvalidInputs() {
        val phone = E2eeKeypair.fromSecretHex(syntheticPhoneSecretHex)
        val phoneCodec = PulseBridgeE2eeV2Codec(phone, syntheticVaultPublicHex, "phone_alpha")
        val validBytes = rustSealedFeedEnvelopeJson.encodeToByteArray()
        val validEnv = json.decodeFromString<E2eeEnvelopeWire>(rustSealedFeedEnvelopeJson)

        // 1. Wrong HTTP method
        assertTrue(
            runCatching {
                phoneCodec.open("POST", "/api/v1/sync/canonical/feed", validBytes)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 2. Wrong HTTP path
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/triage", validBytes)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 3. Wrong expected sender public key
        val wrongSenderKey = E2eeKeypair.generate()
        val wrongSenderCodec = PulseBridgeE2eeV2Codec(phone, wrongSenderKey.publicHex(), "phone_alpha")
        assertTrue(
            runCatching {
                wrongSenderCodec.open("GET", "/api/v1/sync/canonical/feed", validBytes)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 4. Tampered device_id
        val tamperedDevice = json.encodeToString(validEnv.copy(deviceId = "phone_beta")).encodeToByteArray()
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/feed", tamperedDevice)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 5. Tampered ciphertext
        val ctBytes = Base64.getDecoder().decode(validEnv.ciphertextB64)
        ctBytes[0] = (ctBytes[0].toInt() xor 0xFF).toByte()
        val tamperedCt = json.encodeToString(
            validEnv.copy(ciphertextB64 = Base64.getEncoder().encodeToString(ctBytes)),
        ).encodeToByteArray()
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/feed", tamperedCt)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 6. Tampered nonce
        val nonceBytes = Base64.getDecoder().decode(validEnv.nonceB64)
        nonceBytes[0] = (nonceBytes[0].toInt() xor 0x01).toByte()
        val tamperedNonce = json.encodeToString(
            validEnv.copy(nonceB64 = Base64.getEncoder().encodeToString(nonceBytes)),
        ).encodeToByteArray()
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/feed", tamperedNonce)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 7. Version 1 envelope rejected
        val v1Env = json.encodeToString(validEnv.copy(version = 1)).encodeToByteArray()
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/feed", v1Env)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 8. Invalid Base64 rejected
        val badB64Env = json.encodeToString(validEnv.copy(nonceB64 = "!!!not-base64!!!")).encodeToByteArray()
        assertTrue(
            runCatching {
                phoneCodec.open("GET", "/api/v1/sync/canonical/feed", badB64Env)
            }.exceptionOrNull() is GeneralSecurityException,
        )

        // 9. Invalid hex keys rejected
        assertTrue(
            runCatching { E2eeKeypair.fromSecretHex("zzzz") }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { PulseBridgeE2eeV2Codec(phone, "1234", "phone_alpha") }.exceptionOrNull() is IllegalArgumentException,
        )

        // 10. Low-order all-zero peer public key rejected
        val zeroPeerHex = "00".repeat(32)
        val zeroPeerCodec = PulseBridgeE2eeV2Codec(phone, zeroPeerHex, "phone_alpha")
        assertTrue(
            runCatching {
                zeroPeerCodec.seal("GET", "/api/v1/sync/canonical/feed", "{}".encodeToByteArray())
            }.exceptionOrNull() is GeneralSecurityException,
        )
    }
}

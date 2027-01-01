package app.hearthfit.android.ui.health

import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneE2eeKeyStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * In-memory AES-256-GCM AEAD backend matching [AndroidKeystoreAesGcmBackend]'s exact
     * `version(1) || iv(12) || ciphertext_with_16byte_tag` wire format for JVM unit tests.
     */
    internal class InMemoryAesGcmKeystoreBackend : KeystoreAeadBackend {
        private val rng = SecureRandom()
        var key: SecretKey? = null
        var deleteCount: Int = 0

        private fun getOrCreateKey(): SecretKey {
            key?.let { return it }
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256, rng)
            return gen.generateKey().also { key = it }
        }

        override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
            val iv = ByteArray(12).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plaintext)
            return ByteArray(1 + 12 + ct.size).apply {
                this[0] = 0x01
                System.arraycopy(iv, 0, this, 1, 12)
                System.arraycopy(ct, 0, this, 13, ct.size)
            }
        }

        override fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray {
            if (sealed.size < 1 + 12 + 16) {
                throw GeneralSecurityException("Truncated sealed blob")
            }
            if (sealed[0] != 0x01.toByte()) {
                throw GeneralSecurityException("Unsupported sealed blob version: ${sealed[0]}")
            }
            val secretKey = key ?: throw GeneralSecurityException("Missing KEK")
            val iv = sealed.copyOfRange(1, 13)
            val ct = sealed.copyOfRange(13, sealed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(ct)
        }

        override fun deleteKey() {
            key = null
            deleteCount++
        }
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun wrapsSeedWithoutExposingRawKeyAndReloadsIdenticalKeypair() {
        val blobFile = File(tempFolder.root, "phone_e2ee_v2_seed.bin")
        val backend = InMemoryAesGcmKeystoreBackend()
        val store1 = PhoneE2eeKeyStore(blobFile, backend, aadContext = "test_alias")

        assertNull(store1.loadKeypairOrNull())

        val created = store1.getOrCreateKeypair()
        assertTrue(blobFile.exists())

        val onDisk = blobFile.readBytes()
        assertEquals(1 + 12 + 32 + 16, onDisk.size)
        assertEquals(0x01.toByte(), onDisk[0])

        val rawSeed = created.copySecretBytes()
        val rawSeedHexBytes = rawSeed.toHexString().encodeToByteArray()
        assertFalse(containsSubsequence(onDisk, rawSeed))
        assertFalse(containsSubsequence(onDisk, rawSeedHexBytes))

        // Reopen with fresh PhoneE2eeKeyStore instance sharing the same backend/KEK
        val store2 = PhoneE2eeKeyStore(blobFile, backend, aadContext = "test_alias")
        val reloaded = store2.getOrCreateKeypair()
        assertEquals(created.publicHex(), reloaded.publicHex())
        assertEquals(created.publicHex(), store2.publicKeyHex())
        assertNotNull(store2.loadKeypairOrNull())
    }

    @Test
    fun failsClosedOnTamperedCiphertextIvWrongAadTruncatedBlobOrMissingKek() {
        val blobFile = File(tempFolder.root, "phone_e2ee_v2_seed.bin")
        val backend = InMemoryAesGcmKeystoreBackend()
        val store = PhoneE2eeKeyStore(blobFile, backend, aadContext = "alias_a")

        val original = store.getOrCreateKeypair()
        val originalBlob = blobFile.readBytes()

        // 1. Tampered ciphertext fails closed and does NOT overwrite blob
        val tamperedCt = originalBlob.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        blobFile.writeBytes(tamperedCt)
        assertTrue(runCatching { store.getOrCreateKeypair() }.exceptionOrNull() is GeneralSecurityException)
        assertTrue(runCatching { store.loadKeypairOrNull() }.exceptionOrNull() is GeneralSecurityException)
        assertTrue(blobFile.readBytes().contentEquals(tamperedCt))

        // 2. Tampered IV fails closed
        val tamperedIv = originalBlob.copyOf().also { it[1] = (it[1].toInt() xor 0x01).toByte() }
        blobFile.writeBytes(tamperedIv)
        assertTrue(runCatching { store.getOrCreateKeypair() }.exceptionOrNull() is GeneralSecurityException)

        // 3. Truncated blob fails closed
        blobFile.writeBytes(originalBlob.copyOfRange(0, 10))
        assertTrue(runCatching { store.getOrCreateKeypair() }.exceptionOrNull() is GeneralSecurityException)

        // 4. Wrong AAD context fails closed
        blobFile.writeBytes(originalBlob)
        val wrongAadStore = PhoneE2eeKeyStore(blobFile, backend, aadContext = "alias_b")
        assertTrue(runCatching { wrongAadStore.getOrCreateKeypair() }.exceptionOrNull() is GeneralSecurityException)

        // 5. Missing KEK fails closed (never silently regenerates over existing blob)
        backend.key = null
        assertTrue(runCatching { store.getOrCreateKeypair() }.exceptionOrNull() is GeneralSecurityException)
        assertTrue(blobFile.readBytes().contentEquals(originalBlob))
        original.destroy()
    }

    @Test
    fun deleteKeypairRemovesBothBlobAndKek() {
        val blobFile = File(tempFolder.root, "phone_e2ee_v2_seed.bin")
        val backend = InMemoryAesGcmKeystoreBackend()
        val store = PhoneE2eeKeyStore(blobFile, backend, aadContext = "delete_alias")

        store.getOrCreateKeypair().destroy()
        assertTrue(blobFile.exists())
        assertNotNull(backend.key)

        store.deleteKeypair()
        assertFalse(blobFile.exists())
        assertNull(backend.key)
        assertEquals(1, backend.deleteCount)
        assertNull(store.loadKeypairOrNull())
    }

    @Test
    fun pulseBridgeE2eeV2CodecBackedByPhoneE2eeKeyStoreSealsAndOpensEndToEnd() {
        val blobFile = File(tempFolder.root, "phone_e2ee_v2_seed.bin")
        val backend = InMemoryAesGcmKeystoreBackend()
        val store = PhoneE2eeKeyStore(blobFile, backend, aadContext = "codec_alias")
        val vaultKeypair = E2eeKeypair.generate()

        val phoneCodec = PulseBridgeE2eeV2Codec.fromKeyStore(
            keyStore = store,
            peerPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = "phone_alpha",
        )
        val vaultCodec = PulseBridgeE2eeV2Codec(
            localKeypair = vaultKeypair,
            peerPublicKeyHex = store.publicKeyHex(),
            deviceId = "phone_alpha",
        )

        val requestPayload = """{"choice":"keep_accepted"}"""
        val sealedReq = phoneCodec.seal("POST", "/api/v1/sync/conflicts/c-1/resolve", requestPayload.encodeToByteArray())
        val openedByVault = vaultCodec.open("POST", "/api/v1/sync/conflicts/c-1/resolve", sealedReq).decodeToString()
        assertEquals(requestPayload, openedByVault)

        val responsePayload = """{"ok":true,"vault_revision":5}"""
        val sealedResp = vaultCodec.seal("POST", "/api/v1/sync/conflicts/c-1/resolve", responsePayload.encodeToByteArray())
        val openedByPhone = phoneCodec.open("POST", "/api/v1/sync/conflicts/c-1/resolve", sealedResp).decodeToString()
        assertEquals(responsePayload, openedByPhone)

        // Verify file permissions are owner-only (0600) on POSIX filesystems
        val perms = runCatching { Files.getPosixFilePermissions(blobFile.toPath()) }.getOrNull()
        if (perms != null) {
            assertEquals(
                setOf(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                ),
                perms,
            )
        }
    }
}

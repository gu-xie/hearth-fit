package app.hearthfit.android.ui.health

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.GeneralSecurityException
import java.security.KeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live AndroidKeyStore instrumented test verifying hardware/TEE-backed AES-256-GCM wrapping
 * of the phone's X25519 private key seed inside `noBackupFilesDir`.
 */
@RunWith(AndroidJUnit4::class)
class PhoneE2eeKeyStoreAndroidTest {
    private val testAlias = "hearthfit_e2ee_test_kek"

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

    @Test
    fun androidKeystoreWrapsNonExportableKekInNoBackupDirAndFailsClosedOnTamper() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PhoneE2eeKeyStore(context, alias = testAlias)

        // Ensure clean state before starting
        store.deleteKeypair()

        try {
            assertNull(store.loadKeypairOrNull())

            val created = store.getOrCreateKeypair()
            val blobFile = store.storageFile

            // 1. Encrypted blob lives inside noBackupFilesDir
            assertTrue(blobFile.exists())
            assertEquals(context.noBackupFilesDir.canonicalPath, blobFile.parentFile?.canonicalPath)

            // 2. KEK exists in AndroidKeyStore and is non-exportable (encoded == null)
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertTrue(ks.containsAlias(testAlias))
            val kek = ks.getKey(testAlias, null)
            assertNull(kek.encoded)

            // 3. On-disk blob does NOT contain raw 32-byte X25519 secret seed
            val onDisk = blobFile.readBytes()
            val rawSecret = created.copySecretBytes()
            assertFalse(containsSubsequence(onDisk, rawSecret))

            // 4. Fresh PhoneE2eeKeyStore instance reopens the exact same keypair
            val reopened = PhoneE2eeKeyStore(context, alias = testAlias)
            val loaded = reopened.getOrCreateKeypair()
            assertEquals(created.publicHex(), loaded.publicHex())

            // 5. Works end-to-end with PulseBridgeE2eeV2Codec
            val vaultKeypair = E2eeKeypair.generate()
            val phoneCodec = PulseBridgeE2eeV2Codec.fromKeyStore(
                keyStore = reopened,
                peerPublicKeyHex = vaultKeypair.publicHex(),
                deviceId = "phone_emulator",
            )
            val vaultCodec = PulseBridgeE2eeV2Codec(
                localKeypair = vaultKeypair,
                peerPublicKeyHex = loaded.publicHex(),
                deviceId = "phone_emulator",
            )
            val payload = """{"mutation_id":"android-keystore-1","resolution":"apply_first"}"""
            val sealed = phoneCodec.seal(
                "POST",
                "/api/v1/sync/canonical/triage/conflicts/c_1/resolve",
                payload.encodeToByteArray(),
            )
            val opened = vaultCodec.open(
                "POST",
                "/api/v1/sync/canonical/triage/conflicts/c_1/resolve",
                sealed,
            ).decodeToString()
            assertEquals(payload, opened)

            // 6. Tampered blob fails closed (throws GeneralSecurityException, never silently regenerates)
            val tampered = onDisk.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
            blobFile.writeBytes(tampered)
            val tamperErr = runCatching { reopened.getOrCreateKeypair() }.exceptionOrNull()
            assertTrue(tamperErr is GeneralSecurityException)
            assertTrue(blobFile.readBytes().contentEquals(tampered))

            created.destroy()
            loaded.destroy()
        } finally {
            store.deleteKeypair()
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertFalse(ks.containsAlias(testAlias))
            assertFalse(store.storageFile.exists())
        }
    }
}

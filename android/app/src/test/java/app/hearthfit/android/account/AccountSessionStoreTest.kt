package app.hearthfit.android.account

import app.hearthfit.android.ui.health.KeystoreAeadBackend
import java.io.File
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

internal class InMemoryKeystoreAeadBackend : KeystoreAeadBackend {
    private var key: SecretKey? = generateKey()
    private val random = SecureRandom()

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val secretKey = key ?: generateKey().also { key = it }
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return byteArrayOf(0x01) + iv + ct
    }

    override fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < 1 + 12 + 16 || sealed[0] != 0x01.toByte()) {
            throw GeneralSecurityException("Corrupt sealed blob")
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
    }

    private fun generateKey(): SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()
}

class AccountSessionStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createStore(backend: KeystoreAeadBackend = InMemoryKeystoreAeadBackend()): AccountSessionStore =
        AccountSessionStore(
            sessionFile = File(tempFolder.root, "account-session.bin"),
            pendingAuthFile = File(tempFolder.root, "pending-auth.bin"),
            deviceIdFile = File(tempFolder.root, "device-id.txt"),
            backend = backend,
        )

    @Test
    fun encryptsSessionAndPendingAuthWithoutPlaintextOnDisk() {
        val store = createStore()
        val secretToken = "hfs_super_secret_bearer_token_987654321"
        val secretVerifier = AccountCrypto.generatePkceVerifier()
        val session = StoredAccountSession(
            sessionToken = secretToken,
            sessionId = "ses-1",
            expiresAt = "2027-01-14T19:00:00Z",
            user = AccountUserView(
                id = "usr-1",
                googleSub = "sub-123456",
                email = "synthetic-owner@example.com",
                displayName = "Synthetic Owner",
            ),
            deviceId = "android-test-1",
        )

        store.saveSession(session)
        store.savePendingAuth(
            PendingMobileAuthRequest(
                state = "state-1234567890123456",
                codeVerifier = secretVerifier,
                redirectUri = ANDROID_AUTH_REDIRECT_URI,
                createdAtEpochMs = 1_700_000_000_000L,
            ),
        )

        val rawSessionFileText = store.sessionFile.readBytes().decodeToString()
        val rawPendingFileText = store.pendingAuthFile.readBytes().decodeToString()
        assertFalse(rawSessionFileText.contains(secretToken))
        assertFalse(rawSessionFileText.contains("synthetic-owner@example.com"))
        assertFalse(rawPendingFileText.contains(secretVerifier))

        val reloaded = store.loadSessionOrNull()
        assertNotNull(reloaded)
        assertEquals(secretToken, reloaded!!.sessionToken)
        assertEquals("sub-123456", reloaded.user.googleSub)

        val reloadedPending = store.loadPendingAuthOrNull()
        assertNotNull(reloadedPending)
        assertEquals(secretVerifier, reloadedPending!!.codeVerifier)

        store.clearSession()
        store.clearPendingAuth()
        assertNull(store.loadSessionOrNull())
        assertNull(store.loadPendingAuthOrNull())
    }

    @Test
    fun failsClosedOnTamperedSessionBlob() {
        val store = createStore()
        store.saveSession(
            StoredAccountSession(
                sessionToken = "hfs_token_12345",
                sessionId = "ses-1",
                expiresAt = "2027-01-14T19:00:00Z",
                user = AccountUserView(
                    id = "usr-1",
                    googleSub = "sub-123",
                    email = "user@example.com",
                    displayName = "User",
                ),
                deviceId = "android-1",
            ),
        )
        val bytes = store.sessionFile.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        store.sessionFile.writeBytes(bytes)

        var threw = false
        try {
            store.loadSessionOrNull()
        } catch (_: GeneralSecurityException) {
            threw = true
        }
        assertTrue("Expected tamper failure", threw)
    }

    @Test
    fun preservesExistingPairedDeviceIdAcrossUpgrades() {
        val store = createStore()
        val preserved = store.getOrCreateDeviceId(existingPairedDeviceId = "pixel-manual-legacy-1")
        assertEquals("pixel-manual-legacy-1", preserved)
        assertEquals("pixel-manual-legacy-1", store.getOrCreateDeviceId(null))
    }
}

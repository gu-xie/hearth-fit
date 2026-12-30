package app.pulsebridge.android

import app.pulsebridge.android.crypto.E2eeCrypto
import app.pulsebridge.android.health.HealthConnectBridge
import app.pulsebridge.android.sync.PendingRouteUiModel
import app.pulsebridge.android.sync.RouteConsentState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class PulseBridgeAndroidTests {

    @Test
    fun authenticatedV2EnvelopeRoundtripsAndRejectsRogueSender() {
        val vault = E2eeCrypto.generateKeypair()
        val pixel = E2eeCrypto.generateKeypair()
        val rogue = E2eeCrypto.generateKeypair()
        val plaintext = """{"steps":3460,"workout":"Lunch Neighborhood Walk"}""".toByteArray()

        val envelope = E2eeCrypto.sealAuthenticated(
            sender = pixel,
            recipientPubkeyHex = vault.publicHex(),
            deviceId = "pixel_phone",
            method = "POST",
            path = "/api/v1/sync/push",
            plaintext = plaintext,
        )

        val opened = E2eeCrypto.openAuthenticated(
            recipient = vault,
            expectedSenderPubkeyHex = pixel.publicHex(),
            method = "POST",
            path = "/api/v1/sync/push",
            envelope = envelope,
        )
        assertArrayEquals(plaintext, opened)

        // Forged envelope signed by rogue key must fail authentication!
        val forged = E2eeCrypto.sealAuthenticated(
            sender = rogue,
            recipientPubkeyHex = vault.publicHex(),
            deviceId = "pixel_phone",
            method = "POST",
            path = "/api/v1/sync/push",
            plaintext = plaintext,
        )
        try {
            E2eeCrypto.openAuthenticated(
                recipient = vault,
                expectedSenderPubkeyHex = pixel.publicHex(),
                method = "POST",
                path = "/api/v1/sync/push",
                envelope = forged,
            )
            fail("Expected sender authentication failure for rogue X25519 key")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun stage2RouteConsentConcealsBeforeAllowAndClearsPendingCountOnAttach() {
        val initial = PendingRouteUiModel("hc-lunch-walk-20261230", "Lunch Neighborhood Walk")
        assertFalse(initial.shouldRevealRoutePreview)
        assertEquals(1, initial.pendingApprovalCount)

        val denied = initial.openSystemConsent().onSystemConsentDenied()
        assertFalse(denied.shouldRevealRoutePreview)
        assertEquals(RouteConsentState.DENIED_CONCEALED, denied.state)
        assertEquals(1, denied.pendingApprovalCount)

        val attached = denied.onSystemConsentAllowed().onVaultRouteAttached()
        assertTrue(attached.shouldRevealRoutePreview)
        assertEquals(RouteConsentState.ATTACHED_COMPLETE, attached.state)
        assertEquals(0, attached.pendingApprovalCount)
    }

    @Test
    fun healthConnectBridgeDeclaresStrictlyReadOnlyPermissionsAndZeroWriteCalls() {
        assertFalse(HealthConnectBridge.OUTBOUND_HEALTH_WRITES_ENABLED)
        val perms = HealthConnectBridge.READ_ONLY_PERMISSIONS
        assertTrue("READ_ONLY_PERMISSIONS must not be empty", perms.isNotEmpty())
        assertTrue(
            "READ_ONLY_PERMISSIONS must not contain any WRITE permission: $perms",
            perms.none { it.contains("WRITE", ignoreCase = true) },
        )
        assertTrue(
            "Every permission in READ_ONLY_PERMISSIONS must be a Health Connect READ permission: $perms",
            perms.all { it.startsWith("android.permission.health.READ_") },
        )

        val moduleRoot = resolveModuleRoot()
        val manifest = File(moduleRoot, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.health.READ_EXERCISE"))
        assertFalse(
            "AndroidManifest.xml must declare 0 Health Connect WRITE_* permissions",
            manifest.contains("android.permission.health.WRITE_"),
        )

        val bridgeSource = File(
            moduleRoot,
            "src/main/java/app/pulsebridge/android/health/HealthConnectBridge.kt",
        ).readText()
        val workerSource = File(
            moduleRoot,
            "src/main/java/app/pulsebridge/android/sync/SyncWorker.kt",
        ).readText()
        for ((name, src) in listOf("HealthConnectBridge.kt" to bridgeSource, "SyncWorker.kt" to workerSource)) {
            for (forbidden in listOf("getWritePermission", "insertRecords", "updateRecords", "deleteRecords")) {
                assertFalse(
                    "$name must not invoke Health Connect mutation API '$forbidden'",
                    src.contains(forbidden),
                )
            }
        }
    }

    private fun resolveModuleRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            cwd,
            File(cwd, "app"),
            File(cwd, "vault/bridges/android/app"),
        )
        return candidates.firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
            ?: error("Could not locate PulseBridge Android module root from ${cwd.absolutePath}")
    }
}

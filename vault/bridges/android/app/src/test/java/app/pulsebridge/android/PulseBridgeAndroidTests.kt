package app.pulsebridge.android

import app.pulsebridge.android.crypto.E2eeCrypto
import app.pulsebridge.android.sync.PendingRouteUiModel
import app.pulsebridge.android.sync.RouteConsentState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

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
}

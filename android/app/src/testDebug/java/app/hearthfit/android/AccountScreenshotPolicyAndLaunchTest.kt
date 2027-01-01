package app.hearthfit.android

import android.content.Intent
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.account.VaultSummary
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import app.hearthfit.android.ui.settings.AccountConnectionSheetContent
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.android.ui.theme.LocalSecureWindowController
import app.hearthfit.android.ui.theme.SecureWindowController
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecentsActivityShadow::class])
class AccountScreenshotPolicyAndLaunchTest {

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)

    private fun withControlledComposition(
        activity: ComponentActivity,
        content: @Composable () -> Unit,
        block: (pumpFrame: () -> Unit) -> Unit,
    ) {
        val frameClock = BroadcastFrameClock()
        val recomposer = Recomposer(Dispatchers.Unconfined + frameClock)
        val scope = CoroutineScope(Dispatchers.Unconfined + frameClock)
        val job = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composeView = ComposeView(activity).apply {
            setParentCompositionContext(recomposer)
            setContent(content)
        }
        activity.setContentView(composeView)
        var frameNanos = 16_000_000L
        fun pumpFrame() {
            Snapshot.sendApplyNotifications()
            frameNanos += 16_000_000L
            frameClock.sendFrame(frameNanos)
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            block(::pumpFrame)
        } finally {
            recomposer.cancel()
            job.cancel()
        }
    }

    @Test
    fun unpairedColdLaunchShowsNoSignInModalAndAllowsScreenshots() {
        val intent = Intent()
            .putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, UUID.randomUUID().toString())
            .putExtra(HealthV5DebugProvider.EXTRA_SEED_GYM, true)
            .putExtra(HealthV5DebugProvider.EXTRA_TAB, "today")

        Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
            val activity = controller.create().start().resume().visible().get()
            idle()
            // Spec §8.2 step 1: No sign-in modal at launch; offline workout use works immediately.
            assertNull(ShadowDialog.getLatestDialog())
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Test
    fun automaticLinkingNeverDisplaysSensitivePairingScreens() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.create().get()
            val secureController = SecureWindowController { secure ->
                if (secure) {
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            val sampleVault = VaultSummary(
                id = "vault-1",
                deviceName = "Home Mac mini",
                vaultPubkeyX25519 = "ERERERERERERERERERERERERERERERERERERERERERE=",
                vaultPubkeyFingerprint = "0230-5F7B",
                relayUrl = "https://relay.hearthfit.app",
                online = true,
            )

            var uiState by mutableStateOf(AccountConnectionUiState(phase = AccountPairingPhase.Idle))

            withControlledComposition(
                activity = activity,
                content = {
                    CompositionLocalProvider(LocalSecureWindowController provides secureController) {
                        HearthFitTheme {
                            AccountConnectionSheetContent(
                                state = uiState,
                                onDismiss = {},
                                onRefresh = {},
                                onSignInWithGoogle = {},
                                onRequestSignOut = {},
                                onRequestSignOutEverywhere = {},
                                onRequestUnlinkVault = {},
                                onDisconnectManualVault = {},
                                onConfirmSwitchVault = {},
                                onRetryApproval = {},
                                onRequestRevokeDevice = {},
                            )
                        }
                    }
                },
            ) { pumpFrame ->
                controller.start().resume().visible()
                pumpFrame()

                // 1. Normal Account & Vault screen allows screenshots.
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertFalse(secureController.isSecure)

                // Connecting only shows progress, with no matching code or input.
                uiState = AccountConnectionUiState(
                    phase = AccountPairingPhase.AwaitingApproval(
                        requestId = "par-1",
                        vault = sampleVault,
                        vaultFingerprint = "0230-5F7B",
                        matchCode = "707-216",
                        expiresAt = "2026-12-31T20:10:00Z",
                        pollIntervalSeconds = 2,
                        vaultReachable = true,
                    ),
                )
                pumpFrame()
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertFalse(secureController.isSecure)

                // Connected state also contains no sensitive entry fields.
                uiState = AccountConnectionUiState(phase = AccountPairingPhase.Paired)
                pumpFrame()
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertFalse(secureController.isSecure)

            }
        }
    }
}

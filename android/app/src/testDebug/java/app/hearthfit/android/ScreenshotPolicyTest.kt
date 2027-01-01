package app.hearthfit.android

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.window.Dialog
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.android.ui.theme.LocalSecureWindowController
import app.hearthfit.android.ui.theme.SecureScreenEffect
import app.hearthfit.android.ui.theme.SecureWindowController
import app.hearthfit.core.HealthSettings
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowDialog

@Implements(Activity::class)
class RecentsActivityShadow : ShadowActivity() {
    var recentsEnabled = true
        private set

    @Implementation(minSdk = 33)
    fun setRecentsScreenshotEnabled(enabled: Boolean) {
        recentsEnabled = enabled
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecentsActivityShadow::class])
class ScreenshotPolicyTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)

    /**
     * Mounts [content] in [activity] with a test-local [BroadcastFrameClock] + [Recomposer]
     * so recomposition and `DisposableEffect.onDispose` run deterministically across multiple
     * Robolectric tests without relying on AndroidUiDispatcher's cached Choreographer.
     */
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
    fun screenshotBlockingIsOffByDefaultAndPersistsOnlyAfterOptIn() {
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            val activity = controller.create().start().resume().visible().get()
            val preferences = (activity.application as HearthFitApplication).appearanceStore
            fun blocked() = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            idle()
            assertFalse(preferences.blockScreenshots.value)
            assertFalse(blocked())
            try {
                preferences.setBlockScreenshots(true)
                idle()
                assertTrue(blocked())
                assertTrue(app.hearthfit.android.ui.theme.AppAppearanceStore(activity).blockScreenshots.value)
            } finally {
                preferences.setBlockScreenshots(false)
            }
            idle()
            assertFalse(blocked())
            assertFalse(app.hearthfit.android.ui.theme.AppAppearanceStore(activity).blockScreenshots.value)
        }
    }

    @Test
    fun foregroundTabsAllowScreenshotsWithHealthImportEnabled() {
        for (tab in listOf("today", "week", "muscles", "journal", "health")) {
            val intent = Intent()
                .putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, UUID.randomUUID().toString())
                .putExtra(HealthV5DebugProvider.EXTRA_SEED_GYM, true)
                .putExtra(HealthV5DebugProvider.EXTRA_TAB, tab)
            Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
                val activity = controller.create().get()
                val store = (activity.application as HearthFitApplication).store
                assertTrue(store.save { it.copy(health = HealthSettings(importWorkouts = true)) })
                controller.start().resume().visible()
                idle()
                assertEquals(tab, 0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                val policy = Shadow.extract<RecentsActivityShadow>(activity)
                assertEquals(tab, false, policy.recentsEnabled)
                controller.pause().resume()
                idle()
                assertEquals(tab, 0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertEquals(tab, false, policy.recentsEnabled)
            }
        }
    }

    @Test
    fun regularAndFullscreenDialogsAllowScreenshotsByDefault() {
        for (full in listOf(false, true)) {
            Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
                val activity = controller.create().get()
                activity.setContent {
                    Dialog(onDismissRequest = {}) {
                        DialogPrivacyHost(fullScreen = full) { Text("Fixture") }
                    }
                }
                controller.start().resume().visible()
                idle()
                val dialog = checkNotNull(ShadowDialog.getLatestDialog())
                assertTrue(dialog.isShowing)
                assertEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Test
    fun pairingAndRecoveryKeyDialogsApplyFlagSecureAndClearOnDispose() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.create().get()
            var showSecureDialog by mutableStateOf(true)
            val secureController = SecureWindowController { secure ->
                if (secure) {
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            withControlledComposition(
                activity = activity,
                content = {
                    CompositionLocalProvider(LocalSecureWindowController provides secureController) {
                        if (showSecureDialog) {
                            Dialog(onDismissRequest = {}) {
                                DialogPrivacyHost(fullScreen = true, secure = true) {
                                    Text("Recovery Key Fixture")
                                }
                            }
                        }
                    }
                },
            ) { pumpFrame ->
                controller.start().resume().visible()
                pumpFrame()

                val dialog = checkNotNull(ShadowDialog.getLatestDialog())
                assertTrue(dialog.isShowing)
                assertNotEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertNotEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertTrue(secureController.isSecure)

                showSecureDialog = false
                pumpFrame()

                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                assertFalse(secureController.isSecure)
            }
        }
    }

    @Test
    fun secureScreenEffectSetsAndClearsActivityFlagSecure() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.create().get()
            var showPairingScreen by mutableStateOf(false)
            withControlledComposition(
                activity = activity,
                content = {
                    if (showPairingScreen) {
                        SecureScreenEffect()
                        Text("Vault Pairing Fixture")
                    } else {
                        Text("Normal Screen")
                    }
                },
            ) { pumpFrame ->
                controller.start().resume().visible()
                pumpFrame()
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)

                showPairingScreen = true
                pumpFrame()
                assertNotEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)

                showPairingScreen = false
                pumpFrame()
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Test
    fun secureWindowControllerRefCountsOverlappingSensitiveScreens() {
        val transitions = mutableListOf<Boolean>()
        val secureController = SecureWindowController { transitions += it }

        assertFalse(secureController.isSecure)
        secureController.acquire()
        assertTrue(secureController.isSecure)
        secureController.acquire()
        assertTrue(secureController.isSecure)

        secureController.release()
        assertTrue(secureController.isSecure)
        assertEquals(listOf(true), transitions)

        secureController.release()
        assertFalse(secureController.isSecure)
        assertEquals(listOf(true, false), transitions)

        // Extra release is a safe no-op.
        secureController.release()
        assertEquals(listOf(true, false), transitions)
    }
}

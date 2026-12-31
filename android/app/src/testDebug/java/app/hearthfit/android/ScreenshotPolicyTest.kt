package app.hearthfit.android

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.core.HealthSettings
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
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

    @Test fun foregroundTabsAllowScreenshotsWithHealthImportEnabled() {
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
            }
        }
    }

    @Test fun regularAndFullscreenDialogsAllowScreenshots() {
        for (full in listOf(false, true)) {
            Robolectric.buildActivity(MainActivity::class.java).use { controller ->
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
}

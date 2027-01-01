package app.hearthfit.android.ui.theme

import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.MainActivity
import app.hearthfit.android.RecentsActivityShadow
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecentsActivityShadow::class])
class AppAppearanceAndThemeRobolectricTest {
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
    fun appearanceStorePersistsLightAndDarkAcrossRelaunch() {
        val context = RuntimeEnvironment.getApplication()
        val prefsName = "test_appearance_${UUID.randomUUID()}"

        val firstStore = AppAppearanceStore(context, prefsName = prefsName, syncPlatformNightMode = false)
        assertEquals(AppAppearance.System, firstStore.appearance.value)

        firstStore.setAppearance(AppAppearance.Light)
        assertEquals(AppAppearance.Light, firstStore.appearance.value)

        // Simulate process relaunch reading the same SharedPreferences
        val relaunchedLight = AppAppearanceStore(context, prefsName = prefsName, syncPlatformNightMode = false)
        assertEquals(AppAppearance.Light, relaunchedLight.appearance.value)

        relaunchedLight.setAppearance(AppAppearance.Dark)
        val relaunchedDark = AppAppearanceStore(context, prefsName = prefsName, syncPlatformNightMode = false)
        assertEquals(AppAppearance.Dark, relaunchedDark.appearance.value)

        relaunchedDark.setAppearance(AppAppearance.System)
        val relaunchedSystem = AppAppearanceStore(context, prefsName = prefsName, syncPlatformNightMode = false)
        assertEquals(AppAppearance.System, relaunchedSystem.appearance.value)
    }

    @Test
    fun liveAppearanceToggleUpdatesThemeWithoutLosingState() {
        val context = RuntimeEnvironment.getApplication()
        val prefsName = "test_live_toggle_${UUID.randomUUID()}"
        val store = AppAppearanceStore(context, prefsName = prefsName, syncPlatformNightMode = false)

        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.create().get()
            var observedDark = false
            var observedCanvasArgb = 0
            var transientCounter = 0

            withControlledComposition(
                activity = activity,
                content = {
                    val appearance by store.appearance.collectAsState()
                    val systemDark = true // Simulate OS in dark mode
                    val dark = appearance.resolvesDark(systemDark)
                    var counter by remember { mutableIntStateOf(42) }
                    transientCounter = counter
                    CompositionLocalProvider(LocalAppAppearanceStore provides store) {
                        HearthFitTheme(darkTheme = dark) {
                            observedDark = Brand.isDark
                            observedCanvasArgb = Brand.canvas.toArgb()
                        }
                    }
                },
            ) { pumpFrame ->
                controller.start().resume().visible()
                pumpFrame()
                assertTrue(observedDark)
                assertEquals(DarkHearthColors.canvas.toArgb(), observedCanvasArgb)
                assertEquals(42, transientCounter)

                // Switch live to Light override -> immediately updates tokens without losing remembered state
                store.setAppearance(AppAppearance.Light)
                pumpFrame()
                assertFalse(observedDark)
                assertEquals(LightHearthColors.canvas.toArgb(), observedCanvasArgb)
                assertEquals(42, transientCounter)

                // Switch live back to System -> follows OS dark immediately
                store.setAppearance(AppAppearance.System)
                pumpFrame()
                assertTrue(observedDark)
                assertEquals(DarkHearthColors.canvas.toArgb(), observedCanvasArgb)
                assertEquals(42, transientCounter)
            }
        }
    }

    @Test
    fun mainActivityLaunchAppliesMatchingWindowBackgroundAndSystemBarStyleWithNoFlash() {
        for ((themeArg, expectDark) in listOf("light" to false, "dark" to true)) {
            val intent = Intent()
                .putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, UUID.randomUUID().toString())
                .putExtra(HearthFitApplication.EXTRA_TEST_APPEARANCE, themeArg)
                .putExtra(HealthV5DebugProvider.EXTRA_SEED_GYM, true)
                .putExtra(HealthV5DebugProvider.EXTRA_TAB, "today")

            Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
                val activity = controller.create().get()
                val expectedCanvas = (if (expectDark) DarkHearthColors else LightHearthColors).canvas.toArgb()
                val background = activity.window.decorView.background as? ColorDrawable
                assertEquals("Initial window background before resume ($themeArg)", expectedCanvas, background?.color)
                assertEquals("System bar style before resume ($themeArg)", expectDark, activity.appliedSystemBarDarkTheme)
                // Ensure WindowCompat insets controller is reachable on the decorView without throwing.
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)

                controller.start().resume().visible()
                idle()
                assertEquals("System bar style after resume ($themeArg)", expectDark, activity.appliedSystemBarDarkTheme)
            }
        }
    }

    @Test
    fun primaryScreensRenderInBothLightAndDarkThemes() {
        for (themeArg in listOf("light", "dark")) {
            for (tab in listOf("today", "health", "week")) {
                val intent = Intent()
                    .putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, UUID.randomUUID().toString())
                    .putExtra(HearthFitApplication.EXTRA_TEST_APPEARANCE, themeArg)
                    .putExtra(HealthV5DebugProvider.EXTRA_SEED_GYM, true)
                    .putExtra(HealthV5DebugProvider.EXTRA_TAB, tab)

                Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
                    val activity = controller.create().start().resume().visible().get()
                    idle()
                    val expectedCanvas = (if (themeArg == "dark") DarkHearthColors else LightHearthColors).canvas.toArgb()
                    val background = activity.window.decorView.background as? ColorDrawable
                    assertEquals("Canvas mismatch on $tab ($themeArg)", expectedCanvas, background?.color)
                }
            }
        }
    }

    @Test
    fun configurationUiModeHelperDetectsNightAndLight() {
        val lightConfig = Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_NO }
        val darkConfig = Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES }
        assertFalse(AppAppearanceStore.isConfigurationDark(lightConfig))
        assertTrue(AppAppearanceStore.isConfigurationDark(darkConfig))
    }
}

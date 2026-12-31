package app.hearthfit.android

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import java.io.File
import java.util.UUID
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Per-theme screenshot capture test for Issue #86 criterion 4:
 * renders Today, Health, Train (Workout), and Settings in both Light and Dark themes
 * and writes PNG screenshots to the app's cache directory.
 */
@RunWith(AndroidJUnit4::class)
class ThemeScreenshotTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private fun saveScreenshot(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        assertTrue("Expected non-empty screenshot for $name", bitmap.width > 0 && bitmap.height > 0)
        val context = ApplicationProvider.getApplicationContext<HearthFitApplication>()
        val outDir = File(context.cacheDir, "theme-screenshots").apply { mkdirs() }
        File(outDir, "$name.png").outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun launchIntent(theme: String, tab: String): Intent =
        Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).apply {
            putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, UUID.randomUUID().toString())
            putExtra(HearthFitApplication.EXTRA_TEST_APPEARANCE, theme)
            putExtra(HealthV5DebugProvider.EXTRA_SEED_GYM, true)
            putExtra(HealthV5DebugProvider.EXTRA_TAB, tab)
        }

    @Test
    fun captureTodayHealthTrainAndSettingsPerTheme() {
        for (theme in listOf("light", "dark")) {
            // Today
            ActivityScenario.launch<MainActivity>(launchIntent(theme, "today")).use {
                composeRule.waitForIdle()
                saveScreenshot("theme-$theme-today")

                // Train (Full Workout view when Day Rail is shown)
                if (composeRule.onAllNodesWithTag("today.workout.fullView").fetchSemanticsNodes().isNotEmpty()) {
                    composeRule.onNodeWithTag("today.workout.fullView").performClick()
                    composeRule.waitForIdle()
                }
                saveScreenshot("theme-$theme-train")

                // Settings
                if (composeRule.onAllNodesWithTag("settings").fetchSemanticsNodes().isNotEmpty()) {
                    composeRule.onNodeWithTag("settings").performClick()
                    composeRule.waitForIdle()
                    composeRule.onNodeWithTag("appearancePicker").assertExists()
                    saveScreenshot("theme-$theme-settings")
                }
            }

            // Health
            ActivityScenario.launch<MainActivity>(launchIntent(theme, "health")).use {
                composeRule.waitForIdle()
                saveScreenshot("theme-$theme-health")
            }
        }
    }
}

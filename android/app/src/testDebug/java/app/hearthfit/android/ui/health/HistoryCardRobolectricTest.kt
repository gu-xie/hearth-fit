package app.hearthfit.android.ui.health

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hearthfit.android.platform.HistoryProgress
import app.hearthfit.android.ui.theme.HearthFitTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryCardRobolectricTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun consentHistoryPromptProgressAndCachedWorkout() {
        var state by mutableStateOf(HistoryState(paired = true))
        var requested = false
        compose.setContent {
            HearthFitTheme {
                Column {
                    HistoryCard(
                        state, retry = {},
                        changeConsent = {
                            state = state.copy(consented = it, limited = true, progress = HistoryProgress(3, 30, false))
                        },
                        requestHistory = { requested = true },
                    )
                }
            }
        }
        compose.onNodeWithText("Enable health uploads").performClick()
        compose.onNodeWithText("Syncing history: 3 of 30 days").assertIsDisplayed()
        compose.onNodeWithText("Allow history access to sync older Health Connect data").assertIsDisplayed()
        compose.onNodeWithText("Allow history access").performClick()
        compose.runOnIdle {
            assertTrue(requested)
            state = state.copy(
                limited = false,
                progress = HistoryProgress(365, 365, true),
                days = listOf(MergedDay(
                    "2026-01-01", VaultTrendDay(steps = 142), null,
                    listOf(HistoryWorkout("fixture", 1000L, 600_000, "Morning run")),
                )),
            )
        }
        compose.onNodeWithText("History synced").assertIsDisplayed()
        compose.onNodeWithText("View history").performClick()
        compose.onNodeWithText("Morning run", substring = true).assertIsDisplayed()
        compose.onNodeWithText("142 steps").assertIsDisplayed()
    }
}

package app.hearthfit.android.ui.today

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hearthfit.android.ui.CardioNavigation
import app.hearthfit.android.ui.LocalCardio
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.*
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkDayPresentationTest {
    @get:Rule val ui = createComposeRule()

    @Test fun restChipSurvivesCollapseAndQuietWalkOpensTheOriginalDetail() {
        val start = Instant.parse("2026-06-16T08:30:00Z")
        val walk = HealthWorkout(UUID.randomUUID(), "Walking", HealthWorkout.Activity.walk, "Health Connect",
            start, start.plusSeconds(1920), 1920.0, distanceMeters = 2500.0, averageHeartRate = 95.0)
        val store = WorkoutStore(file = LocalLog(File.createTempFile("walk-test", ".json").apply {
            delete()
            deleteOnExit()
        }))
        store.health.seedStoredWorkouts(listOf(walk))
        val timeline = TodayTimelineBuilder.build(walk.endedAt, importedWorkouts = listOf(walk),
            zone = ZoneOffset.UTC, unit = DistanceUnit.kilometers)
        val feed = TodayTimelinePresentationBuilder.build(timeline, zone = ZoneOffset.UTC)
        val nav = CardioNavigation()
        val compact = mutableStateOf(false)
        ui.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(LocalWorkoutStore provides store, LocalCardio provides nav) {
                    Column {
                        TodayScorecardHero(
                            verdictHeadline = "Time to recover", showRest = feed.isRecordedRest,
                            verdictTone = TodayRingVisualTone.Unavailable, reasonText = null, baselineNights = null,
                            showBaselineDots = false, showBaselineReadyBar = false, primaryActionLabel = null,
                            whyButtonLabel = null, presentation = feed, layoutMode = TodayHeroLayoutMode.SplitTwoColumn,
                            isCollapsed = compact.value, onPrimaryAction = {}, onWhyAction = {}, onSelectRing = {},
                            onJumpToNow = {},
                        )
                        TodayPastTimelineSection(feed, {}, {})
                    }
                }
            }
        }
        ui.onNodeWithText("Time to recover").assertIsDisplayed()
        ui.onNodeWithText("☾ Rest").assertIsDisplayed()
        ui.runOnIdle { compact.value = true }
        ui.onNodeWithTag("today.hero.compact").assertIsDisplayed()
        ui.onNodeWithText("☾ Rest").assertIsDisplayed()
        ui.onNodeWithText("◌ Walk · 32 min").assertIsDisplayed()
        ui.onNodeWithText("2.50 km · 95 bpm").assertIsDisplayed()
        ui.onNodeWithText("Light activity · counts toward strain").assertIsDisplayed()
        ui.onNodeWithTag("today.past.strain.import:${walk.id}").assertDoesNotExist()
        assertEquals("Walk · 32 min", feed.latestPastPeekTitle)
        ui.onNodeWithTag("today.past.card.import:${walk.id}").performClick()
        assertEquals(walk, nav.selection)
    }
}

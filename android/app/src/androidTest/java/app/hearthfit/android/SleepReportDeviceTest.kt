package app.hearthfit.android

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.health.*
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.*
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SleepReportDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val today = LocalDate.parse("2026-05-15")
    private val clock = Clock.fixed(today.atTime(18, 0).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault())

    private fun state(): HealthV5UiState {
        val json = instrumentation.context.assets.open("sleep-v2-night.json").bufferedReader().use { it.readText() }
        val main = parseCanonicalHealthSleepResponse(json).days.single().mainSleep!!
        val series = (0 until 98).filterNot { it in 38..41 }.map {
            SleepHeartPoint(main.startMs + 300000L * it, 57.0 + 4 * sin(it * .42) + 2 * sin(it * 1.8), it == 42)
        }
        val band = "Fitness Band"
        val report = main.report!!.copy(
            source = band, comparisons = emptyMap(),
            otherRecordings = listOf(SleepRecording("Recorded sleep stages", "Apple Watch", 410 * SLEEP_MINUTE)),
            vitals = SleepVitals(mapOf(
                "heart_rate" to SleepVital(band, false, 57.0, "heart_rate", 51.0, 63.0, series),
                "rmssd" to SleepVital(band, false, 46.0, "rmssd"),
                "respiratory_rate" to SleepVital(band, false, 14.3, "respiratory_rate"),
                "oxygen_saturation" to SleepVital(band, false, 98.0, "oxygen_saturation"),
                "skin_temperature" to SleepVital(band, false, .24, "skin_change_from_baseline"),
            ), emptyMap()),
        )
        val days = (0..30).filterNot { it == 6 || it == 12 }.map { i ->
            val date = today.minusDays(i.toLong()).toString()
            val delta = i * 86_400_000L
            val extra = if (i == 0) 0L else (i % 7 - 1) * 10 * SLEEP_MINUTE
            val pastStages = main.stages.mapIndexed { index, part ->
                part.copy(startMs = part.startMs - delta, endMs = part.endMs - delta +
                    if (index == main.stages.lastIndex) extra else 0L)
            }
            val session = main.copy(date = date, startMs = main.startMs - delta, endMs = main.endMs - delta + extra,
                stages = pastStages, asleepDurationMs = main.asleepDurationMs + extra)
            CanonicalSleepDayDetail(date, session.copy(report = if (i == 0) report else session.describeSleep(480, band)))
        }
        return HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Normal, today)
            .copy(sleepNights = sleepNights(days, today, clock.millis(), 480))
    }

    private fun capture(name: String) {
        val file = File(instrumentation.targetContext.cacheDir, "sleep-$name.png")
        val bitmap = ui.onNodeWithTag("sleep.report").captureToImage().asAndroidBitmap()
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun report() {
        val state = state()
        var dark by mutableStateOf(true)
        var scale by mutableFloatStateOf(1f)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                HearthFitTheme(darkTheme = dark) {
                    SleepDetail(state, "Today", null, {}, {}, {})
                }
            }
        }
        ui.onNodeWithText("Solid sleep with a long morning pause").assertIsDisplayed()
        ui.onNodeWithText("Sleep goal  92%").assertIsDisplayed()
        capture("dark")
        ui.runOnIdle { dark = false }
        capture("light")
        ui.runOnIdle { scale = 2f }
        capture("large-text")
        ui.onNodeWithText("Tonight").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { scale = 1f; dark = true }
        ui.onNodeWithTag("sleep.source").performScrollTo().performClick()
        ui.onNodeWithText("Apple Watch · 6h 50m").assertIsDisplayed()
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithTag("sleep.timeline").performScrollTo().performTouchInput {
            swipe(centerLeft, center, durationMillis = 140)
            click(center)
        }
        ui.onNodeWithTag("sleep.cursor").assertTextContains("Deep", substring = true)
        ui.onNodeWithTag("sleep.heart.cursor").performScrollTo().assertTextContains("Deep", substring = true)
        ui.onNodeWithText("Skin temperature vs baseline").performScrollTo()
        capture("vitals")
        ui.onNodeWithText("30-day average").performScrollTo().performClick()
        ui.onNodeWithText("Based on 28 of 30 nights").assertExists()
        capture("average")
        ui.onNodeWithText("Trends").performClick()
        for (range in listOf(7, 90, 30)) ui.onNodeWithText("${range}D").performClick()
        capture("trends")
        ui.onNodeWithTag("sleep.day.2026-05-14").performScrollTo().performClick()
        ui.onNodeWithText("Thu, May 14").assertIsDisplayed()
    }

    @Test fun lateSyncMissingStagesAndIndependentPermissions() {
        val base = state()
        val session = base.sleepNights!!.latest!!.session!!
        val nap = session.copy(asleepDurationMs = 32 * SLEEP_MINUTE,
            startMs = session.endMs + 120 * SLEEP_MINUTE, endMs = session.endMs + 152 * SLEEP_MINUTE)
        val napOnly = CanonicalSleepDayDetail(today.toString(), naps = listOf(nap))
        val prior = base.sleepNights.nights.getValue(today.minusDays(1)).session!!
        val old = prior.copy(stages = emptyList(), report = null, sources = listOf("Health Connect"), inBedDurationMs = null)
        val late = listOf(napOnly, CanonicalSleepDayDetail(old.date, old))
        var current by mutableStateOf(base.copy(
            sleepNights = sleepNights(late, today, clock.millis(), 480, clock.millis(), true),
            skinTemperatureSupported = false,
            healthConnectDiagnostics = HealthConnectDiagnostics(missingPermissionLabels = listOf("Blood oxygen (SpO2)")),
        ))
        ui.setContent {
            HearthFitTheme(darkTheme = true) {
                val outage = SyncFailure(clock.millis() - QUIET_MS, vault = true, retries = 1)
                val status = syncStatus(HistoryState(failure = outage), clock.millis())
                CompositionLocalProvider(LocalSyncStatus provides status) {
                    SleepDetail(current, "Health", null, {}, {}, {})
                }
            }
        }
        ui.onNodeWithText("Last night hasn't synced yet").assertIsDisplayed()
        ui.onNodeWithText("Thu, May 14").assertIsDisplayed()
        ui.onNodeWithText(SyncCopy.vault).assertIsDisplayed()
        ui.onNodeWithText("Update the vault to see the full sleep report").assertIsDisplayed()
        ui.onNodeWithText("Stages not recorded").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Estimated from session length").assertIsDisplayed()
        ui.onNodeWithText("Skin temperature").assertDoesNotExist()
        ui.onNodeWithText("Health Connect permission off").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Time in bed not recorded").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { current = current.copy(sleepNights = sleepNights(listOf(napOnly), today, clock.millis(), 480)) }
        ui.onNodeWithText("No overnight sleep recorded").assertIsDisplayed()
        ui.onNodeWithText("Other sleep · 32m").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { current = current.copy(sleepNights = SleepNights(emptyMap())) }
        ui.onNodeWithText("Other sleep and naps").assertDoesNotExist()
    }

    @Test fun entryPoints() {
        val state = state()
        val context = instrumentation.targetContext
        val store = WorkoutStore(file = LocalLog(File(context.cacheDir, "sleep-${UUID.randomUUID()}.json")),
            healthClient = null, restActivityClient = DisabledRestActivityClient(), restAlertClient = null)
        store.finishSetup(TrainingSetup(TrainingGoal.balanced, 3, 45, Gym.starters.first()))
        val live = LiveAccess(context, account = "synthetic-${UUID.randomUUID()}")
        ui.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(store = store, liveAccess = live, useApplicationHealthSession = false,
                    initialHealthUi = state, clock = clock, onRequestHealthPermissions = { _, done -> done(false) },
                    onRequestNotificationPermission = { done -> done(false) })
            }
        }
        fun checkEntry(tag: String, entry: String, date: String = "Fri, May 15") {
            ui.onNodeWithTag(tag).performScrollTo().performClick()
            ui.onNode(hasText(date) and hasAnyAncestor(hasTestTag("sleep.report"))).assertIsDisplayed()
            ui.onNodeWithContentDescription("Back to $entry").performClick()
        }
        ui.onNodeWithTag("today.ring.sleep").performClick()
        ui.onNodeWithText("Fri, May 15").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back to Today").performClick()
        checkEntry("today.past.card.sleep:main", "Today")
        ui.onNodeWithTag("tab.health").performClick()
        checkEntry("health.sleepCard", "Health")
        ui.onNodeWithTag("tab.week").performClick()
        val index = today.minusDays(1).get(WeekFields.of(Locale.getDefault()).dayOfWeek()) - 1
        ui.onNodeWithTag("day.$index").performScrollTo().performClick()
        checkEntry("today.past.card.sleep:overnight", "Week", "Thu, May 14")
    }
}

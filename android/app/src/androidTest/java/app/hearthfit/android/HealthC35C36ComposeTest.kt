package app.hearthfit.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthPage
import app.hearthfit.android.ui.health.HealthV5DebugFixtures
import app.hearthfit.android.ui.health.HealthV5DebugScenario
import app.hearthfit.android.ui.health.HealthV5Screen
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.ReminderPromptState
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.TrendPoint
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/**
 * Compose UI instrumented tests for §14 Criteria (35) and (36):
 * - Criterion (35): Latest completed reading fallback and explicit date labels across Readiness,
 *   Sleep, HRV, and RHR detail screens (yesterday, multi-day-old, today, and zero-readings).
 * - Criterion (36): Zero modal/dialog/bottom-sheet at launch (first run and all seeded prompt
 *   states), inline prompts strictly below the verdict or as Day Rail stops, morning-only reminder
 *   prompt, and explicit-tap-only permissions.
 */
@RunWith(AndroidJUnit4::class)
class HealthC35C36ComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val referenceDate: LocalDate = LocalDate.of(2028, 1, 10)
    private val sdnnKey = HrvKey("watch", HrvMethod.SDNN)
    private val rmssdKey = HrvKey("tracker", HrvMethod.RMSSD)

    private fun fixedClock(hour: Int, minute: Int = 30): Clock {
        val zone = ZoneId.systemDefault()
        val instant = referenceDate.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()
        return Clock.fixed(instant, zone)
    }

    private fun isolatedStore(seedGym: Boolean, corruptFile: Boolean = false): WorkoutStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "c35-c36-tests").apply { mkdirs() }
        val file = File(dir, "store-${UUID.randomUUID()}.json")
        if (corruptFile) {
            file.writeText("{not valid json")
        }
        val store = WorkoutStore(
            file = LocalLog(file),
            healthClient = null,
            restActivityClient = DisabledRestActivityClient(),
            restAlertClient = null,
        )
        if (seedGym && !corruptFile) {
            store.finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            )
        }
        return store
    }

    private fun isolatedLiveAccess(): LiveAccess {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return LiveAccess(context, account = "c35c36-${UUID.randomUUID()}")
    }

    private fun clearMorningReminderPrefs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("hearth_morning_reminder_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun fallbackTrendState(
        readingDate: LocalDate,
        page: HealthPage,
    ): HealthV5UiState {
        val trendDay = VaultTrendDay(
            readiness = 79,
            sleepMinutes = 445, // 7h 25m
            strain = 74.2,
            hrv = mapOf(sdnnKey to 62, rmssdKey to 70),
            restingBpm = 52,
            steps = 8400,
            distanceKm = 6.1,
            activeKcal = 520,
        )
        val trendPoints = listOf(
            TrendPoint(date = readingDate, day = trendDay),
            TrendPoint(date = referenceDate, day = null),
        )
        val emptyToday = HealthDay(
            sleep = emptyList(),
            hrvMs = emptyMap(),
            restingBpm = null,
            readinessKey = sdnnKey,
            components = VaultReadinessComponents(),
        )
        return HealthV5UiState(
            core = HealthViewState(day = emptyToday).navigate(page),
            scoreDate = referenceDate,
            trendPoints = trendPoints,
            vaultConnected = true,
        )
    }

    // ---- Criterion (35): Latest completed reading & explicit date labels ----

    @Test
    fun c35_emptyTodayFallsBackToYesterdayWithExplicitDateLabelsOnAll4Metrics() {
        var currentState by mutableStateOf(
            fallbackTrendState(referenceDate.minusDays(1), HealthPage.Readiness),
        )
        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                HealthV5Screen(
                    state = currentState,
                    onUiChange = { currentState = it },
                    onCoreChange = { transform -> currentState = currentState.copy(core = transform(currentState.core)) },
                    onPermissions = {},
                )
            }
        }

        // 1. Readiness Detail -> shows yesterday's 79 (never "—") + "Yesterday"
        composeRule.onNodeWithTag("health.readiness.dateLabel").assertIsDisplayed().assertTextEquals("Yesterday")
        composeRule.onNodeWithTag("health.readinessValue").assertIsDisplayed().assertTextEquals("79")

        // 2. Sleep Detail -> shows yesterday's 7h 25m (never "—") + "Yesterday"
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Sleep))
        }
        composeRule.onNodeWithTag("health.sleep.dateLabel").assertIsDisplayed().assertTextEquals("Yesterday")
        composeRule.onAllNodesWithText("7h 25m", substring = true).onFirst().assertIsDisplayed()

        // 3 & 4. Vitals Detail (HRV & RHR) -> shows yesterday's 62 ms & 52 bpm + "Yesterday"
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Vitals))
        }
        composeRule.onNodeWithTag("health.vitals.hrvDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Yesterday")
        composeRule.onAllNodesWithText("62 ms", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("health.vitals.rhrDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Yesterday")
        composeRule.onAllNodesWithText("52 bpm", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun c35_emptyTodayFallsBackToMultiDayOldReadingWithFormattedDateLabels() {
        // 2028-01-10 minus 3 days = Fri, Jan 7
        val threeDaysAgo = referenceDate.minusDays(3)
        var currentState by mutableStateOf(fallbackTrendState(threeDaysAgo, HealthPage.Readiness))
        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                HealthV5Screen(
                    state = currentState,
                    onUiChange = { currentState = it },
                    onCoreChange = { transform -> currentState = currentState.copy(core = transform(currentState.core)) },
                    onPermissions = {},
                )
            }
        }

        // 1. Readiness Detail
        composeRule.onNodeWithTag("health.readiness.dateLabel").assertIsDisplayed().assertTextEquals("Fri, Jan 7")
        composeRule.onNodeWithTag("health.readinessValue").assertIsDisplayed().assertTextEquals("79")

        // 2. Sleep Detail
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Sleep))
        }
        composeRule.onNodeWithTag("health.sleep.dateLabel").assertIsDisplayed().assertTextEquals("Fri, Jan 7")
        composeRule.onAllNodesWithText("7h 25m", substring = true).onFirst().assertIsDisplayed()

        // 3 & 4. Vitals Detail (HRV & RHR)
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Vitals))
        }
        composeRule.onNodeWithTag("health.vitals.hrvDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Fri, Jan 7")
        composeRule.onAllNodesWithText("62 ms", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("health.vitals.rhrDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Fri, Jan 7")
        composeRule.onAllNodesWithText("52 bpm", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun c35_completedTodayReadingsShowLastNightOnAll4DetailScreens() {
        val baseNormal = HealthV5DebugFixtures.previewUiState(
            scenario = HealthV5DebugScenario.Normal,
            date = referenceDate,
        )
        var currentState by mutableStateOf(
            baseNormal.copy(core = baseNormal.core.navigate(HealthPage.Readiness)),
        )
        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                HealthV5Screen(
                    state = currentState,
                    onUiChange = { currentState = it },
                    onCoreChange = { transform -> currentState = currentState.copy(core = transform(currentState.core)) },
                    onPermissions = {},
                )
            }
        }

        // 1. Readiness Detail
        composeRule.onNodeWithTag("health.readiness.dateLabel").assertIsDisplayed().assertTextEquals("Today")
        composeRule.onNodeWithTag("health.readinessValue").assertIsDisplayed().assertTextEquals("82")

        // 2. Sleep Detail
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Sleep))
        }
        composeRule.onNodeWithTag("health.sleep.dateLabel").assertIsDisplayed().assertTextEquals("Last night")
        composeRule.onAllNodesWithText("7h 42m", substring = true).onFirst().assertIsDisplayed()

        // 3 & 4. Vitals Detail (HRV & RHR)
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Vitals))
        }
        composeRule.onNodeWithTag("health.vitals.hrvDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Last night")
        composeRule.onAllNodesWithText("64 ms", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("health.vitals.rhrDateLabel").performScrollTo().assertIsDisplayed().assertTextEquals("Last night")
        composeRule.onAllNodesWithText("51 bpm", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun c35_zeroCompletedReadingsRenderEmDashWithReasonAndNoFakeNumbers() {
        val emptyState = HealthV5UiState(
            core = HealthViewState().navigate(HealthPage.Readiness),
            scoreDate = referenceDate,
            trendPoints = emptyList(),
            vaultConnected = false,
        )
        var currentState by mutableStateOf(emptyState)
        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                HealthV5Screen(
                    state = currentState,
                    onUiChange = { currentState = it },
                    onCoreChange = { transform -> currentState = currentState.copy(core = transform(currentState.core)) },
                    onPermissions = {},
                )
            }
        }

        // Readiness -> "—" + reason, no date label
        composeRule.onNodeWithTag("health.readinessValue").assertIsDisplayed().assertTextEquals("—")
        composeRule.onNodeWithTag("health.readinessReason").assertIsDisplayed()
        composeRule.onAllNodesWithTag("health.readiness.dateLabel").assertCountEquals(0)

        // Sleep -> "—" + cause reason (never generic "No data recorded"), no date label
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Sleep))
        }
        composeRule.onAllNodesWithTag("health.sleep.dateLabel").assertCountEquals(0)
        composeRule.onAllNodesWithText("—").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("health.sleep.emptyReason")
            .assertIsDisplayed()
            .assertTextEquals("Not linked to local Vault")

        // Vitals -> "—" + reason, no date labels
        composeRule.runOnIdle {
            currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Vitals))
        }
        composeRule.onAllNodesWithTag("health.vitals.hrvDateLabel").assertCountEquals(0)
        composeRule.onAllNodesWithTag("health.vitals.rhrDateLabel").assertCountEquals(0)
        composeRule.onAllNodesWithText("—").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("health.vitals.hrvReason")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Not linked to local Vault")
        composeRule.onNodeWithTag("health.vitals.rhrReason")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Not linked to local Vault")
    }

    // ---- Criterion (36): No modal/dialog/bottom-sheet at launch; inline prompts below verdict ----

    @Test
    fun c36_firstRunColdLaunchHasNoDialogNoAutoPermissionAndInlineWelcome() {
        clearMorningReminderPrefs()
        val store = isolatedStore(seedGym = false)
        val liveAccess = isolatedLiveAccess()
        var healthPermissionRequests = 0
        var notificationPermissionRequests = 0

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(
                    store = store,
                    liveAccess = liveAccess,
                    onRequestHealthPermissions = { _, onResult ->
                        healthPermissionRequests += 1
                        onResult(false)
                    },
                    onRequestNotificationPermission = { onResult ->
                        notificationPermissionRequests += 1
                        onResult(false)
                    },
                    useApplicationHealthSession = false,
                    clock = fixedClock(8, 30),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals("Health permissions must never auto-prompt at first-run launch", 0, healthPermissionRequests)
        assertEquals("Notification permission must never auto-prompt at first-run launch", 0, notificationPermissionRequests)
        composeRule.onAllNodesWithText("Your training profile", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun c36_seededPromptStatesHaveNoLaunchDialogsAndKeepPromptsBelowVerdict() {
        clearMorningReminderPrefs()
        val store = isolatedStore(seedGym = true)
        val liveAccess = isolatedLiveAccess()
        var healthPermissionRequests = 0
        var notificationPermissionRequests = 0

        val normalMorning = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Normal, referenceDate)
        val firstWeek = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstWeekDay4, referenceDate)
        val missingPermission = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Permission, referenceDate)
        val reminderMorning = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstMorningReminder, referenceDate)
        val offline = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Offline, referenceDate)
        val unlinkedEmpty = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Empty, referenceDate)
        val conflict = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Conflict, referenceDate)
        val travel = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.EdgeTravel, referenceDate)

        var activeUi by mutableStateOf(normalMorning)
        var launchSignal by mutableStateOf(1)

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                // A fresh launch must anchor at Now, independent of the previous fixture's scroll.
                key(launchSignal) {
                    RootView(
                        store = store,
                        liveAccess = liveAccess,
                        onRequestHealthPermissions = { _, onResult ->
                            healthPermissionRequests += 1
                            onResult(false)
                        },
                        onRequestNotificationPermission = { onResult ->
                            notificationPermissionRequests += 1
                            onResult(false)
                        },
                        launchTab = AppTab.Today,
                        useApplicationHealthSession = false,
                        initialHealthUi = activeUi,
                        healthLaunchSignal = launchSignal,
                        clock = fixedClock(8, 30),
                    )
                }
            }
        }

        fun assertState(ui: HealthV5UiState, expectedPromptTag: String?) {
            composeRule.runOnIdle {
                activeUi = ui
                launchSignal += 1
            }
            composeRule.waitForIdle()
            composeRule.onAllNodes(isDialog()).assertCountEquals(0)
            assertEquals(0, healthPermissionRequests)
            assertEquals(0, notificationPermissionRequests)

            when (expectedPromptTag) {
                null -> composeRule.onNodeWithTag("today.wake.headline").assertIsDisplayed()
                "today.wake.baselineDots" -> {
                    // First-week progress is now inside the scorecard, under the headline.
                    val headline = composeRule.onNodeWithTag("today.wake.headline").assertIsDisplayed()
                    val progress = composeRule.onNodeWithTag(expectedPromptTag).assertIsDisplayed()
                    assertTrue(
                        "Baseline progress must follow the verdict",
                        progress.fetchSemanticsNode().boundsInRoot.top >= headline.fetchSemanticsNode().boundsInRoot.bottom,
                    )
                }
                "today.banner.offline" -> {
                    // Connection status sits between the title and scorecard, outside the timeline.
                    val status = composeRule.onNodeWithTag(expectedPromptTag).assertIsDisplayed()
                        .fetchSemanticsNode().boundsInRoot
                    val title = composeRule.onNodeWithTag("today.title").assertIsDisplayed()
                    val hero = composeRule.onNodeWithTag("today.hero.expanded").assertIsDisplayed()
                    assertTrue(status.top >= title.fetchSemanticsNode().boundsInRoot.bottom)
                    assertTrue(status.bottom <= hero.fetchSemanticsNode().boundsInRoot.top)
                }
                else -> composeRule.assertPromptBelowScorecard(expectedPromptTag)
            }
        }

        assertState(normalMorning, null)
        assertState(firstWeek, "today.wake.baselineDots")
        assertState(missingPermission, "today.banner.permission")
        assertState(reminderMorning, "today.reminderPrompt")
        assertState(offline, "today.banner.offline")
        assertState(unlinkedEmpty, "today.banner.empty")
        assertState(conflict, "today.conflictStop")
        assertState(travel, "today.travelBanner")
    }

    @Test
    fun c36_loadFailedStateRendersInlineWithoutLaunchDialog() {
        val brokenStore = isolatedStore(seedGym = false, corruptFile = true)
        assertTrue("Expected corrupt log file to set store.loadFailed", brokenStore.loadFailed)
        val liveAccess = isolatedLiveAccess()
        var healthPermissionRequests = 0
        var notificationPermissionRequests = 0

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(
                    store = brokenStore,
                    liveAccess = liveAccess,
                    onRequestHealthPermissions = { _, onResult ->
                        healthPermissionRequests += 1
                        onResult(false)
                    },
                    onRequestNotificationPermission = { onResult ->
                        notificationPermissionRequests += 1
                        onResult(false)
                    },
                    useApplicationHealthSession = false,
                    clock = fixedClock(8, 30),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(0, healthPermissionRequests)
        assertEquals(0, notificationPermissionRequests)
        composeRule.onNodeWithTag("retryLoadLog").assertIsDisplayed()
    }

    @Test
    fun c36_eveningModeSuppressesReminderPrompt() {
        clearMorningReminderPrefs()
        val store = isolatedStore(seedGym = true)
        val liveAccess = isolatedLiveAccess()
        val eveningWithReminderFlag = HealthV5DebugFixtures.previewUiState(
            scenario = HealthV5DebugScenario.Evening,
            date = referenceDate,
        ).copy(
            dayPhase = DayPhase.Evening,
            reminderPrompt = ReminderPromptState(visible = true, enabled = false, backupTime = "7:00 AM"),
        )

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(
                    store = store,
                    liveAccess = liveAccess,
                    launchTab = AppTab.Today,
                    useApplicationHealthSession = false,
                    initialHealthUi = eveningWithReminderFlag,
                    healthLaunchSignal = 1,
                    clock = fixedClock(20, 30),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
        composeRule.onAllNodesWithTag("today.reminderPrompt").assertCountEquals(0)
    }

    @Test
    fun c36_permissionsAndHealthSettingsFireOnlyOnExplicitUserTap() {
        clearMorningReminderPrefs()
        val store = isolatedStore(seedGym = true)
        val liveAccess = isolatedLiveAccess()
        var notificationPermissionRequests = 0
        var healthPermissionRequests = 0

        val permissionAndReminderUi = HealthV5DebugFixtures.previewUiState(
            scenario = HealthV5DebugScenario.Permission,
            date = referenceDate,
        ).copy(
            dayPhase = DayPhase.Morning,
            reminderPrompt = ReminderPromptState(visible = true, enabled = false, backupTime = "7:00 AM"),
        )

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(
                    store = store,
                    liveAccess = liveAccess,
                    onRequestHealthPermissions = { _, onResult ->
                        healthPermissionRequests += 1
                        onResult(false)
                    },
                    onRequestNotificationPermission = { onResult ->
                        notificationPermissionRequests += 1
                        onResult(true)
                    },
                    launchTab = AppTab.Today,
                    useApplicationHealthSession = false,
                    initialHealthUi = permissionAndReminderUi,
                    healthLaunchSignal = 1,
                    clock = fixedClock(8, 30),
                )
            }
        }

        // At launch: zero permission requests, zero dialogs, Health Connect settings NOT open
        composeRule.waitForIdle()
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(0, notificationPermissionRequests)
        assertEquals(0, healthPermissionRequests)
        composeRule.onAllNodesWithTag("closeHealth").assertCountEquals(0)

        // Explicit tap on "Enable reminder" fires notification permission callback
        composeRule.onNodeWithTag("today.enableReminder").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Expected notification permission to fire strictly after tapping today.enableReminder",
            1,
            notificationPermissionRequests,
        )
        assertEquals(0, healthPermissionRequests)

        // Explicit tap on "Grant read" opens Health Connect settings sheet (never auto-opened)
        composeRule.onNodeWithTag("today.banner.permission.action").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("closeHealth").assertIsDisplayed()
    }
}

// Scrolling a prompt into view can collapse the sticky scorecard. Compare both
// bounds in the same settled layout.
internal fun ComposeTestRule.assertPromptBelowScorecard(tag: String) {
    onNodeWithTag("today.wake.headline").assertIsDisplayed()
    val prompt = onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
    val hero = onNode(hasTestTag("today.hero.expanded") or hasTestTag("today.hero.compact"))
        .assertIsDisplayed().fetchSemanticsNode()
    val top = prompt.fetchSemanticsNode().boundsInRoot.top
    assertTrue(
        "$tag top ($top) overlaps the scorecard (${hero.boundsInRoot})",
        top >= hero.boundsInRoot.bottom - 1f,
    )
}

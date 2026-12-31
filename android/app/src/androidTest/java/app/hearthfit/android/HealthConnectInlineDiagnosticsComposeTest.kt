package app.hearthfit.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthPage
import app.hearthfit.android.ui.health.HealthV5DebugFixtures
import app.hearthfit.android.ui.health.HealthV5DebugScenario
import app.hearthfit.android.ui.health.HealthV5Screen
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.TrendPoint
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.Gym
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import app.hearthfit.core.formatHealthConnectFailure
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
 * Compose UI instrumented tests verifying all 5 Health Connect diagnostic failure kinds render
 * inline on Today (strictly below `today.wakeVerdict`, zero launch dialogs — §14 Criterion 36)
 * and on Health Overview & Detail screens (preserving §14 Criterion 35 latest-reading fallback).
 */
@RunWith(AndroidJUnit4::class)
class HealthConnectInlineDiagnosticsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val referenceDate: LocalDate = LocalDate.of(2028, 1, 10)
    private val sdnnKey = HrvKey("watch", HrvMethod.SDNN)

    private fun fixedMorningClock(): Clock {
        val zone = ZoneId.systemDefault()
        val instant = referenceDate.atTime(LocalTime.of(8, 30)).atZone(zone).toInstant()
        return Clock.fixed(instant, zone)
    }

    private fun seededStore(): WorkoutStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "hc-inline-diag-tests").apply { mkdirs() }
        val file = File(dir, "store-${UUID.randomUUID()}.json")
        return WorkoutStore(
            file = LocalLog(file),
            healthClient = null,
            restActivityClient = DisabledRestActivityClient(),
            restAlertClient = null,
        ).apply {
            finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            )
        }
    }

    private fun isolatedLiveAccess(): LiveAccess {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return LiveAccess(context, account = "hc-diag-${UUID.randomUUID()}")
    }

    private fun diagnosticsCases(): List<Pair<HealthConnectDiagnostics, String>> = listOf(
        HealthConnectDiagnostics(
            availability = HealthConnectAvailability.NotInstalled,
            failureKind = HealthConnectFailureKind.NotInstalled,
            inlineReason = formatHealthConnectFailure(HealthConnectFailureKind.NotInstalled),
        ) to "not installed",
        HealthConnectDiagnostics(
            availability = HealthConnectAvailability.UpdateRequired,
            failureKind = HealthConnectFailureKind.UpdateRequired,
            inlineReason = formatHealthConnectFailure(HealthConnectFailureKind.UpdateRequired),
        ) to "update required",
        HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            missingPermissionLabels = listOf("Sleep", "HRV (RMSSD)"),
            failureKind = HealthConnectFailureKind.PermissionMissing,
            inlineReason = formatHealthConnectFailure(
                HealthConnectFailureKind.PermissionMissing,
                missingLabels = listOf("Sleep", "HRV (RMSSD)"),
            ),
        ) to "Sleep, HRV (RMSSD)",
        HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            historyPermissionMissing = true,
            failureKind = HealthConnectFailureKind.HistoryPermissionMissing,
            inlineReason = formatHealthConnectFailure(HealthConnectFailureKind.HistoryPermissionMissing),
        ) to "last 30 days",
        HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            failureKind = HealthConnectFailureKind.ReadError,
            failureDetail = "Health Connect read failed (SecurityException): Read not permitted",
            inlineReason = "Health Connect read failed (SecurityException): Read not permitted",
        ) to "SecurityException",
    )

    @Test
    fun allFiveDiagnosticsRenderInlineBelowWakeVerdictOnTodayWithZeroLaunchDialogs() {
        val store = seededStore()
        val liveAccess = isolatedLiveAccess()
        val baseUi = HealthV5DebugFixtures.previewUiState(
            scenario = HealthV5DebugScenario.Normal,
            date = referenceDate,
        )
        var currentUi by mutableStateOf(baseUi)
        var launchSignal by mutableStateOf(1)

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                RootView(
                    store = store,
                    liveAccess = liveAccess,
                    launchTab = AppTab.Today,
                    useApplicationHealthSession = false,
                    initialHealthUi = currentUi,
                    healthLaunchSignal = launchSignal,
                    clock = fixedMorningClock(),
                )
            }
        }

        for ((diag, expectedSnippet) in diagnosticsCases()) {
            composeRule.runOnIdle {
                currentUi = baseUi.copy(healthConnectDiagnostics = diag)
                launchSignal += 1
            }
            composeRule.waitForIdle()

            // C36: Zero dialogs/modals at launch
            composeRule.onAllNodes(isDialog()).assertCountEquals(0)

            val banner = composeRule.onNodeWithTag("today.banner.healthConnect")
            runCatching { banner.performScrollTo() }
            composeRule.waitForIdle()
            banner.assertIsDisplayed()

            composeRule.onAllNodesWithText(expectedSnippet, substring = true, ignoreCase = true)
                .onFirst()
                .assertIsDisplayed()

            val verdictBottom = composeRule.onNodeWithTag("today.wakeVerdict")
                .fetchSemanticsNode().boundsInRoot.bottom
            val bannerTop = banner.fetchSemanticsNode().boundsInRoot.top
            assertTrue(
                "Expected today.banner.healthConnect ($bannerTop) >= today.wakeVerdict bottom ($verdictBottom) for ${diag.failureKind}",
                bannerTop >= verdictBottom - 1f,
            )
        }
    }

    @Test
    fun allFiveDiagnosticsRenderInlineOnHealthOverviewAndDetailsWhilePreservingC35() {
        val yesterdayDay = VaultTrendDay(
            readiness = 79,
            sleepMinutes = 445,
            strain = 74.2,
            hrv = mapOf(sdnnKey to 62),
            restingBpm = 52,
            steps = 8400,
            distanceKm = 6.1,
            activeKcal = 520,
        )
        val baseFallbackState = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    sleep = emptyList(),
                    hrvMs = emptyMap(),
                    restingBpm = null,
                    readinessKey = sdnnKey,
                    components = VaultReadinessComponents(),
                ),
            ),
            scoreDate = referenceDate,
            trendPoints = listOf(
                TrendPoint(date = referenceDate.minusDays(1), day = yesterdayDay),
                TrendPoint(date = referenceDate, day = null),
            ),
            vaultConnected = true,
        )

        val emptyNoReadingState = HealthV5UiState(
            core = HealthViewState(),
            scoreDate = referenceDate,
            trendPoints = emptyList(),
            vaultConnected = false,
        )

        var currentState by mutableStateOf(emptyNoReadingState)
        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                HealthV5Screen(
                    state = currentState,
                    onUiChange = { currentState = it },
                    onCoreChange = { transform ->
                        currentState = currentState.copy(core = transform(currentState.core))
                    },
                    onPermissions = {},
                )
            }
        }

        for ((diag, expectedSnippet) in diagnosticsCases()) {
            // 1. Health Overview inline banner for all 5 failure kinds
            composeRule.runOnIdle {
                currentState = emptyNoReadingState.copy(
                    core = emptyNoReadingState.core.navigate(HealthPage.Overview),
                    healthConnectDiagnostics = diag,
                )
            }
            composeRule.waitForIdle()
            composeRule.onAllNodes(isDialog()).assertCountEquals(0)
            composeRule.onNodeWithTag("health.banner.healthConnect").assertIsDisplayed()
            composeRule.onAllNodesWithText(expectedSnippet, substring = true, ignoreCase = true)
                .onFirst()
                .assertIsDisplayed()

            // 2. Readiness Detail (no reading -> "—") renders exact failureReason for all 5 kinds
            composeRule.runOnIdle {
                currentState = currentState.copy(core = currentState.core.navigate(HealthPage.Readiness))
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("health.detail.failureReason").performScrollTo().assertIsDisplayed()
            composeRule.onAllNodesWithText(expectedSnippet, substring = true, ignoreCase = true)
                .onFirst()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("health.readinessValue").assertTextEquals("—")
        }

        // 3. C35 preservation: alongside yesterday's completed reading (79, "Yesterday"),
        // HistoryPermissionMissing and ReadError still show health.detail.failureReason!
        val c35FallbackCases = diagnosticsCases().filter { (diag, _) ->
            diag.failureKind == HealthConnectFailureKind.HistoryPermissionMissing ||
                diag.failureKind == HealthConnectFailureKind.ReadError
        }
        for ((diag, expectedSnippet) in c35FallbackCases) {
            composeRule.runOnIdle {
                currentState = baseFallbackState.copy(
                    core = baseFallbackState.core.navigate(HealthPage.Readiness),
                    healthConnectDiagnostics = diag,
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("health.detail.failureReason").performScrollTo().assertIsDisplayed()
            composeRule.onAllNodesWithText(expectedSnippet, substring = true, ignoreCase = true)
                .onFirst()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("health.readiness.dateLabel").assertTextEquals("Yesterday")
            composeRule.onNodeWithTag("health.readinessValue").assertTextEquals("79")
        }
    }
}

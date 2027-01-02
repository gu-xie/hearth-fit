package app.hearthfit.android

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.platform.HealthConnectFeatureSupport
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.ui.AppActions
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.settings.ACTION_MANAGE_HEALTH_PERMISSIONS
import app.hearthfit.android.ui.settings.HealthConnectAccessCardState
import app.hearthfit.android.ui.settings.HealthSettingsSheet
import app.hearthfit.android.ui.settings.buildHealthConnectPermissionsIntent
import app.hearthfit.android.ui.settings.resolveHealthConnectAccessCardState
import app.hearthfit.android.ui.settings.summarizeHealthConnectPermissions
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.LocalLog
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.WorkoutStore
import app.hearthfit.core.formatHealthConnectFailure
import app.hearthfit.core.formatMissingPermissionReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/**
 * Robolectric + Compose UI tests for Issue #85:
 * - All requested permissions granted -> ask card and partial row are hidden; exact M of M shown.
 * - Partial permissions granted -> compact "N of M allowed" row + Review action opening Health
 *   Connect permissions screen; full ask card is not shown.
 * - None granted -> full ask card shown; "Not now" hides it until Health settings is reopened.
 * - Never shown on Today.
 * - Granting/revoking permissions in system Health Connect and resuming updates within 1 s with
 *   no restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HealthConnectAccessCardRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /**
     * Exact Pixel-like requested permission set (24 permissions: 21 core + skin temp + history +
     * background; excludes foreground-only READ_EXERCISE_ROUTES and unsupported READ_ACTIVITY_INTENSITY).
     */
    private val pixelFeatureSupport = HealthConnectFeatureSupport(
        skinTemperature = true,
        history = true,
        background = true,
        activityIntensity = false,
    )
    private val pixelRequestedPermissions: Set<String> =
        HealthConnectReadSet.bulkRequestPermissions(pixelFeatureSupport)

    private class ControllableLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-mdpi")
    fun syncPixel() = renderSync("pixel", 412, 915)

    @Test @Config(qualifiers = "w360dp-h780dp-mdpi")
    fun syncFolded() = renderSync("duo-folded", 360, 780)

    @Test @Config(qualifiers = "w720dp-h960dp-mdpi")
    fun syncUnfolded() = renderSync("duo-unfolded", 720, 960)

    private fun renderSync(device: String, width: Int, height: Int) {
        val client = FakeHealthConnectClient(requested = pixelRequestedPermissions,
            granted = pixelRequestedPermissions - HealthConnectReadSet.READ_RESTING_HEART_RATE)
        renderSyncStates(composeRule, newStore(client), stubAppActions(), device, width, height)
    }

    private class FakeHealthConnectClient(
        var availability: HealthConnectAvailability = HealthConnectAvailability.Available,
        var requested: Set<String>,
        var granted: Set<String> = emptySet(),
    ) : WorkoutHealthClient {
        var inspectCount: Int = 0
            private set

        override val available: Boolean
            get() = availability == HealthConnectAvailability.Available

        override fun sdkAvailability(): HealthConnectAvailability = availability

        override suspend fun inspectDiagnostics(includeMetrics: Boolean): HealthConnectDiagnostics {
            inspectCount += 1
            if (availability != HealthConnectAvailability.Available) {
                val kind = when (availability) {
                    HealthConnectAvailability.UpdateRequired -> HealthConnectFailureKind.UpdateRequired
                    HealthConnectAvailability.NotInstalled -> HealthConnectFailureKind.NotInstalled
                    HealthConnectAvailability.Error -> HealthConnectFailureKind.ReadError
                    HealthConnectAvailability.Available -> null
                }
                return HealthConnectDiagnostics(
                    availability = availability,
                    failureKind = kind,
                    inlineReason = kind?.let { formatHealthConnectFailure(it) },
                )
            }
            val missingAll = requested.filter { it !in granted }
            val missingData = missingAll.filter {
                it != HealthConnectReadSet.READ_HEALTH_DATA_HISTORY &&
                    it != HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND
            }
            val historyMissing = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in requested &&
                HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
            val (failureKind, inlineReason) = when {
                missingData.isNotEmpty() -> HealthConnectFailureKind.PermissionMissing to
                    formatMissingPermissionReason(missingData.map(HealthConnectReadSet::displayName))
                historyMissing -> HealthConnectFailureKind.HistoryPermissionMissing to
                    formatHealthConnectFailure(HealthConnectFailureKind.HistoryPermissionMissing)
                else -> null to null
            }
            return HealthConnectDiagnostics(
                availability = HealthConnectAvailability.Available,
                grantedPermissions = granted,
                requestedPermissions = requested,
                missingPermissionLabels = missingAll.map(HealthConnectReadSet::displayName),
                historyPermissionMissing = historyMissing,
                failureKind = failureKind,
                inlineReason = inlineReason,
            )
        }

        override suspend fun workoutReadPrompt(): WorkoutReadPrompt =
            if (HealthConnectReadSet.READ_EXERCISE in granted) {
                WorkoutReadPrompt.unnecessary
            } else {
                WorkoutReadPrompt.needed
            }

        override suspend fun authorize(includeMetrics: Boolean) = Unit

        override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> = emptyList()

        override suspend fun readTypeSummaries() = HealthConnectReadSet.SHIP_LIST_TYPES.mapIndexed { i, type ->
            app.hearthfit.core.HealthConnectTypeSummary(type.typeKey, type.displayName, type.permission,
                type.permission in granted, type.recordClass != null, if (type.typeKey == "distance") 0 else 1204 + i * 36,
                lastDate = LocalDate.now(), status = app.hearthfit.core.HealthConnectTypeStatus.Granted)
        }
    }

    private fun newStore(client: WorkoutHealthClient): WorkoutStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "hc-card-robolectric").apply { mkdirs() }
        val file = File(dir, "store-${UUID.randomUUID()}.json")
        return WorkoutStore(
            file = LocalLog(file),
            healthClient = client,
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

    private fun stubAppActions(): AppActions = object : AppActions {
        override val guideVisible: Boolean = false
        override fun selectTab(tab: AppTab) = Unit
        override fun openGuide(request: GuideRequest) = Unit
        override fun openLiveCoach(request: LiveCoachRequest) = Unit
        override fun openSettings() = Unit
        override fun openHealthSettings() = Unit
        override fun openLiveSettings() = Unit
        override fun openVaultAccount() = Unit
        override fun startGoogleSignIn() = Unit
        override fun requestHealthPermissions(includeMetrics: Boolean, onResult: (Boolean) -> Unit) =
            onResult(false)
        override fun requestNotificationPermission(onResult: (Boolean) -> Unit) = onResult(false)
        override fun exportJsonBackup() = Unit
        override fun exportCsvSets() = Unit
        override fun pickImportJson(onBytes: (ByteArray) -> Unit) = Unit
        override fun shareText(title: String, text: String) = Unit
        override fun guideFor(exercise: Exercise): MovementGuide? = null
    }

    private fun settleUi() {
        composeRule.waitForIdle()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.tapAction(): androidx.compose.ui.test.SemanticsNodeInteraction =
        assertIsDisplayed()
            .assertIsEnabled()
            .assertHasClickAction()
            .performClick()

    @Test
    fun purePermissionSummaryAndCardStateMatchExactRequestedSet() {
        assertEquals(24, pixelRequestedPermissions.size)
        assertFalse(HealthConnectReadSet.READ_EXERCISE_ROUTES in pixelRequestedPermissions)
        assertFalse(HealthConnectReadSet.READ_ACTIVITY_INTENSITY in pixelRequestedPermissions)

        // All 24 requested granted -> Hidden (even though ALL_26_READ_PERMISSIONS has 26)
        val allDiag = HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = pixelRequestedPermissions,
            requestedPermissions = pixelRequestedPermissions,
        )
        val allSummary = summarizeHealthConnectPermissions(allDiag)
        assertEquals(24, allSummary.grantedCount)
        assertEquals(24, allSummary.requestedCount)
        assertEquals(0, allSummary.missingCount)
        assertTrue(allSummary.allGranted)
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = true, diagnostics = allDiag, askCardDismissed = false),
        )

        // Extra unrequested permission (READ_EXERCISE_ROUTES) must not inflate N past M or flip 0-of-M to partial
        val extraRouteWithAll = allDiag.copy(
            grantedPermissions = pixelRequestedPermissions + HealthConnectReadSet.READ_EXERCISE_ROUTES,
        )
        assertEquals(24, summarizeHealthConnectPermissions(extraRouteWithAll).grantedCount)
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = true, diagnostics = extraRouteWithAll, askCardDismissed = false),
        )
        val onlyUnrequestedRoute = HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = setOf(HealthConnectReadSet.READ_EXERCISE_ROUTES),
            requestedPermissions = pixelRequestedPermissions,
        )
        assertEquals(0, summarizeHealthConnectPermissions(onlyUnrequestedRoute).grantedCount)
        assertEquals(
            HealthConnectAccessCardState.FullAskCard,
            resolveHealthConnectAccessCardState(available = true, diagnostics = onlyUnrequestedRoute, askCardDismissed = false),
        )

        // Partial (22 of 24, missing History + Background) -> PartialRow(22, 24)
        val missingHistoryAndBg = pixelRequestedPermissions - setOf(
            HealthConnectReadSet.READ_HEALTH_DATA_HISTORY,
            HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND,
        )
        val partialDiag = HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = missingHistoryAndBg,
            requestedPermissions = pixelRequestedPermissions,
        )
        assertEquals(
            HealthConnectAccessCardState.PartialRow(grantedCount = 22, requestedCount = 24),
            resolveHealthConnectAccessCardState(available = true, diagnostics = partialDiag, askCardDismissed = false),
        )

        // None granted -> FullAskCard unless dismissed via "Not now"
        val noneDiag = HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = emptySet(),
            requestedPermissions = pixelRequestedPermissions,
        )
        assertEquals(
            HealthConnectAccessCardState.FullAskCard,
            resolveHealthConnectAccessCardState(available = true, diagnostics = noneDiag, askCardDismissed = false),
        )
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = true, diagnostics = noneDiag, askCardDismissed = true),
        )

        // Device without optional features (21 requested) -> 21 of 21 is Hidden
        val minimalRequested = HealthConnectReadSet.bulkRequestPermissions(HealthConnectFeatureSupport())
        assertEquals(21, minimalRequested.size)
        val minimalAllDiag = HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = minimalRequested,
            requestedPermissions = minimalRequested,
        )
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = true, diagnostics = minimalAllDiag, askCardDismissed = false),
        )

        // Uninspected (empty requested) or unavailable -> Hidden
        val uninspected = HealthConnectDiagnostics(availability = HealthConnectAvailability.Available)
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = true, diagnostics = uninspected, askCardDismissed = false),
        )
        assertEquals(
            HealthConnectAccessCardState.Hidden,
            resolveHealthConnectAccessCardState(available = false, diagnostics = noneDiag, askCardDismissed = false),
        )
    }

    @Test
    fun permissionsIntentUsesManageHealthPermissionsOnApi34PlusAndSettingsBelow() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val api35Intent = buildHealthConnectPermissionsIntent(context, sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertEquals(ACTION_MANAGE_HEALTH_PERMISSIONS, api35Intent.action)
        assertEquals(context.packageName, api35Intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME))

        val api33Intent = buildHealthConnectPermissionsIntent(context, sdkInt = Build.VERSION_CODES.TIRAMISU)
        assertEquals(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS, api33Intent.action)
    }

    @Test
    fun allGrantedHidesAskCardAndShowsExactMOfMCount() {
        val client = FakeHealthConnectClient(
            requested = pixelRequestedPermissions,
            granted = pixelRequestedPermissions,
        )
        val store = newStore(client)
        val lifecycleOwner = ControllableLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalWorkoutStore provides store,
                    LocalAppActions provides stubAppActions(),
                    LocalLifecycleOwner provides lifecycleOwner,
                ) {
                    HealthSettingsSheet(onDismiss = {})
                }
            }
        }
        settleUi()

        assertTrue("Expected getGrantedPermissions/inspectDiagnostics to run on resume", client.inspectCount >= 1)
        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleTitle").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleContinue").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleNotNow").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsPartialRow").assertDoesNotExist()

        composeRule.onNodeWithTag("healthPermissionsSummary")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsSummaryCount")
            .assertTextEquals("24 of 24 allowed")
        composeRule.onNodeWithTag("healthGrantPermissions").assertDoesNotExist()
    }

    @Test
    fun partialGrantedShowsCompactRowWithCountAndReviewOpensHealthConnectPermissions() {
        val partialGranted = pixelRequestedPermissions.take(18).toSet()
        val client = FakeHealthConnectClient(
            requested = pixelRequestedPermissions,
            granted = partialGranted,
        )
        val store = newStore(client)
        val lifecycleOwner = ControllableLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalWorkoutStore provides store,
                    LocalAppActions provides stubAppActions(),
                    LocalLifecycleOwner provides lifecycleOwner,
                ) {
                    HealthSettingsSheet(onDismiss = {})
                }
            }
        }
        settleUi()

        // Full ask card must NOT be shown
        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleTitle").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleContinue").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleNotNow").assertDoesNotExist()

        // Compact row shows exact "N of M allowed" + Review action
        composeRule.onNodeWithTag("healthPermissionsPartialRow").assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsPartialCount")
            .assertIsDisplayed()
            .assertTextEquals("18 of 24 allowed")
        composeRule.onNodeWithTag("healthPermissionsPartialReview")
            .tapAction()
        settleUi()

        val startedIntent = shadowOf(composeRule.activity).nextStartedActivity
        assertNotNull("Expected Review to launch the Health Connect permissions screen", startedIntent)
        assertEquals(ACTION_MANAGE_HEALTH_PERMISSIONS, startedIntent.action)
        assertEquals(
            composeRule.activity.packageName,
            startedIntent.getStringExtra(Intent.EXTRA_PACKAGE_NAME),
        )
    }

    @Test
    fun noneGrantedShowsAskCardAndNotNowHidesItUntilHealthSettingsReopened() {
        val client = FakeHealthConnectClient(
            requested = pixelRequestedPermissions,
            granted = emptySet(),
        )
        val store = newStore(client)
        val lifecycleOwner = ControllableLifecycleOwner(Lifecycle.State.RESUMED)
        var showSheet by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalWorkoutStore provides store,
                    LocalAppActions provides stubAppActions(),
                    LocalLifecycleOwner provides lifecycleOwner,
                ) {
                    if (showSheet) {
                        HealthSettingsSheet(onDismiss = { dismissCount += 1 })
                    } else {
                        Text("Closed", modifier = Modifier.testTag("sheetClosed"))
                    }
                }
            }
        }
        settleUi()

        // Initial open with 0 granted -> full ask card shown
        composeRule.onNodeWithTag("healthRationaleCard").assertIsDisplayed()
        composeRule.onNodeWithTag("healthRationaleTitle")
            .assertIsDisplayed()
            .assertTextEquals("Let Hearth Fit read your health data.")
        composeRule.onNodeWithTag("healthRationaleContinue").assertIsDisplayed()
        composeRule.onNodeWithTag("healthRationaleNotNow").assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsPartialRow").assertDoesNotExist()

        // Tap "Not now" -> hides ask card while staying on Health settings
        composeRule.onNodeWithTag("healthRationaleNotNow").tapAction()
        settleUi()
        assertEquals("Not now must hide the ask card without closing Health settings", 0, dismissCount)
        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthRationaleTitle").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsSummary").performScrollTo().assertIsDisplayed()

        // Close and reopen Health settings -> ask card appears again
        composeRule.runOnIdle { showSheet = false }
        settleUi()
        composeRule.onNodeWithTag("sheetClosed").assertIsDisplayed()
        composeRule.runOnIdle { showSheet = true }
        settleUi()

        composeRule.onNodeWithTag("healthRationaleCard").assertIsDisplayed()
        composeRule.onNodeWithTag("healthRationaleTitle").assertIsDisplayed()
    }

    @Test
    fun returningFromSystemHealthConnectUpdatesCardStateWithinOneSecondWithoutRestart() {
        val client = FakeHealthConnectClient(
            requested = pixelRequestedPermissions,
            granted = emptySet(),
        )
        val store = newStore(client)
        val lifecycleOwner = ControllableLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalWorkoutStore provides store,
                    LocalAppActions provides stubAppActions(),
                    LocalLifecycleOwner provides lifecycleOwner,
                ) {
                    HealthSettingsSheet(onDismiss = {})
                }
            }
        }
        settleUi()

        // Start: none granted -> full ask card
        composeRule.onNodeWithTag("healthRationaleCard").assertIsDisplayed()
        val initialInspectCount = client.inspectCount

        // 1. User leaves for system Health Connect app, grants 18 of 24, returns (same Activity, no restart)
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.CREATED)
        }
        client.granted = pixelRequestedPermissions.take(18).toSet()
        val partialStartMs = System.nanoTime() / 1_000_000L
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.RESUMED)
        }
        settleUi()
        val partialElapsedMs = (System.nanoTime() / 1_000_000L) - partialStartMs

        assertTrue(
            "Expected resume to re-query getGrantedPermissions()",
            client.inspectCount > initialInspectCount,
        )
        assertTrue(
            "Expected card update within 1000 ms after resume, took ${partialElapsedMs} ms",
            partialElapsedMs < 1_000L,
        )
        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsPartialRow").assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsPartialCount")
            .assertTextEquals("18 of 24 allowed")

        // 2. User taps Review, grants remaining 6 permissions in system Health Connect, returns
        composeRule.onNodeWithTag("healthPermissionsPartialReview").tapAction()
        settleUi()
        val reviewIntent = shadowOf(composeRule.activity).nextStartedActivity
        assertNotNull(reviewIntent)
        assertEquals(ACTION_MANAGE_HEALTH_PERMISSIONS, reviewIntent.action)

        val beforeFullInspectCount = client.inspectCount
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.CREATED)
        }
        client.granted = pixelRequestedPermissions
        val fullStartMs = System.nanoTime() / 1_000_000L
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.RESUMED)
        }
        settleUi()
        val fullElapsedMs = (System.nanoTime() / 1_000_000L) - fullStartMs

        assertTrue(client.inspectCount > beforeFullInspectCount)
        assertTrue(
            "Expected card hide within 1000 ms after full grant resume, took ${fullElapsedMs} ms",
            fullElapsedMs < 1_000L,
        )
        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsPartialRow").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsSummary").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsSummaryCount").assertTextEquals("24 of 24 allowed")

        // 3. User revokes 2 permissions in system Health Connect and returns -> compact partial row appears
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.CREATED)
        }
        client.granted = pixelRequestedPermissions.take(22).toSet()
        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.State.RESUMED)
        }
        settleUi()

        composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
        composeRule.onNodeWithTag("healthPermissionsPartialRow").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("healthPermissionsPartialCount")
            .assertTextEquals("22 of 24 allowed")
    }

    @Test
    fun askCardIsNeverShownOnTodayAcrossNonePartialAndAllGrantedStates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val client = FakeHealthConnectClient(
            requested = pixelRequestedPermissions,
            granted = emptySet(),
        )
        val store = newStore(client)
        val liveAccess = LiveAccess(context, account = "hc-today-${UUID.randomUUID()}")
        val lifecycleOwner = ControllableLifecycleOwner(Lifecycle.State.RESUMED)
        val zone = ZoneId.systemDefault()
        val fixedClock = Clock.fixed(
            LocalDate.of(2028, 1, 10).atTime(LocalTime.of(8, 30)).atZone(zone).toInstant(),
            zone,
        )

        composeRule.setContent {
            HearthFitTheme(darkTheme = true) {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    RootView(
                        store = store,
                        liveAccess = liveAccess,
                        launchTab = AppTab.Today,
                        useApplicationHealthSession = false,
                        clock = fixedClock,
                    )
                }
            }
        }

        val permissionSnapshots = listOf(
            emptySet(),
            pixelRequestedPermissions.take(12).toSet(),
            pixelRequestedPermissions,
        )
        for (snapshot in permissionSnapshots) {
            composeRule.runOnIdle {
                lifecycleOwner.moveTo(Lifecycle.State.CREATED)
            }
            client.granted = snapshot
            composeRule.runOnIdle {
                lifecycleOwner.moveTo(Lifecycle.State.RESUMED)
            }
            settleUi()

            composeRule.onNodeWithTag("today.title").assertIsDisplayed()
            composeRule.onNodeWithTag("healthRationaleCard").assertDoesNotExist()
            composeRule.onNodeWithTag("healthRationaleTitle").assertDoesNotExist()
            composeRule.onNodeWithTag("healthRationaleContinue").assertDoesNotExist()
            composeRule.onNodeWithTag("healthRationaleNotNow").assertDoesNotExist()
            composeRule.onNodeWithTag("healthPermissionsPartialRow").assertDoesNotExist()
            assertEquals(
                0,
                composeRule.onAllNodesWithText("Let Hearth Fit read your health data.", substring = true)
                    .fetchSemanticsNodes().size,
            )
        }
    }
}

package app.hearthfit.android

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Isolated end-to-end Compose UI tests for Hearth Fit Android.
 *
 * Each test launches [MainActivity] with a fresh UUID [HearthFitApplication.EXTRA_UI_TEST_STORE]
 * and [HearthFitApplication.EXTRA_TEST_LIVE_ACTIVITY] = `"disabled"` so tests share zero state
 * and remain deterministic on software-rendered emulators.
 */
@RunWith(AndroidJUnit4::class)
class HearthFitInstrumentedTests {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @After
    fun restoreClockAutoAdvance() {
        composeRule.mainClock.autoAdvance = true
    }

    /**
     * Bodyweight onboarding -> Today -> Active Workout logging & rest timer controls ->
     * early completion -> Recap summary -> Week, Muscles, and Journal verification.
     */
    @Test
    fun testSetupBodyweightAndCompleteWorkout() {
        launchApp().use {
            // Welcome screen -> bodyweight setup
            finishSetup("Bodyweight")

            // Today screen shows planned lifts and primary controls
            waitForTag("today.startWorkout").assertIsDisplayed()
            waitForTag("today.guide").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.pushUp"))

            // Switch to manual clock before entering Active Workout so vsync video polling
            // and the live rest progress bar cannot stall Compose idleness on emulators.
            composeRule.mainClock.autoAdvance = false
            tapTag("today.startWorkout")

            // Active Workout renders with progress and Log set action
            waitForTag("active.logSet").assertIsDisplayed()
            waitForTagWithText("sessionProgress", "0 of ")
            scrollAndAssertDisplayed(waitForTag("active.end"))

            // Log first set -> rest countdown banner & controls appear
            tapTag("active.logSet")
            waitForTagWithText("sessionProgress", "1 of ")
            waitForTag("restingBanner").assertIsDisplayed()
            waitForTag("active.restTime").assertIsDisplayed()
            waitForTag("active.restMinus15").assertIsDisplayed()
            waitForTag("active.restPlus15").assertIsDisplayed()
            waitForTag("active.restSkip").assertIsDisplayed()

            // Extend rest by +15s, then skip rest cleanly
            tapTag("active.restPlus15")
            waitForTag("active.restTime").assertIsDisplayed()
            tapTag("active.restSkip")
            waitUntilTagGone("restingBanner")

            // Log second set -> skip rest -> finish early via confirmation dialog
            tapTag("active.logSet")
            waitForTagWithText("sessionProgress", "2 of ")
            waitForTag("restingBanner").assertIsDisplayed()
            tapTag("active.restSkip")
            waitUntilTagGone("restingBanner")

            tapTag("active.end")
            tapTag("active.confirmSave")

            // Recap summary renders and dismisses back to Today
            waitForTag("summary.done").assertIsDisplayed()
            waitForText("Workout saved").assertIsDisplayed()
            composeRule.mainClock.autoAdvance = true

            tapTag("summary.done")
            waitUntilTagGone("summary.done")
            waitForTag("today.startWorkout").assertIsDisplayed()

            // Verify Week, Muscles, and Journal tabs render and Journal shows the saved session
            tapTag("tab.week")
            scrollAndAssertDisplayed(waitForTag("week.grid"))
            scrollAndAssertDisplayed(waitForText("Sets by group"))

            tapTag("tab.muscles")
            scrollAndAssertDisplayed(waitForTag("muscles.map"))
            scrollAndAssertDisplayed(waitForText("Muscle groups"))

            tapTag("tab.journal")
            val completedRow = waitForTagWithText("history.0", "Bodyweight")
            scrollAndAssertDisplayed(completedRow)
            completedRow.assertTextContains("2 work sets", substring = true)
        }
    }

    @Test
    fun exerciseDetailsAutoplayInlineAndRespectPauseOnReturn() {
        launchApp().use {
            finishSetup("Full gym")
            composeRule.mainClock.autoAdvance = false
            tapTag("today.exercise.benchPress")
            waitForTag("inlinePlay").assertContentDescriptionEquals("Pause demo")
            tapTag("inlinePlay")
            waitForTag("inlinePlay").assertContentDescriptionEquals("Play demo")
            tapTag("previewExercise")
            waitForTag("previewTitle").assertTextEquals("Bench press")
            tapTag("closePreview")
            waitUntilTagGone("closePreview")
            waitForTag("inlinePlay").assertContentDescriptionEquals("Play demo")
            tapTag("exercise.close")
            waitForTag("today.startWorkout").assertIsDisplayed()
        }
    }

    /**
     * Full gym setup -> Bench press barbell ramp on Today -> Movement Guide cues & playback
     * controls -> Active Workout warm-up set + rest timer -> Activity recreation persistence.
     */
    @Test
    fun testFullGymBarbellRampGuideAndRestSurvivalAcrossRecreate() {
        launchApp().use { scenario ->
            finishSetup("Full gym")

            // Bench press anchors the default Full gym workout
            waitForTag("today.startWorkout").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
            waitForText("Bench press", substring = true)

            // Pause auto-advance before opening Guide because MovementPlayer polls frames on vsync.
            composeRule.mainClock.autoAdvance = false
            tapTag("today.guide")

            // Verify Guide shows Bench press cues and interactive playback controls
            waitForTag("previewTitle").assertTextEquals("Bench press")
            scrollAndAssertDisplayed(waitForTag("previewCue"))
            scrollAndAssertDisplayed(waitForTag("playPreview"))
            scrollAndAssertDisplayed(waitForTag("speedToggle"))
            scrollAndAssertDisplayed(waitForTag("previewSeek"))
            scrollAndAssertDisplayed(waitForTag("viewAngle"))
            scrollAndAssertDisplayed(waitForTag("pathToggle"))

            // Exercise playback speed toggle and close Guide
            tapTag("speedToggle")
            waitForTagWithText("speedToggle", "0.5×")
            tapTag("closePreview")
            waitUntilTagGone("closePreview")
            waitForTag("today.startWorkout").assertIsDisplayed()

            // Start Full gym workout and verify initial barbell warm-up set
            tapTag("today.startWorkout")
            waitForTag("active.logSet").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForText("Warm-up 1 of ", substring = true))

            // Log warm-up set -> rest countdown activates; add +15s for ample recreate headroom
            tapTag("active.logSet")
            waitForTagWithText("sessionProgress", "1 of ")
            waitForTag("restingBanner").assertIsDisplayed()
            waitForTag("active.restTime").assertIsDisplayed()
            waitForTag("active.restSkip").assertIsDisplayed()
            tapTag("active.restPlus15")

            // Recreate Activity (simulates rotation / configuration change) and verify full recovery
            scenario.recreate()
            advanceFramesIfManual(500L)

            waitForTag("active.logSet").assertIsDisplayed()
            val progressAfterRecreate = waitForTagWithText("sessionProgress", "1 of ")
            scrollAndAssertDisplayed(progressAfterRecreate)
            waitForTag("active.editLastSet").assertIsDisplayed()
            waitForTag("restingBanner").assertIsDisplayed()
            waitForTag("active.restTime").assertIsDisplayed()
            waitForTag("active.restSkip").assertIsDisplayed()
        }
    }

    /**
     * Personalized 5-step onboarding wizard -> Today -> Training settings verification
     * (Exercise preferences, Live Coach, Health Connect, and Your data controls) -> close Settings.
     */
    @Test
    fun testPersonalizeSetupFlowAndSettings() {
        launchApp().use {
            // Step 1: Training profile
            waitForText("Your training profile").assertIsDisplayed()
            tapTag("setup.experience.Training regularly")
            tapTag("setup.next")

            // Step 2: Training goal & schedule
            waitForText("How do you want to train?").assertIsDisplayed()
            tapTag("setup.goal.balanced")
            tapTag("setup.days.3")
            waitForTagWithText("setup.split", "Push / Pull / Legs")
            tapTag("setup.next")

            // Step 3: Gym selection
            waitForText("Where are you lifting?").assertIsDisplayed()
            tapTag("setup.Full gym")
            tapTag("setup.next")

            // Step 4: Optional strength benchmarks
            waitForText("What have you lifted?").assertIsDisplayed()
            tapTag("setup.next")

            // Step 5: First workout plan review -> finish setup
            waitForText("Your first workout").assertIsDisplayed()
            waitForText("Finish setup").assertIsDisplayed()
            tapTag("setup.next")

            // Verify Today renders after personalized setup
            waitForTag("today.startWorkout").assertIsDisplayed()
            waitForTag("today.settings").assertIsDisplayed()

            // Open Settings and verify key sections and controls are accessible
            tapTag("today.settings")
            waitForText("Training settings").assertIsDisplayed()

            scrollAndAssertDisplayed(waitForTag("settings.preferences"))
            scrollAndAssertDisplayed(waitForTag("liveSettings"))
            scrollAndAssertDisplayed(waitForText("Your data", ignoreCase = true))
            scrollAndAssertDisplayed(waitForTag("settings.healthConnect"))
            scrollAndAssertDisplayed(waitForTag("settings.exportJson"))
            scrollAndAssertDisplayed(waitForTag("settings.exportCsv"))
            scrollAndAssertDisplayed(waitForTag("settings.importJson"))

            // Close Settings and confirm Today is visible again
            tapTag("settings.done")
            waitUntilTagGone("settings.done")
            waitForTag("today.startWorkout").assertIsDisplayed()
        }
    }

    /**
     * Bodyweight setup -> Muscles tab RecoveryMap, Core group, and Enlarged Map modal ->
     * Journal Health Connect synthetic fixture import and search filtering.
     */
    @Test
    fun testMusclesCoreRecoveryAndJournalSearch() {
        launchApp(healthMode = "fixture").use {
            finishSetup("Bodyweight")
            waitForTag("today.startWorkout").assertIsDisplayed()

            // Navigate to Muscles tab and verify RecoveryMap, Muscle groups, and Core row
            tapTag("tab.muscles")
            scrollAndAssertDisplayed(waitForTag("muscles.map"))
            scrollAndAssertDisplayed(waitForText("Muscle groups"))
            scrollAndAssertDisplayed(waitForTag("muscle.Core"))

            // Open enlarged recovery map, verify it renders, then close it
            tapTag("muscles.expand")
            waitForTag("recoveryView").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("enlargedRecoveryMap.front"))
            tapTag("enlargedRecovery.done")
            waitUntilTagGone("enlargedRecovery.done")
            scrollAndAssertDisplayed(waitForTag("muscles.map"))

            // Navigate to Journal and enable the synthetic Health Connect fixture import
            tapTag("tab.journal")
            tapTag("healthConnectButton")
            tapTag("healthImport")
            waitForTag("healthImportedCount")
            scrollAndAssertDisplayed(waitForText("3 workouts"))
            tapTag("closeHealth")
            waitUntilTagGone("closeHealth")

            // Verify Health Connect fixture workouts render cleanly in Journal
            val firstImported = waitForTagWithText("healthHistory.0", "Strength training")
            scrollAndAssertDisplayed(firstImported)
            firstImported.assertTextContains("Health Connect", substring = true)

            // Search Journal for "Running" and verify filtering works cleanly
            tapTag("journal.searchToggle")
            val searchField = waitForTag("journal.search")
            scrollAndAssertDisplayed(searchField)
            searchField.performTextInput("Running")

            val filteredRow = waitForTagWithText("healthHistory.0", "Running")
            scrollAndAssertDisplayed(filteredRow)
            composeRule.onAllNodesWithText("Cycling", substring = true).assertCountEquals(0)

            // Close search
            tapTag("journal.searchToggle")
            waitUntilTagGone("journal.search")
        }
    }

    /**
     * Verifies both forced Light and forced Dark appearance themes render Welcome and Today
     * cleanly without crashes.
     */
    @Test
    fun testLightAndDarkAppearanceRenderCleanly() {
        launchApp(appearance = "light").use {
            finishSetup("Bodyweight")

            waitForTag("today.startWorkout").assertIsDisplayed()
            waitForTag("today.guide").assertIsDisplayed()
            waitForTag("tab.today").assertIsDisplayed()
        }

        launchApp(appearance = "dark").use {
            finishSetup("Full gym")

            waitForTag("today.startWorkout").assertIsDisplayed()
            waitForTag("today.guide").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
        }
    }

    @Test
    fun pinAndReleaseUpdateWithoutLeavingToday() {
        launchApp().use {
            finishSetup("Bodyweight")
            val tag = "today.hold.pushUp"
            waitForTag(tag).assertContentDescriptionEquals("Hold Push-up")
            tapTag(tag)
            waitForTag(tag).assertContentDescriptionEquals("Release Push-up")
            tapTag(tag)
            waitForTag(tag).assertContentDescriptionEquals("Hold Push-up")
        }
    }

    @Test
    fun swapFromTodayAndDuringRest() {
        launchApp().use {
            finishSetup("Bodyweight")
            tapTag("today.swap.pushUp")
            tapTag("replace.wallPushUp")
            scrollAndAssertDisplayed(waitForTag("today.exercise.wallPushUp"))
            composeRule.mainClock.autoAdvance = false
            tapTag("today.startWorkout")
            tapTag("active.logSet")
            waitForTag("restingBanner")
            tapTag("active.swap")
            val choices = composeRule.onAllNodes(SemanticsMatcher("Active replacement") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("pickActiveLift.") == true
            })
            composeRule.waitUntil(DEFAULT_TIMEOUT_MS) {
                advanceFramesIfManual()
                choices.fetchSemanticsNodes().isNotEmpty()
            }
            val choice = choices.onFirst()
            val id = choice.fetchSemanticsNode().config[SemanticsProperties.TestTag].substringAfter(".")
            choice.performClick()
            waitForTagWithText("sessionProgress", "1 of ")
            waitForTag("restingBanner").assertIsDisplayed()
            tapTag("active.plan")
            scrollAndAssertDisplayed(waitForTag("active.swap.$id"))
        }
    }

    /**
     * PR #11 Product Review Fixes (1)-(4):
     * (1) Empty/no-vitals Health state shows "—" + reason, never displays hardcoded 58/66/53
     *     baselines, and hides all Why? affordances.
     * (2) Empty Health state never fabricates "Apple Watch Ultra 3", "Fitbit Air", or "collapsed"
     *     on Overview, Sleep detail, or Vitals detail.
     * (3) Normal and Triage Workout Detail "Why this source?" never contains "+1 Core tag".
     * (4) Default/unconnected launch opens Trends with honest "No vault trend history yet" empty
     *     state and never displays "synced from vault".
     */
    @Test
    fun testHealthV2ReviewFixesEmptyAndUnconnectedTrends() {
        // Default unconnected launch (no healthScenario override -> HealthV2UiState() + null trendRepo)
        launchApp(
            seedGym = true,
            tab = "health",
        ).use {
            waitForTagWithText("health.title", "Health").assertIsDisplayed()
            waitForTag("health.emptyCard").assertIsDisplayed()

            // Review Fix (1): "—" + reason, zero hardcoded 58/66/53 baselines, all Why? hidden
            waitForTagWithText("health.readinessValue", "—", substring = false).assertIsDisplayed()
            waitForTag("health.readinessReason").assertIsDisplayed()
            assertNoText("58")
            assertNoText("66")
            assertNoText("53")
            composeRule.onAllNodesWithTag("health.whyReadiness").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whySleep").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyStrain").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyHrv").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyRhr").assertCountEquals(0)

            // Review Fix (2): zero fabricated source/collapse claims on Overview
            assertNoText("Apple Watch Ultra 3", ignoreCase = true)
            assertNoText("Fitbit Air", ignoreCase = true)
            assertNoText("collapsed", ignoreCase = true)

            // Review Fix (2) on Sleep detail
            scrollAndAssertDisplayed(waitForTag("health.sleepCard"))
            tapTag("health.sleepCard")
            waitForTagWithText("health.title", "Sleep").assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.whySleep").assertCountEquals(0)
            assertNoText("Apple Watch Ultra 3", ignoreCase = true)
            assertNoText("Fitbit Air", ignoreCase = true)
            assertNoText("collapsed", ignoreCase = true)
            composeRule.onNodeWithContentDescription("Back").performClick()
            waitForTagWithText("health.title", "Health").assertIsDisplayed()

            // Review Fix (1) & (2) on Vitals detail
            scrollAndAssertDisplayed(waitForTag("health.vitalsCard"))
            tapTag("health.vitalsCard")
            waitForTagWithText("health.title", "HRV & resting HR").assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.whyHrv").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyRhr").assertCountEquals(0)
            assertNoText("58")
            assertNoText("66")
            assertNoText("53")
            assertNoText("Apple Watch Ultra 3", ignoreCase = true)
            assertNoText("Fitbit Air", ignoreCase = true)
            assertNoText("collapsed", ignoreCase = true)
            composeRule.onNodeWithContentDescription("Back").performClick()
            waitForTagWithText("health.title", "Health").assertIsDisplayed()

            // Review Fix (4): unconnected Trends overview & detail show honest empty state
            val trendsCard = scrollAndAssertDisplayed(waitForTag("health.trendsCard"))
            trendsCard.assertTextContains("No vault trend history yet", substring = true)
            assertNoText("synced from vault", ignoreCase = true)
            tapTag("health.trendsCard")
            waitForTag("health.trends.empty").assertIsDisplayed()
            waitForText("No vault trend history yet").assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.trends.provenance").assertCountEquals(0)
            assertNoText("synced from vault", ignoreCase = true)
        }

        // Review Fix (3): Normal Workout Detail "Why this source?" never contains "+1 Core tag"
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "normal",
            healthWorkoutId = "workout-push",
        ).use {
            waitForTag("health.workout.hero").assertIsDisplayed()
            tapTag("health.workout.whySource")
            waitForText("pts", substring = true, ignoreCase = true).assertIsDisplayed()
            assertNoText("+1 Core tag", ignoreCase = true)
            assertNoText("Core tag", ignoreCase = true)
        }

        // Review Fix (3): Triage Core & Strength "Why this source?" never contains "+1 Core tag"
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "triage",
            healthWorkoutId = "core-sets",
        ).use {
            waitForTag("health.workout.hero").assertIsDisplayed()
            tapTag("health.workout.whySource")
            waitForText("pts", substring = true, ignoreCase = true).assertIsDisplayed()
            assertNoText("+1 Core tag", ignoreCase = true)
            assertNoText("Core tag", ignoreCase = true)
        }
    }

    /**
     * Health v2: 5-tab navigation (Today, Week, Muscles, Journal, Health), Normal Health Overview
     * (82 readiness + Why? visible and opens local breakdown sheet), Sleep, Strain, and Vitals.
     */
    @Test
    fun testHealthV2NavigationOverviewAndWhySheet() {
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "normal",
        ).use {
            waitForTag("tab.today").assertIsDisplayed()
            waitForTag("tab.week").assertIsDisplayed()
            waitForTag("tab.muscles").assertIsDisplayed()
            waitForTag("tab.journal").assertIsDisplayed()
            waitForTag("tab.health").assertIsDisplayed()

            waitForTagWithText("health.title", "Health").assertIsDisplayed()
            waitForTag("health.heroCard").assertIsDisplayed()
            waitForTagWithText("health.readinessValue", "82", substring = false).assertIsDisplayed()

            // One-tap Why? visible when real data exists and opens local sheet
            tapTag("health.whyReadiness")
            waitForTag("health.whySheet").assertIsDisplayed()
            waitForText("Training estimate · Not medical advice", substring = true).assertIsDisplayed()
            tapTag("health.whySheet.done")
            waitUntilTagGone("health.whySheet")

            val sleepCard = scrollAndAssertDisplayed(waitForTag("health.sleepCard"))
            sleepCard.assertTextContains("7h 42m", substring = true)

            val strainCard = scrollAndAssertDisplayed(waitForTag("health.strainCard"))
            strainCard.assertTextContains("91.4", substring = true)

            val vitalsCard = scrollAndAssertDisplayed(waitForTag("health.vitalsCard"))
            vitalsCard.assertTextContains("64 ms", substring = true)
            vitalsCard.assertTextContains("51 bpm", substring = true)
        }
    }

    /**
     * Health v2: Building baseline (<7d) and Missing permission (Health Connect read-only) render
     * "—" + reason with zero partial readiness score while keeping available signals visible.
     */
    @Test
    fun testHealthV2BuildingBaselineAndMissingPermission() {
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "building_baseline",
        ).use {
            waitForTagWithText("health.readinessValue", "—", substring = false).assertIsDisplayed()
            waitForTag("health.readinessReason").assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.whyReadiness").assertCountEquals(0)
            waitForText("BASELINE CALIBRATION RAIL", substring = true).assertIsDisplayed()
            waitForText("61 ms").assertIsDisplayed()
            waitForText("52 bpm").assertIsDisplayed()
            waitForText("7h 30m").assertIsDisplayed()
        }

        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "missing_permission",
        ).use {
            waitForTag("health.banner.permission").assertIsDisplayed()
            waitForText("Health Connect", substring = true).assertIsDisplayed()
            waitForText("never writes back", substring = true).assertIsDisplayed()
            waitForTagWithText("health.readinessValue", "—", substring = false).assertIsDisplayed()
            waitForTag("health.readinessReason").assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.whyReadiness").assertCountEquals(0)
            waitForText("52 bpm").assertIsDisplayed()
        }
    }

    /**
     * Health v2: Connected vault-backed 90-day Clarity Trends via CanonicalVaultHealthRepository
     * / VaultHealthRepository.trends90 with 7d | 30d | 90d switching and separate SDNN & RMSSD
     * panels.
     */
    @Test
    fun testHealthV2VaultBackedTrends90d() {
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "normal",
        ).use {
            scrollAndAssertDisplayed(waitForTag("health.trendsCard"))
            tapTag("health.trendsCard")
            waitForTagWithText("health.title", "Clarity trends").assertIsDisplayed()

            tapTag("health.trends.window.7d")
            waitForTag("health.trends.provenance").assertIsDisplayed()
            waitForText("Vault history (7d)", substring = true).assertIsDisplayed()
            tapTag("health.trends.window.30d")
            waitForText("Vault history (30d)", substring = true).assertIsDisplayed()
            tapTag("health.trends.window.90d")
            waitForText("Vault history (90d)", substring = true).assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.trends.empty").assertCountEquals(0)

            scrollAndAssertDisplayed(waitForText("HRV · SDNN", substring = true))
            scrollAndAssertDisplayed(waitForTag("health.trends.hrvNonMerge"))
            scrollAndAssertDisplayed(waitForText("HRV · RMSSD", substring = true))
        }
    }

    /**
     * Health v2: Strain Detail raw linear load + 1-10 Effort Review sheet updating daily load
     * live with one-tap Undo restoring 91.4.
     */
    @Test
    fun testHealthV2StrainEffortReviewAndUndo() {
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "normal",
            healthPage = "strain",
        ).use {
            waitForTagWithText("health.title", "Strain").assertIsDisplayed()
            waitForText("91.4").assertIsDisplayed()

            scrollAndAssertDisplayed(waitForTag("health.strain.effort.watch"))
            tapTag("health.strain.effort.watch")

            waitForTag("health.effortSheet").assertIsDisplayed()
            tapTag("health.effort.8")
            waitForText("122.6", substring = true).assertIsDisplayed()
            tapTag("health.effort.save")
            waitUntilTagGone("health.effortSheet")

            waitForTag("health.toast").assertIsDisplayed()
            waitForText("122.6", substring = true).assertIsDisplayed()
            tapTag("health.toast.undo")
            waitForText("91.4").assertIsDisplayed()
        }
    }

    /**
     * Health v2: Offline triage conflict banner, danger "!" tab badge, and Unified Inbox
     * preserving BOTH #24 sync conflicts (`sync-conflict-24`) and #32 canonical triage conflicts
     * (`triage-conflict-32`) with both device choices until explicit user resolution.
     */
    @Test
    fun testHealthV2ConflictBannerAndInboxResolve() {
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "conflict",
        ).use {
            waitForHealthBadgeText("!").assertIsDisplayed()
            waitForTag("health.conflictBanner").assertIsDisplayed()
            waitForText("iPhone", substring = true).assertIsDisplayed()
            waitForText("Pixel", substring = true).assertIsDisplayed()
        }

        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "conflict",
            healthPage = "inbox",
        ).use {
            waitForHealthBadgeText("!").assertIsDisplayed()

            // Both #24 sync conflict AND #32 canonical triage conflict are visible with both choices
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.sync-conflict-24"))
            scrollAndAssertDisplayed(waitForText("Sync conflict"))
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.sync-conflict-24.first"))
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.sync-conflict-24.second"))

            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.triage-conflict-32"))
            scrollAndAssertDisplayed(waitForText("Canonical triage conflict"))
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.triage-conflict-32.first"))
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.triage-conflict-32.second"))

            // Explicit resolution on #24 sync conflict resolves it while #32 stays open
            tapTag("health.unifiedConflict.sync-conflict-24.first")
            waitUntilTagGone("health.unifiedConflict.sync-conflict-24")
            scrollAndAssertDisplayed(waitForTag("health.unifiedConflict.triage-conflict-32"))

            // Explicit resolution on #32 canonical triage conflict (v2 E2EE endpoint)
            tapTag("health.unifiedConflict.triage-conflict-32.second")
            waitUntilTagGone("health.unifiedConflict.triage-conflict-32")

            // #26 Local conflict card shows both iPhone & Pixel choices -> explicit pick + Undo
            scrollAndAssertDisplayed(waitForTag("health.conflict.card"))
            scrollAndAssertDisplayed(waitForTag("health.conflict.choose.iphone"))
            scrollAndAssertDisplayed(waitForTag("health.conflict.choose.pixel"))
            tapTag("health.conflict.choose.pixel")
            waitUntilTagGone("health.conflict.card")
            waitForTag("health.toast.undo").assertIsDisplayed()
        }
    }

    /**
     * Today tab §14 criterion 31 (low readiness): non-binding "Today's call" banner never alters
     * the planned workout automatically; tapping "Use lighter plan" swaps the unstarted draft and
     * one-tap "Undo" restores the original Push plan.
     */
    @Test
    fun testTodayLowReadinessCallSwapAndUndo() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "low_readiness",
        ).use {
            waitForTag("today.callCard").assertIsDisplayed()
            waitForText("TODAY'S CALL · NON-BINDING").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))

            tapTag("today.previewLighterPlan")
            scrollAndAssertDisplayed(waitForTag("today.lighterPreviewList"))
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))

            tapTag("today.useLighterPlan")
            waitForText("Lighter plan active").assertIsDisplayed()
            waitForTag("today.undoLighterPlan").assertIsDisplayed()

            tapTag("today.undoLighterPlan")
            waitForTag("today.useLighterPlan").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
        }
    }

    private fun finishSetup(gym: String) {
        waitForText("Your training profile").assertIsDisplayed()
        waitForTag("profile.name")
        tapTag("setup.next")
        waitForText("How do you want to train?").assertIsDisplayed()
        tapTag("setup.next")
        tapTag("setup.$gym")
        tapTag("setup.next")
        waitForTag("setup.weight.benchPress")
        tapTag("setup.next")
        waitForText("Finish setup").assertIsDisplayed()
        tapTag("setup.next")
        waitForTag("today.startWorkout").assertIsDisplayed()
    }

    private fun launchApp(
        storeKey: String = UUID.randomUUID().toString(),
        healthMode: String? = null,
        appearance: String? = null,
        liveActivityMode: String = "disabled",
        seedGym: Boolean = false,
        tab: String? = null,
        healthScenario: String? = null,
        healthPage: String? = null,
        healthWorkoutId: String? = null,
    ): ActivityScenario<MainActivity> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(HearthFitApplication.EXTRA_UI_TEST_STORE, storeKey)
            putExtra(HearthFitApplication.EXTRA_TEST_LIVE_ACTIVITY, liveActivityMode)
            if (healthMode != null) {
                putExtra(HearthFitApplication.EXTRA_TEST_HEALTH, healthMode)
            }
            if (appearance != null) {
                putExtra(HearthFitApplication.EXTRA_TEST_APPEARANCE, appearance)
            }
            if (seedGym) {
                putExtra(EXTRA_SEED_GYM, true)
            }
            if (tab != null) {
                putExtra(EXTRA_TAB, tab)
            }
            if (healthScenario != null) {
                putExtra(EXTRA_HEALTH_SCENARIO, healthScenario)
            }
            if (healthPage != null) {
                putExtra(EXTRA_HEALTH_PAGE, healthPage)
            }
            if (healthWorkoutId != null) {
                putExtra(EXTRA_HEALTH_WORKOUT_ID, healthWorkoutId)
            }
        }
        return ActivityScenario.launch(intent)
    }

    private fun assertNoText(text: String, ignoreCase: Boolean = false) {
        composeRule
            .onAllNodesWithText(text = text, substring = true, ignoreCase = ignoreCase)
            .assertCountEquals(0)
    }

    private fun waitForHealthBadgeText(
        expected: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    ): SemanticsNodeInteraction {
        val matcher = hasParent(hasTestTag("tab.health.badge")) and hasText(expected)
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            if (!composeRule.mainClock.autoAdvance) {
                composeRule.mainClock.advanceTimeByFrame()
            }
            composeRule
                .onAllNodes(matcher, useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        return composeRule.onNode(matcher, useUnmergedTree = true)
    }

    private fun advanceFramesIfManual(millis: Long = 350L) {
        if (!composeRule.mainClock.autoAdvance) {
            composeRule.mainClock.advanceTimeBy(millis)
            composeRule.waitForIdle()
        }
    }

    private fun waitForTag(
        tag: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
        useUnmergedTree: Boolean = false,
    ): SemanticsNodeInteraction {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            if (!composeRule.mainClock.autoAdvance) {
                composeRule.mainClock.advanceTimeByFrame()
            }
            composeRule
                .onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        return composeRule.onNodeWithTag(tag, useUnmergedTree = useUnmergedTree)
    }

    private fun waitForTagWithText(
        tag: String,
        text: String,
        substring: Boolean = true,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    ): SemanticsNodeInteraction {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            if (!composeRule.mainClock.autoAdvance) {
                composeRule.mainClock.advanceTimeByFrame()
            }
            val nodes = composeRule
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
            nodes.any { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                texts.any { annotated ->
                    if (substring) annotated.text.contains(text) else annotated.text == text
                }
            }
        }
        return composeRule.onNodeWithTag(tag)
    }

    private fun waitForText(
        text: String,
        substring: Boolean = false,
        ignoreCase: Boolean = false,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
        useUnmergedTree: Boolean = false,
    ): SemanticsNodeInteraction {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            if (!composeRule.mainClock.autoAdvance) {
                composeRule.mainClock.advanceTimeByFrame()
            }
            composeRule
                .onAllNodesWithText(
                    text = text,
                    substring = substring,
                    ignoreCase = ignoreCase,
                    useUnmergedTree = useUnmergedTree,
                )
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        return composeRule
            .onAllNodesWithText(
                text = text,
                substring = substring,
                ignoreCase = ignoreCase,
                useUnmergedTree = useUnmergedTree,
            )
            .onFirst()
    }

    private fun waitUntilTagGone(
        tag: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            if (!composeRule.mainClock.autoAdvance) {
                composeRule.mainClock.advanceTimeByFrame()
            }
            composeRule
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
    }

    private fun scrollAndAssertDisplayed(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        runCatching { node.performScrollTo() }
        advanceFramesIfManual(100L)
        return try {
            node.assertIsDisplayed()
        } catch (e: AssertionError) {
            val info = runCatching {
                val sn = node.fetchSemanticsNode()
                "boundsInRoot=${sn.boundsInRoot}, boundsInWindow=${sn.boundsInWindow}, positionInWindow=${sn.positionInWindow}, size=${sn.size}"
            }.getOrElse { it.toString() }
            throw AssertionError("${e.message} [$info]", e)
        }
    }

    private fun tapTag(tag: String, timeoutMillis: Long = DEFAULT_TIMEOUT_MS) {
        val node = waitForTag(tag, timeoutMillis = timeoutMillis)
        runCatching { node.performScrollTo() }
        advanceFramesIfManual(100L)
        node.assertIsDisplayed().performClick()
        advanceFramesIfManual(350L)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val EXTRA_SEED_GYM = "extra_seed_gym"
        const val EXTRA_TAB = "extra_tab"
        const val EXTRA_HEALTH_SCENARIO = "extra_health_scenario"
        const val EXTRA_HEALTH_PAGE = "extra_health_page"
        const val EXTRA_HEALTH_WORKOUT_ID = "extra_health_workout_id"
    }
}

package app.hearthfit.android

import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.text.format.DateFormat
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.TimeZone
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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

    @Test
    fun floatingStartConfirmsPlanAndNeverOffersASecondSession() {
        launchApp(seedGym = true, healthScenario = "normal", fontScale = 2f).use {
            val store = ApplicationProvider.getApplicationContext<HearthFitApplication>().store
            val planned = store.exercises
            val tabs = listOf("today", "week", "muscles", "journal", "health")
            for (tab in tabs) {
                tapTag("tab.$tab")
                waitForTag("startWorkout.fab").assertIsDisplayed()
                    .assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp)
                    .assertContentDescriptionEquals("Start workout")
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            }
            tapTag("startWorkout.fab")
            waitUntilTagGone("startWorkout.fab")
            waitForTag("startWorkout.confirm").assertIsDisplayed()
            assertTrue(store.log.active == null)
            composeRule.mainClock.autoAdvance = false
            tapTag("startWorkout.confirm")
            waitForTag("active.logSet")
            val active = requireNotNull(store.log.active)
            assertTrue(active.plan.lifts.map { it.exercise } == planned)
            for (tab in tabs) {
                tapTag("tab.$tab")
                composeRule.onAllNodesWithTag("startWorkout.fab").assertCountEquals(0)
                assertTrue(store.log.active?.id == active.id)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    fun floatingStartHidesForKeyboardAndSettings() {
        launchApp(seedGym = true, tab = "today", healthScenario = "normal").use { scenario ->
            waitForTag("startWorkout.fab")
            // The emulator may have a hardware keyboard. Drive the platform inset signal directly.
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                decor.dispatchApplyWindowInsets(
                    WindowInsets.Builder(decor.rootWindowInsets)
                        .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 600))
                        .setVisible(WindowInsets.Type.ime(), true)
                        .build(),
                )
            }
            waitUntilTagGone("startWorkout.fab")
            scenario.onActivity { it.window.decorView.requestApplyInsets() }
            waitForTag("startWorkout.fab")
            tapTag("today.settings")
            waitForTag("settings.done")
            waitUntilTagGone("startWorkout.fab")
        }
    }

    @Test
    fun floatingStartHidesForModalAndBuildsEmptyWorkoutOnRestDay() {
        launchApp(seedGym = true, tab = "week", healthScenario = "rest").use {
            val store = ApplicationProvider.getApplicationContext<HearthFitApplication>().store
            waitForTag("startWorkout.fab")
            tapTag("week.editGoals")
            waitForTag("week.goalsCancel")
            waitUntilTagGone("startWorkout.fab")
            tapTag("week.goalsCancel")
            tapTag("startWorkout.fab")
            waitForText("Recommended").assertIsDisplayed()
            assertTrue(store.log.active == null)
            waitForText("Empty workout").performClick()
            waitForTag("active.elapsed")
            val empty = requireNotNull(store.log.active)
            assertTrue(empty.plan.lifts.isEmpty())
            tapTag("active.addFirst")
            tapTag("pickActiveLift.benchPress")
            composeRule.mainClock.autoAdvance = false
            tapTag("confirmAddActiveLift")
            waitForTag("active.logSet")
            assertTrue(store.log.active?.id == empty.id)
            assertTrue(store.log.active?.plan?.lifts?.single()?.exercise == Exercise.benchPress)
        }
    }

    @Test
    fun floatingStartCanChooseRecommendationFromThePlan() {
        launchApp(seedGym = true, healthScenario = "normal").use {
            val store = ApplicationProvider.getApplicationContext<HearthFitApplication>().store
            val next = store.nextDay
            tapTag("startWorkout.fab")
            waitForText("Choose something else").performClick()
            waitForText("Recommended")
            assertTrue(store.log.active == null)
            composeRule.mainClock.autoAdvance = false
            waitForText("Recommended").performClick()
            waitForTag("active.logSet")
            assertTrue(store.log.active?.plan?.split == next)
        }
    }

    @Test
    fun floatingStartListsOnlyLastThreeWorkoutsAndReplaysTheTappedRow() {
        val app = ApplicationProvider.getApplicationContext<HearthFitApplication>()
        val key = UUID.randomUUID().toString()
        val today = LocalDate.now()
        var now = Instant.now()
        val seed = WorkoutStore(LocalLog(File(app.filesDir, "UITests/$key.json")), now = { now })
        check(seed.finishSetup(TrainingSetup(TrainingGoal.balanced, 3, 45, Gym.starters.first())))
        listOf(Split.full, Split.push, Split.legs, Split.pull).forEachIndexed { index, split ->
            now = today.minusDays(9L - index * 2).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()
            seed.switchTo(split)
            seed.start()
            do {
                now = now.plusSeconds(60)
                check(seed.quickLogSet())
            } while (requireNotNull(seed.log.active).workingSets.isEmpty())
            seed.end()
        }
        launchApp(storeKey = key, seedGym = true, healthScenario = "rest").use {
            tapTag("startWorkout.fab")
            waitForText("Repeat")
            assertNoText("9 days ago")
            waitForText("7 days ago", substring = true).assertIsDisplayed()
            waitForText("5 days ago", substring = true).assertIsDisplayed()
            assertTrue(app.store.log.active == null)
            composeRule.mainClock.autoAdvance = false
            waitForText("↙ Pull · 3 days ago").performClick()
            waitForTag("active.logSet")
            val replay = requireNotNull(app.store.log.active)
            assertTrue(replay.plan.isReplay == true && replay.plan.split == Split.pull)
            composeRule.runOnUiThread { app.store.end() }
        }
    }

    @Test
    fun floatingStartRequiresWeightsBeforeLogging() {
        launchApp(seedGym = true, healthScenario = "normal").use { scenario ->
            val store = ApplicationProvider.getApplicationContext<HearthFitApplication>().store
            scenario.onActivity { check(store.save { it.copy(startWithSuggestions = false) }) }
            tapTag("startWorkout.fab")
            waitForTagWithText("startWorkout.confirm", "Review weights")
            tapTag("startWorkout.confirm")
            waitForTag("weights.apply")
            assertTrue(store.log.active == null)
        }
    }

    @Test
    fun weekRingsNavigateAndKeepSuggestionOptional() {
        for (theme in listOf("light", "dark")) {
            launchApp(seedGym = true, tab = "week", appearance = theme).use {
                scrollAndAssertDisplayed(waitForTag("week.grid"))
                repeat(7) { waitForTag("day.$it").assertIsDisplayed() }
                tapTag("week.dismiss")
                tapTag("week.undo")
                tapTag("day.2")
                waitForTag("week.timeline.date").assertIsDisplayed()
                tapTag("week.back")
                tapTag("week.prev")
                composeRule.onAllNodesWithTag("week.dismiss").assertCountEquals(0)
                tapTag("week.next")
                waitForTag("week.dismiss").assertIsDisplayed()
                tapTag("week.editGoals")
                tapTag("week.goalsCancel")
                scrollAndAssertDisplayed(waitForTag("weekMethod"))
            }
        }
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
            scrollAndAssertDisplayed(waitForTag("today.guide"))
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))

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
            // Allow the scorecard to collapse and the scroller to settle before freezing frames.
            val bench = scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
            composeRule.mainClock.autoAdvance = false
            bench.performClick()
            advanceFramesIfManual()
            waitForTag("inlinePlay").assertContentDescriptionEquals("Pause demo")
            tapTag("inlinePlay")
            waitForTag("inlinePlay").assertContentDescriptionEquals("Play demo")
            tapTag("previewExercise")
            waitForTag("previewTitle").assertTextEquals("Bench press")
            tapTag("closePreview")
            waitUntilTagGone("closePreview")
            waitForTag("inlinePlay").assertContentDescriptionEquals("Play demo")
            tapTag("exercise.close")
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))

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
            openTrainingSetup()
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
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
            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))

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

            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
            scrollAndAssertDisplayed(waitForTag("today.guide"))
            waitForTag("tab.today").assertIsDisplayed()
        }

        launchApp(appearance = "dark").use {
            finishSetup("Full gym")

            scrollAndAssertDisplayed(waitForTag("today.startWorkout"))
            scrollAndAssertDisplayed(waitForTag("today.guide"))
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
     * Health v5: Above-the-fold Morning Day Rail, Polish #2 reminder copy (zero "Local only" /
     * "No server push"), and First-Morning Reminder positioned strictly AFTER Planned Workout.
     */
    @Test
    fun testV5MorningDayRailAndReminderOrder() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "first_morning_reminder",
        ).use {
            waitForTag("today.title").assertIsDisplayed()
            waitForTagWithText("today.wake.headline", "Good day to train hard").assertIsDisplayed()
            waitForTag("today.ring.recovery").assertIsDisplayed()
                .assertContentDescriptionContains("82 out of 100, High", substring = true)
            tapTag("today.ring.recovery")
            waitForText("within your usual range (68–84)", substring = true).assertIsDisplayed()
            tapTag("today.ringDetail.close")
            waitUntilTagGone("today.ringDetail.close")

            scrollAndAssertDisplayed(waitForTag("today.workoutCard"))
            waitForTag("today.customizeWorkout").assertIsDisplayed()

            val reminderNode = scrollAndAssertDisplayed(waitForTag("today.reminderPrompt"))
            // Compare both bounds at the same scroll position!
            val workoutBottom = waitForTag("today.workoutCard").fetchSemanticsNode().boundsInRoot.bottom
            val reminderTop = reminderNode.fetchSemanticsNode().boundsInRoot.top
            assertTrue(
                "Expected First-Morning Reminder ($reminderTop) strictly AFTER Planned Workout ($workoutBottom)",
                reminderTop >= workoutBottom - 1f,
            )
            waitForText("Get a quiet nudge when your day is ready", substring = true)
                .assertIsDisplayed()
            assertNoText("Local only", ignoreCase = true)
            assertNoText("No server push", ignoreCase = true)
        }
    }

    /**
     * Health v5: 1-tap expanded old-Today Workout Controls (`Customize`): split switching,
     * heavy-compound warm-up ramp, Pin, Swap + Undo, and Like / Avoid with reasons.
     */
    @Test
    fun testV5ExpandedWorkoutControlsPinSwapPreferenceWarmup() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "normal",
        ).use {
            tapTag("today.customizeWorkout")

            // Split switching
            scrollAndAssertDisplayed(waitForTag("today.split.Pull"))
            tapTag("today.split.Pull")
            tapTag("today.split.Push")

            // Heavy-compound warm-up ramp visible for Bench press
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
            scrollAndAssertDisplayed(waitForTag("today.warmup.benchPress"))

            // Pin / Unpin
            val pinTag = "today.hold.benchPress"
            scrollAndAssertDisplayed(waitForTag(pinTag))
                .assertContentDescriptionEquals("Hold Bench press")
            tapTag(pinTag)
            waitForTag(pinTag).assertContentDescriptionEquals("Release Bench press")
            tapTag(pinTag)
            waitForTag(pinTag).assertContentDescriptionEquals("Hold Bench press")

            // Swap + Undo
            tapTag("today.swap.benchPress")
            val choices = composeRule.onAllNodes(SemanticsMatcher("Swap replacement") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("replace.") == true
            })
            composeRule.waitUntil(DEFAULT_TIMEOUT_MS) {
                choices.fetchSemanticsNodes().isNotEmpty()
            }
            choices.onFirst().performClick()
            scrollAndAssertDisplayed(waitForTag("today.undoLineupChange"))
            tapTag("today.undoLineupChange")
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))

            // Like / Avoid with reason
            tapTag("today.preference.benchPress")
            scrollAndAssertDisplayed(waitForTag("today.prefOption.less"))
            tapTag("today.prefOption.less")
            waitForText("Joint discomfort", substring = true).performClick()
            tapTag("today.prefSave")
            waitUntilTagGone("today.prefSave")
        }
    }

    /**
     * Health v5: First Week onboarding (Day 1, Day 4 with Polish #1 "Why no score yet?" and NEVER
     * "Why —?"), plus Day 7 immediate "Baseline ready" transition.
     */
    @Test
    fun testV5FirstWeekOnboardingAndDay7Ready() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "day1",
        ).use {
            waitForTagWithText("today.wake.headline", "Follow your usual plan").assertIsDisplayed()
            waitForTagWithText("today.wake.reason", "No sleep recorded last night").assertIsDisplayed()
            waitForTagWithText("today.whyReadiness", "Why no score yet?").assertIsDisplayed()
            assertNoText("Why —?")
        }

        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "day4",
        ).use {
            waitForTagWithText("today.wake.headline", "Follow your usual plan").assertIsDisplayed()
            waitForTagWithText("today.wake.reason", "Baseline in 4 nights").assertIsDisplayed()
            waitForTagWithText("today.whyReadiness", "Why no score yet?").assertIsDisplayed()
            assertNoText("Why —?")
        }

        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "day7_ready",
        ).use {
            waitForText("Baseline ready", substring = true).assertIsDisplayed()
            waitForTag("today.ring.recovery").assertContentDescriptionContains("68 out of 100", substring = true)
            assertNoText("Why —?")
        }
    }

    /**
     * Health v5: All 5 Edge Days (Rest Day, Two Workouts, Missed Workout, Travel, 3+ Collapsed
     * Alerts with Polish #4 Review button expansion).
     */
    @Test
    fun testV5AllFiveEdgeDaysAndCollapsedAlerts() {
        // 1. Rest Day
        launchApp(seedGym = true, tab = "today", healthScenario = "rest").use {
            waitForTagWithText("today.wake.headline", "Time to recover").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.restDayCard"))
            waitForText("Rest Day", substring = true).assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.logWorkoutAnyway"))
        }

        // 2. Two Workouts
        launchApp(seedGym = true, tab = "today", healthScenario = "two_workouts").use {
            scrollAndAssertDisplayed(waitForTag("today.completedWorkoutCard"))
            scrollAndAssertDisplayed(waitForTag("today.secondWorkoutCard"))
            waitForText("Evening Tempo Run", substring = true).assertIsDisplayed()
        }

        // 3. Missed Workout
        launchApp(seedGym = true, tab = "today", healthScenario = "missed").use {
            scrollAndAssertDisplayed(waitForTag("today.missedWorkoutCard"))
            waitForText("Skipped · No problem", substring = true).assertIsDisplayed()
            tapTag("today.moveToTomorrow")
            scrollAndAssertDisplayed(waitForTag("today.undoMoveToTomorrow"))
        }

        // 4. Travel (zero NaN)
        launchApp(seedGym = true, tab = "today", healthScenario = "travel").use {
            waitForTag("today.travelBanner").assertIsDisplayed()
            waitForText("Time zone changed · +7h · London", substring = true).assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.bedtimeCard"))
            waitForText("Based on your wake time · adjusting to local clock", substring = true)
                .assertIsDisplayed()
            assertNoText("NaN")
        }

        // 5. 3+ Alerts collapsed (Polish #4) -> expands inline alerts
        launchApp(seedGym = true, tab = "today", healthScenario = "alerts3").use {
            scrollAndAssertDisplayed(waitForTag("today.collapsedAlerts"))
            waitForText("3 things to review", substring = true).assertIsDisplayed()
            tapTag("today.alertsReviewButton")
            scrollAndAssertDisplayed(waitForTag("today.vaultConflict.vc-101"))
            scrollAndAssertDisplayed(waitForTag("today.staleAlert.stale-fitbit"))
        }
    }

    /**
     * Health v5: Evening Mode (live NOW divider above 11:02 pm Bedtime + Tomorrow preview)
     * and BedtimeGoalSheet (6.0h–10.0h in 0.5h steps).
     */
    @Test
    fun testV5EveningModeAndBedtimeGoalSheet() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "evening",
        ).use {
            scrollAndAssertDisplayed(waitForTag("today.nowDivider"))
            assertNow()
            scrollAndAssertDisplayed(waitForTag("today.bedtimeCard"))
            waitForText("11:02 pm", substring = true).assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.tomorrowCard"))
            waitForText("Tomorrow", substring = true).assertIsDisplayed()

            tapTag("today.bedtimePill")
            waitForTag("health.bedtimeSheet").assertIsDisplayed()
            waitForTagWithText("health.bedtimeSheet.goalValue", "8.0h", substring = false)
                .assertIsDisplayed()
            tapTag("health.bedtimeSheet.plus")
            waitForTagWithText("health.bedtimeSheet.goalValue", "8.5h", substring = false)
                .assertIsDisplayed()
            tapTag("health.bedtimeSheet.reset")
            waitForTagWithText("health.bedtimeSheet.goalValue", "8.0h", substring = false)
                .assertIsDisplayed()
            tapTag("health.bedtimeSheet.save")
            waitUntilTagGone("health.bedtimeSheet")
        }
    }

    /**
     * Health v5: Post-Workout Summary ("How hard did it feel?" 1-10 live load update, collapsed
     * "Why this source?", and "Undo merge (keep separate)").
     */
    @Test
    fun testV5PostWorkoutSummaryEffortAndUndoMerge() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "post_workout",
            postWorkout = true,
        ).use {
            waitForTag("postWorkout.savedCard").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("postWorkout.effortCard"))
            waitForText("How hard did it feel?", substring = true).assertIsDisplayed()

            tapTag("postWorkout.effort.8")
            waitForTagWithText("postWorkout.effortValue", "8/10").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("postWorkout.dailyLoadFormula"))
            waitForText("122.6", substring = true).assertIsDisplayed()

            scrollAndAssertDisplayed(waitForTag("postWorkout.combinedSourceCard"))
            tapTag("postWorkout.whyThisSource")
            waitForText("pts", substring = true, ignoreCase = true).assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("postWorkout.undoMerge"))
            tapTag("postWorkout.undoMerge")
            waitForText("Recordings kept separate", substring = true).assertIsDisplayed()
        }
    }

    /**
     * Health v5: Health Body & Recovery Drill-Down (zero duplicated Today Workout/Morning Call),
     * empty/unconnected correctness rules, Normal Health drill-down + 90D trends, and Offline
     * Conflict preservation + resolution.
     */
    @Test
    fun testV5HealthDrillDownEmptyNormalAndConflict() {
        // Empty / unconnected launch
        launchApp(seedGym = true, tab = "health").use {
            waitForTagWithText("health.title", "Health").assertIsDisplayed()
            waitForTag("health.emptyCard").assertIsDisplayed()
            composeRule.onAllNodesWithTag("today.workoutCard").assertCountEquals(0)
            composeRule.onAllNodesWithTag("today.hero.expanded").assertCountEquals(0)
            composeRule.onAllNodesWithTag("today.callCard").assertCountEquals(0)

            waitForTag("health.readinessValue", useUnmergedTree = true).assertTextEquals("—")
            waitForTag("health.readinessReason", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onAllNodesWithTag("health.whyReadiness").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whySleep").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyStrain").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyHrv").assertCountEquals(0)
            composeRule.onAllNodesWithTag("health.whyRhr").assertCountEquals(0)
            assertNoText("58")
            assertNoText("66")
            assertNoText("53")
            assertNoText("Apple Watch Ultra 3", ignoreCase = true)
            assertNoText("Fitbit Air", ignoreCase = true)
            assertNoText("collapsed", ignoreCase = true)

            scrollAndAssertDisplayed(waitForTag("health.trendsCard"))
            waitForText("No vault trend history yet", substring = true).assertIsDisplayed()
            assertNoText("synced from vault", ignoreCase = true)
            tapTag("health.trendsCard")
            waitForTag("health.trends.empty").assertIsDisplayed()
            assertNoText("synced from vault", ignoreCase = true)
        }

        // Normal Health Body & Recovery Drill-Down + 90D Trends
        launchApp(seedGym = true, tab = "health", healthScenario = "normal").use {
            waitForTagWithText("health.title", "Health").assertIsDisplayed()
            composeRule.onAllNodesWithTag("today.workoutCard").assertCountEquals(0)
            composeRule.onAllNodesWithTag("today.hero.expanded").assertCountEquals(0)
            waitForTag("health.readinessValue", useUnmergedTree = true).assertTextEquals("82")
            waitForText("Usual 68–84", substring = true).assertIsDisplayed()

            scrollAndAssertDisplayed(waitForTag("health.sleepCard"))
            waitForText("Using Ultra 3 because it recorded detailed sleep stages", substring = true)
                .assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("health.vitalsCard"))
            waitForText("Fitbit", substring = true).assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("health.rhrCard"))
            scrollAndAssertDisplayed(waitForTag("health.strainCard"))
            waitForText("91.4", substring = true).assertIsDisplayed()

            scrollAndAssertDisplayed(waitForTag("health.trendsCard"))
            tapTag("health.trendsCard")
            tapTag("health.trends.window.90D")
            waitForTag("health.trends.provenance").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("health.trends.hrvNonMerge"))
        }

        // Offline Conflict Inbox
        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "conflict",
            healthPage = "inbox",
        ).use {
            waitForHealthBadgeText("2").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("health.vaultConflict.vc-101"))
            scrollAndAssertDisplayed(waitForTag("health.vaultConflict.vc-101.0"))
            scrollAndAssertDisplayed(waitForTag("health.vaultConflict.vc-101.1"))
            tapTag("health.vaultConflict.vc-101.0")
            waitUntilTagGone("health.vaultConflict.vc-101")

            scrollAndAssertDisplayed(waitForTag("health.conflict.card"))
            scrollAndAssertDisplayed(waitForTag("health.conflict.card.0"))
            scrollAndAssertDisplayed(waitForTag("health.conflict.card.1"))
            tapTag("health.conflict.card.1")
            waitUntilTagGone("health.conflict.card")
            waitForTag("health.toast.undo").assertIsDisplayed()
        }
    }

    /**
     * Health v5: Today Low Readiness (41) non-binding "Lighter day suggested" -> "Use lighter
     * plan" -> one-tap "Undo" restores original Push plan.
     */
    @Test
    fun testV5TodayLowReadinessLighterPlanAndUndo() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "low",
        ).use {
            waitForTagWithText("today.wake.headline", "Lighter day suggested").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.callCard"))
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))

            tapTag("today.useLighterPlan")
            waitForTag("today.undoLighterPlan").assertIsDisplayed()

            tapTag("today.undoLighterPlan")
            waitForTag("today.useLighterPlan").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
        }
    }

    /**
     * Health v5: Exact §5 TalkBack / accessibility contentDescriptions across Recovery ring,
     * wake headline, Now divider, Reminder stop, Collapsed alerts stop, Bedtime stop, Tomorrow stop,
     * and Travel banner.
     */
    @Test
    fun testV5TalkBackSemantics() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "first_morning_reminder",
        ).use {
            waitForTag("today.ring.recovery").assertContentDescriptionEquals(
                "Recovery ring: 82 out of 100, High, Last night · 7:02 AM. Double tap for breakdown and usual range.",
            )
            waitForTag("today.wake.headline").assertTextEquals("Good day to train hard")
            assertNow()
            waitForContentDescriptionEquals("Morning reminder prompt. Optional local reminder at 7:00 AM.")
            waitForContentDescriptionEquals(
                "Bedtime stop tonight at 11:02 pm. Based on your wake time. Sleep goal 8.0h.",
            )
            waitForContentDescriptionEquals(
                "Tomorrow stop, Thursday. Pull A, 48 minutes, 9 sets. Opens with Weighted Pull-Ups 3×6.",
            )
        }

        launchApp(seedGym = true, tab = "today", healthScenario = "alerts3").use {
            waitForContentDescriptionEquals(
                "PM review stop. 3 things to review. Collapsed. Activate Review to inspect items.",
            )
        }

        launchApp(seedGym = true, tab = "today", healthScenario = "travel").use {
            waitForTag("today.travelBanner").assertContentDescriptionEquals(
                "Travel notice: Time zone changed, plus 7 hours, London. Wake and bedtime are adjusting to local clock.",
            )
        }
    }

    /**
     * Health v5: Android 200% font scale (`extra_font_scale = 2.0f`) renders Today Morning and
     * Health Drill-Down with zero horizontal clipping/overflow and all key controls accessible.
     */
    @Test
    fun testV5Android200FontScaleNoHorizontalOverflow() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "normal",
            fontScale = 2.0f,
        ).use {
            val rootRight = composeRule.onRoot().fetchSemanticsNode().boundsInRoot.right
            listOf(
                "today.title",
                "today.hero.expanded",
                "today.workoutCard",
                "today.customizeWorkout",
                "today.startWorkout",
            ).forEach { tag ->
                val node = scrollAndAssertDisplayed(waitForTag(tag))
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue(
                    "Expected $tag right (${bounds.right}) <= root right ($rootRight) at 200% font scale",
                    bounds.right <= rootRight + 2f,
                )
            }

            // PR #42 Fix #5: at 200% font scale, bottom tabs use accessible icon-only mode
            // with full contentDescriptions and zero truncated text labels.
            listOf(
                "tab.today" to "Today",
                "tab.week" to "Week",
                "tab.muscles" to "Muscles",
                "tab.journal" to "Journal",
                "tab.health" to "Health",
            ).forEach { (tag, label) ->
                waitForTag(tag).assertIsDisplayed().assertContentDescriptionContains(label)
            }
            listOf("Muscl", "Journ", "Healt").forEach { truncated ->
                composeRule.onAllNodesWithText(truncated, substring = false).assertCountEquals(0)
            }
        }

        launchApp(
            seedGym = true,
            tab = "health",
            healthScenario = "normal",
            fontScale = 2.0f,
        ).use {
            val rootRight = composeRule.onRoot().fetchSemanticsNode().boundsInRoot.right
            listOf(
                "health.title",
                "health.readinessCard",
                "health.sleepCard",
                "health.vitalsCard",
                "health.rhrCard",
                "health.strainCard",
            ).forEach { tag ->
                val node = scrollAndAssertDisplayed(waitForTag(tag))
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue(
                    "Expected $tag right (${bounds.right}) <= root right ($rootRight) at 200% font scale",
                    bounds.right <= rootRight + 2f,
                )
            }
        }
    }

    /**
     * PR #42 Fix #1: Cardio and Rest split pills persist via WorkoutStore (`dayPlanOverride`),
     * Cardio Start opens the non-strength merge dialog (never launches ActiveWorkoutView), and
     * Rest Day switches back cleanly to Push.
     */
    @Test
    fun testV5ReviewFix42CardioRestPersistenceAndDialog() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "normal",
        ).use {
            // Switch to Cardio -> collapse -> verify Cardio stop + Start dialog (no ActiveWorkout)
            tapTag("today.customizeWorkout")
            tapTag("today.split.Cardio")
            tapTag("today.customizeWorkout")
            scrollAndAssertDisplayed(waitForTag("today.workoutCard"))
            waitForText("Cardio", substring = true).assertIsDisplayed()

            tapTag("today.startWorkout")
            waitForTag("today.cardioRecordDialog").assertIsDisplayed()
            waitForText("Record it on your watch or Peloton — it'll merge here").assertIsDisplayed()
            composeRule.onAllNodesWithTag("active.logSet").assertCountEquals(0)
            tapTag("today.cardioRecordDialog.ok")
            waitUntilTagGone("today.cardioRecordDialog")

            // Switch to Rest -> collapse -> verify persisted Rest Day ("Time to recover" / "Rest Day")
            tapTag("today.customizeWorkout")
            tapTag("today.split.Rest")
            tapTag("today.customizeWorkout")
            waitForText("Time to recover").assertIsDisplayed()
            scrollAndAssertDisplayed(waitForTag("today.restDayCard"))
            waitForText("Rest Day", substring = true).assertIsDisplayed()

            // Switch back to Push -> clears dayPlanOverride and restores strength plan
            tapTag("today.customizeWorkout")
            tapTag("today.split.Push")
            tapTag("today.customizeWorkout")
            scrollAndAssertDisplayed(waitForTag("today.workoutCard"))
            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
        }
    }

    /**
     * PR #42 Fix #2: Fresh default/release launch (no debug healthScenario override) surfaces the
     * First-Morning Reminder prompt from `MorningNotificationScheduler`, and tapping
     * "Enable reminder" schedules, hides, and persists it in `hearth_morning_reminder_prefs`.
     * Uses a fixed 08:30 local morning [Clock] so the test is deterministic after 18:00 local time.
     */
    @Test
    fun testV5ReviewFix42FirstMorningReleasePromptAndSchedule() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("hearth_morning_reminder_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val zone = ZoneId.systemDefault()
        val morningClock = Clock.fixed(
            LocalDate.now(zone).atTime(LocalTime.of(8, 30)).atZone(zone).toInstant(),
            zone,
        )

        withTodayClock(morningClock) {
            assertNow(morningClock)
            scrollAndAssertDisplayed(waitForTag("today.reminderPrompt"))
            waitForText("Get a quiet nudge when your day is ready", substring = true)
                .assertIsDisplayed()

            tapTag("today.enableReminder")
            waitUntilTagGone("today.reminderPrompt")
            assertTrue(
                "Expected morning reminder enabled to persist in SharedPreferences",
                prefs.getBoolean("enabled", false),
            )
            assertTrue(
                "Expected morning reminder promptHandled to persist in SharedPreferences",
                prefs.getBoolean("prompt_handled", false),
            )
        }
    }

    /**
     * PR #42 Fixes #3, #4, #5a: "More often" preference badge (never "Preferred"), and Travel wake
     * rationale displaying real overnight drivers (sleep, HRV, RHR) instead of fabricated copy.
     */
    @Test
    fun testV5ReviewFix42MoreOftenBadgeAndTravelDrivers() {
        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "normal",
        ).use {
            tapTag("today.customizeWorkout")
            tapTag("today.preference.benchPress")
            scrollAndAssertDisplayed(waitForTag("today.prefOption.preferred"))
            tapTag("today.prefOption.preferred")
            tapTag("today.prefSave")
            waitUntilTagGone("today.prefSave")

            scrollAndAssertDisplayed(waitForTag("today.exercise.benchPress"))
            waitForText("More often", substring = true).assertIsDisplayed()
            assertNoText("Preferred")
        }

        launchApp(
            seedGym = true,
            tab = "today",
            healthScenario = "travel",
        ).use {
            waitForTag("today.travelBanner").assertIsDisplayed()
            waitForText("Adjusted to local clock (+7h · London).", substring = true)
                .assertIsDisplayed()
            waitForText("7h 42m sleep", substring = true).assertIsDisplayed()
            waitForText("HRV 64 ms", substring = true).assertIsDisplayed()
            waitForText("RHR 51 bpm", substring = true).assertIsDisplayed()
        }
    }

    @Test
    fun todayClockTicksAtTheMinuteAndRefreshesOnResume() {
        val testZone = ZoneId.of("Asia/Kathmandu")
        val clock = object : Clock() {
            @Volatile var now = Instant.parse("2026-06-15T12:14:55Z")
            override fun instant(): Instant = now
            override fun getZone(): ZoneId = testZone
            override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
        }

        withTodayClock(clock) { scenario ->
            assertNow(clock)
            waitForText("· Morning", substring = true).assertIsDisplayed()
            // 17:59:55 -> 18:00 in the injected zone. Only five seconds to the next tick.
            clock.now = clock.now.plusSeconds(5)
            composeRule.mainClock.advanceTimeBy(5_100L)
            assertNow(clock)
            waitForText("· Evening", substring = true).assertIsDisplayed()

            // Another tick without a header phase change or user interaction.
            clock.now = clock.now.plusSeconds(60)
            composeRule.mainClock.advanceTimeBy(60_000L)
            assertNow(clock)

            scenario.moveToState(Lifecycle.State.CREATED)
            clock.now = clock.now.plusSeconds(3_720)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertNow(clock)
        }
    }

    private fun withTodayClock(clock: Clock, test: (ActivityScenario<ComponentActivity>) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testDir = File(context.cacheDir, "uitest-morning-clock").apply { mkdirs() }
        val store = WorkoutStore(
            file = LocalLog(File(testDir, "store-${UUID.randomUUID()}.json")),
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
        val liveAccess = LiveAccess(context, account = "uitest-morning-${UUID.randomUUID()}")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    HearthFitTheme(darkTheme = true) {
                        RootView(
                            store = store,
                            liveAccess = liveAccess,
                            onRequestNotificationPermission = { onResult -> onResult(true) },
                            launchTab = AppTab.Today,
                            useApplicationHealthSession = false,
                            clock = clock,
                        )
                    }
                }
            }

            test(scenario)
        }
    }

    private fun assertNow(clock: Clock = Clock.systemDefaultZone()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val format = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone(clock.zone) }
        val pill = waitForTag("today.nowPill")
        composeRule.waitUntil(DEFAULT_TIMEOUT_MS) {
            val label = format.format(Date.from(clock.instant()))
            val semantics = pill.fetchSemanticsNode().config
            semantics[SemanticsProperties.Text].single().text == "Now · $label" &&
                semantics[SemanticsProperties.ContentDescription].single() ==
                "Now, $label. Double tap to anchor timeline at current time."
        }
        pill.assertIsDisplayed()
    }

    private fun openTrainingSetup() {
        tapTag("onboarding.choice.offline")
        tapTag("onboarding.health.notNow")
        waitForTag("today.title").assertIsDisplayed()
        tapTag("today.settings")
        waitForTag("settings.done").assertIsDisplayed()
        waitForTag("settings.customizeTraining")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        waitForTag("profile.name").assertIsDisplayed()
    }

    private fun finishSetup(gym: String) {
        openTrainingSetup()
        waitForText("Your training profile").assertIsDisplayed()
        waitForTag("profile.name")
        tapTag("setup.next")
        waitForText("How do you want to train?").assertIsDisplayed()
        tapTag("setup.days.3")
        tapTag("setup.next")
        tapTag("setup.$gym")
        tapTag("setup.next")
        waitForTag("setup.weight.benchPress")
        tapTag("setup.next")
        waitForText("Finish setup").assertIsDisplayed()
        tapTag("setup.next")
        waitUntilTagGone("setup.next")
        waitForTag("today.title").assertIsDisplayed()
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
        postWorkout: Boolean = false,
        fontScale: Float? = null,
    ): ActivityScenario<MainActivity> {
        val context = ApplicationProvider.getApplicationContext<HearthFitApplication>()
        // V2 completion is app-scoped, independent of each test's UUID training log.
        if (!seedGym) context.onboardingStore.resetForAppReset()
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
            if (postWorkout) {
                putExtra(EXTRA_POST_WORKOUT, true)
            }
            if (fontScale != null) {
                putExtra(MainActivity.EXTRA_FONT_SCALE, fontScale)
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

    private fun waitForContentDescriptionEquals(
        expected: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    ): SemanticsNodeInteraction {
        val matcher = hasContentDescription(expected, substring = false)
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule
                .onAllNodes(matcher, useUnmergedTree = false)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        return composeRule.onAllNodes(matcher, useUnmergedTree = false).onFirst()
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
        const val EXTRA_POST_WORKOUT = "extra_post_workout"
    }
}

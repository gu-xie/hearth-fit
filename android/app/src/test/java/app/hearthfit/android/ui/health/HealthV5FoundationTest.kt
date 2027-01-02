package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.MORNING_REMINDER_BODY
import app.hearthfit.android.platform.MORNING_REMINDER_DEEP_LINK
import app.hearthfit.android.platform.MORNING_REMINDER_TITLE
import app.hearthfit.android.platform.MorningNotificationPayload
import app.hearthfit.android.platform.MorningReminderNotification
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthV5FoundationTest {

    @Test
    fun verdictWordingSet1RevisedHasZeroSplitCollisionsAndZeroGoodDayToPush() {
        val workoutNames = listOf(
            "Push A",
            "Pull A",
            "Legs A",
            "Upper A",
            "Lower A",
            "30-min Tempo Run (Cardio)",
            "Rest Day",
            "Full Body A",
        )
        val reservedSplitWords = listOf(
            "push", "pull", "legs", "upper", "lower", "cardio", "rest", "full body",
        )
        val scoreCases = listOf(
            Triple(82, false, "Good day to train hard"),
            Triple(68, false, "Good day for steady training"),
            Triple(41, false, "Lighter day suggested"),
            Triple(82, true, "Time to recover"),
            Triple(null, false, "Follow your usual plan"),
        )

        for ((score, dayOff, expected) in scoreCases) {
            val headline = HealthV5Copy.wakeVerdictHeadline(score, dayOff)
            assertEquals(expected, headline)
            assertFalse(headline.contains("Good day to push", ignoreCase = true))
            val tokens = Regex("[a-z]+").findAll(headline.lowercase()).map { it.value }.toList()
            for (workout in workoutNames) {
                for (reserved in reservedSplitWords) {
                    if (reserved.contains(' ')) {
                        assertFalse(
                            "Split phrase '$reserved' collided in '$headline' above '$workout'",
                            headline.lowercase().contains(reserved),
                        )
                    } else {
                        assertFalse(
                            "Split word '$reserved' collided in '$headline' above '$workout'",
                            reserved in tokens,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun polish1AndPolish2CopyContractsHold() {
        // Polish #1: "Why?" when score exists; "Why no score yet?" when building/missing (never "Why —?")
        assertEquals("Why?", HealthV5Copy.whyTriggerLabel(hasScore = true))
        assertEquals("Why no score yet?", HealthV5Copy.whyTriggerLabel(hasScore = false))
        assertFalse(HealthV5Copy.whyTriggerLabel(hasScore = false).contains("—"))

        // Polish #2: Reminder prompt copy without "Local only · No server push"
        assertEquals("Get a quiet nudge when your day is ready", HealthV5Copy.REMINDER_TITLE)
        assertEquals(listOf("6:30 AM", "7:00 AM", "7:30 AM", "8:00 AM"), HealthV5Copy.REMINDER_BACKUP_TIMES)
        assertEquals("Enable reminder", HealthV5Copy.REMINDER_PRIMARY_CTA)
        assertEquals("Not now", HealthV5Copy.REMINDER_SECONDARY_CTA)
        assertFalse(HealthV5Copy.REMINDER_TITLE.contains("Local only", ignoreCase = true))
        assertFalse(HealthV5Copy.REMINDER_TITLE.contains("server push", ignoreCase = true))

        // Bedtime copy variants
        assertEquals("Based on your wake time", HealthV5Copy.bedtimeSurfaceSubtitle(false, true, false))
        assertEquals(
            "Based on your wake time · adjusting to local clock",
            HealthV5Copy.bedtimeSurfaceSubtitle(false, true, true),
        )
        assertEquals(
            "Turn on sleep access to calculate bedtime",
            HealthV5Copy.bedtimeSurfaceSubtitle(true, false, false),
        )
        assertEquals(
            "No wake time recorded yet",
            HealthV5Copy.bedtimeSurfaceSubtitle(false, false, false),
        )
    }

    @Test
    fun section5TalkBackAccessibilityLabelsMatchSpecVerbatim() {
        assertEquals(
            "Readiness gauge: 82 out of 100, High, within your usual range of 68 to 84.",
            HealthV5Copy.readinessGaugeA11yLabel(82, ReadinessBand.High, 68, 84),
        )
        assertEquals(
            "Readiness gauge: 41 out of 100, Lower, below your usual range of 68 to 84.",
            HealthV5Copy.readinessGaugeA11yLabel(41, ReadinessBand.Lower, 68, 84),
        )
        assertEquals(
            "Readiness baseline building: 5 of 7 nights recorded. Score unavailable.",
            HealthV5Copy.readinessGaugeA11yLabel(null, ReadinessBand.Building, recordedNights = 5),
        )
        assertEquals(
            "Readiness score unavailable. Waiting for all three overnight readings.",
            HealthV5Copy.readinessGaugeA11yLabel(null, ReadinessBand.NoScore),
        )
        assertEquals(
            "Wake stop at 7:02 AM. Good day to train hard. Readiness 82, High. Sleep and vitals are strong.",
            HealthV5Copy.wakeStopA11yLabel("7:02 AM", "Good day to train hard", 82, ReadinessBand.High, "Sleep and vitals are strong."),
        )
        assertEquals("Current time 7:45 AM", HealthV5Copy.nowDividerA11yLabel("7:45 AM"))
        assertEquals(
            "Workout stop at 8:00 AM. Push A, Normal mode, 52 minutes, 9 sets, 14,520 lb. Activate Customize to edit lifts in one tap.",
            HealthV5Copy.workoutStopA11yLabel("Push A", "Normal", 52, 9, "14,520 lb", expanded = false),
        )
        assertEquals(
            "Workout stop at 8:00 AM. Push A, Normal mode, 52 minutes, 9 sets, 14,520 lb. Expanded with split, mode, pin, swap, preference, and warm-up controls.",
            HealthV5Copy.workoutStopA11yLabel("Push A", "Normal", 52, 9, "14,520 lb", expanded = true),
        )
        assertEquals(
            "Planned rest day. Rest Day, active recovery. Log workout anyway available.",
            HealthV5Copy.restDayStopA11yLabel(),
        )
        assertEquals(
            "8:00 AM Push A skipped. No problem. Options to move to tomorrow or log anyway.",
            HealthV5Copy.missedWorkoutStopA11yLabel(),
        )
        assertEquals(
            "Second workout at 5:30 PM. Evening Tempo Run, 30 minutes, 5.2 kilometers. Combined daily activity load 91.4.",
            HealthV5Copy.secondWorkoutStopA11yLabel("Evening Tempo Run", 30, 5.2, 91.4),
        )
        assertEquals(
            "Morning reminder prompt. Optional local reminder at 7:00 AM.",
            HealthV5Copy.reminderPromptA11yLabel("7:00 AM"),
        )
        assertEquals(
            "PM review stop. 3 things to review. Collapsed. Activate Review to inspect items.",
            HealthV5Copy.pmAlertsStopA11yLabel(3, expanded = false),
        )
        assertEquals(
            "PM review stop. 3 things to review. Expanded.",
            HealthV5Copy.pmAlertsStopA11yLabel(3, expanded = true),
        )
        assertEquals(
            "PM possible duplicate. Indoor Cycling saved twice. 1 open.",
            HealthV5Copy.pmDuplicateStopA11yLabel("Indoor Cycling", 1),
        )
        assertEquals(
            "Possible duplicate workout. Indoor Cycling: iPhone chose Merge, Pixel chose Keep separate.",
            HealthV5Copy.pmConflictStopA11yLabel(
                title = "Indoor Cycling",
                firstDevice = "iPhone",
                firstChoice = "Merge",
                secondDevice = "Pixel",
                secondChoice = "Keep separate",
            ),
        )
        assertEquals(
            "Travel notice: Time zone changed, plus 7 hours, London. Wake and bedtime are adjusting to local clock.",
            HealthV5Copy.travelBannerA11yLabel(7, "London"),
        )
        assertEquals(
            "Bedtime stop tonight at 11:02 pm. Based on your wake time. Sleep goal 8.0h.",
            HealthV5Copy.bedtimeStopA11yLabel("11:02 pm", "Based on your wake time", "8.0h"),
        )
        assertEquals(
            "Tomorrow stop, Thursday. Pull A, 48 minutes, 9 sets. Opens with Weighted Pull-Ups 3×6.",
            HealthV5Copy.tomorrowStopA11yLabel("Thursday", "Pull A", 48, 9, "Weighted Pull-Ups 3×6"),
        )
    }

    @Test
    fun firstWeekDays1To7AndNightSevenTransitionAreHonestAndNonDestructive() {
        val day1 = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstWeekDay1)
        assertEquals("—", day1.readinessText)
        assertEquals(ReadinessBand.Building, day1.readinessBand)
        assertEquals("Follow your usual plan", day1.wakeHeadline)
        assertEquals("0 of 7 nights", day1.firstWeek?.progressText)
        assertEquals("Baseline in 7 nights", day1.firstWeek?.subtitle)
        assertEquals("Why no score yet?", day1.whyReadinessLabel)

        val day4 = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstWeekDay4)
        assertEquals("—", day4.readinessText)
        assertEquals("3 of 7 nights", day4.firstWeek?.progressText)
        assertEquals("Baseline in 4 nights", day4.firstWeek?.subtitle)

        val day7 = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstWeekDay7)
        assertEquals("—", day7.readinessText)
        assertEquals("6 of 7 nights", day7.firstWeek?.progressText)
        assertEquals("Baseline in 1 night", day7.firstWeek?.subtitle)

        // Night 7 arrives: transitions cleanly to 7 of 7 nights + Baseline ready + score without altering workouts
        val workoutsBefore = day7.core.route.workouts
        val readyDay = requireNotNull(HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.FirstWeekDay7Ready).core.day)
        val transitioned = day7.applyNightSevenArrival(readyDay)
        assertEquals(68, transitioned.readinessScore)
        assertEquals(ReadinessBand.Steady, transitioned.readinessBand)
        assertEquals("Good day for steady training", transitioned.wakeHeadline)
        assertEquals("7 of 7 nights", transitioned.firstWeek?.progressText)
        assertEquals("Baseline ready", transitioned.firstWeek?.subtitle)
        assertEquals(workoutsBefore, transitioned.core.route.workouts)
    }

    @Test
    fun edgeDaysRestTravelAndCollapsed3PlusAlertsBehaveProperly() {
        // Rest day prioritizes "Time to recover" even when readiness is 82
        val rest = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.EdgeRest)
        assertEquals(82, rest.readinessScore)
        assertEquals(ReadinessBand.High, rest.readinessBand)
        assertEquals("Time to recover", rest.wakeHeadline)

        // Travel TZ computes valid bedtime with zero NaN across extreme offsets
        val travel = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.EdgeTravel)
        assertEquals("Based on your wake time · adjusting to local clock", travel.bedtimeSurfaceSubtitle)
        assertNotNull(travel.resolvedBedtimeLabel)
        assertFalse(travel.resolvedBedtimeLabel!!.contains("NaN"))
        for (offset in listOf(-12, -7, 0, 7, 14)) {
            val computed = HealthV5Copy.computeBedtimeLabel(422, 480, offset)
            assertEquals("11:02 pm", computed)
        }

        // 3+ alerts collapses cleanly and decrements live as alerts resolve
        val alerts3 = runBlocking { HealthV5DebugFixtures.uiState(HealthV5DebugScenario.EdgeAlerts3) }
        assertEquals(3, alerts3.totalOpenAlerts)
        assertTrue(alerts3.shouldCollapseAlerts)
        assertEquals("2", alerts3.badgeText)
        val afterDismissStale = alerts3.resolveStaleAlert("stale-fitbit")
        assertEquals(2, afterDismissStale.totalOpenAlerts)
        assertFalse(afterDismissStale.shouldCollapseAlerts)
    }

    @Test
    fun morningReminderNotificationIsStrictlyPrivacySafe() {
        val payload = MorningReminderNotification.defaultPayload()
        assertEquals(MORNING_REMINDER_TITLE, payload.title)
        assertEquals("Your day is ready", payload.body)
        assertEquals(MORNING_REMINDER_BODY, payload.body)
        assertEquals("hearthfit://today?mode=morning", payload.deepLinkUri)
        assertEquals(MORNING_REMINDER_DEEP_LINK, payload.deepLinkUri)
        assertTrue(payload.body.none { it.isDigit() })
        assertFalse(payload.body.contains("HRV", ignoreCase = true))
        assertFalse(payload.body.contains("RHR", ignoreCase = true))
        assertFalse(payload.body.contains("sleep", ignoreCase = true))

        val rejected = runCatching { MorningNotificationPayload(body = "Readiness 82 · 7h 42m sleep") }
        assertTrue(rejected.isFailure)
    }

    @Test
    fun correctnessRulesEnforceZeroFakeBaselinesZeroFakeSourcesZeroCoreTagAndEmptyReleaseTrends() {
        // 1 & 2: Empty state has zero hardcoded baselines, zero fabricated sources, and hides Why?
        val empty = HealthV5UiState()
        assertNull(empty.sleepSourceLabel())
        assertNull(empty.rhrSourceLabel())
        assertNull(empty.hrvSourceLabel())
        assertNull(empty.sleepPrimarySelectionNote)
        for (topic in WhyTopic.entries) {
            assertFalse(empty.canExplain(topic))
            val breakdown = empty.whyBreakdown(topic)
            val combined = (listOf(breakdown.title, breakdown.subtitle) +
                breakdown.rows.flatMap { listOf(it.label, it.value, it.detail) }).joinToString(" | ")
            assertFalse(combined.contains("58 ms"))
            assertFalse(combined.contains("66 ms"))
            assertFalse(combined.contains("53 bpm"))
            assertFalse(combined.contains("Apple Watch Ultra 3"))
            assertFalse(combined.contains("Fitbit Air"))
        }

        // Plain-language sleep primary note uses real canonical SleepEntry source
        val normal = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.Normal)
        assertEquals(
            "Using Ultra 3 because it recorded detailed sleep stages",
            normal.sleepPrimarySelectionNote,
        )

        // 3: Zero "+1 Core tag" across all debug fixture scenarios
        for (scenario in HealthV5DebugScenario.entries) {
            val state = HealthV5DebugFixtures.previewUiState(scenario)
            for (meta in state.feedMeta?.workoutMetaByIds?.values.orEmpty()) {
                assertFalse(meta.richnessSummary.contains("Core tag", ignoreCase = true))
                assertFalse(meta.plainSourceReason.contains("Core tag", ignoreCase = true))
            }
        }

        // 4: Default/release state has empty trends with zero "synced from vault"
        assertFalse(empty.vaultConnected)
        assertTrue(empty.trendPoints.isEmpty())
        for (window in TrendWindow.entries) {
            for (metric in TrendMetricKey.entries) {
                val series = empty.trendChartSeries(metric, window)
                assertFalse(series.hasData)
                assertTrue(series.points.isEmpty())
                assertNull(series.median)
                assertNull(series.sourceLabel)
                assertFalse(series.directionalReadout.contains("synced from vault", ignoreCase = true))
                assertFalse(series.disclaimer.contains("synced from vault", ignoreCase = true))
            }
        }
    }
}

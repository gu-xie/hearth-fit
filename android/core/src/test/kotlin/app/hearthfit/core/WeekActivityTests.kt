package app.hearthfit.core

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.WeekFields
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WeekActivityTests {
    private val today = LocalDate.of(2026, 10, 15)
    private val zone = ZoneOffset.UTC
    private val now = today.atTime(12, 0).toInstant(zone)

    private fun workout(activity: HealthWorkout.Activity, offset: Long, hour: Int = 8): HealthWorkout {
        val start = today.plusDays(offset).atTime(hour, 0).toInstant(zone)
        val seconds = if (activity == HealthWorkout.Activity.walk) 1680L else 3000L
        return HealthWorkout(UUID.randomUUID(), "Session", activity, "Watch", start, start.plusSeconds(seconds), seconds.toDouble())
    }

    @Test fun fixtureWeekReconcilesWithTodayAndFollowsCalendar() {
        val imports = listOf(
            workout(HealthWorkout.Activity.strength, -4), workout(HealthWorkout.Activity.run, -3),
            workout(HealthWorkout.Activity.walk, -2), workout(HealthWorkout.Activity.strength, -1, 15),
            workout(HealthWorkout.Activity.ride, -1),
        )
        val readings = mapOf(today to WeekDayReadings(steps = 0), today.minusDays(1) to WeekDayReadings(steps = 8420))
        val week = WeekActivitySummary(today, now, emptyList(), imports = imports, readings = readings,
            nextSplit = Split.legs, zone = zone, weekFields = WeekFields.SUNDAY_START)
        assertEquals(listOf(WeekDayKind.Strength, WeekDayKind.Cardio, WeekDayKind.Light, WeekDayKind.Mixed,
            WeekDayKind.Rest, WeekDayKind.Ahead, WeekDayKind.Ahead), week.days.map { it.kind })
        assertEquals(listOf(50, 50, 28, 100, 0, 0, 0), week.days.map { it.minutes })
        assertEquals(listOf(WeekActivity.Cardio, WeekActivity.FullBody), week.days[3].sessions.map { it.activity })
        assertEquals(4, week.activeDays)
        assertEquals(today.minusDays(1), week.selectedDate)
        for (day in week.days) assertEquals(day.timeline.scorecard.accumulatedStrain ?: 0.0, day.total, 0.0001)
        val live = WeekActivitySummary(today, now, emptyList(), imports = imports + workout(HealthWorkout.Activity.run, 0),
            readings = readings, nextSplit = Split.legs, zone = zone, weekFields = WeekFields.ISO)
        assertEquals(today.minusDays(3), live.days.first().date)
        assertEquals(today, live.selectedDate)
        assertEquals(WeekDayKind.Cardio, live.days[3].kind)
    }

    @Test fun ringIdentitiesFollowClassifiedDaysSessionsAndTomorrowOnly() {
        val imports = listOf(workout(HealthWorkout.Activity.run, -3), workout(HealthWorkout.Activity.walk, -2),
            workout(HealthWorkout.Activity.strength, -1, 15), workout(HealthWorkout.Activity.ride, -1))
        fun week(recovery: Int?) = WeekActivitySummary(today, now, emptyList(), imports = imports,
            readings = mapOf(today to WeekDayReadings(steps = 0, recovery = recovery)), nextSplit = Split.legs,
            zone = zone, weekFields = WeekFields.SUNDAY_START)
        val summary = week(null)
        val rings = summary.rings()
        assertEquals(WeekActivity.Legs, summary.suggestion)
        assertEquals(listOf(null, WeekActivity.Cardio, WeekActivity.Cardio, WeekActivity.FullBody,
            WeekActivity.Rest, WeekActivity.Legs, null), rings.map { it.activity })
        assertEquals(listOf("—", "♥", "◌", "✦", "☾", "▲", "—"), rings.map { it.glyph })
        assertEquals(rings[3].day.sessions.map { it.activity }, rings[3].captions.map { it.activity })
        assertEquals(WeekActivity.FullBody, rings[3].day.strengthActivity)
        assertEquals(WeekActivity.Cardio, rings[3].day.cardioActivity)
        assertEquals(summary.days.map { it.activity }, summary.rings(showSuggestion = false).map { it.activity })
        assertEquals(listOf(WeekActivity.Push, WeekActivity.Pull, WeekActivity.Legs),
            TrainingGroup.splitGroups.mapNotNull { WeekActivity.from(it) })
        assertNull(WeekActivity.from(TrainingGroup.core))
        val low = week(30)
        assertEquals(low.suggestion, low.rings()[5].activity)
        assertEquals(WeekActivity.Rest.glyph, low.rings()[5].glyph)
    }

    @Test fun thresholdsAndGaps() {
        val lift = WeekSession(WeekActivity.Push, "Push", 30, 6.0)
        fun classify(strength: Double, cardio: Double) =
            WeekClassifier.classify(strength, cardio, 30, listOf(lift), WeekDayReadings())
        assertEquals(WeekDayKind.Strength, classify(6.0, 4.0))
        assertEquals(WeekDayKind.Mixed, classify(5.0, 5.0))
        assertEquals(WeekDayKind.Cardio, classify(4.0, 6.0))
        assertEquals(WeekDayKind.Missing, WeekClassifier.classify(0.0, 0.0, 0, emptyList(), WeekDayReadings()))
        assertEquals(WeekDayKind.Planned, WeekClassifier.classify(0.0, 0.0, 0, emptyList(), WeekDayReadings(planned = true)))
        assertEquals(WeekDayKind.Light, WeekClassifier.classify(0.0, 1.0, 20, emptyList(), WeekDayReadings()))
        assertEquals(WeekDayKind.Rest, WeekClassifier.classify(0.0, 0.0, 19, emptyList(), WeekDayReadings()))
        assertEquals(WeekActivity.entries.toList(), listOf(Split.push, Split.pull, Split.legs, Split.upper, Split.lower, Split.full)
            .map(WeekActivity::from) + listOf(WeekActivity.Cardio, WeekActivity.Rest))
    }

    @Test fun nativeSessionAndItsWatchCopyCountOnceAcrossEightWeeks() {
        val start = today.atTime(8, 0).toInstant(zone)
        val lift = PlannedLift(exercise = Exercise.benchPress, sets = listOf(SetTarget(load = 135.0, reps = 8)))
        val plan = WorkoutPlan(gym = Gym.starters[0], split = Split.pull, minutes = 50, lifts = listOf(lift), isReplay = true)
        var session = TrainingSession.create(plan, start)
        session = session.recording(requireNotNull(session.next), 135.0, 8, 2, start.plusSeconds(300))
            .finishing(start.plusSeconds(3000))
        val history = (1L..55L).map { workout(HealthWorkout.Activity.run, -it) } + workout(HealthWorkout.Activity.strength, 0)
        val began = System.nanoTime()
        val week = WeekActivitySummary(today, now, listOf(session), imports = history,
            nextSplit = Split.legs, zone = zone, weekFields = WeekFields.SUNDAY_START)
        assertTrue(System.nanoTime() - began < 300_000_000L)
        assertEquals(listOf(WeekActivity.Pull), week.days[4].sessions.map { it.activity })
        assertEquals(1, week.days[4].sets)
        assertEquals(WorkoutAutoRater.rate(session).strainContribution, week.days[4].strength)
    }

    @Test fun patternAndRecovery() {
        val history = listOf(WeekDayKind.Strength, WeekDayKind.Cardio, WeekDayKind.Rest,
            WeekDayKind.Strength, WeekDayKind.Cardio, WeekDayKind.Rest, WeekDayKind.Strength)
        assertEquals(WeekActivity.Cardio, WeekClassifier.suggest(history, 40, Split.legs))
        assertEquals(WeekActivity.Rest, WeekClassifier.suggest(history, 39, Split.legs))
        assertEquals(WeekActivity.Legs, WeekClassifier.suggest(history.dropLast(1), 82, Split.legs))
        assertNull(WeekClassifier.suggest(history + List(14) { WeekDayKind.Missing }, null, Split.legs))
    }
}

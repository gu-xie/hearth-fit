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
        assertEquals(listOf(WeekDayKind.Strength, WeekDayKind.Cardio, WeekDayKind.Rest, WeekDayKind.Mixed,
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
        assertEquals(listOf(null, WeekActivity.Cardio, WeekActivity.Rest, WeekActivity.FullBody,
            WeekActivity.Rest, WeekActivity.Legs, null), rings.map { it.activity })
        assertEquals(listOf("—", "♥", "☾", "✦", "☾", "▲", "—"), rings.map { it.glyph })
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

    private fun todayRing(vararg imports: HealthWorkout, steps: Int? = null) =
        WeekActivitySummary(today, now, emptyList(), imports = imports.toList(),
            readings = mapOf(today to WeekDayReadings(steps = steps)), nextSplit = Split.legs, zone = zone)
            .rings().single { it.day.date == today }

    @Test fun stepsAloneAreRestEvenAboveTheOldCardioThreshold() {
        val ring = todayRing(steps = 18_000)
        assertEquals(WeekDayKind.Rest, ring.day.kind)
        assertEquals(WeekActivity.Rest.glyph, ring.glyph)
        assertNull(ring.day.cardioActivity)
        assertNull(ring.walkNote)
        assertEquals("0 sets", ring.metric)
        assertEquals(18.0, ring.day.total)
        assertEquals("0% strength · 100% light activity", ring.shares)
        val feed = TodayTimelinePresentationBuilder.build(ring.day.timeline, zone = zone)
        assertEquals(WeekDayKind.Rest, feed.dayKind)
        assertEquals(TodayPastFeedCardModel.Kind.Steps, feed.pastFeedItems.single().kind)
    }

    @Test fun walksStayOnTheRestDayTimelineWithTheirStrainAndCalories() {
        val walk = workout(HealthWorkout.Activity.walk, 0).copy(title = "Morning walk", kilocalories = 120.0)
        val ring = todayRing(walk, steps = 8_000)
        assertEquals(WeekDayKind.Rest, ring.day.kind)
        assertEquals("0 sets", ring.metric)
        assertEquals("☾ Rest", ring.names.single())
        assertEquals("◌ Walk 28 min", ring.walkNote)
        assertNull(ring.day.cardioActivity)
        assertEquals(120.0, ring.day.workouts.single().kilocalories)
        assertEquals(8.0 + WorkoutAutoRater.rate(walk).strainContribution, ring.day.total)
        assertEquals(ring.day.total, ring.day.timeline.scorecard.accumulatedStrain)
        val feed = TodayTimelinePresentationBuilder.build(ring.day.timeline, zone = zone)
        assertEquals(WeekDayKind.Rest, feed.dayKind)
        val card = feed.pastFeedItems.first()
        assertEquals(TodayPastFeedCardModel.Kind.LightActivity, card.kind)
        assertEquals("◌ Walk · 28 min", card.displayTitle)
        assertEquals("Walk · 28 min", feed.latestPastPeekTitle)
        assertNull(card.formattedStrainChip)
        assertTrue(feed.isRecordedRest)
        assertEquals(walk.id.toString(), card.workoutId)
        assertTrue(card.strainPoints > 0)
    }

    @Test fun multipleWalksShareOneNoteButRetainSeparateDetails() {
        val ring = todayRing(workout(HealthWorkout.Activity.walk, 0), workout(HealthWorkout.Activity.walk, 0, 10))
        assertEquals(WeekDayKind.Rest, ring.day.kind)
        assertEquals("0 sets", ring.metric)
        assertEquals("◌ Walk 56 min", ring.walkNote)
        assertEquals(2, ring.day.timeline.pastItems.size)
    }

    @Test fun walkingAndStepLoadCannotTurnStrengthIntoMixedOrCardio() {
        val lift = workout(HealthWorkout.Activity.strength, 0)
        val walk = workout(HealthWorkout.Activity.walk, 0, 10)
        val ring = todayRing(lift, walk, steps = 50_000)
        assertEquals(WeekDayKind.Strength, ring.day.kind)
        assertEquals(WeekActivity.FullBody, ring.activity)
        assertEquals("◌ Walk 28 min", ring.walkNote)
        assertEquals(listOf("✦ Strength"), ring.names)
        assertEquals(WeekDayKind.Strength, TodayTimelinePresentationBuilder.build(ring.day.timeline, zone = zone).dayKind)
        assertEquals(WeekDayKind.Mixed, todayRing(lift, walk.copy(activity = HealthWorkout.Activity.run)).day.kind)
    }

    @Test fun cardioRequiresANonWalkingCardioWorkout() {
        val walk = workout(HealthWorkout.Activity.walk, 0)
        for ((activity, title) in listOf(
            HealthWorkout.Activity.run to "Run", HealthWorkout.Activity.ride to "Peloton",
            HealthWorkout.Activity.row to "Row", HealthWorkout.Activity.swim to "Swim",
            HealthWorkout.Activity.legs to "Elliptical", HealthWorkout.Activity.legs to "Stair climbing",
            HealthWorkout.Activity.mixed to "HIIT",
        )) {
            val cardio = workout(activity, 0, 10).copy(title = title)
            val ring = todayRing(walk, cardio)
            assertEquals(WeekDayKind.Cardio, ring.day.kind, title)
            assertEquals(WeekDayKind.Cardio, TodayTimelinePresentationBuilder.build(ring.day.timeline, zone = zone).dayKind, title)
        }
        assertEquals(WeekDayKind.Rest, todayRing(workout(HealthWorkout.Activity.other, 0).copy(title = "Yoga")).day.kind)
    }

    @Test fun hikingUsesWalkingPaceIncludingTheBoundaryAndMissingPace() {
        val hike = workout(HealthWorkout.Activity.legs, 0).copy(title = "Hiking") // 50 minutes
        for (meters in listOf(null, 3000.0, 6000.0, 6001.0)) {
            val ring = todayRing(hike.copy(distanceMeters = meters))
            val expected = if (meters == 6001.0) WeekDayKind.Cardio else WeekDayKind.Rest
            assertEquals(expected, ring.day.kind)
            assertEquals(expected, TodayTimelinePresentationBuilder.build(ring.day.timeline, zone = zone).dayKind)
        }
        assertEquals(WeekDayKind.Rest, todayRing(hike.copy(title = "Trail loop", hiking = true)).day.kind)
        assertEquals(WeekDayKind.Cardio, todayRing(hike.copy(title = "Stairs", hiking = false)).day.kind)
    }

    @Test fun recentWalkDaysSuggestRestEvenWhenTheyCrossAWeekBoundary() {
        val walks = (0L..7L).map { workout(HealthWorkout.Activity.walk, -it) }
        val week = WeekActivitySummary(today, now, emptyList(), imports = walks, nextSplit = Split.legs,
            zone = zone, weekFields = WeekFields.SUNDAY_START)
        assertEquals(WeekActivity.Rest, week.suggestion)
        assertEquals(WeekActivity.Rest, week.rings().single { it.day.date == week.tomorrow }.suggestion)
        val past = WeekActivitySummary(today.minusWeeks(1), now, emptyList(), imports = walks,
            nextSplit = Split.legs, zone = zone, weekFields = WeekFields.SUNDAY_START)
        assertEquals(WeekDayKind.Rest, past.days.last().kind)
    }

    @Test fun gapsAndPlansStayDistinctFromRest() {
        assertEquals(WeekDayKind.Missing, WeekClassifier.classify(emptyList()))
        assertEquals(WeekDayKind.Planned, WeekClassifier.classify(emptyList(), WeekDayReadings(planned = true)))
        assertEquals(WeekDayKind.Rest, WeekClassifier.classify(emptyList(), WeekDayReadings(activeMinutes = 30)))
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

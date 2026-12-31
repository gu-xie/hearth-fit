package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.abs

class WeekClassifierTests {

    private val utc = ZoneOffset.UTC

    private fun makeStrengthSession(day: LocalDate, hour: Int = 12, durationMinutes: Long = 45L): TrainingSession {
        val start = day.atTime(hour, 0).toInstant(utc)
        val gym = Gym.starters[0]
        val lift = PlannedLift(Exercise.benchPress, List(4) { SetTarget(135.0, 8) })
        var session = TrainingSession.create(WorkoutPlan(gym, Split.push, 45, listOf(lift), isReplay = true), start)
        for (i in 0 until 4) {
            session = session.recording(session.next!!, 135.0, 8, 2, start.plusSeconds((i + 1) * 300L))
        }
        return session.finishing(start.plusSeconds(durationMinutes * 60L))
    }

    private fun makeRun(day: LocalDate, hour: Int = 8, durationMinutes: Long = 50L): HealthWorkout {
        val start = day.atTime(hour, 0).toInstant(utc)
        val base = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = start,
            endedAt = start.plusSeconds(durationMinutes * 60L),
            duration = (durationMinutes * 60L).toDouble(),
            distanceMeters = 2.01 * 1609.344,
            averageHeartRate = 153.0,
            maximumHeartRate = 181.0,
            rawSource = "com.fitbit.FitbitMobile",
        )
        return base.copy(autoRating = WorkoutAutoRater.rate(base))
    }

    private fun makeWalk(day: LocalDate, hour: Int = 8, durationMinutes: Long = 30L): HealthWorkout {
        val start = day.atTime(hour, 0).toInstant(utc)
        val base = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Walking",
            activity = HealthWorkout.Activity.walk,
            source = "Apple Watch",
            startedAt = start,
            endedAt = start.plusSeconds(durationMinutes * 60L),
            duration = (durationMinutes * 60L).toDouble(),
        )
        return base.copy(autoRating = WorkoutAutoRater.rate(base))
    }

    @Test
    fun fiveFixtureDaysClassifyCorrectlyAndMatchSection11Within1Point() {
        val day = LocalDate.of(2026, 12, 31)
        val now = day.atTime(20, 0).toInstant(utc)

        val session = makeStrengthSession(day, hour = 12, durationMinutes = 45L)
        val run = makeRun(day, hour = 8, durationMinutes = 50L)
        val walk = makeWalk(day, hour = 8, durationMinutes = 30L)

        val expectedStrengthStrain = 45.0 * WorkoutAutoRater.rate(session).effort / 5.0
        val expectedRunStrain = 50.0 * run.autoRating!!.effort / 5.0
        val expectedWalkStrain = 30.0 * walk.autoRating!!.effort / 5.0

        val strengthOnly = WeekClassifier.classifyDay(day, sessions = listOf(session), now = now, zone = utc)
        assertEquals(WeekDayActivityType.strength, strengthOnly.type)
        assertTrue(strengthOnly.isActive)
        assertTrue(abs(strengthOnly.strengthStrain - expectedStrengthStrain) < 1.0)
        assertEquals(0.0, strengthOnly.cardioStrain, 1e-6)

        val runOnly = WeekClassifier.classifyDay(day, importedWorkouts = listOf(run), now = now, zone = utc)
        assertEquals(WeekDayActivityType.cardio, runOnly.type)
        assertTrue(runOnly.isActive)
        assertTrue(abs(runOnly.cardioStrain - expectedRunStrain) < 1.0)
        assertEquals(0.0, runOnly.strengthStrain, 1e-6)

        val mixed = WeekClassifier.classifyDay(
            day,
            sessions = listOf(session),
            importedWorkouts = listOf(run),
            now = now,
            zone = utc,
        )
        assertEquals(WeekDayActivityType.mixed, mixed.type)
        assertTrue(mixed.isActive)
        assertTrue(abs(mixed.strengthStrain - expectedStrengthStrain) < 1.0)
        assertTrue(abs(mixed.cardioStrain - expectedRunStrain) < 1.0)
        assertTrue(abs(mixed.totalStrain - (expectedStrengthStrain + expectedRunStrain)) < 1.0)

        val walkOnly = WeekClassifier.classifyDay(day, importedWorkouts = listOf(walk), now = now, zone = utc)
        assertEquals(WeekDayActivityType.light, walkOnly.type)
        assertTrue(walkOnly.isActive)
        assertTrue(abs(walkOnly.cardioStrain - expectedWalkStrain) < 1.0)

        val restDay = WeekClassifier.classifyDay(day, now = now, zone = utc)
        assertEquals(WeekDayActivityType.rest, restDay.type)
        assertFalse(restDay.isActive)
        assertEquals(0.0, restDay.totalStrain, 1e-6)
    }

    @Test
    fun nextDaySuggestionFollowsAlternationPatternUnlessRecoveryBelow40() {
        val start = LocalDate.of(2026, 12, 18)
        val pattern = listOf(
            WeekDayActivityType.strength,
            WeekDayActivityType.cardio,
            WeekDayActivityType.rest,
            WeekDayActivityType.strength,
            WeekDayActivityType.cardio,
            WeekDayActivityType.rest,
            WeekDayActivityType.strength,
        )
        val days = pattern.mapIndexed { idx, type ->
            WeekDayClassification(
                date = start.plusDays(idx.toLong()),
                type = type,
                isFuture = false,
                strengthStrain = if (type == WeekDayActivityType.strength) 64.0 else 0.0,
                cardioStrain = if (type == WeekDayActivityType.cardio) 70.0 else 0.0,
                totalStrain = if (type == WeekDayActivityType.rest) 0.0 else 65.0,
                strainTarget = 70.0,
                activeMinutes = if (type == WeekDayActivityType.rest) 0.0 else 45.0,
                workoutCount = if (type == WeekDayActivityType.rest) 0 else 1,
            )
        }

        val afterStrength = WeekClassifier.suggestNextDay(days, todayRecovery = 75)
        assertEquals(NextDaySuggestionKind.cardio, afterStrength.kind)
        assertFalse(afterStrength.isLowRecoveryOverride)

        val lowRecovery = WeekClassifier.suggestNextDay(days, todayRecovery = 35)
        assertEquals(NextDaySuggestionKind.rest, lowRecovery.kind)
        assertTrue(lowRecovery.isLowRecoveryOverride)

        val withCardio = days + WeekDayClassification(
            date = start.plusDays(7),
            type = WeekDayActivityType.cardio,
            isFuture = false,
            strengthStrain = 0.0,
            cardioStrain = 70.0,
            totalStrain = 70.0,
            strainTarget = 70.0,
            activeMinutes = 50.0,
            workoutCount = 1,
        )
        assertEquals(NextDaySuggestionKind.rest, WeekClassifier.suggestNextDay(withCardio, todayRecovery = 75).kind)

        val withRest = withCardio + WeekDayClassification(
            date = start.plusDays(8),
            type = WeekDayActivityType.rest,
            isFuture = false,
            strengthStrain = 0.0,
            cardioStrain = 0.0,
            totalStrain = 0.0,
            strainTarget = 70.0,
            activeMinutes = 0.0,
            workoutCount = 0,
        )
        assertEquals(
            NextDaySuggestionKind.strength,
            WeekClassifier.suggestNextDay(withRest, todayRecovery = 80, preferredNextSplit = Split.push).kind,
        )
    }

    @Test
    fun eightWeeksBenchmarkCompletesWellUnder300Ms() {
        val start = LocalDate.of(2026, 11, 1)
        val today = start.plusDays(55)
        val sessions = mutableListOf<TrainingSession>()
        val imports = mutableListOf<HealthWorkout>()
        val passive = HashMap<LocalDate, WeekDayPassiveMetrics>()

        for (offset in 0 until 56) {
            val day = start.plusDays(offset.toLong())
            when (offset % 3) {
                0 -> {
                    sessions.add(makeStrengthSession(day, hour = 12, durationMinutes = 45L))
                    passive[day] = WeekDayPassiveMetrics(steps = 6_500, recoveryScore = 78)
                }
                1 -> {
                    imports.add(makeRun(day, hour = 8, durationMinutes = 50L))
                    passive[day] = WeekDayPassiveMetrics(steps = 9_200, recoveryScore = 72)
                }
                else -> {
                    passive[day] = WeekDayPassiveMetrics(steps = 1_500, activeMinutes = 10.0, recoveryScore = 84)
                }
            }
        }

        val t0 = System.nanoTime()
        val summary = WeekClassifier.classifyRange(
            startDay = start,
            dayCount = 56,
            today = today,
            sessions = sessions,
            importedWorkouts = imports,
            passiveByDay = passive,
            todayRecovery = 78,
            zone = utc,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        assertTrue("Expected < 300 ms for 8 weeks, took $elapsedMs ms", elapsedMs < 300.0)
        assertEquals(56, summary.days.size)
        assertTrue(summary.activeDaysCount > 30)
    }
}

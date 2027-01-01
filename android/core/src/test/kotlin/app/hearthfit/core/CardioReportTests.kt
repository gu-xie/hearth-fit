package app.hearthfit.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class CardioReportTests {
    private val start = Instant.ofEpochSecond(1780000000)
    private fun workout(source: String, ride: Boolean = false, miles: Int = 5) = HealthWorkout(
        UUID.randomUUID(), if (ride) "Indoor ride" else "Running",
        if (ride) HealthWorkout.Activity.ride else HealthWorkout.Activity.run,
        source, start, start.plusSeconds(2700), 2700.0, miles * 1609.344,
    )

    @Test fun reportStates() {
        for (state in listOf("outdoor", "indoor", "missing-hr", "duplicate", "long", "offline", "calories-fallback", "route-off")) {
            val miles = if (state == "long") 26 else 5
            val w = workout("Fitbit", state == "indoor", miles)
            val data = CardioWorkoutSamples(
                heartRateSamples = if (state == "missing-hr") emptyList() else
                    List(45) { HeartRateSample(start.plusSeconds(it * 60L), 125.0) },
                distanceSamples = listOf(DistanceIntervalSample(start, w.endedAt, w.distanceMeters!!)),
                routeAvailability = if (state == "route-off") RouteAvailability.RequiresForegroundConsent else RouteAvailability.Unavailable,
                activeCaloriesTotalKcal = if (state == "calories-fallback") 40.0 else null,
                totalCaloriesTotalKcal = if (state == "calories-fallback") 615.0 else null,
            )
            val result = cardioReport(w, data, HealthSettings(), null, TodayTimelineBuilder.build(w.endedAt),
                if (state == "duplicate") workout("Peloton") else null, null, w.endedAt.takeIf { state == "offline" },
                WeekActivitySummary(start.atZone(ZoneOffset.UTC).toLocalDate(), w.endedAt, emptyList(),
                    imports = listOf(w), nextSplit = Split.legs, zone = ZoneOffset.UTC))
            assertFalse(result.toString().contains(w.id.toString()))
            assertEquals(JsonNull, result["defaultRpe"])
            assertEquals(state == "indoor", result.getValue("isIndoor").jsonPrimitive.boolean)
            assertEquals(result["isIndoor"], result["isRide"])
            assertEquals(state == "missing-hr", result.getValue("samples").jsonArray.isEmpty())
            assertEquals(if (state == "missing-hr") 0 else 5, result.getValue("zones").jsonArray.size)
            val splits = result.getValue("splits").jsonObject
            assertEquals(miles, splits.getValue("mi").jsonArray.size)
            assertTrue(splits.getValue("km").jsonArray.size > miles)
            assertEquals(state == "offline", result["id"] == JsonPrimitive("offline"))
            assertEquals(state == "route-off", result["routeMode"] == JsonPrimitive("route-off"))
            assertEquals(state == "duplicate", result["duplicateSource"] == JsonPrimitive("Peloton"))
            if (state == "calories-fallback") {
                val calories = result.getValue("calories").jsonObject
                assertEquals(JsonPrimitive(615), calories["value"])
                assertEquals(JsonPrimitive(true), calories["fallbackApplied"])
            } else assertNull(result["calories"])
        }
    }

    @Test fun tomorrowMatchesWeekForTheSameHistoryAndReadings() {
        val w = workout("Fitbit")
        val today = start.atZone(ZoneOffset.UTC).toLocalDate()
        val previous = today.minusDays(1)
        val earlier = today.minusDays(2)
        // Keep the workout and its load fixed while Week changes its prediction.
        val scenarios = listOf(
            emptyMap<java.time.LocalDate, WeekDayReadings>() to null,
            mapOf(today to WeekDayReadings(recovery = 39)) to WeekActivity.Rest,
            mapOf(earlier to WeekDayReadings(steps = 5000), previous to WeekDayReadings(steps = 5000)) to WeekActivity.Cardio,
            mapOf(earlier to WeekDayReadings(steps = 0), previous to WeekDayReadings(steps = 0)) to WeekActivity.Legs,
        )
        for ((readings, expected) in scenarios) {
            val week = WeekActivitySummary(today, w.endedAt, emptyList(), imports = listOf(w),
                readings = readings, nextSplit = Split.legs, zone = ZoneOffset.UTC)
            assertEquals(expected, week.suggestion)
            val detail = cardioReport(w, CardioWorkoutSamples(), HealthSettings(), null,
                TodayTimelineBuilder.build(w.endedAt), null, null, null, week)
            assertEquals(week.suggestion?.title, detail.getValue("weekSuggestion").jsonPrimitive.contentOrNull)
        }
    }

    @Test fun decisionsPreserveOriginalsAndUndo() {
        val dir = Files.createTempDirectory("cardio-report").toFile()
        try {
            val store = WorkoutStore(file = LocalLog(File(dir, "log.json")))
            assertTrue(store.save { it.copy(health = HealthSettings(importWorkouts = true)) })
            val a = workout("Fitbit")
            val b = workout("Peloton")
            val health = store.health
            health.seedStoredWorkouts(listOf(a,b))
            for (choice in ImportDecision.Choice.entries) {
                assertTrue(health.decide(a, store, b, choice))
                assertEquals(if (choice == ImportDecision.Choice.both) 2 else 1, health.workouts.size)
                assertTrue(health.workouts.contains(if (choice == ImportDecision.Choice.second) b else a))
                if (choice == ImportDecision.Choice.linked) {
                    assertTrue(health.editWorkout(a.id, ImportedWorkoutUserEdits(title = "Morning run"), store))
                    assertTrue(health.editWorkout(a.id, null, store))
                }
                assertEquals(choice, health.reportPair(a, store).second)
                assertTrue(health.decide(a, store, b))
                assertEquals(2, health.workouts.size)
            }
            assertTrue(health.decide(a, store, deleted = true))
            assertEquals(listOf(b), health.workouts)
            assertTrue(health.decide(a, store, deleted = false))
            assertEquals(2, health.workouts.size)
            assertFalse(workout("com.unknown.app").reportSource.contains('.'))
        } finally { dir.deleteRecursively() }
    }
}

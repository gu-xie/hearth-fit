package app.hearthfit.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

class DayPlanOverrideTests {
    @get:Rule
    val folder = TemporaryFolder()

    private val dayOne: Instant = Instant.parse("2028-01-10T12:00:00Z")
    private val dayTwo: Instant = Instant.parse("2028-01-11T12:00:00Z")

    private fun seededStore(file: File, clock: () -> Instant = { dayOne }): WorkoutStore {
        val store = WorkoutStore(file = LocalLog(file), now = clock)
        if (store.log.gym == null) {
            assertTrue(
                store.finishSetup(
                    TrainingSetup(
                        goal = TrainingGoal.balanced,
                        days = 3,
                        minutes = 45,
                        gym = Gym.starters.first(),
                        startWithSuggestions = true,
                    ),
                ),
            )
        }
        return store
    }

    @Test
    fun cardioAndRestOverridesPersistAcrossReloadAndSerializeInTrainingLog() {
        val file = File(folder.root, "training-override.json")
        val store = seededStore(file)
        assertNull(store.activeDayPlanOverride)
        assertNull(store.state.value.dayPlanOverride)

        // Cardio override persists to disk and survives reload
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertEquals(DayPlanKind.cardio, store.activeDayPlanOverride)
        assertEquals(DayPlanKind.cardio, store.state.value.dayPlanOverride)
        val reloadedCardio = WorkoutStore(file = LocalLog(file), now = { dayOne })
        assertEquals(DayPlanKind.cardio, reloadedCardio.activeDayPlanOverride)
        assertEquals(DayPlanKind.cardio, reloadedCardio.state.value.dayPlanOverride)

        // Rest override persists to disk and round-trips through TrainingLog JSON (sync-ready)
        assertTrue(reloadedCardio.selectDayPlan(DayPlanKind.rest))
        assertEquals(DayPlanKind.rest, reloadedCardio.activeDayPlanOverride)
        val reloadedRest = WorkoutStore(file = LocalLog(file), now = { dayOne })
        assertEquals(DayPlanKind.rest, reloadedRest.activeDayPlanOverride)

        val encoded = Json.encodeToString(reloadedRest.log)
        val decoded = Json.decodeFromString<TrainingLog>(encoded)
        assertEquals(reloadedRest.log.dayPlanOverride, decoded.dayPlanOverride)
        assertEquals(DayPlanKind.rest, decoded.dayPlanOverride?.kind)
    }

    @Test
    fun switchingToStrengthSplitOrResumingRotationClearsDayPlanOverride() {
        val file = File(folder.root, "training-clear.json")
        val store = seededStore(file)

        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertEquals(DayPlanKind.cardio, store.activeDayPlanOverride)

        store.switchTo(Split.push)
        assertNull(store.activeDayPlanOverride)
        assertNull(store.log.dayPlanOverride)
        assertNull(WorkoutStore(file = LocalLog(file), now = { dayOne }).activeDayPlanOverride)

        assertTrue(store.selectDayPlan(DayPlanKind.rest))
        assertEquals(DayPlanKind.rest, store.activeDayPlanOverride)

        store.resumeRotation()
        assertNull(store.activeDayPlanOverride)
        assertNull(store.log.dayPlanOverride)
    }

    @Test
    fun yesterdayOverrideDoesNotApplyToday() {
        val file = File(folder.root, "training-rollover.json")
        val yesterdayStore = seededStore(file, clock = { dayOne })
        assertTrue(yesterdayStore.selectDayPlan(DayPlanKind.rest))
        assertEquals(DayPlanKind.rest, yesterdayStore.activeDayPlanOverride)

        val todayStore = WorkoutStore(file = LocalLog(file), now = { dayTwo })
        assertNull(todayStore.activeDayPlanOverride)
        assertNull(todayStore.state.value.dayPlanOverride)
    }
}

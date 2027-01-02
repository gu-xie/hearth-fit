package app.hearthfit.android.ui

import app.hearthfit.android.ui.health.EdgeDayMode
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.core.DayPlanKind
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.WorkoutStore
import app.hearthfit.core.isValid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StartWorkoutTest {
    @get:Rule val folder = TemporaryFolder()

    private fun store() = WorkoutStore(LocalLog(File(folder.root, "training.json"))).apply {
        check(choose(Gym.starters[2]))
    }

    @Test
    fun strengthDraftBehindRestOrCardioIsOnlyARecommendation() {
        val store = store()
        val today = HealthV5UiState()
        assertTrue(today.hasPlannedWorkout(store))
        assertFalse(today.copy(edgeDayMode = EdgeDayMode.RestDay).hasPlannedWorkout(store))
        assertFalse(today.copy(missedWorkoutMovedToTomorrow = true).hasPlannedWorkout(store))
        for (kind in listOf(DayPlanKind.rest, DayPlanKind.cardio)) {
            assertTrue(store.selectDayPlan(kind))
            assertFalse(today.hasPlannedWorkout(store))
            assertTrue(store.clearDayPlanOverride())
            assertTrue(today.hasPlannedWorkout(store))
        }
    }

    @Test
    fun emptyWorkoutPersistsUntilDiscardOrFirstLiftWithoutAllowingASecondSession() {
        val store = store()
        assertTrue(store.startEmpty())
        val empty = requireNotNull(store.log.active)
        assertTrue(empty.plan.lifts.isEmpty())
        assertFalse(empty.copy(finishedAt = empty.startedAt).isValid)
        assertFalse(empty.copy(plan = empty.plan.copy(isCustom = null)).isValid)
        store.reload()
        assertEquals(empty.id, store.log.active?.id)
        assertFalse(store.startEmpty())
        store.start()
        assertEquals(empty.id, store.log.active?.id)
        store.end()
        assertNull(store.log.active)
        assertTrue(store.log.history.isEmpty())
        assertTrue(store.startEmpty())
        assertTrue(store.addActiveLift(Exercise.pushUp))
        val active = requireNotNull(store.log.active)
        assertEquals(Exercise.pushUp, active.plan.lifts.single().exercise)
        assertTrue(store.save { it.record(requireNotNull(active.next), load = 0.0, reps = 10) })
        store.end()
        assertFalse(HealthV5UiState().hasPlannedWorkout(store))
        assertTrue(store.replay(store.log.history.single()))
        assertTrue(HealthV5UiState().hasPlannedWorkout(store))
    }
}

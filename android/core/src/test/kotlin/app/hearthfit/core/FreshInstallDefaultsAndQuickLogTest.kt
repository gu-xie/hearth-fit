package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FreshInstallDefaultsAndQuickLogTest {

    @Test
    fun freshInstallDefaultsToFullGymNeverInventsWeightsAndOffersBodyweightQuickLog() {
        val dir = Files.createTempDirectory("hf-fresh-defaults-").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "log.json")))
            assertNull(store.log.selectedGymID)

            assertTrue(store.applyFreshInstallDefaults())

            // Spec §7.1 & §9 criterion 3 & §15 decision 2:
            // Full gym, 30 min, balanced goal, default split, untouched-defaults marker.
            val gym = store.log.gym
            assertNotNull(gym)
            assertEquals("Full gym", gym!!.name)
            assertEquals(Equipment.entries.toSet(), gym.equipment)
            assertEquals(30, store.log.minutes)
            assertEquals(TrainingGoal.balanced, store.log.effectiveGoal)
            assertEquals(Split.full, store.log.defaultSplit)
            assertTrue(store.log.hasUntouchedDefaults)

            // Never invents lifting weights for weighted lifts on a fresh install.
            assertTrue(store.exercises.isNotEmpty())
            val weightedInDraft = store.exercises.filter { gym.range(it) != null }
            assertTrue(weightedInDraft.isNotEmpty())
            for (lift in weightedInDraft) {
                assertNull(store.proposedLoad(lift))
            }
            assertTrue(store.needsWeights)

            // Spec §9 criterion 5 & §15 decision 2:
            // First quick log candidate is a bodyweight movement with load == 0.0.
            val candidate = store.quickLogCandidate
            assertNotNull(candidate)
            assertTrue(candidate!!.isBodyweight)
            assertTrue(candidate.exercise.gear.isEmpty())
            assertNull(gym.range(candidate.exercise))
            assertEquals(0.0, candidate.load, 0.0001)
            assertTrue(candidate.reps > 0)
            assertFalse(candidate.isFromActiveSession)

            // Logging the first quick set succeeds atomically and preserves `hasUntouchedDefaults`
            // so later vault enrollment uploads the workout without overwriting vault settings.
            assertTrue(store.quickLogSet())
            val active = store.log.active
            assertNotNull(active)
            assertEquals(1, active!!.completed.size)
            assertEquals(candidate.exercise, active.completed[0].exercise)
            assertEquals(0.0, active.completed[0].actual.load, 0.0001)
            assertEquals(candidate.reps, active.completed[0].actual.reps)
            assertTrue(store.log.hasUntouchedDefaults)

            // Next quick-log candidate continues from the active session.
            val nextCandidate = store.quickLogCandidate
            assertNotNull(nextCandidate)
            assertTrue(nextCandidate!!.isFromActiveSession)
            assertEquals(candidate.exercise, nextCandidate.exercise)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prefilledWeightedQuickLogUsesRealUserWeights() {
        val dir = Files.createTempDirectory("hf-weighted-quicklog-").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "log.json")))
            assertTrue(store.applyFreshInstallDefaults())
            val gym = store.log.gym!!

            val chosenWeights = LinkedHashMap<Exercise, Double>()
            for (lift in store.exercises) {
                val range = gym.range(lift)
                if (range != null) {
                    chosenWeights[lift] = range.load(4)
                }
            }
            store.useWeights(chosenWeights)
            assertFalse(store.needsWeights)

            val candidate = store.quickLogCandidate
            assertNotNull(candidate)
            val firstLift = store.exercises.first()
            assertEquals(firstLift, candidate!!.exercise)
            val expected = chosenWeights[firstLift]
            if (expected != null) {
                assertFalse(candidate.isBodyweight)
                assertTrue(candidate.load > 0.0)
                assertTrue(candidate.load <= expected)
            }
            assertTrue(store.quickLogSet())
            val active = store.log.active
            assertNotNull(active)
            assertEquals(1, active!!.completed.size)
            assertEquals(candidate.exercise, active.completed[0].exercise)
            assertEquals(candidate.load, active.completed[0].actual.load, 0.0001)
        } finally {
            dir.deleteRecursively()
        }
    }
}

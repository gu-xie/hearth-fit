package app.hearthfit.core

import java.io.File
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TodaysCallTest {
    @get:Rule val folder = TemporaryFolder()
    private var time = Instant.parse("2026-01-10T18:00:00Z")
    private val day = time.atZone(ZoneId.systemDefault()).toLocalDate()
    private fun store() = WorkoutStore(LocalLog(File(folder.root, "training.json")), now = { time }).apply {
        choose(log.gyms[2])
        chooseMethod(TrainingMethod.pushPullLegs)
    }

    @Test fun onlyTapChangesAutomaticPlanAndUndoRestoresIt() {
        val s = store()
        val original = s.exercises
        val split = s.split
        assertTrue(s.canUseLighterPlan(41, day))
        assertFalse(s.useLighterPlan(null, day))
        assertFalse(s.useLighterPlan(55, day))
        assertFalse(s.useLighterPlan(41, day.minusDays(1)))
        assertEquals(original, s.exercises)
        assertTrue(s.useLighterPlan(41, day))
        assertEquals(Split.light, s.split)
        assertTrue(s.undoLighterPlan())
        assertEquals(split, s.split)
        assertEquals(original, s.exercises)
        assertFalse(s.undoLighterPlan())
    }

    @Test fun manualSelectionAndConfirmedDraftBlockStaleTap() {
        val s = store()
        s.switchTo(Split.pull)
        assertFalse(s.useLighterPlan(41, day))
        assertEquals(Split.pull, s.split)
        s.resumeRotation()
        s.useWeights(mapOf(s.exercises.first() to 0.0))
        assertTrue(s.hasCustomizedDraft)
        assertFalse(s.useLighterPlan(41, day))
        assertTrue(s.loads.isNotEmpty())
    }

    @Test fun activeWorkoutCannotBeChanged() {
        val s = store()
        s.start()
        val active = s.log.active
        assertNotNull(active)
        assertFalse(s.useLighterPlan(41, day))
        assertFalse(s.undoLighterPlan())
        assertEquals(active, s.log.active)
    }

    @Test fun expiresNextDayAndUndoCannotOverwriteManualChoice() {
        val s = store()
        assertTrue(s.useLighterPlan(41, day))
        time = time.plusSeconds(86400)
        s.expireLighterPlan()
        assertEquals(s.nextDay, s.split)
        assertTrue(s.useLighterPlan(41, day.plusDays(1)))
        s.switchTo(Split.legs)
        assertFalse(s.undoLighterPlan())
        assertEquals(Split.legs, s.split)
    }
}

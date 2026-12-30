package app.hearthfit.android.ui.health

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HealthSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun decisionsSurviveFreshSessionsAndFeedReplay() = runBlocking {
        val file = File(folder.root, "health/state.json")
        val normal = HealthFixture.Normal.state()
        val ride = normal.route.workouts.last()
        val session = HealthSession(file)
        assertEquals(480, session.state().goalMinutes)
        session.update { it.resync(normal.route.workouts).open(ride).review(9) }
        session.update { it.pickPrimary(ride.recordings.last()).setGoal(525) }
        val restarted = HealthSession(file)
        val state = restarted.update { it.resync(normal.route.workouts) }
        assertEquals(525, state.goalMinutes)
        assertEquals("pixel", state.route.workouts.last().primary.id)
        assertEquals(9, state.route.workouts.last().reviewedEffort)
        restarted.update { it.open(ride).separate() }
        assertEquals(3, HealthSession(file).state().route.workouts.size)
        assertEquals(2, HealthSession(file).update { it.undo() }.route.workouts.size)
    }

    @Test fun unreadableSnapshotIsNotReplaced() = runBlocking {
        val file = folder.newFile()
        file.writeText("{")
        val attempt = runCatching { HealthSession(file).update { it.setGoal(510) } }
        assertTrue(attempt.isFailure)
        assertEquals("{", file.readText())
    }
}

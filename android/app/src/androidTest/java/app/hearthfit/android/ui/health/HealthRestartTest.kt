package app.hearthfit.android.ui.health

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HealthRestartTest {
    @Test fun reopenPrivateFileAfterReviewAndResolution() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.noBackupFilesDir, "test-${UUID.randomUUID()}.json")
        try {
            val initial = HealthFixture.Conflict.state()
            val pair = initial.conflicts.single()
            val first = initial.route.workouts.first()
            val reviewed = initial.open(first).review(8).setGoal(510)
            HealthDecisionStore(file).save(reviewed)
            val reopened = HealthDecisionStore(file).load()
            assertEquals(510, reopened.goalMinutes)
            assertEquals(8, reopened.route.workouts.first().reviewedEffort)
            assertNull(reopened.day)
            assertNull(reopened.route.selected)
            assertEquals(pair.conflict, reopened.conflicts.single().conflict)
            val choice = checkNotNull(pair.conflict).choices.first()
            HealthDecisionStore(file).save(reopened.open(pair).resolve(choice))
            val resolved = HealthDecisionStore(file).load()
            assertTrue(resolved.conflicts.isEmpty())
            assertEquals(choice.decision, resolved.route.edits[pair.ids]?.decision)
            assertEquals(pair.conflict, resolved.undo().conflicts.single().conflict)
            assertEquals(8, resolved.resync(initial.route.workouts).route.workouts.first().reviewedEffort)
        } finally {
            file.delete()
        }
    }
}

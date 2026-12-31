package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

class RestExpiryInlineErrorTest {

    private fun blockLogFileWithNonEmptyDirectory(logFile: File) {
        if (logFile.exists()) {
            assertTrue(logFile.deleteRecursively())
        }
        assertTrue(logFile.mkdirs())
        File(logFile, "blocker").writeText("keep-directory-non-empty")
    }

    @Test
    fun expiredRestWriteFailureAtLaunchStaysInline() {
        val dir = Files.createTempDirectory("hf-rest-expiry-inline").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            val now = Instant.ofEpochSecond(1_778_500_000L)
            val setup = WorkoutStore(file, now = { now })
            assertTrue(setup.choose(Gym.starters[2]))
            setup.switchTo(Split.push)
            setup.start()
            val first = requireNotNull(setup.log.active?.next)
            assertTrue(setup.save { it.record(first, load = 0.0, reps = 10, at = now) })
            val deadline = requireNotNull(setup.log.active?.restUntil)

            val restored = WorkoutStore(file, now = { deadline })
            // Block atomic replacement of the log file so automatic expiry at launch fails.
            blockLogFileWithNonEmptyDirectory(file.file)

            assertFalse(restored.expireRestIfNeeded())
            assertNull(restored.message)
            assertNull(restored.state.value.message)
            assertNotNull(restored.restExpiryIssue)
            assertEquals(restored.restExpiryIssue, restored.state.value.restExpiryIssue)
            assertEquals(deadline, restored.log.active?.restUntil)

            // Once the write succeeds on retry, the inline issue clears automatically.
            assertTrue(file.file.deleteRecursively())
            assertTrue(restored.expireRestIfNeeded())
            assertNull(restored.message)
            assertNull(restored.restExpiryIssue)
            assertNull(restored.state.value.restExpiryIssue)
            assertNull(restored.log.active?.restUntil)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun explicitUserActionFailureStillPopulatesGlobalMessageAndClearsInlineIssueOnSuccess() {
        val dir = Files.createTempDirectory("hf-rest-expiry-explicit").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            val now = Instant.ofEpochSecond(1_778_510_000L)
            val setup = WorkoutStore(file, now = { now })
            assertTrue(setup.choose(Gym.starters[2]))
            setup.switchTo(Split.push)
            setup.start()
            val first = requireNotNull(setup.log.active?.next)
            assertTrue(setup.save { it.record(first, load = 0.0, reps = 10, at = now) })
            val deadline = requireNotNull(setup.log.active?.restUntil)

            val restored = WorkoutStore(file, now = { deadline })
            blockLogFileWithNonEmptyDirectory(file.file)

            // Automatic expiry stays inline and leaves global dialog message null.
            assertFalse(restored.expireRestIfNeeded())
            assertNull(restored.message)
            assertNotNull(restored.restExpiryIssue)

            // Explicit user-initiated actions still populate store.message for the global dialog.
            assertFalse(restored.adjustRest(15))
            assertNotNull(restored.message)
            assertEquals(restored.message, restored.state.value.message)

            // Clearing the message and succeeding on explicit skipRest clears restExpiryIssue too.
            restored.message = null
            assertTrue(file.file.deleteRecursively())
            assertTrue(restored.skipRest())
            assertNull(restored.message)
            assertNull(restored.restExpiryIssue)
            assertNull(restored.log.active?.restUntil)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reloadClearsRestExpiryIssue() {
        val dir = Files.createTempDirectory("hf-rest-expiry-reload").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            val now = Instant.ofEpochSecond(1_778_520_000L)
            val setup = WorkoutStore(file, now = { now })
            assertTrue(setup.choose(Gym.starters[2]))
            setup.switchTo(Split.push)
            setup.start()
            val first = requireNotNull(setup.log.active?.next)
            assertTrue(setup.save { it.record(first, load = 0.0, reps = 10, at = now) })
            val deadline = requireNotNull(setup.log.active?.restUntil)

            val backupBytes = file.file.readBytes()
            val restored = WorkoutStore(file, now = { deadline })
            blockLogFileWithNonEmptyDirectory(file.file)

            assertFalse(restored.expireRestIfNeeded())
            assertNotNull(restored.restExpiryIssue)
            assertNull(restored.message)

            assertTrue(file.file.deleteRecursively())
            file.file.writeBytes(backupBytes)
            restored.reload()
            assertNull(restored.restExpiryIssue)
            assertNull(restored.state.value.restExpiryIssue)
            assertNull(restored.message)
        } finally {
            dir.deleteRecursively()
        }
    }
}

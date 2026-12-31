package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HealthV5ReminderTime
import app.hearthfit.android.platform.MORNING_REMINDER_BODY
import app.hearthfit.android.platform.MORNING_REMINDER_DEEP_LINK
import app.hearthfit.android.platform.MorningNotificationClient
import app.hearthfit.android.platform.MorningNotificationPayload
import app.hearthfit.android.platform.MorningNotificationScheduler
import app.hearthfit.android.platform.MorningReminderPrefsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

class HealthV5ReviewFixes42Test {
    private class FakeReminderPrefs : MorningReminderPrefsStore {
        override var enabled: Boolean = false
        override var backupTime: HealthV5ReminderTime = HealthV5ReminderTime.T700
        override var promptHandled: Boolean = false
        override var lastDeliveredDate: String? = null
    }

    private class FakeNotificationClient : MorningNotificationClient {
        val scheduled = mutableListOf<Pair<Long, MorningNotificationPayload>>()
        val delivered = mutableListOf<MorningNotificationPayload>()
        var cancelCount: Int = 0

        override fun scheduleAt(
            triggerAtMillis: Long,
            payload: MorningNotificationPayload,
            repeatingBackup: Boolean,
        ) {
            scheduled.add(triggerAtMillis to payload)
        }

        override fun deliverNow(payload: MorningNotificationPayload) {
            delivered.add(payload)
        }

        override fun cancel() {
            cancelCount++
        }
    }

    @Test
    fun morningNotificationSchedulerShowsFirstMorningPromptAndSchedulesExactTimesWithPrivacySafePayload() {
        val prefs = FakeReminderPrefs()
        val client = FakeNotificationClient()
        // 06:45 UTC on 2028-01-10 -> 7:00 AM is today; 6:30 AM rolls to tomorrow.
        val clock = Clock.fixed(Instant.parse("2028-01-10T06:45:00Z"), ZoneOffset.UTC)
        val scheduler = MorningNotificationScheduler(prefs, client, clock)

        // First-morning release prompt is visible before handled
        assertTrue(scheduler.shouldShowFirstMorningPrompt)
        val initial = scheduler.initialPromptState()
        assertTrue(initial.visible)
        assertFalse(initial.enabled)
        assertEquals("7:00 AM", initial.backupTime)

        // Enabling 7:00 AM schedules today at 07:00 UTC with privacy-safe payload
        val trigger700 = scheduler.enable(HealthV5ReminderTime.T700)
        assertEquals(ZonedDateTime.parse("2028-01-10T07:00:00Z").toInstant().toEpochMilli(), trigger700)
        assertFalse(scheduler.shouldShowFirstMorningPrompt)
        assertEquals(1, client.scheduled.size)
        val payload = client.scheduled.single().second
        assertEquals(MORNING_REMINDER_BODY, payload.body)
        assertEquals(MORNING_REMINDER_DEEP_LINK, payload.deepLinkUri)
        assertTrue(payload.body.none { it.isDigit() })

        // Enabling 6:30 AM (already passed at 06:45) rolls to tomorrow 2028-01-11T06:30:00Z
        val trigger630 = scheduler.enable(HealthV5ReminderTime.T630)
        assertEquals(ZonedDateTime.parse("2028-01-11T06:30:00Z").toInstant().toEpochMilli(), trigger630)

        // Enabling 7:30 AM and 8:00 AM schedule today
        assertEquals(
            ZonedDateTime.parse("2028-01-10T07:30:00Z").toInstant().toEpochMilli(),
            scheduler.enable(HealthV5ReminderTime.T730),
        )
        assertEquals(
            ZonedDateTime.parse("2028-01-10T08:00:00Z").toInstant().toEpochMilli(),
            scheduler.enable(HealthV5ReminderTime.T800),
        )

        // notifyIfDayReadyToday delivers once per calendar day and schedules tomorrow's fallback
        val today = LocalDate.of(2028, 1, 10)
        assertTrue(scheduler.notifyIfDayReadyToday(today))
        assertEquals(1, client.delivered.size)
        assertEquals("Your day is ready", client.delivered.single().body)
        assertFalse(scheduler.notifyIfDayReadyToday(today))
        assertEquals(1, client.delivered.size)

        // Disabling cancels alarm cleanly
        scheduler.disable()
        assertFalse(prefs.enabled)
        assertEquals(1, client.cancelCount)
    }

    @Test
    fun dismissPromptHidesFirstMorningPromptWithoutEnabling() {
        val prefs = FakeReminderPrefs()
        val client = FakeNotificationClient()
        val scheduler = MorningNotificationScheduler(prefs, client)

        assertTrue(scheduler.shouldShowFirstMorningPrompt)
        scheduler.dismissPrompt()
        assertFalse(scheduler.shouldShowFirstMorningPrompt)
        assertFalse(prefs.enabled)
        assertFalse(scheduler.initialPromptState().visible)
        assertTrue(client.scheduled.isEmpty())
    }

    @Test
    fun tomorrowPreviewNeverHardcodesNineSetsAndTravelWakeReasonUsesRealDriversOnly() {
        // Default moveMissedWorkoutToTomorrow never invents duration=52 or totalSets=9
        val empty = HealthV5UiState(scoreDate = LocalDate.of(2028, 1, 10))
        val moved = empty.moveMissedWorkoutToTomorrow("Pull A")
        val preview = moved.tomorrowPreview
        assertNotNull(preview)
        assertEquals("Pull A", preview!!.title)
        assertNull(preview.durationMinutes)
        assertNull(preview.totalSets)
        assertEquals("—", preview.statsLabel)

        // Real plan values render cleanly when provided
        val withRealStats = empty.moveMissedWorkoutToTomorrow(
            planTitle = "Push A",
            durationMinutes = 45,
            totalSets = 12,
            openingSummary = "Incline Press",
        )
        assertEquals("45 min · 12 sets", withRealStats.tomorrowPreview?.statsLabel)

        // travelWakeReason reflects missing data honestly on empty travel state
        val emptyTravel = HealthV5UiState(
            edgeDayMode = EdgeDayMode.Travel,
            travelNotice = TravelNotice("+7h", "London", 7),
        )
        val emptyReason = emptyTravel.travelWakeReason()
        assertTrue(emptyReason.contains("+7h"))
        assertTrue(emptyReason.contains("London"))
        assertTrue(emptyReason.contains("Not linked to local Vault"))
        assertFalse(emptyReason.contains("No data recorded"))

        // travelWakeReason uses real overnight measurements when present
        val populatedTravel = HealthV5DebugFixtures.previewUiState(HealthV5DebugScenario.EdgeTravel)
        val populatedReason = populatedTravel.travelWakeReason()
        assertTrue(populatedReason.contains("+7h"))
        assertTrue(populatedReason.contains("London"))
        assertTrue(populatedReason.contains("sleep"))
        assertTrue(populatedReason.contains("RHR 51 bpm"))
    }
}

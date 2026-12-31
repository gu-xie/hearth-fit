package app.hearthfit.android.platform

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

class MorningReminderRescheduleTest {
    private class FakeReminderPrefs(
        override var enabled: Boolean = false,
        override var backupTime: HealthV5ReminderTime = HealthV5ReminderTime.T700,
        override var promptHandled: Boolean = false,
        override var lastDeliveredDate: String? = null,
    ) : MorningReminderPrefsStore

    private class FakeNotificationClient : MorningNotificationClient {
        val scheduled = mutableListOf<Pair<Long, MorningNotificationPayload>>()
        var cancelCount: Int = 0

        override fun scheduleAt(
            triggerAtMillis: Long,
            payload: MorningNotificationPayload,
            repeatingBackup: Boolean,
        ) {
            scheduled.add(triggerAtMillis to payload)
        }

        override fun deliverNow(payload: MorningNotificationPayload) = Unit

        override fun cancel() {
            cancelCount++
        }
    }

    @Test
    fun rescheduleIfEnabledReturnsNullAndDoesNothingWhenDisabled() {
        val prefs = FakeReminderPrefs(enabled = false, backupTime = HealthV5ReminderTime.T730)
        val client = FakeNotificationClient()
        val clock = Clock.fixed(Instant.parse("2028-01-10T06:00:00Z"), ZoneOffset.UTC)
        val scheduler = MorningNotificationScheduler(prefs, client, clock)

        assertNull(scheduler.rescheduleIfEnabled())
        assertTrue(client.scheduled.isEmpty())
    }

    @Test
    fun rescheduleIfEnabledSchedulesTodayBeforeBackupTimeAndTomorrowAfterBackupTime() {
        // Before 7:00 AM UTC -> schedules today at 07:00 UTC
        val beforePrefs = FakeReminderPrefs(enabled = true, backupTime = HealthV5ReminderTime.T700)
        val beforeClient = FakeNotificationClient()
        val beforeClock = Clock.fixed(Instant.parse("2028-01-10T06:15:00Z"), ZoneOffset.UTC)
        val beforeScheduler = MorningNotificationScheduler(beforePrefs, beforeClient, beforeClock)

        val todayTrigger = beforeScheduler.rescheduleIfEnabled()
        assertEquals(
            ZonedDateTime.parse("2028-01-10T07:00:00Z").toInstant().toEpochMilli(),
            todayTrigger,
        )
        assertEquals(1, beforeClient.scheduled.size)
        val payload = beforeClient.scheduled.single().second
        assertEquals(MORNING_REMINDER_BODY, payload.body)
        assertEquals("Your day is ready", payload.body)
        assertTrue(payload.body.none { it.isDigit() })
        assertEquals(MORNING_REMINDER_DEEP_LINK, payload.deepLinkUri)

        // Past 7:00 AM UTC -> schedules tomorrow at 07:00 UTC
        val afterPrefs = FakeReminderPrefs(enabled = true, backupTime = HealthV5ReminderTime.T700)
        val afterClient = FakeNotificationClient()
        val afterClock = Clock.fixed(Instant.parse("2028-01-10T07:30:00Z"), ZoneOffset.UTC)
        val afterScheduler = MorningNotificationScheduler(afterPrefs, afterClient, afterClock)

        val tomorrowTrigger = afterScheduler.rescheduleIfEnabled()
        assertEquals(
            ZonedDateTime.parse("2028-01-11T07:00:00Z").toInstant().toEpochMilli(),
            tomorrowTrigger,
        )
        assertEquals(1, afterClient.scheduled.size)
    }

    @Test
    fun rescheduleIfEnabledForcesTomorrowWhenAlreadyDeliveredToday() {
        // Even before 7:00 AM, if already delivered today, never double-deliver today.
        val prefs = FakeReminderPrefs(
            enabled = true,
            backupTime = HealthV5ReminderTime.T700,
            lastDeliveredDate = "2028-01-10",
        )
        val client = FakeNotificationClient()
        val clock = Clock.fixed(Instant.parse("2028-01-10T06:20:00Z"), ZoneOffset.UTC)
        val scheduler = MorningNotificationScheduler(prefs, client, clock)

        val trigger = scheduler.rescheduleIfEnabled()
        assertEquals(
            ZonedDateTime.parse("2028-01-11T07:00:00Z").toInstant().toEpochMilli(),
            trigger,
        )
        assertEquals(1, client.scheduled.size)
        assertEquals("Your day is ready", client.scheduled.single().second.body)
    }

    @Test
    fun bootReceiverHandlesAllowlistedSystemActionsOnly() {
        var calls = 0
        val reschedule: () -> Long? = {
            calls++
            123456L
        }

        val supported = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
        )
        for (action in supported) {
            assertTrue("Expected supported action: $action", MorningReminderBootReceiver.handleAction(action, reschedule))
        }
        assertEquals(supported.size, calls)

        val rejected = listOf(null, "", "android.intent.action.AIRPLANE_MODE", "com.example.SPOOFED")
        for (action in rejected) {
            assertFalse("Expected rejected action: $action", MorningReminderBootReceiver.handleAction(action, reschedule))
        }
        assertEquals(supported.size, calls)
    }

    @Test
    fun manifestDeclaresBootPermissionAndNonExportedMorningReminderBootReceiver() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("android/app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() } ?: error("AndroidManifest.xml not found")
        val xml = manifestFile.readText()

        assertTrue(xml.contains("""android:name="android.permission.RECEIVE_BOOT_COMPLETED""""))
        assertTrue(xml.contains("""android:name=".platform.MorningReminderBootReceiver""""))
        assertTrue(xml.contains("""android:name="android.intent.action.BOOT_COMPLETED""""))
        assertTrue(xml.contains("""android:name="android.intent.action.MY_PACKAGE_REPLACED""""))
        assertTrue(xml.contains("""android:name="android.intent.action.TIMEZONE_CHANGED""""))
        assertTrue(xml.contains("""android:name="android.intent.action.TIME_SET""""))

        val receiverStartTag = Regex("""<receiver\b[^>]*\.platform\.MorningReminderBootReceiver[^>]*>""")
            .find(xml)
            ?.value
            ?: error("MorningReminderBootReceiver <receiver> declaration not found in AndroidManifest.xml")
        assertTrue(
            "Expected MorningReminderBootReceiver to declare android:exported=\"false\", got: $receiverStartTag",
            receiverStartTag.contains("""android:exported="false""""),
        )
        assertFalse(
            "MorningReminderBootReceiver must NOT be exported: $receiverStartTag",
            receiverStartTag.contains("""android:exported="true""""),
        )
    }
}

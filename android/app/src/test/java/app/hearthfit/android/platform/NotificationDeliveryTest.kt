package app.hearthfit.android.platform

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import app.hearthfit.core.RestActivitySnapshot
import app.hearthfit.core.TrainingGroup
import java.time.Instant
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationDeliveryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notifications = shadowOf(manager)

    @After
    fun clearRestState() {
        RestTimerBridge.activeRestProvider = null
        RestTimerService.currentRecord = null
    }

    @Test
    fun restrictedServiceStartOnlyFallsBackToLiveNotificationWhenPermitted() {
        val restricted = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName =
                throw IllegalStateException("Background start disallowed")
        }
        val now = Instant.now()
        val snapshot = RestActivitySnapshot(
            sessionID = UUID(0, 1),
            restToken = "rest",
            restStartedAt = now,
            restEndsAt = now.plusSeconds(60),
            nextExerciseTitle = "Squat",
            nextSetLabel = "Set 2",
            supersetRoundLabel = null,
            completedSets = 1,
            totalSets = 3,
            group = TrainingGroup.legs,
        )

        shadowOf(app).denyPermissions(POST_NOTIFICATIONS)
        RestTimerService.startOrUpdate(restricted, "timer", snapshot)
        assertEquals(0, notifications.size())

        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        RestTimerService.startOrUpdate(restricted, "timer", snapshot)
        assertEquals(
            RestTimerService.CHANNEL_ID_LIVE,
            notifications.getNotification(RestTimerService.NOTIFICATION_ID_LIVE).channelId,
        )
    }

    @Test
    fun revocationDuringRestValidationLeavesAlarmPendingUntilPermittedDelivery() {
        val session = "session"
        val deadline = System.currentTimeMillis()
        val intent = Intent(RestTimerService.ACTION_REST_ALERT_FIRED)
            .putExtra(RestTimerService.EXTRA_SESSION_ID, session)
            .putExtra(RestTimerService.EXTRA_FIRE_AT_MILLIS, deadline)
        val receiver = RestTimerActionReceiver()
        val state = RestTimerBridge.ActiveRestState(session, deadline, restAlertsEnabled = true)
        RestAlertAndroidClient.persistScheduledAlarm(app, session, deadline)
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        RestTimerBridge.activeRestProvider = {
            shadowOf(app).denyPermissions(POST_NOTIFICATIONS)
            state
        }

        receiver.onReceive(app, intent)
        assertEquals(0, notifications.size())
        assertTrue(RestAlertAndroidClient.matchesScheduledAlarm(app, session, deadline))

        RestTimerBridge.activeRestProvider = { state }
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        receiver.onReceive(app, intent)
        assertFalse(RestAlertAndroidClient.matchesScheduledAlarm(app, session, deadline))
        assertEquals(
            RestTimerService.CHANNEL_ID_ALERT,
            notifications.getNotification(RestTimerService.NOTIFICATION_ID_ALERT).channelId,
        )

        manager.cancelAll()
        receiver.onReceive(app, intent)
        assertEquals(0, notifications.size())
    }

    @Test
    fun morningReminderRespectsBothAppSettingsAndRuntimePermission() {
        val client = AndroidAlarmMorningNotificationClient(app)
        val payload = MorningReminderNotification.defaultPayload()
        shadowOf(app).denyPermissions(POST_NOTIFICATIONS)
        client.deliverNow(payload)
        assertEquals(0, notifications.size())

        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        notifications.setNotificationsEnabled(false)
        client.deliverNow(payload)
        assertEquals(0, notifications.size())

        notifications.setNotificationsEnabled(true)
        client.deliverNow(payload)
        assertEquals(
            MORNING_REMINDER_CHANNEL_ID,
            notifications.getNotification(MORNING_REMINDER_NOTIFICATION_ID).channelId,
        )
    }
}

package app.hearthfit.android.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate

/**
 * Receives the local morning reminder alarm, posts the privacy-safe `"Your day is ready"`
 * notification (when permitted and not already delivered today), and schedules tomorrow's backup alarm.
 */
class MorningReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = SharedPrefsMorningReminderStore(context)
        if (!prefs.enabled) return

        val today = LocalDate.now()
        val client = AndroidAlarmMorningNotificationClient(context)
        if (prefs.lastDeliveredDate != today.toString()) {
            client.deliverNow(MorningReminderNotification.defaultPayload())
        }
        MorningNotificationScheduler(prefs, client).scheduleNextBackupAfterDelivery(today)
    }

    internal companion object {
        const val ACTION_MORNING_REMINDER = "app.hearthfit.android.action.MORNING_REMINDER"
        const val EXTRA_TITLE = "morning_title"
        const val EXTRA_BODY = "morning_body"
        const val EXTRA_DEEP_LINK = "morning_deep_link"
    }
}

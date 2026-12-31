package app.hearthfit.android.platform

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.hearthfit.android.ui.health.ReminderPromptState
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime

internal enum class HealthV5ReminderTime(
    val displayLabel: String,
    val hour: Int,
    val minute: Int,
) {
    T630("6:30 AM", 6, 30),
    T700("7:00 AM", 7, 0),
    T730("7:30 AM", 7, 30),
    T800("8:00 AM", 8, 0);

    companion object {
        fun fromLabel(label: String?): HealthV5ReminderTime =
            entries.firstOrNull { it.displayLabel.equals(label?.trim(), ignoreCase = true) } ?: T700
    }
}

internal interface MorningNotificationClient {
    fun scheduleAt(
        triggerAtMillis: Long,
        payload: MorningNotificationPayload,
        repeatingBackup: Boolean,
    )

    fun deliverNow(payload: MorningNotificationPayload)

    fun cancel()
}

internal interface MorningReminderPrefsStore {
    var enabled: Boolean
    var backupTime: HealthV5ReminderTime
    var promptHandled: Boolean
    var lastDeliveredDate: String?
}

internal class SharedPrefsMorningReminderStore(context: Context) : MorningReminderPrefsStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    override var backupTime: HealthV5ReminderTime
        get() = HealthV5ReminderTime.fromLabel(prefs.getString(KEY_BACKUP_TIME, HealthV5ReminderTime.T700.displayLabel))
        set(value) {
            prefs.edit().putString(KEY_BACKUP_TIME, value.displayLabel).apply()
        }

    override var promptHandled: Boolean
        get() = prefs.getBoolean(KEY_PROMPT_HANDLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PROMPT_HANDLED, value).apply()
        }

    override var lastDeliveredDate: String?
        get() = prefs.getString(KEY_LAST_DELIVERED_DATE, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_DELIVERED_DATE, value).apply()
        }

    private companion object {
        const val PREFS_NAME = "hearth_morning_reminder_prefs"
        const val KEY_ENABLED = "enabled"
        const val KEY_BACKUP_TIME = "backup_time"
        const val KEY_PROMPT_HANDLED = "prompt_handled"
        const val KEY_LAST_DELIVERED_DATE = "last_delivered_date"
    }
}

/**
 * Local-only Android AlarmManager notification client for the morning reminder.
 * Never crashes on exact-alarm permission restrictions and never posts numeric health data.
 */
internal class AndroidAlarmMorningNotificationClient(context: Context) : MorningNotificationClient {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    override fun scheduleAt(
        triggerAtMillis: Long,
        payload: MorningNotificationPayload,
        repeatingBackup: Boolean,
    ) {
        MorningReminderNotification.ensureChannel(appContext)
        val pendingIntent = receiverPendingIntent(appContext, payload)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (canExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                return
            } catch (_: SecurityException) {
                // Fall back gracefully to inexact while-idle alarm if exact alarm permission was revoked.
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    override fun deliverNow(payload: MorningNotificationPayload) {
        if (!canPostNotifications(appContext)) return
        val notification = MorningReminderNotification.buildMorningNotification(appContext, payload)
        try {
            NotificationManagerCompat.from(appContext).notify(MORNING_REMINDER_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently; ignore cleanly.
        }
    }

    override fun cancel() {
        val pendingIntent = receiverPendingIntent(appContext, MorningReminderNotification.defaultPayload())
        alarmManager.cancel(pendingIntent)
        NotificationManagerCompat.from(appContext).cancel(MORNING_REMINDER_NOTIFICATION_ID)
    }

    internal companion object {
        private const val REQUEST_CODE = 4103

        fun canPostNotifications(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }
            return true
        }

        fun receiverPendingIntent(
            context: Context,
            payload: MorningNotificationPayload,
        ): PendingIntent {
            val intent = Intent(context, MorningReminderReceiver::class.java).apply {
                action = MorningReminderReceiver.ACTION_MORNING_REMINDER
                putExtra(MorningReminderReceiver.EXTRA_TITLE, payload.title)
                putExtra(MorningReminderReceiver.EXTRA_BODY, payload.body)
                putExtra(MorningReminderReceiver.EXTRA_DEEP_LINK, payload.deepLinkUri)
            }
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

/**
 * Coordinates local-only morning reminder scheduling matching iOS `MorningNotificationScheduler`:
 * - Surfaces the first-morning prompt in release builds until handled (`!promptHandled && !enabled`).
 * - Schedules privacy-safe `"Your day is ready"` local backup alarms (zero health metrics).
 * - Delivers at most once per calendar day on `notifyIfDayReadyToday`.
 */
internal class MorningNotificationScheduler(
    private val prefs: MorningReminderPrefsStore,
    private val client: MorningNotificationClient,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    val shouldShowFirstMorningPrompt: Boolean
        get() = !prefs.promptHandled && !prefs.enabled

    fun initialPromptState(): ReminderPromptState = ReminderPromptState(
        visible = shouldShowFirstMorningPrompt,
        enabled = prefs.enabled,
        backupTime = prefs.backupTime.displayLabel,
    )

    fun computeNextTriggerMillis(
        backupTime: HealthV5ReminderTime,
        forceTomorrow: Boolean = false,
    ): Long {
        val now = ZonedDateTime.now(clock)
        var candidate = now
            .withHour(backupTime.hour)
            .withMinute(backupTime.minute)
            .withSecond(0)
            .withNano(0)
        if (forceTomorrow || !candidate.isAfter(now)) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    fun enable(backupTime: HealthV5ReminderTime): Long {
        prefs.enabled = true
        prefs.backupTime = backupTime
        prefs.promptHandled = true
        val triggerAt = computeNextTriggerMillis(backupTime, forceTomorrow = false)
        client.scheduleAt(
            triggerAtMillis = triggerAt,
            payload = MorningReminderNotification.defaultPayload(),
            repeatingBackup = true,
        )
        return triggerAt
    }

    fun dismissPrompt() {
        prefs.promptHandled = true
    }

    fun disable() {
        prefs.enabled = false
        prefs.promptHandled = true
        client.cancel()
    }

    fun rescheduleIfEnabled(): Long? {
        if (!prefs.enabled) return null
        val today = LocalDate.now(clock)
        val forceTomorrow = prefs.lastDeliveredDate == today.toString()
        val triggerAt = computeNextTriggerMillis(prefs.backupTime, forceTomorrow = forceTomorrow)
        client.scheduleAt(
            triggerAtMillis = triggerAt,
            payload = MorningReminderNotification.defaultPayload(),
            repeatingBackup = true,
        )
        return triggerAt
    }

    fun notifyIfDayReadyToday(today: LocalDate): Boolean {
        if (!prefs.enabled) return false
        if (prefs.lastDeliveredDate == today.toString()) return false
        val payload = MorningReminderNotification.defaultPayload()
        client.deliverNow(payload)
        prefs.lastDeliveredDate = today.toString()
        val tomorrowTrigger = computeNextTriggerMillis(prefs.backupTime, forceTomorrow = true)
        client.scheduleAt(
            triggerAtMillis = tomorrowTrigger,
            payload = payload,
            repeatingBackup = true,
        )
        return true
    }

    fun scheduleNextBackupAfterDelivery(deliveredDate: LocalDate): Long? {
        prefs.lastDeliveredDate = deliveredDate.toString()
        if (!prefs.enabled) return null
        val tomorrowTrigger = computeNextTriggerMillis(prefs.backupTime, forceTomorrow = true)
        client.scheduleAt(
            triggerAtMillis = tomorrowTrigger,
            payload = MorningReminderNotification.defaultPayload(),
            repeatingBackup = true,
        )
        return tomorrowTrigger
    }

    companion object {
        fun create(context: Context, clock: Clock = Clock.systemDefaultZone()): MorningNotificationScheduler =
            MorningNotificationScheduler(
                prefs = SharedPrefsMorningReminderStore(context),
                client = AndroidAlarmMorningNotificationClient(context),
                clock = clock,
            )
    }
}

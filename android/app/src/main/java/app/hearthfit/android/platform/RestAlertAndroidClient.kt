package app.hearthfit.android.platform

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.hearthfit.core.RestAlertAuthorization
import app.hearthfit.core.RestAlertClient
import app.hearthfit.core.RestAlertSnapshot
import java.time.Duration
import java.time.Instant

/**
 * Android counterpart to `UserNotificationRestAlertClient`.
 * Schedules a privacy-safe rest-complete notification via [AlarmManager] and
 * supports explicit opt-in `POST_NOTIFICATIONS` permission requests on Android 13+.
 */
class RestAlertAndroidClient(
    context: Context,
    @Volatile
    private var permissionRequester: (suspend () -> Boolean)? = null,
) : RestAlertClient {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun bindPermissionRequester(requester: (suspend () -> Boolean)?) {
        permissionRequester = requester
    }

    override suspend fun authorizationStatus(): RestAlertAuthorization {
        val notificationsEnabled = NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted && notificationsEnabled) {
                if (isAlertChannelBlocked()) return RestAlertAuthorization.denied
                return RestAlertAuthorization.authorized
            }
            val alreadyRequested = prefs.getBoolean(KEY_PERMISSION_REQUESTED, false)
            return if (!granted && !alreadyRequested) {
                RestAlertAuthorization.notDetermined
            } else {
                RestAlertAuthorization.denied
            }
        }
        if (!notificationsEnabled || isAlertChannelBlocked()) {
            return RestAlertAuthorization.denied
        }
        return RestAlertAuthorization.authorized
    }

    override suspend fun requestAuthorization(): Boolean {
        RestTimerService.ensureAlertChannel(appContext)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return NotificationManagerCompat.from(appContext).areNotificationsEnabled() && !isAlertChannelBlocked()
        }
        val alreadyGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted) {
            return NotificationManagerCompat.from(appContext).areNotificationsEnabled() && !isAlertChannelBlocked()
        }
        val requester = permissionRequester ?: return false
        val granted = requester()
        prefs.edit().putBoolean(KEY_PERMISSION_REQUESTED, true).commit()
        return granted &&
            NotificationManagerCompat.from(appContext).areNotificationsEnabled() &&
            !isAlertChannelBlocked()
    }

    override suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant) {
        val delayMillis = Duration.between(now, snapshot.fireAt).toMillis()
        if (delayMillis <= 0L) {
            cancelAll()
            return
        }
        cancelAll()
        RestTimerService.ensureAlertChannel(appContext)

        persistScheduledAlarm(
            context = appContext,
            sessionID = snapshot.sessionID.toString(),
            fireAtMillis = snapshot.fireAt.toEpochMilli(),
        )
        val pendingIntent = buildAlarmPendingIntent(snapshot)
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMillis
        scheduleAlarm(triggerAtElapsed, pendingIntent)
    }

    override suspend fun cancelAll() {
        clearScheduledAlarm(appContext)
        val existing = PendingIntent.getBroadcast(
            appContext,
            REQ_REST_ALERT_ALARM,
            Intent(appContext, RestTimerActionReceiver::class.java).apply {
                action = RestTimerService.ACTION_REST_ALERT_FIRED
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existing != null) {
            alarmManager.cancel(existing)
            existing.cancel()
        }
        NotificationManagerCompat.from(appContext).cancel(RestTimerService.NOTIFICATION_ID_ALERT)
    }

    override suspend fun onNaturalExpiry(snapshot: RestAlertSnapshot) {
        // Intentional no-op: do not cancel an inexact AlarmManager delivery that may
        // still be pending, and do not dismiss an already delivered rest-complete alert.
    }

    private fun isAlertChannelBlocked(): Boolean {
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = manager.getNotificationChannel(RestTimerService.CHANNEL_ID_ALERT)
        return channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun buildAlarmPendingIntent(snapshot: RestAlertSnapshot): PendingIntent {
        val intent = Intent(appContext, RestTimerActionReceiver::class.java).apply {
            action = RestTimerService.ACTION_REST_ALERT_FIRED
            putExtra(RestTimerService.EXTRA_SESSION_ID, snapshot.sessionID.toString())
            putExtra(RestTimerService.EXTRA_ALERT_TITLE, snapshot.title)
            putExtra(RestTimerService.EXTRA_ALERT_BODY, snapshot.body)
            putExtra(RestTimerService.EXTRA_FIRE_AT_MILLIS, snapshot.fireAt.toEpochMilli())
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQ_REST_ALERT_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun scheduleAlarm(triggerAtElapsed: Long, pendingIntent: PendingIntent) {
        val canUseExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (canUseExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent,
                )
                return
            } catch (_: SecurityException) {
                // Fall through to inexact idle-safe alarm when exact alarm privilege is absent.
            }
        }
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtElapsed,
            pendingIntent,
        )
    }

    companion object {
        private const val PREFS_NAME = "hearthfit_rest_alert_prefs"
        private const val KEY_PERMISSION_REQUESTED = "post_notifications_requested"
        internal const val ALARM_PREFS_NAME = "hearthfit_rest_alert"
        internal const val KEY_SCHEDULED_SESSION_ID = "scheduled_session_id"
        internal const val KEY_SCHEDULED_FIRE_AT_MILLIS = "scheduled_fire_at_millis"
        private const val REQ_REST_ALERT_ALARM = 4209
        private val alarmPrefsLock = Any()

        internal fun persistScheduledAlarm(
            context: Context,
            sessionID: String,
            fireAtMillis: Long,
        ) {
            synchronized(alarmPrefsLock) {
                context.applicationContext
                    .getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SCHEDULED_SESSION_ID, sessionID)
                    .putLong(KEY_SCHEDULED_FIRE_AT_MILLIS, fireAtMillis)
                    .commit()
            }
        }

        internal fun clearScheduledAlarm(context: Context) {
            synchronized(alarmPrefsLock) {
                context.applicationContext
                    .getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_SCHEDULED_SESSION_ID)
                    .remove(KEY_SCHEDULED_FIRE_AT_MILLIS)
                    .commit()
            }
        }

        internal fun matchesScheduledAlarm(
            context: Context,
            sessionID: String,
            fireAtMillis: Long,
        ): Boolean = synchronized(alarmPrefsLock) {
            val prefs = context.applicationContext
                .getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
            val expectedSession = prefs.getString(KEY_SCHEDULED_SESSION_ID, null) ?: return@synchronized false
            val expectedFireAt = prefs.getLong(KEY_SCHEDULED_FIRE_AT_MILLIS, Long.MIN_VALUE)
            expectedSession.equals(sessionID, ignoreCase = true) && expectedFireAt == fireAtMillis
        }

        internal fun consumeScheduledAlarmIfMatches(
            context: Context,
            sessionID: String,
            fireAtMillis: Long,
        ): Boolean = synchronized(alarmPrefsLock) {
            val prefs = context.applicationContext
                .getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
            val expectedSession = prefs.getString(KEY_SCHEDULED_SESSION_ID, null) ?: return@synchronized false
            val expectedFireAt = prefs.getLong(KEY_SCHEDULED_FIRE_AT_MILLIS, Long.MIN_VALUE)
            if (!expectedSession.equals(sessionID, ignoreCase = true) || expectedFireAt != fireAtMillis) {
                return@synchronized false
            }
            prefs.edit()
                .remove(KEY_SCHEDULED_SESSION_ID)
                .remove(KEY_SCHEDULED_FIRE_AT_MILLIS)
                .commit()
            true
        }
    }
}

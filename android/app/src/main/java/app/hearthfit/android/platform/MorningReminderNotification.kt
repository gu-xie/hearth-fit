package app.hearthfit.android.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import app.hearthfit.android.MainActivity
import app.hearthfit.android.R

internal const val MORNING_REMINDER_CHANNEL_ID = "hearth_morning_reminder"
internal const val MORNING_REMINDER_CHANNEL_NAME = "Morning reminder"
internal const val MORNING_REMINDER_NOTIFICATION_ID = 4102
internal const val MORNING_REMINDER_TITLE = "Hearth Fit"
internal const val MORNING_REMINDER_BODY = "Your day is ready"
internal const val MORNING_REMINDER_DEEP_LINK = "hearthfit://today?mode=morning"

/**
 * Privacy-safe payload for the local morning reminder notification.
 * Strict invariant: [body] is always `"Your day is ready"` with ZERO digits,
 * readiness scores, HRV, RHR, or sleep hours.
 */
internal data class MorningNotificationPayload(
    val title: String = MORNING_REMINDER_TITLE,
    val body: String = MORNING_REMINDER_BODY,
    val deepLinkUri: String = MORNING_REMINDER_DEEP_LINK,
) {
    init {
        require(body == MORNING_REMINDER_BODY) {
            "Morning notification body must stay privacy-safe: '$MORNING_REMINDER_BODY'."
        }
        require(body.none { it.isDigit() }) {
            "Morning notification body must never contain numeric health values."
        }
    }
}

/**
 * Local-only morning reminder notification builder.
 * Never uses server push, widgets, or Live Activity; tapping deep-links to `Today` Morning.
 */
internal object MorningReminderNotification {
    fun defaultPayload(): MorningNotificationPayload = MorningNotificationPayload()

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(MORNING_REMINDER_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            MORNING_REMINDER_CHANNEL_ID,
            MORNING_REMINDER_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Quiet local reminder when your day is ready."
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun buildMorningIntent(
        context: Context,
        payload: MorningNotificationPayload = defaultPayload(),
    ): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(payload.deepLinkUri), context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    fun buildMorningNotification(
        context: Context,
        payload: MorningNotificationPayload = defaultPayload(),
    ): Notification {
        ensureChannel(context)
        val pendingIntent = PendingIntent.getActivity(
            context,
            MORNING_REMINDER_NOTIFICATION_ID,
            buildMorningIntent(context, payload),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, MORNING_REMINDER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hearth_mark)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .build()
    }
}

package app.hearthfit.android.platform

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

internal fun canPostNotifications(context: Context): Boolean {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
}

// Check at delivery even if the caller already checked before doing asynchronous work.
// Build lazily so a denied post never claims a pending rest alarm.
internal inline fun postNotificationIfPermitted(
    context: Context,
    id: Int,
    buildNotification: () -> Notification,
) {
    if (!canPostNotifications(context)) return
    val notification = buildNotification()
    try {
        NotificationManagerCompat.from(context).notify(id, notification)
    } catch (_: SecurityException) {
        // Permission can be revoked between the check and the system call.
    }
}

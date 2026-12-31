package app.hearthfit.android.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restores an enabled local morning reminder alarm after device reboot, app update,
 * or local clock / timezone changes. Only allowlisted system actions are handled.
 */
class MorningReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            handleAction(intent?.action) {
                MorningNotificationScheduler.create(context.applicationContext).rescheduleIfEnabled()
            }
        }
    }

    internal companion object {
        val SUPPORTED_ACTIONS: Set<String> = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
        )

        internal fun handleAction(action: String?, reschedule: () -> Long?): Boolean {
            if (action == null || action !in SUPPORTED_ACTIONS) return false
            reschedule()
            return true
        }
    }
}

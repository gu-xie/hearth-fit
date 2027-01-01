package app.hearthfit.android.ui.workout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Only the resumed active-workout composition may keep its host view awake. */
@Composable
internal fun WorkoutScreenAwake() {
    val view = LocalView.current
    LifecycleResumeEffect(view) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                view.keepScreenOn = intent.allowsWorkoutScreenAwake()
            }
        }
        // The sticky intent supplies the current level even after a long pause.
        val battery = view.context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        view.keepScreenOn = battery?.allowsWorkoutScreenAwake() ?: true

        onPauseOrDispose {
            view.context.unregisterReceiver(receiver)
            view.keepScreenOn = false
        }
    }
}

private fun Intent.allowsWorkoutScreenAwake(): Boolean {
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val status = getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    return level < 0 || scale <= 0 || level * 10 >= scale ||
        status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
}

package app.hearthfit.android.ui.today

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.Clock
import java.time.Instant
import java.util.Date
import java.util.TimeZone

// Clock.systemDefaultZone() captures the zone at construction. Refresh it for both
// the header's day boundary and the timeline when the device changes zones.
@Composable
internal fun rememberDeviceClock(): Clock {
    val context = LocalContext.current
    var clock by remember { mutableStateOf(Clock.systemDefaultZone()) }
    LifecycleResumeEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                clock = Clock.systemDefaultZone()
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED))
        clock = Clock.systemDefaultZone()
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return clock
}

internal class TodayTime(clock: Clock, format: java.text.DateFormat) {
    constructor(clock: Clock, context: Context) : this(clock, DateFormat.getTimeFormat(context))

    val instant: Instant = clock.instant()
    val zone = clock.zone
    private val formatter = format.apply {
        timeZone = TimeZone.getTimeZone(zone)
    }
    val nowLabel = label(instant)

    fun label(at: Instant): String = formatter.format(Date.from(at))
}

@Composable
internal fun rememberTodayTime(clock: Clock): TodayTime {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val configuration = LocalConfiguration.current
    fun readTime() = TodayTime(clock, context)

    var time by remember(clock) { mutableStateOf(readTime()) }
    LaunchedEffect(clock, lifecycle, configuration) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                time = readTime()
                delay(60_000L - Math.floorMod(time.instant.toEpochMilli(), 60_000L))
            }
        }
    }
    return time
}

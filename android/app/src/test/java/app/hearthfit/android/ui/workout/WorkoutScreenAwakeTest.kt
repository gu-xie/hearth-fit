package app.hearthfit.android.ui.workout

import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkoutScreenAwakeTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private lateinit var host: View
    private val workout = ComposeView(controller.get())

    @After fun tearDown() {
        controller.pause().stop().destroy()
    }

    private fun mount() {
        workout.setContent {
            host = LocalView.current
            WorkoutScreenAwake()
        }
        controller.get().setContentView(workout)
    }

    @Suppress("DEPRECATION") // Simulate the system's sticky battery broadcast in Robolectric.
    private fun battery(level: Int, charging: Boolean = false, scale: Int = 100) {
        val status = if (charging) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_DISCHARGING
        controller.get().sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, scale)
                .putExtra(BatteryManager.EXTRA_STATUS, status),
        )
    }

    private fun assertAwake(expected: Boolean) {
        // Deliver broadcasts and advance two Compose frames on the virtual clock.
        shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
        assertEquals(expected, host.keepScreenOn)
    }

    @Test
    fun pauseAndRemovalReleaseTheHostAndResumeRechecksPower() {
        battery(50)
        mount()
        assertAwake(true)
        controller.pause()
        assertAwake(false)
        battery(9)
        assertAwake(false)
        controller.resume()
        assertAwake(false)
        battery(10)
        assertAwake(true)
        controller.pause()
        assertAwake(false)
        controller.resume()
        assertAwake(true)
        controller.get().setContentView(View(controller.get()))
        assertAwake(false)
        battery(90)
        assertAwake(false)
        controller.get().setContentView(workout)
        assertAwake(true)
        controller.get().setContentView(View(controller.get()))
        assertAwake(false)
    }

    @Test
    fun chargingAndLevelChangesApplyWhileVisible() {
        battery(9)
        mount()
        assertAwake(false)
        battery(9, charging = true)
        assertAwake(true)
        battery(9)
        assertAwake(false)
        battery(20, scale = 200)
        assertAwake(true)
        battery(19, scale = 200)
        assertAwake(false)
        battery(-1)
        assertAwake(true)
    }
}

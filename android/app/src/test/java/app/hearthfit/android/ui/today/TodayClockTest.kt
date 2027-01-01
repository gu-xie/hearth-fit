package app.hearthfit.android.ui.today

import android.provider.Settings
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class TodayClockTest {
    private fun readTime(clock: Clock, hourCycle: String): TodayTime {
        val context = RuntimeEnvironment.getApplication()
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, hourCycle)
        return TodayTime(clock, context)
    }

    @Test
    fun usesTheDeviceHourCycleAndInjectedZoneAcrossMidnight() {
        val clock = Clock.fixed(Instant.parse("2026-06-15T18:14:59Z"), ZoneId.of("Asia/Kathmandu"))
        val twelve = readTime(clock, "12")
        val twentyFour = readTime(clock, "24")

        assertEquals("11:59 PM", twelve.nowLabel.replace('\u202f', ' '))
        assertEquals("23:59", twentyFour.nowLabel)
        val midnight = clock.instant().plusSeconds(1)
        assertEquals("12:00 AM", twelve.label(midnight).replace('\u202f', ' '))
        assertEquals("00:00", twentyFour.label(midnight))
    }

    @Test
    fun appliesDaylightSavingAtTheInstantBeingFormatted() {
        val clock = Clock.fixed(Instant.parse("2026-03-08T07:59:59Z"), ZoneId.of("America/Chicago"))
        val time = readTime(clock, "24")

        assertEquals("01:59", time.nowLabel)
        assertEquals("03:00", time.label(clock.instant().plusSeconds(1)))
    }
}

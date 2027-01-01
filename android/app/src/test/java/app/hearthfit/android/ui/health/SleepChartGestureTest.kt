package app.hearthfit.android.ui.health

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.HearthFitTheme
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SleepChartGestureTest {
    @get:Rule val ui = createComposeRule()

    @Test fun stagesScrollVerticallyAndScrubHorizontally() = checkChart(heart = false)
    @Test fun heartScrollsVerticallyAndScrubsHorizontally() = checkChart(heart = true)

    private fun checkChart(heart: Boolean) {
        val day = parseCanonicalHealthSleepResponse(File("../../vault/contracts/sleep-v2-night.json").readText())
            .days.single()
        val night = sleepNights(listOf(day), LocalDate.parse(day.date), Long.MAX_VALUE, 480).latest!!
        val start = night.session!!.startMs
        val cursor = mutableLongStateOf(start)
        val scroll = ScrollState(0)
        ui.setContent {
            HearthFitTheme(darkTheme = false) {
                Column(Modifier.height(200.dp).verticalScroll(scroll)) {
                    SleepChart(night, cursor.longValue, heart) { cursor.longValue = it }
                    Spacer(Modifier.height(400.dp))
                }
            }
        }
        val chart = ui.onNodeWithTag(if (heart) "sleep.heart" else "sleep.timeline")
        chart.performTouchInput { swipe(centerLeft, center, durationMillis = 300) }
        val inspected = ui.runOnIdle {
            assertEquals(0, scroll.value)
            assertTrue(cursor.longValue > start)
            cursor.longValue
        }
        chart.performTouchInput {
            val x = right * .8f
            swipe(Offset(x, bottom * .9f), Offset(x, bottom * .1f), durationMillis = 300)
        }
        ui.runOnIdle {
            assertTrue(scroll.value > 0)
            assertEquals(inspected, cursor.longValue)
        }
    }
}

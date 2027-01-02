package app.hearthfit.android

import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.core.rings
import app.hearthfit.android.ui.week.WeekRings
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.Split
import app.hearthfit.core.WeekActivitySummary
import app.hearthfit.core.WeekDayReadings
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.WeekFields
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeekRingsLayoutTest {
    private fun SemanticsNode.allNodes(): List<SemanticsNode> = listOf(this) + children.flatMap { it.allNodes() }

    @Test fun sevenAccessibleTargetsOnCompactAndLargeTextLayouts() {
        val today = LocalDate.of(2026, 10, 15)
        val zone = ZoneOffset.UTC
        val start = today.minusDays(1).atTime(8, 30).toInstant(zone)
        val walk = HealthWorkout(UUID.randomUUID(), "Walking", HealthWorkout.Activity.walk, "Health Connect",
            start, start.plusSeconds(1920), 1920.0)
        val summary = WeekActivitySummary(today, today.atTime(12, 0).toInstant(zone), emptyList(),
            imports = listOf(walk), readings = mapOf(today to WeekDayReadings(steps = 3500, activeMinutes = 37)),
            nextSplit = Split.legs, zone = zone, weekFields = WeekFields.SUNDAY_START)
        val models = summary.rings()
        for (dark in listOf(true, false)) for (stacked in listOf(false, true)) {
            Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
                val activity = controller.setup().get()
                var picked: LocalDate? = null
                val view = ComposeView(activity).apply {
                    setContent {
                        HearthFitTheme(darkTheme = dark) {
                            CompositionLocalProvider(LocalDensity provides Density(1f, if (stacked) 2f else 1f)) {
                                WeekRings(models, today, today, stacked) { picked = it }
                            }
                        }
                    }
                }
                activity.setContentView(view)
                shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
                view.measure(View.MeasureSpec.makeMeasureSpec(324, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                view.layout(0, 0, 324, view.measuredHeight)
                val root = (view.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode
                val cells = root.allNodes().filter {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("day.") == true
                }
                assertEquals(7, cells.size)
                assertTrue(cells.all { it.size.width >= 44 && it.size.height >= 44 })
                assertEquals(stacked, cells[1].positionInRoot.y > cells[0].positionInRoot.y)
                val walkLabel = cells[3].config[SemanticsProperties.ContentDescription].single()
                assertTrue(walkLabel.contains("Rest, Rest, 0 sets, with a 32 minute walk"))
                val stepsLabel = cells[4].config[SemanticsProperties.ContentDescription].single()
                assertTrue(stepsLabel.contains("Rest, Rest, 0 sets"))
                assertTrue(!stepsLabel.contains("walk", ignoreCase = true))
                cells[3].config[SemanticsActions.OnClick].action!!.invoke()
                assertEquals(today.minusDays(1), picked)
            }
        }
    }
}

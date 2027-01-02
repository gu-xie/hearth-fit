package app.hearthfit.android.ui.week

import androidx.compose.ui.graphics.luminance
import app.hearthfit.android.ui.theme.*
import app.hearthfit.core.*
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeekRingsTest {
    @Test fun allEightGrayscaleIdentitiesAndBothThemes() {
        assertEquals(8, WeekActivity.entries.map { it.glyph }.toSet().size)
        for (theme in listOf(LightHearthColors, DarkHearthColors)) {
            for (type in WeekActivity.entries) {
                val fg = type.token(theme.isDark).luminance()
                for (background in listOf(theme.canvas, theme.surface, theme.raised)) {
                    val bg = background.luminance()
                    assertTrue((maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05) >= 4.5, type.title)
                }
            }
        }
    }

    @Test fun ringsAndDatedFeedAgreeOnSessionOrderMinutesAndStrain() {
        val today = LocalDate.of(2026, 10, 15)
        val zone = ZoneOffset.UTC
        fun workout(back: Long, hour: Int, minutes: Int, activity: HealthWorkout.Activity): HealthWorkout {
            val start = today.minusDays(back).atTime(hour, 0).toInstant(zone)
            return HealthWorkout(UUID.randomUUID(), activity.name, activity, "Watch", start,
                start.plusSeconds(minutes * 60L), minutes * 60.0)
        }
        val summary = WeekActivitySummary(
            today, today.atTime(12, 0).toInstant(zone), emptyList(),
            imports = listOf(workout(3, 7, 37, HealthWorkout.Activity.run), workout(2, 7, 28, HealthWorkout.Activity.walk),
                workout(1, 15, 22, HealthWorkout.Activity.strength), workout(1, 7, 30, HealthWorkout.Activity.run)),
            nextSplit = Split.legs, zone = zone, weekFields = WeekFields.SUNDAY_START,
        )
        val models = summary.rings()
        assertTrue(models[0].spoken(Locale.US).contains("Sunday"))
        assertTrue(models[1].spoken(Locale.US).contains("37 active minutes"))
        assertEquals("0 sets", models[2].metric)
        assertEquals("◌ Walk 28 min", models[2].walkNote)
        val walkLabel = models[2].spoken(Locale.US)
        assertTrue(walkLabel.contains("Rest, Rest, 0 sets, with a 28 minute walk"))
        assertFalse(walkLabel.contains("cardio", ignoreCase = true))
        val mixed = models[3]
        assertEquals("2 sessions", mixed.metric)
        assertEquals(listOf("♥ Run", "✦ Strength"), mixed.names)
        assertTrue(mixed.spoken(Locale.US).contains("Run and Strength"))
        assertEquals(mixed.day.date, summary.selectedDate)
        val feed = TodayTimelinePresentationBuilder.build(
            mixed.day.timeline, zone, historicalSleep = TodayHistoricalSleep(440, "Overnight", "Health"),
            dayWorkouts = mixed.day.workouts, includeOvernightSummary = true,
        )
        assertEquals(listOf("Sleep", "CardioWorkout", "StrengthSession"), feed.pastFeedItems.map { it.kind.name })
        assertEquals(TodayStrainFormatter.format(mixed.day.total), feed.formattedStrainSum)
    }
}

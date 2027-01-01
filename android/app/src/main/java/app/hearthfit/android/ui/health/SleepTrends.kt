package app.hearthfit.android.ui.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import java.time.LocalDate
import kotlin.math.roundToInt

@Composable
internal fun SleepTrends(
    book: SleepNights, today: LocalDate, goal: Int, range: Int, setRange: (Int) -> Unit,
    naps: Boolean, setNaps: (Boolean) -> Unit, pick: (LocalDate) -> Unit,
) {
    val choices = listOf(7, 30, 90)
    val dates = remember(today, range) { (range - 1 downTo 0).map { today.minusDays(it.toLong()) } }
    val colors = rememberHealthColors()
    val average = book.latest?.let { book.comparison(it, "asleep_ms") }
    val sessions = dates.mapNotNull { book.nights[it]?.takeUnless { n -> n.report.zoneChanged }?.session }
    fun variation(wake: Boolean) = sleepVariation(sessions.map { it.clockMinute(wake) })
        ?.let { "±${it.roundToInt()} min" } ?: "—"
    fun other(date: LocalDate) = if (naps) book.other[date].orEmpty().sumOf { it.asleepDurationMs } else 0L
    val goalMs = goal * SLEEP_MINUTE
    val scale = maxOf(goalMs, average?.mean?.toLong() ?: 0L,
        dates.maxOf { (book.nights[it]?.asleepMs ?: 0L) + other(it) }) * 1.12f
    val axis = Brand.secondary
    val line = Brand.text
    val chart = Modifier.fillMaxWidth().height(156.dp).pointerInput(dates, book) {
        detectTapGestures {
            val date = dates[(it.x * dates.size / size.width).toInt().coerceIn(dates.indices)]
            if (date in book.nights) pick(date)
        }
    }
    @Composable fun Axis() {
        SleepPair({ SleepNote(dates.first().format(sleepDateFormat)) }, { SleepNote(today.format(sleepDateFormat)) })
    }
    SleepChoice(choices.map { "${it}D" }, choices.indexOf(range)) { setRange(choices[it]) }
    ChamferedPlate {
        Text("Main sleep", style = HealthType.sectionHeading, color = Brand.text)
        SleepNote("━ Goal ${sleepDuration(goalMs)}  ·  ┄ 30-day average ${sleepDuration(average?.mean)}")
        SleepNote("Based on ${average?.count ?: 0} of 30 nights before the latest night")
        Canvas(chart.semantics { contentDescription = "Main sleep duration. Select a night from the list below." }) {
            val width = size.width / range
            fun y(value: Number) = size.height * (1 - value.toFloat() / scale)
            dates.forEachIndexed { i, date ->
                val duration = book.nights[date]?.asleepMs ?: 0L
                val x = width * (i + .14f)
                if (duration > 0) drawRect(colors.sleepRem, Offset(x, y(duration)), Size(width * .72f, size.height - y(duration)))
                val extra = other(date)
                if (extra > 0) drawRect(colors.sleepCore, Offset(x, y(duration + extra)), Size(width * .72f, y(duration) - y(duration + extra)))
            }
            drawLine(line, Offset(0f, y(goalMs)), Offset(size.width, y(goalMs)), 1.5.dp.toPx())
            average?.mean?.let {
                drawLine(axis, Offset(0f, y(it)), Offset(size.width, y(it)), 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
            }
        }
        Axis()
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(naps, role = Role.Checkbox, onValueChange = setNaps),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(naps, null)
            Text("Show naps separately", Modifier.padding(start = 10.dp), style = HealthType.body, color = Brand.text)
        }
    }
    ChamferedPlate {
        Text("Schedule consistency", style = HealthType.sectionHeading, color = Brand.text)
        SleepNote("Typical variation · ${sessions.size} nights · 7 needed")
        SleepPair({ Text("Onset ${variation(false)}", color = colors.sleepRem, style = HealthType.bodyTabular) },
            { Text("Wake ${variation(true)}", color = Brand.accent, style = HealthType.bodyTabular) })
        SleepNote("Noon")
        Canvas(chart.semantics { contentDescription = "Recorded local start and wake times, noon to noon" }) {
            val width = size.width / range
            val middle = size.height / 2
            drawLine(axis, Offset(0f, middle), Offset(size.width, middle))
            dates.forEachIndexed { index, date ->
                val s = book.nights[date]?.session ?: return@forEachIndexed
                val x = width * (index + .5f)
                fun y(wake: Boolean) = ((s.clockMinute(wake) + 720) % 1440 / 1440).toFloat() * size.height
                val start = y(false)
                val end = y(true)
                fun interval(a: Float, b: Float) = drawLine(colors.sleepRem.copy(alpha = .4f),
                    Offset(x, a), Offset(x, b), minOf(width * .6f, 10.dp.toPx()))
                if (end >= start) interval(start, end) else {
                    interval(start, size.height)
                    interval(0f, end)
                }
                drawCircle(colors.sleepRem, minOf(4.dp.toPx(), width * .4f), Offset(x, start))
                drawCircle(colors.info.foreground, minOf(4.dp.toPx(), width * .4f), Offset(x, end))
            }
        }
        SleepNote("Noon · Center line at midnight")
        Axis()
        if (dates.any { book.nights[it]?.report?.zoneChanged == true }) SleepNote("TZ · Offset changed, excluded from variation")
    }
    ChamferedPlate {
        Text("Nights", style = HealthType.sectionHeading, color = Brand.text)
        for (date in dates.asReversed()) {
            val night = book.nights[date]
            HorizontalDivider(color = Brand.separator)
            Column(Modifier.fillMaxWidth().testTag("sleep.day.$date").clickable(enabled = night != null) { pick(date) }
                .heightIn(min = 48.dp).padding(vertical = 6.dp)) {
                SleepPair({
                    Text(date.format(sleepDateFormat) + if (night?.report?.zoneChanged == true) " · TZ" else "",
                        color = Brand.text, style = HealthType.body)
                }, {
                    Text(if (night == null) "No data" else sleepDuration(night.asleepMs),
                        color = if (night == null) Brand.secondary else Brand.text, style = HealthType.sectionHeading)
                })
                night?.let {
                    val window = it.session?.run { "${clockAt(startMs)}–${clockAt(endMs)} · " }.orEmpty()
                    SleepNote(window + it.source)
                }
                if (other(date) > 0) SleepNote("Other sleep · ${sleepDuration(other(date))}")
            }
        }
    }
}

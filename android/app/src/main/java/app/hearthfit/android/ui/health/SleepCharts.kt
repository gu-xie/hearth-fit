package app.hearthfit.android.ui.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import java.util.Locale
import kotlin.math.roundToInt

private val stages = linkedMapOf("awake" to "Awake", "rem" to "REM", "core" to "Core / Light",
    "deep" to "Deep", "unspecified" to "Asleep (unspecified)", "unknown" to "No data")

private fun SleepReport.rows() = stages.keys.filter { it !in listOf("unknown", "unspecified") || it in totalsMs }

private fun HealthColors.stage(key: String) = when (key) {
    "awake" -> sleepAwake
    "rem" -> sleepRem
    "core" -> sleepCore
    "deep" -> sleepDeep
    "unspecified" -> sleepUnspecified
    else -> sleepHatch
}

@Composable
internal fun SleepMiniBar(night: SleepNight) {
    val colors = rememberHealthColors()
    val total = night.report.totalsMs
    val summary = night.report.rows().joinToString(", ") { "${stages[it]} ${sleepDuration(total[it])}" }
    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).semantics { contentDescription = summary }) {
        night.report.rows().forEach { key ->
            total[key]?.takeIf { it > 0 }?.let {
                Spacer(Modifier.weight(it.toFloat()).fillMaxHeight().background(colors.stage(key)))
            }
        }
    }
}

@Composable
internal fun SleepChart(night: SleepNight, cursor: Long, heart: Boolean, move: (Long) -> Unit) {
    val s = night.session ?: return
    val report = night.report
    val colors = rememberHealthColors()
    val timeline = report.timeline
    val points = report.vitals?.readings?.get("heart_rate")?.series.orEmpty()
    val span = s.endMs - s.startMs
    val rows = if (report.detailed) report.rows().filter { it != "unknown" }
        else listOf("awake", "unspecified").filter { it in report.totalsMs }.ifEmpty { listOf("unknown") }
    val ticks = if (heart) points.map { it.startMs } else timeline.map { it.startMs }
    val label = night.inspect(cursor)
    fun step(next: Boolean): Boolean {
        val target = if (next) ticks.firstOrNull { it > cursor } else ticks.lastOrNull { it < cursor }
        target?.let(move)
        return target != null
    }
    fun scrub(x: Float, width: Int) {
        move(s.startMs + (x / width * span).toLong().coerceIn(0, span - 1))
    }
    val interaction = Modifier.testTag(if (heart) "sleep.heart" else "sleep.timeline")
        .pointerInput(s) { detectTapGestures { scrub(it.x, size.width) } }
        .pointerInput(s) { detectHorizontalDragGestures { change, _ -> scrub(change.position.x, size.width) } }
        .onKeyEvent {
            it.type == KeyEventType.KeyDown && when (it.key) {
                Key.DirectionLeft -> step(false)
                Key.DirectionRight -> step(true)
                else -> false
            }
        }.semantics {
            contentDescription = if (heart) "Heart rate" else "Sleep timeline"
            stateDescription = label
            customActions = listOf(CustomAccessibilityAction("Previous interval") { step(false) },
                CustomAccessibilityAction("Next interval") { step(true) })
        }.focusable()
    val guide = Brand.separator
    val ink = Brand.text
    val dot = Brand.surface
    Canvas(interaction.fillMaxWidth().height(if (heart) 102.dp else (rows.size * 32).dp)) {
        fun x(ms: Long) = (ms - s.startMs).toFloat() / span * size.width
        val group = size.height / rows.size
        fun y(index: Int) = group * (index + .5f)
        for (i in 0..4) {
            val xx = size.width * i / 4
            drawLine(guide, Offset(xx, 0f), Offset(xx, size.height), 1.dp.toPx())
        }
        if (heart) {
            val min = (points.minOfOrNull { it.mean } ?: 0.0) - 2
            val max = (points.maxOfOrNull { it.mean } ?: 0.0) + 2
            var previous: Offset? = null
            points.forEach {
                val pos = Offset(x(it.startMs), ((max - it.mean) / (max - min)).toFloat() * size.height)
                if (!it.breakBefore) previous?.let { from ->
                    drawLine(colors.sleepHeart, from, pos, 2.dp.toPx(), StrokeCap.Round)
                }
                drawCircle(colors.sleepHeart, 1.5.dp.toPx(), pos)
                previous = pos
            }
        } else {
            rows.indices.forEach { i ->
                drawLine(guide, Offset(0f, y(i)), Offset(size.width, y(i)), 1.dp.toPx())
            }
            var last: Float? = null
            for (part in timeline) {
                val left = x(part.startMs)
                val right = x(part.endMs)
                val index = rows.indexOf(part.stage)
                if (part.stage == "unknown" || index < 0) {
                    clipRect(left, 0f, right, size.height) {
                        var xx = left
                        while (xx < right + size.height) {
                            drawLine(colors.sleepHatch, Offset(xx, 0f), Offset(xx - size.height, size.height), 1.dp.toPx())
                            xx += 7.dp.toPx()
                        }
                    }
                    last = null
                } else {
                    val cy = y(index)
                    val color = colors.stage(part.stage)
                    last?.let { drawLine(color.copy(alpha = .55f), Offset(left, it), Offset(left, cy), 2.dp.toPx()) }
                    drawRoundRect(color, Offset(left, cy - group * .31f), Size(right - left, group * .62f),
                        CornerRadius(4.dp.toPx()))
                    last = cy
                }
            }
        }
        val xx = x(cursor)
        drawLine(ink, Offset(xx, 0f), Offset(xx, size.height), 1.5.dp.toPx())
        drawCircle(ink, 4.dp.toPx(), Offset(xx, 4.dp.toPx()))
        drawCircle(dot, 2.dp.toPx(), Offset(xx, 4.dp.toPx()))
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        SleepNote(s.clockAt(s.startMs))
        SleepNote(s.clockAt(s.endMs))
    }
    Text(label, style = HealthType.bodyTabular, color = Brand.text, modifier = Modifier.testTag(
        if (heart) "sleep.heart.cursor" else "sleep.cursor"))
    if (!heart) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (key in rows + listOfNotNull("unknown".takeIf { it in report.totalsMs && it !in rows })) {
                StageLabel(key)
            }
        }
    }
}

@Composable
private fun StageLabel(key: String) {
    val colors = rememberHealthColors()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(9.dp).background(colors.stage(key), RoundedCornerShape(3.dp)))
        Text(stages.getValue(key), style = HealthType.sub, color = Brand.text)
    }
}

@Composable
internal fun SleepStages(night: SleepNight) {
    val r = night.report
    ChamferedPlate {
        Text("Stages", style = HealthType.sectionHeading, color = Brand.text)
        SleepNote("Device estimates · % of asleep time")
        if (!r.detailed) SleepNote("Stages not recorded")
        if (r.estimated) SleepNote("Estimated from session length")
        if (r.partial) SleepNote("Partial stage data")
        for (key in r.rows()) {
            SleepPair({ StageLabel(key) }, {
                val percent = r.asleepPercent[key]?.let { "   ${it.roundToInt()}%" }.orEmpty()
                Text(sleepDuration(r.totalsMs[key]) + percent, style = HealthType.bodyTabular, color = Brand.text)
            })
        }
    }
}

@Composable
internal fun StageComparison(night: SleepNight, book: SleepNights) {
    val colors = rememberHealthColors()
    val count = book.comparison(night, "asleep_ms").count
    SleepNote("Based on $count of 30 nights" + if (count < 7) " · $count of 7 prior nights available" else "")
    SleepNote("This night / 30-day average · Detailed stages only")
    for (key in night.report.rows().filter { it != "unknown" }) {
        val c = book.comparison(night, "${key}_ms")
        val value = night.report.totalsMs[key]
        SleepPair({ StageLabel(key) }, {
            SleepNote("${sleepDuration(value)} / ${sleepDuration(c.mean)}")
        })
        val max = maxOf(value?.toDouble() ?: 0.0, c.mean ?: 0.0, 1.0)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            value?.let { Spacer(Modifier.fillMaxWidth((it / max).toFloat()).height(7.dp).background(colors.stage(key))) }
            c.mean?.let { Spacer(Modifier.fillMaxWidth((it / max).toFloat()).height(4.dp).background(Brand.secondary)) }
            SleepNote(if (c.count == 1) "1 detailed night" else "${c.count} detailed nights")
        }
    }
}

@Composable
internal fun SleepContinuity(night: SleepNight, book: SleepNights) {
    val colors = rememberHealthColors()
    ChamferedPlate {
        Text("Continuity", style = HealthType.sectionHeading, color = Brand.text)
        SleepNote("Your usual range · Middle 50% of the previous 30 days")
        for ((key, name) in listOf("awake_ms" to "Awake time", "awakenings" to "Awakenings",
            "continuity_percent" to "Continuity", "efficiency_percent" to "Efficiency")) {
            val value = night.metric(key)
            val c = book.comparison(night, key)
            fun fmt(v: Double?) = when {
                v == null -> "—"
                key == "awake_ms" -> sleepDuration(v)
                key == "awakenings" -> String.format(Locale.US, "%.1f", v).removeSuffix(".0")
                else -> "${v.roundToInt()}%"
            }
            HorizontalDivider(color = Brand.separator)
            SleepPair({ Text(name, color = Brand.text, style = HealthType.body) },
                { Text(fmt(value), color = Brand.text, style = HealthType.sectionHeading) })
            if (key == "efficiency_percent") SleepNote(night.report.efficiencyReason
                ?: "Asleep / ${sleepDuration(night.session?.inBedDurationMs)} in bed")
            if (key == "continuity_percent") SleepNote(if (value == null) "Less than 90% stage coverage"
                else "Asleep / recorded sleep and awake time")
            val low = c.p25
            val high = c.p75
            if (low == null || high == null) {
                SleepNote("Usual range — · ${c.count} of 7 nights available")
                continue
            }
            val badge = when {
                value == null -> "○ No data"
                value < low -> "▼ Below"
                value > high -> "▲ Above"
                else -> "● Within"
            }
            val track = Brand.raised
            val mark = Brand.text
            Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                val max = if (key.endsWith("percent")) 100.0 else maxOf(high, value ?: 0.0, 1.0) * 1.15
                fun x(v: Double) = (v / max).toFloat() * size.width
                drawRect(track)
                drawRect(colors.scale.usualRangeFill, Offset(x(low), 0f), Size((x(high) - x(low)).coerceAtLeast(3f), size.height))
                if (value != null) drawLine(mark, Offset(x(value), 0f), Offset(x(value), size.height), 3.dp.toPx())
            }
            Text("$badge · ${fmt(low)}–${fmt(high)} · ${c.count} nights",
                style = HealthType.sub, color = if (badge == "● Within") Brand.success else Brand.accent)
        }
    }
}

@Composable
internal fun SleepVitalRows(
    night: SleepNight, cursor: Long, move: (Long) -> Unit, state: HealthV5UiState,
    settings: () -> Unit, hrv: (String) -> Unit,
) {
    val vitals = night.report.vitals
    val labels = mapOf("heart_rate" to "Heart rate", "rmssd" to "HRV (RMSSD)", "sdnn" to "HRV (SDNN)",
        "respiratory_rate" to "Respiratory rate", "oxygen_saturation" to "Blood oxygen (SpO2)",
        "skin_temperature" to "Skin temperature")
    val permissions = state.healthConnectDiagnostics.missingPermissionLabels
    val colors = rememberHealthColors()
    ChamferedPlate {
        Text("Overnight vitals", style = HealthType.sectionHeading, color = Brand.text)
        for ((metric, label) in labels) {
            val reading = vitals?.readings?.get(metric)
            if (metric == "skin_temperature" && !state.skinTemperatureSupported && reading == null) continue
            val title = when (reading?.kind) {
                "wrist_change_28d" -> "Wrist temperature vs 28-day median"
                "skin_change_from_baseline" -> "Skin temperature vs baseline"
                "recorded_skin_change" -> "Recorded skin temperature change"
                else -> label
            }
            val tint = when (metric) {
                "heart_rate" -> colors.sleepHeart
                "skin_temperature" -> colors.sleepTemperature
                "respiratory_rate" -> Brand.success
                "oxygen_saturation" -> Brand.accent
                else -> Brand.text
            }
            val value = reading?.let {
                when (metric) {
                    "heart_rate" -> "${it.value.roundToInt()} bpm"
                    "respiratory_rate" -> String.format(Locale.US, "%.1f breaths/min", it.value)
                    "oxygen_saturation" -> String.format(Locale.US, "%.1f%%", it.value)
                    "skin_temperature" -> String.format(Locale.US, "%+.2f °C", it.value)
                    else -> "${it.value.roundToInt()} ms"
                }
            }
            var expanded by remember { mutableStateOf(false) }
            HorizontalDivider(color = Brand.separator)
            Column(Modifier.fillMaxWidth().clickable {
                if (reading != null && state.availableHrvKeys().any { it.method.name.equals(metric, true) }) {
                    hrv(metric)
                } else expanded = !expanded
            }.heightIn(min = 48.dp).padding(vertical = 4.dp)) {
                SleepPair({ Text(title, style = HealthType.body, color = Brand.text) },
                    { Text(value ?: "—", style = HealthType.sectionHeading, color = if (value == null) Brand.secondary else tint) })
                SleepNote(when {
                    reading != null -> sleepSource(reading.source) + if (reading.fallback) " · Other source" else ""
                    label in permissions -> "Health Connect permission off"
                    else -> vitals?.missing?.get(metric) ?: "No recorded samples during sleep"
                })
                if (expanded) SleepNote(when {
                    reading == null -> "Check read access and whether your device records this measurement."
                    metric == "skin_temperature" -> "Temperature change during this sleep period"
                    metric == "rmssd" || metric == "sdnn" -> "Median of ${metric.uppercase()} samples during this sleep period"
                    else -> "Average of samples recorded during this sleep period"
                })
            }
            if (metric == "heart_rate" && reading != null) {
                SleepNote("Average · Min ${reading.minimum?.roundToInt() ?: "—"} · Max ${reading.maximum?.roundToInt() ?: "—"} bpm")
                if (!reading.series.isNullOrEmpty()) SleepChart(night, cursor, true, move)
            }
        }
        if (permissions.any { it in labels.values }) TextButton(onClick = settings) { Text("Health Connect settings") }
    }
}

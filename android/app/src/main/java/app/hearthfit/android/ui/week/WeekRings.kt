package app.hearthfit.android.ui.week

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.theme.*
import app.hearthfit.android.ui.today.AndroidTodayTimelineAdapter
import app.hearthfit.android.ui.today.ScorecardRingGeometry
import app.hearthfit.android.ui.today.TodayPastTimelineSection
import app.hearthfit.android.ui.today.TodayRingDetailContent
import app.hearthfit.core.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

@Composable
private fun WeekRing(model: WeekRingModel, diameter: Dp) {
    val day = model.day
    val tint = model.activity?.tint ?: Brand.secondary
    val track = if (day.kind == WeekDayKind.Rest) WeekActivity.Rest.tint else model.suggestion?.tint ?: Brand.separator
    val strength = day.strengthActivity?.tint ?: Brand.separator
    val cardio = day.cardioActivity?.tint ?: Brand.separator
    val accent = Brand.accent
    val surface = Brand.surface
    val denominator = maxOf(day.target, day.total)
    val split = (360 * day.strength / denominator).toFloat()
    val end = (360 * day.total / denominator).toFloat()
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val geometry = ScorecardRingGeometry(size.minDimension)
            val scale = geometry.scale
            val radius = geometry.radius
            val origin = Offset(center.x - radius, center.y - radius)
            val bounds = Size(radius * 2, radius * 2)
            val stroke = geometry.stroke
            fun dash(on: Float, off: Float) = PathEffect.dashPathEffect(floatArrayOf(on * scale, off * scale))
            drawCircle(track, radius, style = Stroke(stroke, pathEffect = when {
                day.kind.isRecorded -> null
                model.suggestion != null -> dash(4.2f, 3.8f)
                else -> dash(3.5f, 4f)
            }))
            if (split > 0) drawArc(strength, -90f, split, false, origin, bounds, style = Stroke(stroke))
            if (day.cardioActivity != null && end > split) drawArc(cardio, split - 90f, end - split, false, origin, bounds,
                style = Stroke(stroke, pathEffect = dash(3.8f, 2.4f)))
            if (day.inProgress) {
                val angle = Math.toRadians((end - 90).toDouble())
                val tip = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius
                drawCircle(accent.copy(alpha = 0.24f), 5.2f * scale, tip)
                drawCircle(surface, 4.6f * scale, tip)
                drawCircle(accent, 3.2f * scale, tip)
            }
        }
        Text(model.glyph, color = tint, fontSize = (diameter.value * 18 / 46).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun WeekRings(
    models: List<WeekRingModel>, today: LocalDate, picked: LocalDate?, stacked: Boolean, select: (LocalDate) -> Unit,
) {
    val locale = Locale.getDefault()
    val reduce = isReduceMotionEnabled()
    Column(Modifier.fillMaxWidth().testTag("week.grid"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Daily strain", fontWeight = FontWeight.Bold, color = Brand.text)
            Spacer(Modifier.weight(1f))
            if (!stacked) Text("Tap a day for its timeline", style = MaterialTheme.typography.bodySmall, color = Brand.secondary)
        }
        @Composable fun Cell(index: Int, model: WeekRingModel, modifier: Modifier) {
            val day = model.day
            val chosen = day.date == picked
            val background by animateColorAsState(
                Brand.accent.copy(alpha = if (chosen) 0.16f else if (day.date == today) 0.09f else 0f),
                animationSpec = tween(if (reduce) 0 else 160), label = "Day selection",
            )
            val cell = modifier.clip(RoundedCornerShape(9.dp)).background(background)
                .clickable(role = Role.Button, onClickLabel = "Open timeline") { select(day.date) }
                .clearAndSetSemantics {
                    contentDescription = model.spoken(locale)
                    selected = chosen
                    role = Role.Button
                    testTag = "day.$index"
                    onClick("Open timeline") { select(day.date); true }
                }.padding(vertical = 7.dp)
            @Composable fun Captions() {
                val font = if (stacked) 14.sp else 10.sp
                val date = day.date.format(DateTimeFormatter.ofPattern(if (stacked) "EEEE, MMM d" else "EEE d", locale))
                Text(date, color = if (day.date == today) Brand.accent else Brand.text, fontSize = font, fontWeight = FontWeight.Bold)
                Text(model.title, color = Brand.secondary, fontSize = font, lineHeight = font)
                model.captions.forEach { caption ->
                    Text(caption.text, fontSize = font, lineHeight = font, textAlign = TextAlign.Center,
                        color = caption.activity.tint)
                }
                Text(if (day.inProgress) "Now" else model.metric, fontSize = font, lineHeight = font,
                    color = if (day.inProgress || model.captions.size > 1) Brand.accent else Brand.secondary)
                model.walkNote?.let { WalkNote(it, stacked) }
            }
            if (stacked) {
                Row(cell, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    WeekRing(model, 46.dp)
                    Column(Modifier.weight(1f)) { Captions(); Shares(model) }
                }
            } else {
                BoxWithConstraints(cell) {
                    val diameter = if (maxWidth < 49.dp) 36.dp else 40.dp
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        WeekRing(model, diameter)
                        Captions()
                    }
                }
            }
        }
        if (stacked) models.forEachIndexed { index, model -> Cell(index, model, Modifier.fillMaxWidth()) }
        else Row(Modifier.fillMaxWidth()) {
            models.forEachIndexed { index, model -> Cell(index, model, Modifier.weight(1f)) }
        }
        Text("▬ Strength     ┅ Cardio     ◯ Full ring = strain target", Modifier.fillMaxWidth(),
            color = Brand.secondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun WalkNote(note: String, stacked: Boolean) {
    val style = TextStyle(fontSize = if (stacked) 14.sp else 8.5.sp, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        // Seven phone columns can be narrower than the one-line note.
        val width = measurer.measure(note, style, softWrap = false).size.width
        val scale = (constraints.maxWidth.toFloat() / width.coerceAtLeast(1)).coerceAtMost(1f)
        Text(note, color = Brand.secondary, maxLines = 1, softWrap = false,
            style = style.copy(textGeometricTransform = TextGeometricTransform(scaleX = scale)))
    }
}

@Composable
private fun Shares(model: WeekRingModel) {
    if (model.day.total > 0 && model.day.kind != WeekDayKind.Rest) {
        Text(model.shares, color = Brand.text, style = MaterialTheme.typography.bodySmall)
        Meter(model.percent / 100f, model.day.strengthActivity?.tint ?: Brand.separator,
            model.day.cardioActivity?.tint ?: Brand.separator)
    }
}

@Composable
private fun Meter(fraction: Float, tint: Color, track: Color) {
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(track)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(tint))
    }
}

@Composable
internal fun WeekProgress(week: TrainingWeek, activeDays: Int) {
    Meter(week.credited.toFloat() / week.target.coerceAtLeast(1), Brand.accent, Brand.separator)
    Text(if (activeDays == 1) "1 active day" else "$activeDays active days", Modifier.fillMaxWidth(),
        textAlign = TextAlign.End, color = Brand.success, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun WeekBalance(week: TrainingWeek) {
    val groups = TrainingGroup.splitGroups
    val group = groups.maxBy { (week.goals[it] ?: 12) - (week.totals[it] ?: 0) }
    val goal = week.goals[group] ?: 12
    val done = week.totals[group] ?: 0
    if (done < goal) Text("${group.rawValue} · $done of $goal sets", Modifier.padding(vertical = 8.dp), color = Brand.secondary)
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).height(7.dp).clip(RoundedCornerShape(4.dp))) {
        groups.forEach { key ->
            val count = week.totals[key] ?: 0
            val activity = WeekActivity.from(key) ?: return@forEach
            if (count > 0) Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(activity.tint))
        }
    }
}

@Composable
internal fun WeekSuggestion(activity: WeekActivity?, today: WeekActivityDay?, daysAgo: Int?, hidden: Boolean, toggle: () -> Unit) {
    val tint = activity?.tint ?: Brand.accent
    Panel {
        Row(Modifier.fillMaxWidth()) {
            if (hidden) {
                Text("Suggestion hidden. Your split is unchanged.", Modifier.weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }, color = Brand.text)
                TextButton(onClick = toggle, modifier = Modifier.testTag("week.undo")) { Text("Undo") }
            } else {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("SUGGESTION · TOMORROW", style = MaterialTheme.typography.labelSmall, color = tint)
                    Text(activity?.let { "${it.glyph} ${it.title} day" } ?: "Follow your usual plan",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = tint)
                    if (activity == null) {
                        Text("Personal suggestions start after a few days of history.", color = Brand.secondary)
                    } else {
                        val last = when (daysAgo) {
                            0 -> "today"
                            1 -> "yesterday"
                            else -> "$daysAgo days ago"
                        }
                        Text(when {
                            daysAgo != null -> "You last trained ${activity.title.lowercase()} $last."
                            activity == WeekActivity.Rest -> "Leave space for a quieter day."
                            activity == WeekActivity.Cardio -> "Cardio fits your recent rhythm."
                            else -> "Next in your training split."
                        }, color = Brand.text)
                        Text("Based on your last 14 days" + today?.readings?.recovery?.let { " · Recovery $it today" }.orEmpty(),
                            style = MaterialTheme.typography.bodySmall, color = Brand.secondary)
                    }
                }
                IconButton(onClick = toggle, modifier = Modifier.testTag("week.dismiss").clearAndSetSemantics {
                    contentDescription = "Dismiss tomorrow’s suggestion"
                    role = Role.Button
                    onClick { toggle(); true }
                }) { Text("×", color = Brand.secondary, fontSize = 22.sp) }
            }
        }
    }
}

@Composable
internal fun WeekTimeline(model: WeekRingModel, health: HealthV5UiState, zone: ZoneId, locale: Locale) {
    val day = model.day
    val openSleep = app.hearthfit.android.ui.health.LocalOpenSleep.current
    val feed = TodayTimelinePresentationBuilder.build(
        snapshot = day.timeline, zone = zone, sleepGoalMinutes = health.core.goalMinutes,
        historicalSleep = day.readings.sleepMinutes?.let { TodayHistoricalSleep(it, "Overnight", "Health") },
        sleepStages = AndroidTodayTimelineAdapter.buildSleepSegments(health, day.date),
        dayWorkouts = day.workouts, includeOvernightSummary = true,
    )
    var detail by remember(day.date) { mutableStateOf<TodayLatestReadingDetail?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WeekRing(model, 68.dp)
        Column {
            Text(day.date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale)), Modifier.testTag("week.timeline.date"),
                color = Brand.text, style = MaterialTheme.typography.titleLarge)
            Text(if (day.kind == WeekDayKind.Planned) "Planned, not logged" else (listOf(model.title) + model.names).joinToString(" · "),
                color = Brand.text)
            if (day.kind.isRecorded) Text(model.strain, color = Brand.secondary)
        }
    }
    Shares(model)
    if (feed.pastFeedItems.isEmpty()) {
        Text(when {
            model.suggestion != null -> "A suggestion only. Your split is unchanged."
            day.kind == WeekDayKind.Ahead -> "Ahead"
            else -> "No activities recorded."
        }, color = Brand.secondary)
    } else {
        TodayPastTimelineSection(feed, {
            if (it.detailTarget == TodayRingKind.Sleep && openSleep != null) {
                openSleep(day.date.takeIf { date -> date < health.scoreDate })
            } else detail = feed.detail(it)
        }, {}, heading = "DAY TIMELINE")
    }
    detail?.let { reading ->
        Dialog(onDismissRequest = { detail = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Brand.surface) {
                TodayRingDetailContent(reading, onClose = { detail = null },
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp))
            }
        }
    }
}

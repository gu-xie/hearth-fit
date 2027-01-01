package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal val LocalOpenSleep = staticCompositionLocalOf<((LocalDate?) -> Unit)?> { null }

@Composable
internal fun SleepDetail(
    state: HealthV5UiState, entry: String, initialDate: String?, onBack: () -> Unit,
    onPermissions: () -> Unit, onGoal: (Int) -> Unit,
) {
    val book = state.sleepNights ?: remember(state) { state.summarySleep() }
    var date by rememberSaveable(initialDate) { mutableStateOf(initialDate) }
    val night = date?.let { book.nights[LocalDate.parse(it)] } ?: book.latest
    var trends by rememberSaveable { mutableStateOf(false) }
    var average by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var range by rememberSaveable { mutableIntStateOf(30) }
    var naps by rememberSaveable { mutableStateOf(false) }
    val goal = state.core.goalMinutes
    val large = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val pick: (LocalDate) -> Unit = { date = it.toString(); trends = false }
    LaunchedEffect(book, date) {
        if (date != null && book.nights.isNotEmpty() && LocalDate.parse(date) !in book.nights) date = null
    }

    Column(Modifier.fillMaxSize().background(Brand.canvas).testTag("sleep.report")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to $entry", tint = Brand.text)
            }
            if (!large) Text(entry, style = HealthType.body, color = Brand.text)
            Spacer(Modifier.weight(.1f))
            SleepChoice(listOf("Night", "Trends"), if (trends) 1 else 0, Modifier.weight(1f)) { trends = it == 1 }
            Spacer(Modifier.weight(.1f))
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Sleep options", tint = Brand.text) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Edit sleep goal") }, { menu = false; sheet = "goal" })
                    DropdownMenuItem({ Text("Health Connect settings") }, { menu = false; onPermissions() })
                }
            }
        }
        key(trends, night?.date) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if ((book.offline || state.isVaultUnreachable) && (night != null || book.other.isNotEmpty())) {
                    val stamp = book.syncedAt?.let {
                        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, h:mm a"))
                    } ?: state.lastSyncedLabel?.takeUnless { it == "Synced" }
                    SleepNote("Offline · Cached sleep" + (stamp?.let { " · Last synced $it" } ?: ""))
                }
                if (trends) {
                    SleepTrends(book, state.scoreDate, goal, range, { range = it }, naps, { naps = it }, pick)
                } else if (night == null) {
                    ChamferedPlate {
                        Text("No overnight sleep recorded", style = HealthType.pageTitle, color = Brand.text)
                        Text("—", style = HealthType.heroMetric, color = Brand.secondary)
                        Text("Sleep goal  —", color = Brand.secondary)
                        Text(state.emptySleepReason(), Modifier.testTag("health.sleep.emptyReason"), color = Brand.secondary)
                        TextButton(onClick = onPermissions) { Text("Health Connect settings") }
                    }
                    OtherSleep(book.other.values.flatten())
                } else {
                    val session = night.session
                    val pause = night.report.awakenings?.maxByOrNull { it.endMs - it.startMs }
                    var cursor by rememberSaveable(session?.startMs, session?.endMs) {
                        mutableLongStateOf(pause?.startMs ?: session?.startMs ?: 0L)
                    }
                    NightHeader(night, state.scoreDate, book, pick) { sheet = "source" }
                    if (night.date == book.latest?.date && night.date < state.scoreDate) SleepNote("Last night hasn't synced yet")
                    if (night.oldVault) SleepNote("Update the vault to see the full sleep report")
                    ChamferedPlate(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(night.report.headline.orEmpty(), style = HealthType.pageTitle, color = Brand.text)
                        SleepPair({
                            Text(sleepDuration(night.asleepMs), style = HealthType.heroMetric, color = Brand.text)
                            SleepNote("Asleep · ${state.sleepGoalHoursLabel} goal")
                        }, {
                            Text("Sleep goal  ${night.goalPercent(goal)}%", style = HealthType.metricMd, color = Brand.accent)
                            SleepNote("Duration only")
                        })
                        val baseline = book.comparison(night, "asleep_ms")
                        SleepNote("30-day average  ${sleepDuration(baseline.mean)}  ·  ${baseline.count} of 30 nights")
                        if (night.report.differentSourceMajority) SleepNote("Includes more than one recording source")
                        SleepChoice(listOf("Timeline", "30-day average"), if (average) 1 else 0) { average = it == 1 }
                        if (average) {
                            StageComparison(night, book)
                        } else if (session != null) {
                            SleepChart(night, cursor, false) { cursor = it }
                        }
                        pause?.let {
                            SleepNote("Longest awakening  ${session?.clockAt(it.startMs)}–${session?.clockAt(it.endMs)}  ·  ${sleepDuration(it.endMs - it.startMs)}")
                        }
                    }
                    SleepStages(night)
                    SleepContinuity(night, book)
                    SleepVitalRows(night, cursor, { cursor = it }, state, onPermissions) { sheet = it }
                    val laterNaps = if (night == book.latest) {
                        book.other.filterKeys { it > night.date }.values.flatten()
                    } else emptyList()
                    OtherSleep(book.other[night.date].orEmpty() + laterNaps)
                    if (night == book.latest) {
                        ChamferedPlate {
                            val bedtime = HealthV5Copy.computeBedtimeLabel(session?.clockMinute(true)?.toInt(), goal)
                                ?: state.resolvedBedtimeLabel
                            Text("Tonight", style = HealthType.sectionHeading, color = Brand.text)
                            Text("Bedtime  ${bedtime ?: "—"}", style = HealthType.metricLg, color = Brand.text)
                            SleepNote("Based on your wake time and ${state.sleepGoalHoursLabel} goal")
                            TextButton(onClick = { sheet = "goal" }) { Text("Edit sleep goal") }
                        }
                    }
                }
            }
        }
    }
    when (sheet) {
        "goal" -> BedtimeGoalSheet(state.copy(wakeMinuteOfDay = book.latest?.session?.clockMinute(true)?.toInt()
            ?: state.wakeMinuteOfDay), { sheet = null }, onGoal)
        "source" -> if (night != null) SleepSources(night) { sheet = null }
        "sdnn", "rmssd" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Brand.canvas,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            val key = state.availableHrvKeys().firstOrNull { it.method.name.equals(sheet, true) }
            var vitals by remember(state) { mutableStateOf(state.copy(selectedHrvKey = key)) }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                VitalsDetail(vitals, { vitals = it }, onPermissions)
            }
        }
    }
}

@Composable
internal fun SleepChoice(options: List<String>, selected: Int, modifier: Modifier = Modifier, choose: (Int) -> Unit) {
    val stack = LocalDensity.current.fontScale >= 1.5f && options.any { it.length > 8 }
    val base = modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(16.dp)).background(Brand.raised).padding(3.dp)
    @Composable fun Option(i: Int, item: Modifier) {
        Box(item.heightIn(min = 40.dp).clip(RoundedCornerShape(13.dp))
            .background(if (selected == i) Brand.surface else Brand.raised)
            .selectable(selected == i, role = Role.Tab, onClick = { choose(i) }).padding(4.dp),
            contentAlignment = Alignment.Center) {
            Text(options[i], style = HealthType.indexLabel, color = if (selected == i) Brand.accent else Brand.secondary)
        }
    }
    if (stack) Column(base) { options.indices.forEach { Option(it, Modifier.fillMaxWidth()) } }
    else Row(base) { options.indices.forEach { Option(it, Modifier.weight(1f)) } }
}

@Composable
internal fun SleepNote(text: String) = Text(text, style = HealthType.subTabular, color = Brand.secondary)

@Composable
internal fun SleepPair(first: @Composable ColumnScope.() -> Unit, last: @Composable ColumnScope.() -> Unit) {
    if (LocalDensity.current.fontScale >= 1.35f) Column { first(); last() }
    else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), content = first)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, content = last)
    }
}

@Composable
private fun NightHeader(night: SleepNight, today: LocalDate, book: SleepNights, pick: (LocalDate) -> Unit, source: () -> Unit) {
    val index = book.dates.indexOf(night.date)
    val session = night.session
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ pick(book.dates[index - 1]) }, enabled = index > 0) {
                Icon(Icons.Rounded.ChevronLeft, "Previous night")
            }
            Column {
                Text(night.date.format(sleepDateFormat), style = HealthType.sectionHeading, color = Brand.text)
                if (session == null) {
                    Text(HealthV5Copy.readingDateLabel(night.date, today), Modifier.testTag("health.sleep.dateLabel"),
                        style = HealthType.caption, color = Brand.secondary)
                } else {
                    Text("${session.clockAt(session.startMs)}–${session.clockAt(session.endMs)}",
                        style = HealthType.captionTabular, color = Brand.secondary)
                }
            }
            IconButton({ pick(book.dates[index + 1]) }, enabled = index < book.dates.lastIndex) {
                Icon(Icons.Rounded.ChevronRight, "Next night")
            }
        }
        if (session != null) {
            val count = night.report.otherRecordings.size
            Row(Modifier.clip(RoundedCornerShape(16.dp)).background(Brand.raised)
                .clickable(role = Role.Button, onClick = source).testTag("sleep.source")
                .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.widthIn(max = if (LocalDensity.current.fontScale > 1.2f) 250.dp else 142.dp)) {
                    Text("Recorded by", style = HealthType.caption, color = Brand.secondary)
                    Text(night.source + if (count > 0) " +$count" else "", style = HealthType.indexLabel, color = Brand.text)
                }
                Icon(Icons.Rounded.ExpandMore, null, tint = Brand.accent, modifier = Modifier.size(18.dp))
            }
        }
    }
    session?.zoneNote()?.let { SleepNote(it) }
}

@Composable
private fun SleepSources(night: SleepNight, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = Brand.surface, contentColor = Brand.text) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Recorded by ${night.source}", style = HealthType.pageTitle)
            Text("Main sleep · ${sleepDuration(night.asleepMs)}", style = HealthType.metricMd)
            if (night.report.otherRecordings.isEmpty()) SleepNote("Only saved recording for this sleep period")
            else {
                Text("Other saved recordings", style = HealthType.sectionHeading)
                SleepNote("Overlapping time is counted once. Only the selected recording supplies stages.")
                night.report.otherRecordings.forEach {
                    HorizontalDivider(color = Brand.separator)
                    Text("${sleepSource(it.source)} · ${sleepDuration(it.asleepMs)}")
                    SleepNote("Why ${night.source} was selected · ${it.selectionReason}")
                }
            }
            TextButton(onClick = close) { Text("Done") }
        }
    }
}

@Composable
private fun OtherSleep(others: List<CanonicalSleepSessionDetail>) {
    if (others.isEmpty()) return
    ChamferedPlate {
        Text("Other sleep and naps", style = HealthType.sectionHeading, color = Brand.text)
        for (s in others.sortedByDescending { it.startMs }) {
            var expanded by rememberSaveable(s.startMs) { mutableStateOf(false) }
            val gap = s.report?.splitGapMs
            HorizontalDivider(color = Brand.separator)
            Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 6.dp)) {
                Text((if (gap != null) "Another sleep period" else "Other sleep") + " · ${sleepDuration(s.asleepDurationMs)}",
                    style = HealthType.sectionHeading, color = Brand.text)
                SleepNote("${LocalDate.parse(s.date).format(sleepDateFormat)} · ${s.clockAt(s.startMs)}–${s.clockAt(s.endMs)}" +
                    (gap?.let { " · ${(it / 60_000.0).roundToInt()}m gap" } ?: "") + if (expanded) " ▴" else " ▾")
                if (expanded) SleepNote("${sleepSource(s.report?.source)} · Excluded from Sleep goal")
            }
        }
    }
}

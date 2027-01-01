package app.hearthfit.android.ui.week

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.AdaptiveColumns
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.PageHeader
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.TrainingPage
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.platePath
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.TrainingDay
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.TrainingMethod
import app.hearthfit.core.TrainingWeek
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun WeekView() {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    val rev = rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f
    val reduceMotion = isReduceMotionEnabled()

    var editingGoals by remember { mutableStateOf(false) }
    var choosingMethod by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var selectedDate by remember { mutableStateOf<LocalDate?>(null) }
    var clock by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            clock = Instant.now()
        }
    }

    val zone = ZoneId.systemDefault()
    val locale = Locale.getDefault()
    val weekFields = WeekFields.of(locale)
    val anchorDate = remember(clock, offset, zone) {
        clock.atZone(zone).plusWeeks(offset.toLong()).toInstant()
    }
    val week = remember(rev, anchorDate, zone, weekFields) {
        TrainingWeek(store.log, anchorDate, zone, weekFields)
    }

    TrainingPage(spacing = 18.dp, usesColumns = true) { isWide ->
        PageHeader(title = "Week") {
            val first = week.days.firstOrNull()
            val last = week.days.lastOrNull()
            if (first != null && last != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    WeekStepButton(
                        step = -1,
                        enabled = true,
                        onClick = {
                            offset = min(0, offset - 1)
                            selectedDate = null
                        },
                    )
                    Text(
                        text = formatWeekInterval(first.date, last.date, locale),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    WeekStepButton(
                        step = 1,
                        enabled = offset < 0,
                        onClick = {
                            offset = min(0, offset + 1)
                            selectedDate = null
                        },
                    )
                }
            }
        }

        AdaptiveColumns(
            isWide = isWide,
            spacing = 18.dp,
            wideSpacing = 24.dp,
            leading = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${week.credited} of ${week.target} sets",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.4).sp,
                                ).tabular,
                                color = Brand.text,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            val progress = ((week.credited.toDouble() / max(week.target, 1).toDouble()) * 100.0).roundToInt()
                            Text(
                                text = "$progress%",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = Brand.accent,
                            )
                        }
                        val coreTotal = week.totals[TrainingGroup.core]
                        if (coreTotal != null && coreTotal > 0) {
                            Text(
                                text = if (coreTotal == 1) {
                                    "1 Core set tracked separately"
                                } else {
                                    "$coreTotal Core sets tracked separately"
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = Brand.color(TrainingGroup.core),
                                modifier = Modifier.testTag("weekCoreTotal"),
                            )
                        }
                    }

                    if (largeType) {
                        ReadableDays(
                            week = week,
                            selected = selectedDate,
                            onSelect = { date ->
                                selectedDate = if (selectedDate == date) null else date
                            },
                            dayDetailContent = { picked ->
                                DayDetail(
                                    day = picked,
                                    zone = zone,
                                    locale = locale,
                                    onWatch = { actions.openExerciseGuide(it) },
                                )
                            },
                        )
                    } else {
                        WeekMatrix(
                            week = week,
                            selected = selectedDate,
                            today = clock.atZone(zone).toLocalDate(),
                            locale = locale,
                            onSelect = { date ->
                                selectedDate = if (selectedDate == date) null else date
                            },
                            modifier = Modifier.testTag("week.grid"),
                        )

                        val picked = week.days.firstOrNull { it.date == selectedDate }
                        if (reduceMotion) {
                            if (picked != null) {
                                DayDetail(
                                    day = picked,
                                    zone = zone,
                                    locale = locale,
                                    onWatch = { actions.openExerciseGuide(it) },
                                )
                            } else {
                                TapDayHint()
                            }
                        } else {
                            AnimatedVisibility(
                                visible = picked != null,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically(),
                            ) {
                                if (picked != null) {
                                    DayDetail(
                                        day = picked,
                                        zone = zone,
                                        locale = locale,
                                        onWatch = { actions.openExerciseGuide(it) },
                                    )
                                }
                            }
                            if (picked == null) {
                                TapDayHint()
                            }
                        }
                    }

                    if (offset == 0) {
                        RotationCard(
                            onChooseMethod = { choosingMethod = true },
                        )
                    }
                }
            },
            trailing = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    FitRowOrColumn(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 4.dp,
                        leading = { SectionHeading("Sets by group") },
                        trailing = {
                            TextButton(
                                onClick = { editingGoals = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("week.editGoals"),
                            ) {
                                Text(
                                    text = "Edit goals",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.accent,
                                )
                            }
                        },
                    )
                    Rule()
                    TrainingGroup.splitGroups.forEach { group ->
                        val goal = week.goals[group] ?: 12
                        val done = week.totals[group] ?: 0
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 13.dp)
                                .semantics(mergeDescendants = true) {},
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = group.rawValue,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "$done / $goal",
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                    color = Brand.secondary,
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                if (done >= goal) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = Brand.success,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Goal met",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.success,
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "${goal - done} to go",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                            SetTally(
                                count = done,
                                goal = goal,
                                color = Brand.color(group),
                            )
                        }
                        Rule()
                    }
                    val coreCount = week.totals[TrainingGroup.core]
                    if (coreCount != null && coreCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Core",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = if (coreCount == 1) "1 set" else "$coreCount sets",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = Brand.secondary,
                            )
                        }
                        Rule()
                    }
                    Text(
                        text = "Warm-ups don’t count. Core sets are tracked separately from split goals.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                }
            },
        )
    }

    if (editingGoals) {
        TargetEditorSheet(
            initialGoals = store.log.weeklyGoal,
            onDismiss = { editingGoals = false },
        )
    }

    if (choosingMethod) {
        MethodPickerSheet(
            onDismiss = { choosingMethod = false },
        )
    }
}

@Composable
private fun TapDayHint() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.TouchApp,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = "Tap a day to see the lifts behind its sets.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun WeekStepButton(
    step: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(44.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .testTag(if (step < 0) "week.prev" else "week.next"),
    ) {
        Icon(
            imageVector = if (step < 0) {
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft
            } else {
                Icons.AutoMirrored.Rounded.KeyboardArrowRight
            },
            contentDescription = if (step < 0) "Previous week" else "Next week",
            tint = Brand.accent,
        )
    }
}

@Composable
private fun RotationCard(
    onChooseMethod: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f
    val days = store.upcomingDays
    val shape = remember { PlateShape(cut = 9.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brand.surface, shape)
            .padding(
                start = 13.dp,
                end = 13.dp,
                top = if (store.log.active == null) 4.dp else 12.dp,
                bottom = 13.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SplitMark(method = store.log.method, scale = 0.8f)
            Text(
                text = store.log.method.rawValue,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (store.log.active == null) {
                TextButton(
                    onClick = onChooseMethod,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("weekMethod")
                        .semantics { contentDescription = "Change training split" },
                ) {
                    Text(
                        text = "Change",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            } else {
                IndexLabel("In progress")
            }
        }
        val targetDays = store.log.trainingDaysPerWeek
        if (targetDays != null) {
            Text(
                text = "$targetDays ${if (targetDays == 1) "day" else "days"} per week",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.secondary,
                modifier = Modifier.testTag("weeklyTrainingDays"),
            )
        }
        if (days.size == 1) {
            Text(
                text = "Train push, pull and legs each session.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        } else {
            val orderDescription = "Training order. " + days.joinToString(", then ") { it.rawValue }
            val stackVertically = largeType || days.size > 3
            if (stackVertically) {
                Column(
                    modifier = Modifier
                        .testTag("trainingOrder")
                        .clearAndSetSemantics { contentDescription = orderDescription },
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    days.forEachIndexed { index, day ->
                        RotationDayItem(index = index, title = day.shortTitle)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .testTag("trainingOrder")
                        .clearAndSetSemantics { contentDescription = orderDescription },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    days.forEachIndexed { index, day ->
                        RotationDayItem(index = index, title = day.shortTitle)
                    }
                }
            }
        }
    }
}

@Composable
private fun RotationDayItem(
    index: Int,
    title: String,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index > 0) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = Brand.control,
                modifier = Modifier.size(12.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (index == 0) Brand.accent else Brand.secondary,
        )
    }
}

@Composable
private fun ReadableDays(
    week: TrainingWeek,
    selected: LocalDate?,
    onSelect: (LocalDate) -> Unit,
    dayDetailContent: @Composable (TrainingDay) -> Unit,
) {
    val formatter = remember { DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("week.grid"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        week.days.forEachIndexed { index, day ->
            val chosen = day.date == selected
            Rule()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("day.$index")
                    .semantics(mergeDescendants = true) {
                        this.selected = chosen
                        role = Role.Button
                    }
                    .clickable(role = Role.Button) { onSelect(day.date) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = formatter.format(day.date),
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (day.total == 1) "1 set" else "${day.total} sets",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = Brand.secondary,
                )
                Icon(
                    imageVector = if (chosen) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (chosen) {
                dayDetailContent(day)
            }
        }
    }
}

@Composable
private fun DayDetail(
    day: TrainingDay,
    zone: ZoneId,
    locale: Locale,
    onWatch: (Exercise) -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val sessions = remember(store.log.history, store.log.active) {
        store.log.history + listOfNotNull(store.log.active)
    }
    val counts = remember(sessions, day.date, zone) {
        sessions.flatMap { it.workingSets }
            .filter { it.loggedAt.atZone(zone).toLocalDate() == day.date }
            .groupBy { it.exercise }
    }
    val headingDate = remember(day.date, locale) {
        DateTimeFormatter.ofPattern("EEEE, MMM d", locale).format(day.date)
    }

    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = headingDate,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (day.total == 1) "1 work set" else "${day.total} work sets",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = Brand.secondary,
                )
            }
            app.hearthfit.android.ui.CardioEntries(day.date, "week")
            val lifts = remember(counts) { Exercise.entries.filter { counts[it] != null } }
            if (lifts.isEmpty()) {
                Text(
                    text = "No work sets logged on this day.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            } else {
                lifts.forEach { lift ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("watch.${lift.rawValue}")
                            .clickable(role = Role.Button) { onWatch(lift) }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayCircle,
                            contentDescription = "Preview ${lift.title}",
                            tint = Brand.color(lift.muscle.group),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = lift.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.text,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${counts[lift]?.size ?: 0}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium).tabular,
                            color = Brand.text,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekMatrix(
    week: TrainingWeek,
    selected: LocalDate?,
    today: LocalDate,
    locale: Locale,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowHeight = 29.dp
    val headerHeight = 42.dp
    val minColumnWidth = 38.dp
    val labelColumnWidth = 44.dp
    val minTotalWidth = labelColumnWidth + minColumnWidth * 7
    val cellShape = remember { PlateShape(cut = 5.dp) }
    val indicatorShape = remember { PlateShape(cut = 1.dp) }
    val fullDateFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEEE, MMMM d", locale) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val needsScroll = maxWidth < minTotalWidth
        val rowModifier = if (needsScroll) {
            Modifier.horizontalScroll(rememberScrollState())
        } else {
            Modifier.fillMaxWidth()
        }

        Row(
            modifier = rowModifier,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.padding(end = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Spacer(modifier = Modifier.height(headerHeight))
                TrainingGroup.entries.forEach { group ->
                    Box(
                        modifier = Modifier.height(rowHeight),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = group.rawValue,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.color(group),
                            maxLines = 1,
                        )
                    }
                }
            }

            week.days.forEachIndexed { index, day ->
                val chosen = day.date == selected
                val isToday = day.date == today
                val narrowWeekday = day.date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
                val accessibilityDate = fullDateFormatter.format(day.date)
                val accessibilityCounts = TrainingGroup.entries.joinToString(", ") { group ->
                    "${group.rawValue} ${day.sets[group] ?: 0}"
                }

                Box(
                    modifier = Modifier
                        .then(
                            if (needsScroll) Modifier.width(minColumnWidth)
                            else Modifier.weight(1f)
                        )
                        .testTag("day.$index")
                        .semantics(mergeDescendants = true) {
                            contentDescription = accessibilityDate
                            stateDescription = accessibilityCounts
                            this.selected = chosen
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { onSelect(day.date) },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(
                            modifier = Modifier.height(headerHeight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = narrowWeekday,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = Brand.secondary,
                            )
                            Text(
                                text = day.date.dayOfMonth.toString(),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = if (isToday) Brand.accent else Brand.text,
                            )
                        }

                        TrainingGroup.entries.forEach { group ->
                            val count = day.sets[group] ?: 0
                            val color = Brand.color(group)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp)
                                    .height(rowHeight)
                                    .clip(cellShape)
                                    .background(if (count > 0) color else Brand.raised, cellShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (count > 0) count.toString() else "·",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                    color = if (count > 0) Brand.canvas else Brand.control,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }

                    if (chosen) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp)
                                .height(3.dp)
                                .background(Brand.accent, indicatorShape),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SetTally(
    count: Int,
    goal: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val separator = Brand.separator
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(11.dp)
            .clearAndSetSemantics {},
    ) {
        val slots = max(1, goal)
        val width = size.width / slots.toFloat()
        val gap = min(4.dp.toPx(), width * 0.23f)
        val cutPx = 3.dp.toPx()
        for (index in 0 until slots) {
            val barWidth = (width - gap).coerceAtLeast(1f)
            val path = platePath(
                left = index * width,
                top = 0f,
                width = barWidth,
                height = size.height,
                cutPx = cutPx,
            )
            drawPath(path = path, color = if (index < count) color else separator)
        }
    }
}

/**
 * The three colors always read push, pull, legs. Spacing groups them by day.
 */
@Composable
fun SplitMark(
    method: TrainingMethod,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    spread: Float = 1f,
) {
    val shape = remember(scale) { PlateShape(cut = (2.5f * scale).dp) }
    Row(
        modifier = modifier
            .width((28f * scale).dp)
            .clearAndSetSemantics {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrainingGroup.splitGroups.forEach { group ->
            val separate = method == TrainingMethod.pushPullLegs ||
                (method == TrainingMethod.upperLower && group == TrainingGroup.legs)
            val leadingPad = if (group == TrainingGroup.push) {
                0.dp
            } else {
                ((1.5f + if (separate) 4f * spread else 0f) * scale).dp
            }
            Box(
                modifier = Modifier
                    .padding(start = leadingPad)
                    .size(width = (5f * scale).dp, height = (18f * scale).dp)
                    .background(Brand.color(group), shape),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetEditorSheet(
    initialGoals: Map<TrainingGroup, Int>,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val goals = remember(initialGoals) {
        mutableStateMapOf<TrainingGroup, Int>().apply {
            TrainingGroup.splitGroups.forEach { group ->
                put(group, initialGoals[group] ?: 12)
            }
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.canvas,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Brand.separator) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("week.goalsCancel"),
                ) {
                    Text("Cancel", color = Brand.secondary)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Weekly targets",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        if (store.save { it.copy(weeklyGoal = goals.toMap()) }) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("week.goalsSave"),
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                }
            }

            IndexLabel("Working sets per week")

            Panel(padding = 0.dp) {
                TrainingGroup.splitGroups.forEachIndexed { idx, group ->
                    if (idx > 0) Rule()
                    val value = goals[group] ?: 12
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 5.dp, height = 18.dp)
                                .background(Brand.color(group), PlateShape(2.dp)),
                        )
                        Text(
                            text = "${group.rawValue} · $value",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium).tabular,
                            color = Brand.text,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { if (value > 1) goals[group] = value - 1 },
                            enabled = value > 1,
                            modifier = Modifier.testTag("week.goalMinus.${group.rawValue}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Remove,
                                contentDescription = "Decrease ${group.rawValue} weekly target",
                                tint = if (value > 1) Brand.accent else Brand.control,
                            )
                        }
                        IconButton(
                            onClick = { if (value < 100) goals[group] = value + 1 },
                            enabled = value < 100,
                            modifier = Modifier.testTag("week.goalPlus.${group.rawValue}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Increase ${group.rawValue} weekly target",
                                tint = if (value < 100) Brand.accent else Brand.control,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MethodPickerSheet(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f
    val reduceMotion = isReduceMotionEnabled()
    var appeared by remember { mutableStateOf(false) }
    var pendingMethod by remember { mutableStateOf<TrainingMethod?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) { appeared = true }
    val spread by animateFloatAsState(
        targetValue = if (appeared || reduceMotion) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessLow,
        ),
        label = "splitMarkSpread",
    )

    fun choose(method: TrainingMethod) {
        if (store.chooseMethod(method)) {
            onDismiss()
        }
    }

    fun methodDescription(method: TrainingMethod): String {
        val next = store.nextDay(method)
        return when (method) {
            TrainingMethod.fullBody -> "Train your whole body each session."
            TrainingMethod.pushPullLegs -> "Rotate through three days. ${next.shortTitle} is next."
            TrainingMethod.upperLower -> "Alternate two days. ${next.shortTitle} is next."
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.canvas,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Brand.separator) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = Brand.secondary)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Training split",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.width(64.dp))
            }

            Text(
                text = "Choose how you train across sessions. You can switch anytime without losing your place.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Rule()
                TrainingMethod.entries.forEach { method ->
                    val isSelected = store.log.method == method
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("method.${method.name}")
                            .semantics(mergeDescendants = true) {
                                selected = isSelected
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) {
                                when {
                                    isSelected -> onDismiss()
                                    store.hasCustomizedDraft -> pendingMethod = method
                                    else -> choose(method)
                                }
                            }
                            .padding(vertical = 17.dp),
                        horizontalArrangement = Arrangement.spacedBy(15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!largeType) {
                            SplitMark(method = method, scale = 1.6f, spread = spread)
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = method.rawValue,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = methodDescription(method),
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                        }
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                            contentDescription = null,
                            tint = if (isSelected) Brand.accent else Brand.control,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Rule()
                }
            }

            val usesHealth = store.log.health?.importWorkouts == true && store.log.health?.useForRecovery == true
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Autorenew,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (usesHealth) {
                        "Log a work set or label a workout in Journal to guide the next day."
                    } else {
                        "Save at least one work set to advance to the next day."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }

    val confirmMethod = pendingMethod
    if (confirmMethod != null) {
        AlertDialog(
            onDismissRequest = { pendingMethod = null },
            containerColor = Brand.surface,
            title = { Text("Change today’s workout?", color = Brand.text) },
            text = {
                Text(
                    "This replaces today’s edits. Your saved routines and history stay unchanged.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingMethod = null
                        choose(confirmMethod)
                    },
                ) {
                    Text("Switch to ${confirmMethod.rawValue}", color = Brand.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMethod = null }) {
                    Text("Keep current workout", color = Brand.accent)
                }
            },
        )
    }
}

private fun formatWeekInterval(first: LocalDate, last: LocalDate, locale: Locale): String {
    val monthDay = DateTimeFormatter.ofPattern("MMM d", locale)
    return if (first.month == last.month && first.year == last.year) {
        "${monthDay.format(first)}–${last.dayOfMonth}"
    } else {
        "${monthDay.format(first)} – ${monthDay.format(last)}"
    }
}

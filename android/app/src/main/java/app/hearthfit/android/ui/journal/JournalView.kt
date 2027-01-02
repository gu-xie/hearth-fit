package app.hearthfit.android.ui.journal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.rounded.ArrowCircleUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.health.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.StartWorkoutClearance
import app.hearthfit.android.ui.components.SessionTrace
import app.hearthfit.android.ui.components.SetDiagram
import app.hearthfit.android.ui.components.SteelBar
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.motion.MovementThumbnail
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.settings.HealthButton
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DuoSplitPane
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PageTitle
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.JournalWorkout
import app.hearthfit.core.Muscle
import app.hearthfit.core.RoutineReloadMode
import app.hearthfit.core.SavedRoutine
import app.hearthfit.core.graphemeCount
import app.hearthfit.core.takeGraphemes
import app.hearthfit.core.SessionMilestone
import app.hearthfit.core.SessionRecap
import app.hearthfit.core.SessionReplay
import app.hearthfit.core.TrainingCalendar
import app.hearthfit.core.TrainingJourney
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.elapsed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private sealed class JournalEditorState {
    data class SaveRoutine(val session: TrainingSession) : JournalEditorState()
    data class Review(
        val target: JournalSelection,
        val review: WorkoutReview?,
        val defaultMuscles: List<Muscle>,
        val prefill: WorkoutReview?,
    ) : JournalEditorState()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalView(
    startButton: @Composable () -> Unit = {},
    onOpenToday: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var period by remember { mutableStateOf(TrainingJourney.Period.all) }
    val history = LocalHistory.current
    val db = history?.replica
    key(db) {
        // Keep the period selector, totals and rows on the same completed read.
        // A pending query is never evidence that the journal is empty.
        var result by remember { mutableStateOf<Pair<TrainingJourney.Period, ReplicaView>?>(null) }
        LaunchedEffect(period, history?.publication, query) {
            if (db != null) {
                val requested = period
                result = withContext(Dispatchers.IO) {
                    requested to db.journal(requested, query)
                }
            }
        }
        if (history?.paired == true && result == null) {
            Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                JournalHeaderRow(false, false) {}
                HealthButton()
                PeriodPicker(period) { period = it }
            }
        } else {
            CompositionLocalProvider(LocalReplica provides result?.second) {
                JournalContent(onOpenToday, startButton, result?.first ?: period, query, { query = it }) { period = it }
            }
        }
    }
}

private val LocalJournalFocus = androidx.compose.runtime.compositionLocalOf<ReplicaWorkout?> { null }

@Composable
private fun JournalContent(onOpenToday: () -> Unit, startButton: @Composable () -> Unit, period: TrainingJourney.Period, query: String, updateQuery: (String) -> Unit, select: (TrainingJourney.Period) -> Unit) {
    val replica = LocalReplica.current
    val app = LocalContext.current.applicationContext as? app.hearthfit.android.HearthFitApplication
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    val rev = rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val scope = rememberCoroutineScope()
    val fontScale = LocalDensity.current.fontScale

    var selectedEntry by remember { mutableStateOf<JournalSelection?>(null) }
    var narrowSheetOpen by remember { mutableStateOf(false) }
    var editorState by remember { mutableStateOf<JournalEditorState?>(null) }
    var searching by remember { mutableStateOf(false) }
    var displayedMonth by remember(replica?.date) { mutableStateOf(replica?.date ?: LocalDate.now()) }
    var selectedDay by remember { mutableStateOf<LocalDate?>(null) }
    var isRefreshing by remember { mutableStateOf(false) }

    val zone = replica?.zone ?: ZoneId.systemDefault()
    val locale = Locale.getDefault()
    val weekFields = WeekFields.of(locale)

    val hasHistory = if (replica == null) store.log.history.isNotEmpty() || healthState.workouts.isNotEmpty()
        else replica.journal?.isNotEmpty() == true || period != TrainingJourney.Period.all || query.isNotBlank()

    LaunchedEffect(hasHistory) {
        if (!hasHistory) {
            searching = false
            updateQuery("")
            selectedDay = null
            selectedEntry = null
            narrowSheetOpen = false
            editorState = null
        }
    }

    LaunchedEffect(period) {
        selectedDay = null
    }

    val journey = remember(replica, rev, healthState.workouts, period, query, zone, weekFields) {
        replica?.journal?.journey(period, replica.date, weekFields) ?: TrainingJourney(
            sessions = store.log.history,
            imports = healthState.workouts,
            period = period,
            search = query,
            zone = zone,
            weekFields = weekFields,
        )
    }

    val filteredEntries = remember(journey.entries, selectedDay, zone) {
        val day = selectedDay ?: return@remember journey.entries
        (journey.entries as? JournalSections)?.day(day)
            ?: journey.entries.filter { it.start.atZone(zone).toLocalDate() == day }
    }

    val ranked = filteredEntries as? JournalSections
    var focus by remember(ranked) { mutableStateOf<ReplicaWorkout?>(null) }
    val activeSelection = if (ranked != null) focus?.let { JournalSelection.Imported(it.uuid) }
        else remember(selectedEntry, filteredEntries) { resolvedSelection(selectedEntry, filteredEntries) }

    fun triggerRefresh() {
        if (replica != null) {
            app?.history?.refresh(force = true)
            return
        }
        if (store.log.health?.importWorkouts != true) return
        scope.launch {
            isRefreshing = true
            try {
                store.health.refresh(store)
            } finally {
                isRefreshing = false
            }
        }
    }

    CompositionLocalProvider(LocalJournalFocus provides focus) {
    Box(modifier = Modifier.fillMaxSize()) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 720.dp && fontScale <= 1.3f

        LaunchedEffect(isWide) {
            if (isWide && narrowSheetOpen && editorState == null) {
                narrowSheetOpen = false
            }
        }

        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { triggerRefresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            val header: @Composable () -> Unit = {
                JournalHeaderRow(hasHistory, searching) {
                    searching = !searching
                    updateQuery("")
                }
                if (searching) JournalSearchField(query, updateQuery) else HealthButton()
            }
            val list: @Composable () -> Unit = {
                // All entries and totals are ready together. Only compose and
                // measure the rows on screen, even for a multi-year journal.
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = if (isWide) PaddingValues(0.dp)
                        else PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = StartWorkoutClearance),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(if (isWide) 12.dp else 14.dp)) {
                            if (!isWide) header()
                            if (!hasHistory) {
                                EmptyJournalState()
                            } else {
                                PeriodPicker(period = period, onSelect = select)
                                if (!isWide && !searching && journey.entries.isNotEmpty()) {
                                    JourneySummary(journey = journey, locale = locale)
                                }
                                selectedDay?.let { day ->
                                    SelectedDayBanner(day = day, onClear = { selectedDay = null })
                                }
                                if (filteredEntries.isEmpty()) {
                                    Text(
                                        text = if (journey.entries.isEmpty())
                                            "No matching workouts. Try another period or search."
                                        else "No workouts logged on this day.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                        }
                    }
                    if (ranked != null) {
                        items(ranked.size) { index ->
                            key(ranked, index) {
                                var row by remember { mutableStateOf<Pair<ReplicaWorkout, JournalWorkout?>?>(null) }
                                LaunchedEffect(Unit) {
                                    row = withContext(Dispatchers.IO) { ranked.pair(index) }
                                    if (index == 0 && focus == null) focus = row?.first
                                }
                                val pair = row
                                if (pair == null) Spacer(Modifier.height(72.dp))
                                else JournalRow(pair.first.entry(), index, pair.second, emptyMap(),
                                    activeSelection, isWide, zone, locale) { selection ->
                                    focus = pair.first
                                    selectedEntry = selection
                                    if (!isWide) narrowSheetOpen = true
                                }
                            }
                        }
                    } else itemsIndexed(filteredEntries, key = { _, entry -> entry.id }) { index, entry ->
                        JournalRow(
                            entry, index, filteredEntries.getOrNull(index - 1), journey.linked,
                            activeSelection, isWide, zone, locale,
                        ) { selection ->
                            selectedEntry = selection
                            if (!isWide) narrowSheetOpen = true
                        }
                    }
                    if (!searching && journey.entries.isNotEmpty()) {
                        item {
                            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                HistoryCalendarCard(
                                    month = displayedMonth, selectedDay = selectedDay,
                                    entries = journey.entries, zone = zone, locale = locale, weekFields = weekFields,
                                    onMonthChange = { displayedMonth = it }, onSelectDay = { selectedDay = it },
                                )
                                if (isWide) JourneySummary(journey = journey, locale = locale)
                            }
                        }
                    }
                }
            }
            if (isWide) {
                DuoSplitPane(
                    bottomPadding = StartWorkoutClearance,
                    spacing = 10.dp,
                    leadingFraction = 0.44f,
                    leadingScrollEnabled = false,
                    header = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { header() } },
                    leading = { list() },
                    trailing = { _ ->
                        WideDetailPane(
                            active = activeSelection,
                            hasHistory = hasHistory,
                            onReplay = onOpenToday,
                            onSaveRoutine = { editorState = JournalEditorState.SaveRoutine(it) },
                            onWatch = { actions.openExerciseGuide(it) },
                            onOpenReview = { t, r, m, p ->
                                editorState = JournalEditorState.Review(t, r, m, p)
                            },
                        )
                    },
                )
            } else {
                Box(Modifier.fillMaxSize().background(Brand.canvas), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 640.dp)) { list() }
                }
            }
        }
    }

    val openTarget = if (narrowSheetOpen) activeSelection else null
    if (openTarget == null && editorState == null) startButton()
    if (openTarget != null) {
        JournalDetailSheet(
            target = openTarget,
            onDismiss = { narrowSheetOpen = false },
            onReplay = {
                narrowSheetOpen = false
                onOpenToday()
            },
            onSaveRoutine = { editorState = JournalEditorState.SaveRoutine(it) },
            onWatch = { actions.openExerciseGuide(it) },
            onOpenReview = { t, r, m, p ->
                editorState = JournalEditorState.Review(t, r, m, p)
            },
        )
    }

    when (val editor = editorState) {
        is JournalEditorState.SaveRoutine -> {
            val performed = editor.session.plan.lifts
                .filter { lift -> editor.session.workingSets.any { it.exercise == lift.exercise } }
                .map { it.exercise }
            JournalSaveRoutineSheet(
                initialName = "${editor.session.plan.split.rawValue} routine",
                lifts = performed,
                onSave = { name, pinned, mode ->
                    store.saveSessionAsRoutine(editor.session, name = name, pinned = pinned, defaultMode = mode)
                },
                onDismiss = { editorState = null },
            )
        }
        is JournalEditorState.Review -> {
            val isCardio = (editor.target as? JournalSelection.Imported)?.let { importedTarget ->
                healthState.workouts.firstOrNull { it.id == importedTarget.id }?.activity?.isCardio
            } == true
            WorkoutReviewEditorSheet(
                target = editor.target,
                review = editor.review,
                defaultMuscles = editor.defaultMuscles,
                prefill = editor.prefill,
                isCardio = isCardio,
                onDismiss = { editorState = null },
            )
        }
        null -> Unit
    }
    }
    }
}

private fun resolvedSelection(
    selectedEntry: JournalSelection?,
    filteredEntries: List<JournalWorkout>,
): JournalSelection? {
    if (selectedEntry != null) {
        val exists = when (selectedEntry) {
            is JournalSelection.Session -> filteredEntries.any {
                it is JournalWorkout.Local && it.session.id == selectedEntry.id
            }
            is JournalSelection.Imported -> filteredEntries.any {
                it is JournalWorkout.Imported && it.workout.id == selectedEntry.id
            }
        }
        if (exists) return selectedEntry
    }
    val first = filteredEntries.firstOrNull() ?: return null
    return when (first) {
        is JournalWorkout.Local -> JournalSelection.Session(first.session.id)
        is JournalWorkout.Imported -> JournalSelection.Imported(first.workout.id)
    }
}

@Composable
private fun JournalHeaderRow(
    hasHistory: Boolean,
    searching: Boolean,
    onToggleSearch: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageTitle(title = "Journal", fillWidth = false, modifier = Modifier.weight(1f))
        if (hasHistory || searching) {
            IconButton(
                onClick = onToggleSearch,
                modifier = Modifier
                    .size(44.dp)
                    .testTag("journal.searchToggle"),
            ) {
                Icon(
                    imageVector = if (searching) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = if (searching) "Close search" else "Search journal",
                    tint = Brand.accent,
                )
            }
        }
    }
}

@Composable
private fun JournalSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = {
            Text(
                text = "Exercise, gym, muscle or notes",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )
        },
        singleLine = true,
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = Brand.secondary,
                    )
                }
            }
        } else {
            null
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Brand.surface,
            unfocusedContainerColor = Brand.surface,
            focusedBorderColor = Brand.accent,
            unfocusedBorderColor = Brand.separator,
            focusedTextColor = Brand.text,
            unfocusedTextColor = Brand.text,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("journal.search"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeriodPicker(
    period: TrainingJourney.Period,
    onSelect: (TrainingJourney.Period) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("journal.period"),
    ) {
        TrainingJourney.Period.entries.forEachIndexed { index, range ->
            SegmentedButton(
                selected = period == range,
                onClick = { onSelect(range) },
                shape = SegmentedButtonDefaults.itemShape(
                    index = index,
                    count = TrainingJourney.Period.entries.size,
                ),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = Brand.accent,
                    activeContentColor = Brand.onAccent,
                    inactiveContainerColor = Brand.surface,
                    inactiveContentColor = Brand.text,
                    activeBorderColor = Brand.accent,
                    inactiveBorderColor = Brand.separator,
                ),
                modifier = Modifier.testTag("journal.period.${range.name}"),
            ) {
                Text(
                    text = range.rawValue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SelectedDayBanner(
    day: LocalDate,
    onClear: () -> Unit,
) {
    val formatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = formatter.format(day),
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.accent,
        )
        Spacer(modifier = Modifier.weight(1f))
        TextButton(
            onClick = onClear,
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .testTag("clearCalendarDay"),
        ) {
            Text(
                text = "Clear day",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
            )
        }
    }
}

@Composable
private fun EmptyJournalState() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SteelBar(
            draftingLines = true,
            modifier = Modifier
                .fillMaxWidth()
                .height(86.dp),
        )
        SectionHeading("Your first page")
        Text(
            text = "Finish a workout to see every set here, or bring in your history from Health Connect.",
            style = MaterialTheme.typography.bodyMedium,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun HistoryCalendarCard(
    month: LocalDate,
    selectedDay: LocalDate?,
    entries: List<JournalWorkout>,
    zone: ZoneId,
    locale: Locale,
    weekFields: WeekFields,
    onMonthChange: (LocalDate) -> Unit,
    onSelectDay: (LocalDate?) -> Unit,
) {
    val grid = remember(month, entries, zone, weekFields) {
        if (entries is JournalSections) {
            val dates = entries.sections.associateBy { it.day }
            TrainingCalendar.monthGrid(month, emptyList(), emptyList(), zone, weekFields).map {
                it.copy(importedWorkouts = dates[it.id]?.size ?: 0)
            }
        } else {
            TrainingCalendar.monthGrid(month,
                entries.mapNotNull { (it as? JournalWorkout.Local)?.session },
                entries.mapNotNull { (it as? JournalWorkout.Imported)?.workout }, zone, weekFields)
        }
    }
    val weekdaySymbols = remember(weekFields, locale) {
        val first = weekFields.firstDayOfWeek
        (0L until 7L).map { offset ->
            first.plus(offset).getDisplayName(TextStyle.NARROW, locale)
        }
    }
    val dateFormatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val cardShape = remember { PlateShape(10.dp) }
    val cellShape = remember { PlateShape(4.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("journalCalendar")
            .clip(cardShape)
            .background(Brand.surface, cardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { onMonthChange(month.minusMonths(1)) },
                modifier = Modifier
                    .size(44.dp)
                    .testTag("calendarPrevMonth"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "Previous month",
                    tint = Brand.accent,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = TrainingCalendar.monthTitle(month, locale),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
                modifier = Modifier.testTag("calendarMonthTitle"),
            )
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = { onMonthChange(month.plusMonths(1)) },
                modifier = Modifier
                    .size(44.dp)
                    .testTag("calendarNextMonth"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Next month",
                    tint = Brand.accent,
                )
            }
        }

        // Weekday header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            weekdaySymbols.forEach { symbol ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = symbol,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.secondary,
                    )
                }
            }
        }

        // Calendar week rows
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            grid.chunked(7).forEach { weekRow ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    weekRow.forEach { day ->
                        val isSelected = selectedDay == day.id
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(cellShape)
                                .background(
                                    when {
                                        isSelected -> Brand.accent
                                        day.inMonth -> Brand.raised.copy(alpha = 0.45f)
                                        else -> Color.Transparent
                                    },
                                    cellShape,
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = dateFormatter.format(day.id)
                                    stateDescription = "${day.localSessions} Hearth Fit, ${day.importedWorkouts} imported"
                                    selected = isSelected
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) {
                                    onSelectDay(if (isSelected) null else day.id)
                                }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = day.dayNumber.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                ).tabular,
                                color = when {
                                    isSelected -> Brand.onAccent
                                    day.inMonth -> Brand.text
                                    else -> Brand.secondary.copy(alpha = 0.6f)
                                },
                            )
                            Row(
                                modifier = Modifier.height(5.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (day.localSessions > 0) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) Brand.onAccent else Brand.accent),
                                    )
                                }
                                if (day.importedWorkouts > 0) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) Brand.onAccent else Brand.success),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Brand.accent))
                Text("Hearth Fit", style = MaterialTheme.typography.labelSmall, color = Brand.secondary)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Brand.success))
                Text("Imported", style = MaterialTheme.typography.labelSmall, color = Brand.secondary)
            }
        }
    }
}

@Composable
private fun JourneySummary(
    journey: TrainingJourney,
    locale: Locale,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val barShape = remember { PlateShape(3.dp) }

    fun bucketLabel(date: LocalDate): String = when (journey.unit) {
        TrainingJourney.BucketUnit.day,
        TrainingJourney.BucketUnit.weekOfYear,
        -> DateTimeFormatter.ofPattern("MMM d", locale).format(date)
        TrainingJourney.BucketUnit.month -> DateTimeFormatter.ofPattern("MMM yyyy", locale).format(date)
        TrainingJourney.BucketUnit.year -> DateTimeFormatter.ofPattern("yyyy", locale).format(date)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (largeType) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryMetric(
                    value = journey.entries.size.toString(),
                    label = if (journey.entries.size == 1) "Workout" else "Workouts",
                    horizontal = true,
                )
                SummaryMetric(
                    value = journey.days.toString(),
                    label = if (journey.days == 1) "Active day" else "Active days",
                    horizontal = true,
                )
                SummaryMetric(
                    value = formatDuration(journey.elapsed),
                    label = "Time",
                    horizontal = true,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SummaryMetric(
                    value = journey.entries.size.toString(),
                    label = if (journey.entries.size == 1) "Workout" else "Workouts",
                    horizontal = false,
                    modifier = Modifier.weight(1f),
                )
                SummaryMetric(
                    value = journey.days.toString(),
                    label = if (journey.days == 1) "Active day" else "Active days",
                    horizontal = false,
                    modifier = Modifier.weight(1f),
                )
                SummaryMetric(
                    value = formatDuration(journey.elapsed),
                    label = "Time",
                    horizontal = false,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        val peak = max(1, journey.buckets.maxOfOrNull { it.total } ?: 0)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp),
            horizontalArrangement = Arrangement.spacedBy(if (journey.buckets.size > 20) 3.dp else 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            journey.buckets.forEach { bin ->
                val scale = 64f / peak.toFloat()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clearAndSetSemantics {
                            contentDescription = "${bucketLabel(bin.id)}, ${bin.local} in Hearth Fit, ${bin.imported} from connected sources"
                        },
                    verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.Bottom),
                ) {
                    if (bin.imported > 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(max(3f, bin.imported * scale).dp)
                                .background(Brand.success, barShape),
                        )
                    }
                    if (bin.local > 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(max(3f, bin.local * scale).dp)
                                .background(Brand.accent, barShape),
                        )
                    }
                    if (bin.total == 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Brand.separator),
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            journey.buckets.firstOrNull()?.let { IndexLabel(bucketLabel(it.id)) }
            Spacer(modifier = Modifier.weight(1f))
            journey.buckets.lastOrNull()?.let { IndexLabel(bucketLabel(it.id)) }
        }

        val legendRow: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FitnessCenter,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${journey.localCount} in Hearth Fit",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.accent,
                )
            }
        }
        val healthLegend: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Brand.success,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${journey.importedCount} from connected sources",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.success,
                )
            }
        }

        if (largeType) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                legendRow()
                if (journey.importedCount > 0) healthLegend()
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                legendRow()
                if (journey.importedCount > 0) healthLegend()
            }
        }

        if (journey.workingSets > 0) {
            Text(
                text = "${journey.workingSets} ${if (journey.workingSets == 1) "work set" else "work sets"} logged in Hearth Fit",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun SummaryMetric(
    value: String,
    label: String,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    if (horizontal) {
        Row(
            modifier = modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                ).tabular,
                color = Brand.text,
            )
            IndexLabel(label)
        }
    } else {
        Column(
            modifier = modifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                ).tabular,
                color = Brand.text,
            )
            IndexLabel(label)
        }
    }
}

@Composable
private fun JournalRow(
    entry: JournalWorkout,
    index: Int,
    previous: JournalWorkout?,
    linked: Map<UUID, HealthWorkout>,
    selected: JournalSelection?,
    inlineSelect: Boolean,
    zone: ZoneId,
    locale: Locale,
    onSelect: (JournalSelection) -> Unit,
) {
    val cardio = app.hearthfit.android.ui.LocalCardio.current
    val canonical = LocalReplica.current != null
    val monthFormatter = remember(locale) { DateTimeFormatter.ofPattern("MMMM yyyy", locale) }
    val selectedShape = remember { PlateShape(6.dp) }
    val barShape = remember { PlateShape(1.dp) }

    Column(modifier = Modifier.fillMaxWidth()) {
        val currentLocalDate = entry.start.atZone(zone).toLocalDate()
        val prevLocalDate = previous?.start?.atZone(zone)?.toLocalDate()
        if (prevLocalDate == null ||
            prevLocalDate.year != currentLocalDate.year ||
            prevLocalDate.month != currentLocalDate.month
        ) {
            IndexLabel(
                text = monthFormatter.format(currentLocalDate),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 8.dp),
            )
            Rule()
        }

        val entrySelection = when (entry) {
            is JournalWorkout.Local -> JournalSelection.Session(entry.session.id)
            is JournalWorkout.Imported -> JournalSelection.Imported(entry.workout.id)
        }
        val isSelected = inlineSelect && selected == entrySelection
        val tag = when (entry) {
            is JournalWorkout.Local -> "history.$index"
            is JournalWorkout.Imported -> "healthHistory.$index"
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(selectedShape)
                .background(if (isSelected) Brand.surface else Color.Transparent, selectedShape)
                .padding(horizontal = if (isSelected) 6.dp else 0.dp)
                .testTag(tag)
                .semantics(mergeDescendants = true) {
                    this.selected = isSelected
                    role = Role.Button
                }
                .clickable(role = Role.Button) {
                    if (!canonical && entry is JournalWorkout.Imported && entry.workout.activity.isCardio) {
                        cardio.open(entry.workout, "journal")
                    } else onSelect(entrySelection)
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp, top = 8.dp, bottom = 8.dp)
                        .width(3.dp)
                        .height(56.dp)
                        .background(Brand.accent, barShape),
                )
            }
            when (entry) {
                is JournalWorkout.Local -> JournalEntryRow(
                    session = entry.session,
                    linked = linked[entry.session.id],
                    zone = zone,
                    locale = locale,
                )
                is JournalWorkout.Imported -> HealthJournalEntryRow(
                    workout = entry.workout,
                    zone = zone,
                    locale = locale,
                )
            }
        }
        Rule()
    }
}

@Composable
private fun JournalEntryRow(
    session: TrainingSession,
    linked: HealthWorkout?,
    zone: ZoneId,
    locale: Locale,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val localDate = session.startedAt.atZone(zone).toLocalDate()
    val count = session.workingSets.size

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        DateStamp(date = localDate, locale = locale)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = session.plan.split.rawValue,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = "${session.plan.gym.name} · ${formatDuration(session.elapsed)} · $count ${if (count == 1) "work set" else "work sets"}",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            val review = session.review ?: linked?.review
            if (review != null) {
                ReviewSummary(review = review, compact = true)
            }
            if (linked != null) {
                HealthSourceLabel(workout = linked)
            }
            SessionTrace(
                session = session,
                modifier = Modifier.padding(vertical = 3.dp),
            )
            val lifts = session.plan.lifts.filter { lift ->
                session.completed.any { it.exercise == lift.exercise }
            }
            Text(
                text = lifts.joinToString(" · ") { it.exercise.title },
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
                maxLines = if (largeType) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HealthJournalEntryRow(
    workout: HealthWorkout,
    zone: ZoneId,
    locale: Locale,
) {
    val localDate = workout.startedAt.atZone(zone).toLocalDate()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        DateStamp(date = localDate, locale = locale)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = workout.activity.activityIcon(),
                    contentDescription = null,
                    tint = Brand.text,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = workout.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            val meta = listOfNotNull(
                formatDuration(workout.duration),
                workout.distanceLabel(locale),
                workout.energyLabel(),
            ).joinToString(" · ")
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            val review = workout.review
            if (review != null) {
                ReviewSummary(review = review, compact = true)
            } else if (LocalReplica.current == null && workout.activity == HealthWorkout.Activity.strength) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.EditNote,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Add focus and soreness",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Brand.accent,
                    )
                }
            }
            HealthSourceLabel(workout = workout)
        }
    }
}

@Composable
private fun DateStamp(
    date: LocalDate,
    locale: Locale,
) {
    Column(
        modifier = Modifier.width(34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = String.format(Locale.US, "%02d", date.dayOfMonth),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold).tabular,
            color = Brand.text,
        )
        IndexLabel(date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale))
    }
}

@Composable
private fun HealthSourceLabel(workout: HealthWorkout) {
    val label = listOfNotNull(
        "Health Connect".takeIf { LocalReplica.current == null },
        workout.source.takeIf { it.isNotBlank() },
        workout.averageHeartRateLabel()?.let { "$it avg" },
    ).joinToString(" · ")
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Favorite,
            contentDescription = null,
            tint = Brand.success,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = Brand.success,
        )
    }
}

@Composable
private fun HealthWorkoutFacts(
    workout: HealthWorkout,
    linked: Boolean = false,
) {
    val locale = Locale.getDefault()
    val reportingZone = LocalReplica.current?.zone ?: ZoneId.systemDefault()
    val dateFormatter = remember(reportingZone) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(reportingZone)
    }
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Brand.success,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (LocalReplica.current == null) "Health Connect" else "Workout details",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.success,
                )
            }
            if (linked) {
                Text(
                    text = "This strength workout overlaps your logged sets. It counts once in Journal and recovery.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
            FactRow("Recorded by", workout.source, "healthSource")
            FactRow("Started", dateFormatter.format(workout.startedAt), "healthStartedDate")
            FactRow("Ended", dateFormatter.format(workout.endedAt), "healthEndedDate")
            FactRow("Active time", formatDuration(workout.duration), "healthDuration")
            workout.distanceLabel(locale)?.let { FactRow("Distance", it, "healthDistance") }
            workout.energyLabel()?.let {
                FactRow(workout.caloriesLabel ?: "Active energy", it, "healthEnergy")
            }
            workout.averageHeartRateLabel()?.let { FactRow("Average heart rate", it, "healthAverageHR") }
            workout.maximumHeartRateLabel()?.let { FactRow("Peak heart rate", it, "healthMaximumHR") }
            workout.effortLabel()?.let { FactRow("Effort", it, "healthEffort") }
        }
    }
}

@Composable
private fun FactRow(
    name: String,
    value: String,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.tabular,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun WideDetailPane(
    active: JournalSelection?,
    hasHistory: Boolean,
    onReplay: () -> Unit,
    onSaveRoutine: (TrainingSession) -> Unit,
    onWatch: (Exercise) -> Unit,
    onOpenReview: (JournalSelection, WorkoutReview?, List<Muscle>, WorkoutReview?) -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()

    when (active) {
        is JournalSelection.Session -> {
            val session = store.log.history.firstOrNull { it.id == active.id }
            if (session != null) {
                SessionDetailContent(
                    session = session,
                    linked = store.healthMatches.linked[active.id],
                    inline = true,
                    onReplay = onReplay,
                    onSaveRoutine = onSaveRoutine,
                    onWatch = onWatch,
                    onOpenReview = onOpenReview,
                )
            } else {
                EmptyDetailPlaceholder(hasHistory)
            }
        }
        is JournalSelection.Imported -> {
            val workout = LocalJournalFocus.current?.takeIf { it.uuid == active.id }?.asHealthWorkout()
                ?: healthState.workouts.firstOrNull { it.id == active.id }
            if (workout != null) {
                HealthWorkoutDetailContent(
                    workout = workout,
                    inline = true,
                    onOpenReview = onOpenReview,
                )
            } else {
                EmptyDetailPlaceholder(hasHistory)
            }
        }
        null -> EmptyDetailPlaceholder(hasHistory)
    }
}

@Composable
private fun EmptyDetailPlaceholder(hasHistory: Boolean) {
    Panel(padding = 18.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (hasHistory) Icons.Outlined.CalendarMonth else Icons.Outlined.MenuBook,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(28.dp),
            )
            SectionHeading(if (hasHistory) "No workout selected" else "Ready when you are")
            Text(
                text = if (hasHistory) {
                    "Choose a workout from the list or clear the date filter to inspect sets, recap, and telemetry."
                } else {
                    "Complete a workout or import from Health Connect to inspect full session details here."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalDetailSheet(
    target: JournalSelection,
    onDismiss: () -> Unit,
    onReplay: () -> Unit,
    onSaveRoutine: (TrainingSession) -> Unit,
    onWatch: (Exercise) -> Unit,
    onOpenReview: (JournalSelection, WorkoutReview?, List<Muscle>, WorkoutReview?) -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val largeType = LocalDensity.current.fontScale > 1.3f

    val session = (target as? JournalSelection.Session)?.let { sel ->
        store.log.history.firstOrNull { it.id == sel.id }
    }
    val importedWorkout = (target as? JournalSelection.Imported)?.let { sel ->
        LocalJournalFocus.current?.takeIf { it.uuid == sel.id }?.asHealthWorkout()
            ?: healthState.workouts.firstOrNull { it.id == sel.id }
    }

    if (session == null && importedWorkout == null) {
        LaunchedEffect(target) { onDismiss() }
        return
    }

    val title = session?.plan?.split?.rawValue ?: importedWorkout?.title ?: ""

    BackHandler(onBack = onDismiss)
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                actions = {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("journalDetail.done"),
                    ) {
                        Text("Done", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Brand.canvas,
                    titleContentColor = Brand.text,
                    actionIconContentColor = Brand.accent,
                ),
            )
        },
        bottomBar = {
                if (session != null) {
                    val gym = store.log.gym
                    if (gym != null) {
                        val draft = SessionReplay(session, gym, store.log.preferences)
                        val performedExercises = session.plan.lifts
                            .filter { lift -> session.workingSets.any { it.exercise == lift.exercise } }
                            .map { it.exercise }
                        val buttonShape = remember { PlateShape(6.dp) }
                        ActionBar(
                            summary = {
                                Text(
                                    when {
                                        store.log.active != null -> "Workout in progress"
                                        draft.exercises.isEmpty() -> "No lifts fit this gym"
                                        else -> "${draft.exercises.size} ${if (draft.exercises.size == 1) "lift" else "lifts"} for ${gym.name}"
                                    },
                                )
                            },
                            action = {
                                val saveRoutineBtn: @Composable () -> Unit = {
                                    Box(
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .alpha(if (performedExercises.isEmpty()) 0.5f else 1f)
                                            .clip(buttonShape)
                                            .background(Brand.surface, buttonShape)
                                            .border(1.dp, Brand.separator, buttonShape)
                                            .testTag("saveJournalRoutine")
                                            .clickable(enabled = performedExercises.isNotEmpty(), role = Role.Button) {
                                                onSaveRoutine(session)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Save routine",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                    }
                                }
                                val useAgainBtn: @Composable () -> Unit = {
                                    MainActionButton(
                                        text = "Use again",
                                        enabled = store.log.active == null && draft.exercises.isNotEmpty(),
                                        onClick = {
                                            if (store.replay(session)) {
                                                onReplay()
                                            }
                                        },
                                        modifier = Modifier.testTag("useAgain"),
                                    )
                                }

                                if (largeType) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        horizontalAlignment = Alignment.End,
                                    ) {
                                        saveRoutineBtn()
                                        useAgainBtn()
                                    }
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        saveRoutineBtn()
                                        useAgainBtn()
                                    }
                                }
                            },
                        )
                    }
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                if (session != null) {
                    SessionDetailContent(
                        session = session,
                        linked = store.healthMatches.linked[session.id],
                        inline = false,
                        onReplay = onReplay,
                        onSaveRoutine = onSaveRoutine,
                        onWatch = onWatch,
                        onOpenReview = onOpenReview,
                    )
                } else if (importedWorkout != null) {
                    HealthWorkoutDetailContent(
                        workout = importedWorkout,
                        inline = false,
                        onOpenReview = onOpenReview,
                    )
                }
            }
        }
}

@Composable
private fun SessionDetailContent(
    session: TrainingSession,
    linked: HealthWorkout?,
    inline: Boolean,
    onReplay: () -> Unit,
    onSaveRoutine: (TrainingSession) -> Unit,
    onWatch: (Exercise) -> Unit,
    onOpenReview: (JournalSelection, WorkoutReview?, List<Muscle>, WorkoutReview?) -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val reportingZone = LocalReplica.current?.zone ?: ZoneId.systemDefault()
    val dateFormatter = remember(reportingZone) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(reportingZone)
    }
    val performedExercises = remember(session) {
        session.plan.lifts
            .filter { lift -> session.workingSets.any { it.exercise == lift.exercise } }
            .map { it.exercise }
    }
    val recap = remember(session, store.log.history) { store.recap(session) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (inline) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = session.plan.split.rawValue,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    ),
                    color = Brand.text,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = dateFormatter.format(session.startedAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        } else {
            Text(
                text = dateFormatter.format(session.startedAt),
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }

        Text(
            text = "${session.plan.gym.name} · ${formatDuration(session.elapsed)} · ${session.workingSets.size} ${if (session.workingSets.size == 1) "work set" else "work sets"}",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = Brand.text,
        )

        if (session.workingSets.isNotEmpty()) {
            JournalSessionRecapCard(session = session, recap = recap)
        }

        if (session.completed.isNotEmpty()) {
            WorkoutExportActions(session = session)
        }

        val gym = store.log.gym
        if (inline && gym != null) {
            val draft = SessionReplay(session, gym, store.log.preferences)
            val buttonShape = remember { PlateShape(6.dp) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .alpha(if (performedExercises.isEmpty()) 0.5f else 1f)
                        .clip(buttonShape)
                        .background(Brand.surface, buttonShape)
                        .border(1.dp, Brand.separator, buttonShape)
                        .testTag("saveJournalRoutine")
                        .clickable(enabled = performedExercises.isNotEmpty(), role = Role.Button) {
                            onSaveRoutine(session)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Save as routine",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
                MainActionButton(
                    text = "Use again",
                    enabled = store.log.active == null && draft.exercises.isNotEmpty(),
                    onClick = {
                        if (store.replay(session)) onReplay()
                    },
                    modifier = Modifier.testTag("useAgain"),
                )
            }
        }

        val trained = performedExercises.map { it.muscle }
        val prefill = if (session.review == null) WorkoutReview.prefill(session) else null
        if (linked != null && linked.review != null && session.review == null) {
            WorkoutReviewView(
                target = JournalSelection.Imported(linked.id),
                review = linked.review,
                defaultMuscles = trained,
                onOpenEditor = onOpenReview,
            )
        } else {
            WorkoutReviewView(
                target = JournalSelection.Session(session.id),
                review = session.review,
                defaultMuscles = trained,
                prefill = prefill,
                onOpenEditor = onOpenReview,
            )
        }

        if (linked != null) {
            HealthWorkoutFacts(workout = linked, linked = true)
        }

        session.plan.lifts.forEach { lift ->
            val logged = session.completed.filter { it.exercise == lift.exercise }
            if (logged.isNotEmpty()) {
                Rule()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeading(
                        title = lift.exercise.title + if (lift.exercise.perHand) " · each" else "",
                        modifier = Modifier.weight(1f),
                    )
                    WatchExerciseButton(
                        exercise = lift.exercise,
                        compact = true,
                        onClick = { onWatch(lift.exercise) },
                    )
                }
                SetDiagram(
                    sets = logged.map { it.actual },
                    unit = session.plan.gym.unit,
                    tint = Brand.color(lift.exercise.muscle.group),
                    exercise = lift.exercise,
                )
                if (lift.exercise.offersAddedWeight ||
                    (lift.exercise.allowsAddedWeight && logged.any { it.actual.load > 1e-7 })
                ) {
                    val summary = logged.joinToString(" · ") { set ->
                        "${lift.exercise.loadDisplay(set.actual.load, session.plan.gym.unit)} × ${set.actual.reps}"
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = Brand.secondary,
                        modifier = Modifier.testTag("journalAddedLoad.${lift.exercise.rawValue}"),
                    )
                }
                if (logged.any { it.repsInReserve != null }) {
                    val effort = logged.joinToString(" / ") { set ->
                        set.repsInReserve?.let { if (it == 4) "4+" else it.toString() } ?: "–"
                    }
                    Text(
                        text = "Reps in reserve · $effort",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = Brand.secondary,
                    )
                }
            }
        }

        if (gym != null && store.log.active == null) {
            val draft = SessionReplay(session, gym, store.log.preferences)
            Rule()
            Text(
                text = "On Today you can review the lifts and weights for ${gym.name} before you start.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            if (draft.skipped.isNotEmpty()) {
                Text(
                    text = "Skipped for this gym or your preferences · " + draft.skipped.joinToString(", ") { it.title },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.caution,
                )
            }
        }
    }
}

@Composable
private fun HealthWorkoutDetailContent(
    workout: HealthWorkout,
    inline: Boolean,
    onOpenReview: (JournalSelection, WorkoutReview?, List<Muscle>, WorkoutReview?) -> Unit,
) {
    val reportingZone = LocalReplica.current?.zone ?: ZoneId.systemDefault()
    val dateFormatter = remember(reportingZone) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(reportingZone)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (inline) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = workout.title,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    ),
                    color = Brand.text,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = dateFormatter.format(workout.startedAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }

        val item = LocalJournalFocus.current?.takeIf { it.uuid == workout.id }
        if (item != null) {
            ReplicaFacts(item)
            return@Column
        }
        WorkoutReviewView(
            target = JournalSelection.Imported(workout.id),
            review = workout.review,
            defaultMuscles = workout.activity.muscles,
            autoRating = workout.autoRating ?: app.hearthfit.core.WorkoutAutoRater.rate(workout),
            isCardio = workout.activity.isCardio,
            onOpenEditor = onOpenReview,
        )

        HealthWorkoutFacts(workout = workout)

        Text(
            text = "The original workout stays in Health Connect. To change it, open Health Connect or the recording app.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

/**
 * Self-contained faithful port of SessionRecapCard.swift rendered directly from `:core`'s [SessionRecap].
 */
@Composable
private fun JournalSessionRecapCard(
    session: TrainingSession,
    recap: SessionRecap,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    var showsSets by remember { mutableStateOf(false) }
    var showsGoals by remember { mutableStateOf(false) }
    var showsRewards by remember { mutableStateOf(false) }

    val performed = remember(session) { session.completed.map { it.exercise }.toSet() }
    val lifts = remember(session, performed) {
        session.plan.lifts.map { it.exercise }.filter { it in performed }
    }
    val visibleMilestones = remember(recap.milestones) { recap.milestones.take(5) }
    val visibleGrowth = remember(recap.liftGrowth) { recap.liftGrowth.take(4) }
    val warmups = session.completed.size - recap.workingSets
    val totalSets = session.completed.size
    val thumbShape = remember { PlateShape(7.dp) }
    val strengthShape = remember { PlateShape(9.dp) }
    val segmentShape = remember { PlateShape(2.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sessionRecap"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Logged work card
        Panel(padding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val firstLift = lifts.firstOrNull()
                    if (firstLift != null && !largeType) {
                        MovementThumbnail(
                            exercise = firstLift,
                            modifier = Modifier
                                .size(width = 60.dp, height = 50.dp)
                                .clip(thumbShape),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = if (lifts.size == 1) lifts[0].title else "${lifts.size} lifts",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.4).sp,
                            ),
                            color = Brand.text,
                        )
                        val count = "${recap.workingSets} work set${if (recap.workingSets == 1) "" else "s"}"
                        Text(
                            text = if (warmups == 0) count else "$warmups warm-up${if (warmups == 1) "" else "s"} · $count",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }
                Rule()
                val leftLabel = if (recap.workingSets == 1) "Work set" else "Work reps"
                val leftValue = if (recap.workingSets == 1) {
                    session.workingSets.firstOrNull()?.let { it.actual.description(it.exercise, recap.unit) }
                        ?: recap.totalReps.toString()
                } else {
                    recap.totalReps.toString()
                }
                val volumeText = if (recap.totalVolume > 0.0 && recap.totalVolume.isFinite()) {
                    val nf = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                        maximumFractionDigits = 2
                    }
                    "${nf.format(recap.totalVolume)} ${recap.unit.rawValue}"
                } else {
                    null
                }

                FitRowOrColumn(
                    horizontalSpacing = 12.dp,
                    verticalSpacing = 10.dp,
                    leading = { RecapMetric(label = leftLabel, value = leftValue) },
                    trailing = {
                        if (volumeText != null) {
                            RecapMetric(label = "Work volume", value = volumeText)
                        }
                    },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("recapSets")
                        .clickable(role = Role.Button) { showsSets = !showsSets },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            showsSets -> "Hide sets"
                            totalSets == 1 -> "View set"
                            else -> "View all $totalSets sets"
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                    Icon(
                        imageVector = if (showsSets) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }

                if (showsSets) {
                    session.completed.forEachIndexed { idx, entry ->
                        Rule()
                        FitRowOrColumn(
                            modifier = Modifier
                                .testTag("loggedSet.$idx")
                                .semantics(mergeDescendants = true) {},
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 3.dp,
                            leading = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (lifts.size > 1) {
                                        Text(
                                            text = entry.exercise.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                        )
                                    }
                                    Text(
                                        text = "${idx + 1} · ${if (entry.actual.isWarmup) "Warm-up" else "Work set"}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.secondary,
                                    )
                                }
                            },
                            trailing = {
                                Text(
                                    text = entry.actual.description(entry.exercise, recap.unit),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                    color = Brand.text,
                                )
                            },
                        )
                    }
                }
            }
        }

        // Strength score card
        if (recap.strengthScoreAfter > 0) {
            val delta = recap.strengthScoreDelta
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("recapStrength")
                    .clip(strengthShape)
                    .background(Brand.raised, strengthShape)
                    .padding(14.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (delta == null) "First strength score" else "Strength score",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = recap.strengthScoreAfter.toString(),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).tabular,
                        color = Brand.text,
                    )
                }
                Text(
                    text = when {
                        delta == null -> "Your baseline for future comparisons."
                        delta == 0 -> "Unchanged since your last workout"
                        delta > 0 -> "+$delta pts since your last workout"
                        else -> "$delta pts since your last workout"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (delta != null && delta > 0) Brand.success else Brand.secondary,
                )
            }
        }

        // Weekly targets progress
        if (recap.groupProgress.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recap.groupProgress.forEach { item ->
                    val barColor = if (item.metGoal) Brand.success else Brand.color(item.group)
                    val segments = max(1, min(24, item.goalSets))
                    val progress = item.afterSets.toDouble() / max(1, item.goalSets).toDouble() * segments.toDouble()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("weeklyRecap.${item.group.rawValue}")
                            .clickable(role = Role.Button) { showsGoals = !showsGoals }
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${item.group.rawValue} this week",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${item.afterSets} of ${item.goalSets} work sets",
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = Brand.accent,
                            )
                            Icon(
                                imageVector = if (item.metGoal) Icons.Rounded.CheckCircle else Icons.Outlined.Info,
                                contentDescription = null,
                                tint = if (item.metGoal) Brand.success else Brand.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clearAndSetSemantics {},
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            repeat(segments) { segIdx ->
                                val fill = (progress - segIdx).coerceIn(0.0, 1.0).toFloat()
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(8.dp)
                                        .background(Brand.separator, segmentShape),
                                ) {
                                    if (fill > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(fill)
                                                .height(8.dp)
                                                .background(barColor, segmentShape),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (showsGoals) {
                    Text(
                        text = "Only work sets count toward weekly goals. Your warm-ups stay in the log.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }

        // Expandable milestones & growth disclosure
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
                .clickable(role = Role.Button) { showsRewards = !showsRewards },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = recap.headlineReward,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (showsRewards) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(18.dp),
            )
        }

        if (showsRewards) {
            Column(
                modifier = Modifier.padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val change = recap.volumeDeltaPercent
                if (change != null && change.isFinite()) {
                    val sign = if (change > 0) "+" else ""
                    Text(
                        text = "Work volume $sign${change.roundToInt()}% vs last ${session.plan.split.shortTitle} workout.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.text,
                    )
                }

                if (visibleMilestones.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Rewards & milestones")
                        visibleMilestones.forEachIndexed { idx, milestone ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("recapMilestone.$idx")
                                    .semantics(mergeDescendants = true) {},
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = milestoneIcon(milestone.kind),
                                    contentDescription = null,
                                    tint = milestoneTint(milestone.kind),
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(18.dp),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = milestone.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                    Text(
                                        text = milestone.detail,
                                        style = MaterialTheme.typography.bodySmall.tabular,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                        }
                    }
                }

                if (visibleGrowth.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        IndexLabel("Lift growth vs last session")
                        visibleGrowth.forEach { entry ->
                            FitRowOrColumn(
                                modifier = Modifier.semantics(mergeDescendants = true) {},
                                horizontalSpacing = 8.dp,
                                verticalSpacing = 2.dp,
                                leading = {
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            text = entry.exercise.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = entry.headline,
                                            style = MaterialTheme.typography.labelSmall.tabular,
                                            color = Brand.secondary,
                                        )
                                    }
                                },
                                trailing = {
                                    Text(
                                        text = entry.deltaLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                        color = if (entry.improved) Brand.success else Brand.secondary,
                                    )
                                },
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MonitorHeart,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(16.dp),
                    )
                    Text(
                        text = recap.adaptationNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecapMetric(
    label: String,
    value: String,
) {
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IndexLabel(label)
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = Brand.text,
        )
    }
}

private fun milestoneIcon(kind: SessionMilestone.Kind): ImageVector = when (kind) {
    SessionMilestone.Kind.e1rmPR,
    SessionMilestone.Kind.loadPR,
    SessionMilestone.Kind.repPR,
    -> Icons.Rounded.EmojiEvents
    SessionMilestone.Kind.unlockedProgress -> Icons.Rounded.ArrowCircleUp
    SessionMilestone.Kind.weeklyGoalHit -> Icons.Rounded.Verified
    SessionMilestone.Kind.streak -> Icons.Rounded.LocalFireDepartment
    SessionMilestone.Kind.firstBaseline -> Icons.Rounded.Flag
}

@Composable
private fun milestoneTint(kind: SessionMilestone.Kind): Color = when (kind) {
    SessionMilestone.Kind.e1rmPR,
    SessionMilestone.Kind.loadPR,
    SessionMilestone.Kind.repPR,
    SessionMilestone.Kind.weeklyGoalHit,
    -> Brand.success
    SessionMilestone.Kind.unlockedProgress,
    SessionMilestone.Kind.streak,
    -> Brand.accent
    SessionMilestone.Kind.firstBaseline -> Brand.secondary
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalSaveRoutineSheet(
    initialName: String,
    lifts: List<Exercise>,
    onSave: (String, Set<Exercise>, RoutineReloadMode) -> Boolean,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName.takeGraphemes(SavedRoutine.nameLimit)) }
    var pinned by remember { mutableStateOf(emptySet<Exercise>()) }
    var defaultMode by remember { mutableStateOf(RoutineReloadMode.adapt) }

    val trimmedName = name.trim()
    val canSave = trimmedName.graphemeCount() in 1..SavedRoutine.nameLimit && lifts.isNotEmpty()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas)
                .systemBarsPadding()
                .imePadding(),
            containerColor = Brand.canvas,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "Save routine",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("routineSaveCancel"),
                        ) {
                            Text("Cancel", color = Brand.secondary)
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                if (onSave(trimmedName, pinned, defaultMode)) {
                                    onDismiss()
                                }
                            },
                            enabled = canSave,
                            modifier = Modifier.testTag("routineSaveConfirm"),
                        ) {
                            Text(
                                text = "Save",
                                fontWeight = FontWeight.SemiBold,
                                color = if (canSave) Brand.accent else Brand.control,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
                    ),
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    IndexLabel("Name")
                    OutlinedTextField(
                        value = name,
                        onValueChange = { updated ->
                            name = updated.replace("\n", "").takeGraphemes(SavedRoutine.nameLimit)
                        },
                        placeholder = { Text("Routine name", color = Brand.secondary) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Brand.surface,
                            unfocusedContainerColor = Brand.surface,
                            focusedBorderColor = Brand.accent,
                            unfocusedBorderColor = Brand.separator,
                            focusedTextColor = Brand.text,
                            unfocusedTextColor = Brand.text,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("routineNameField"),
                    )
                    Text(
                        text = "Saved routines stay local and are never overwritten when you adapt them to another gym.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("When reusing")
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        RoutineReloadMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = defaultMode == mode,
                                onClick = { defaultMode = mode },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = RoutineReloadMode.entries.size,
                                ),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = Brand.accent,
                                    activeContentColor = Brand.onAccent,
                                    inactiveContainerColor = Brand.surface,
                                    inactiveContentColor = Brand.text,
                                    activeBorderColor = Brand.accent,
                                    inactiveBorderColor = Brand.separator,
                                ),
                            ) {
                                Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text(
                        text = defaultMode.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Pin priority lifts")
                    Panel(padding = 0.dp) {
                        lifts.forEachIndexed { idx, exercise ->
                            if (idx > 0) Rule()
                            val isPinned = exercise in pinned
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = exercise.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                    Text(
                                        text = "${exercise.muscle.rawValue} · ${exercise.equipmentLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Brand.secondary,
                                    )
                                }
                                Switch(
                                    checked = isPinned,
                                    onCheckedChange = { on ->
                                        pinned = if (on) pinned + exercise else pinned - exercise
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Brand.onAccent,
                                        checkedTrackColor = Brand.accent,
                                    ),
                                    modifier = Modifier.testTag("routinePin.${exercise.rawValue}"),
                                )
                            }
                        }
                    }
                    Text(
                        text = "Pinned lifts keep priority when adapting this routine to a different gym.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }
    }
}

private fun HealthWorkout.distanceLabel(locale: Locale): String? {
    val meters = distanceMeters ?: return null
    if (!meters.isFinite() || meters <= 0.0) return null
    val imperial = locale.country in setOf("US", "GB", "LR", "MM")
    val nf = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 2
    }
    return if (imperial) {
        "${nf.format(meters / 1609.344)} mi"
    } else {
        "${nf.format(meters / 1000.0)} km"
    }
}

private fun HealthWorkout.energyLabel(): String? {
    val kcal = kilocalories ?: return null
    if (!kcal.isFinite() || kcal <= 0.0) return null
    return "${kcal.roundToInt()} kcal"
}

private fun HealthWorkout.averageHeartRateLabel(): String? = heartRateLabel(averageHeartRate)

private fun HealthWorkout.maximumHeartRateLabel(): String? = heartRateLabel(maximumHeartRate)

private fun heartRateLabel(value: Double?): String? {
    if (value == null || !value.isFinite() || value <= 0.0) return null
    return "${value.roundToInt()} bpm"
}

private fun HealthWorkout.effortLabel(): String? {
    val score = effortScore ?: return null
    if (!score.isFinite() || score < 1.0 || score > 10.0) return null
    val nf = NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 1
    }
    return "${nf.format(score)}/10"
}


@Composable
internal fun ReplicaFacts(item: ReplicaWorkout) {
    HealthWorkoutFacts(item.asHealthWorkout())
    val hr = item.data.hr
    if (hr.ecosystems.isNotEmpty()) {
        FactRow("Heart rate from", hr.ecosystems.joinToString(" · ") { sourceName(it) }, "canonical.hr")
    }
    if (item.data.sets.isNotEmpty()) {
        Panel {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item.data.sets.forEach {
                    val load = it.weight_g?.let { grams -> " × ${grams / 1000.0} kg" }.orEmpty()
                    FactRow(it.exercise, "${it.reps} reps$load", "canonical.set")
                }
            }
        }
    }
}

package app.hearthfit.android.ui.muscles

import app.hearthfit.android.ui.health.LocalReplica
import app.hearthfit.android.ui.health.ReplicaScreen
import app.hearthfit.android.ui.health.replicaView
import app.hearthfit.android.ui.health.trainingLog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.StartWorkoutClearance
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.journal.activityIcon
import app.hearthfit.android.ui.journal.formatDuration
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DuoSplitPane
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.PageHeader
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.HealthMatches
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.Muscle
import app.hearthfit.core.Preference
import app.hearthfit.core.RecoveryOrder
import app.hearthfit.core.StrengthScores
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.formatLoadLabel
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun MusclesView(startButton: @Composable () -> Unit = {}) {
    val replica = replicaView(ReplicaScreen.Muscles)
    androidx.compose.runtime.CompositionLocalProvider(LocalReplica provides replica) { MuscleContent(startButton) }
}

@Composable
private fun MuscleContent(startButton: @Composable () -> Unit) {
    val store = LocalWorkoutStore.current
    val rev = rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val largeType = LocalDensity.current.fontScale > 1.3f

    var showMap by remember { mutableStateOf(false) }
    var order by remember { mutableStateOf(RecoveryOrder.group) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var showMethod by remember { mutableStateOf(false) }
    var showTrends by remember { mutableStateOf(false) }
    var selectedMuscle by remember { mutableStateOf<Muscle?>(null) }
    var clock by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            clock = Instant.now()
        }
    }

    val now = maxOf(clock, Instant.now())
    val replica = LocalReplica.current
    val log = remember(replica, rev) { replica?.trainingLog(store.log) ?: store.log }
    val recoveryActivities = remember(rev, replica, healthState) {
        if (replica == null) store.recoveryActivities else emptyList()
    }
    val levels = remember(rev, replica, recoveryActivities, now) {
        log.recovery(now, recoveryActivities)
    }
    val matches = remember(rev, replica, recoveryActivities) {
        HealthMatches(log.history, recoveryActivities)
    }
    val activities = remember(matches, now) {
        matches.standalone.filter { it.recoveryPoints(now).isNotEmpty() }
    }
    val imports = activities.size
    val feelings = remember(rev, replica, recoveryActivities, now) {
        log.recentFeelings(now, recoveryActivities)
    }
    val latest = remember(rev, replica, activities, matches.linked, now) {
        latestActivityMap(
            history = log.history,
            active = store.log.active,
            at = now,
            activities = activities,
            linked = matches.linked,
        )
    }
    val muscles = remember(order, levels, latest) {
        order.sorted(levels, latest)
    }
    val scores = remember(rev, replica) { app.hearthfit.core.StrengthAnalytics.scores(log.history, log.gym?.unit ?: WeightUnit.lb) }

    Box(modifier = Modifier.fillMaxSize()) {
        DuoSplitPane(
        bottomPadding = StartWorkoutClearance,
        spacing = 10.dp,
        leadingFraction = 0.49f,
        header = { _ ->
            PageHeader(title = "Muscles") {
                if (largeType) {
                    IconButton(
                        onClick = { showMethod = true },
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("muscles.howItWorks"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = "How it works",
                            tint = Brand.accent,
                        )
                    }
                } else {
                    TextButton(
                        onClick = { showMethod = true },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("muscles.howItWorks"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "How it works",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = Brand.accent,
                        )
                    }
                }
            }
        },
        leading = { isWide ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RecoveryMap(
                    levels = levels,
                    onSelect = { selectedMuscle = it },
                    onExpand = { showMap = true },
                )
                if (imports > 0) {
                    Row(
                        modifier = Modifier.testTag("healthRecoveryNote"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = Brand.secondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Includes $imports recent ${if (imports == 1) "workout" else "workouts"} from Health Connect",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = Brand.secondary,
                        )
                    }
                }
                if (isWide) {
                    StrengthScoresCard(
                        scores = scores,
                        onShowTrends = { showTrends = true },
                    )
                }
            }
        },
        trailing = { isWide ->
            Column(modifier = Modifier.fillMaxWidth()) {
                FitRowOrColumn(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 2.dp,
                    leading = { SectionHeading("Muscle groups") },
                    trailing = {
                        Box {
                            TextButton(
                                onClick = { sortMenuOpen = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("sortMuscles")
                                    .semantics {
                                        contentDescription = "Sort muscles"
                                        stateDescription = order.rawValue
                                    },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapVert,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (order == RecoveryOrder.group) "Sort" else order.rawValue,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.accent,
                                )
                            }
                            DropdownMenu(
                                expanded = sortMenuOpen,
                                onDismissRequest = { sortMenuOpen = false },
                                containerColor = Brand.surface,
                            ) {
                                RecoveryOrder.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = option.rawValue,
                                                color = if (option == order) Brand.accent else Brand.text,
                                                fontWeight = if (option == order) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        trailingIcon = if (option == order) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Brand.accent,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            order = option
                                            sortMenuOpen = false
                                        },
                                        modifier = Modifier.testTag("sortOption.${option.name}"),
                                    )
                                }
                            }
                        }
                    },
                )

                muscles.forEachIndexed { index, muscle ->
                    val isFirstInGroup = order == RecoveryOrder.group &&
                        muscle == muscles.firstOrNull { it.group == muscle.group }
                    if (isFirstInGroup) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    top = if (index == 0) 4.dp else 13.dp,
                                    bottom = 3.dp,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IndexLabel(
                                text = muscle.group.rawValue,
                                tint = Brand.color(muscle.group),
                                modifier = Modifier.semantics { heading() },
                            )
                            Rule(modifier = Modifier.weight(1f))
                        }
                    } else {
                        Rule()
                    }
                    RecoveryRow(
                        muscle = muscle,
                        grouped = order == RecoveryOrder.group,
                        level = levels[muscle],
                        last = latest[muscle]?.let { formatElapsed(it, now) },
                        feeling = feelings[muscle],
                        isManual = store.log.activeRecoveryOverride(muscle, now) != null,
                        onSelect = { selectedMuscle = muscle },
                    )
                }

                if (!isWide) {
                    Spacer(modifier = Modifier.height(16.dp))
                    StrengthScoresCard(
                        scores = scores,
                        onShowTrends = { showTrends = true },
                    )
                }
            }
        },
    )

    if (!showMap && selectedMuscle == null && !showTrends && !showMethod) startButton()

    if (showMap) {
        EnlargedRecoveryMapSheet(onDismiss = { showMap = false })
    }

    val picked = selectedMuscle
    if (picked != null) {
        MuscleHistorySheet(
            muscle = picked,
            onDismiss = { selectedMuscle = null },
        )
    }

    if (showTrends) {
        StrengthTrendsSheet(
            scores = scores,
            unit = store.log.gym?.unit ?: WeightUnit.lb,
            onDismiss = { showTrends = false },
        )
    }

    if (showMethod) {
        RecoveryMethodSheet(
            showHealthConnectSection = store.log.health?.importWorkouts == true,
            onDismiss = { showMethod = false },
        )
    }
    }
}

@Composable
private fun RecoveryRow(
    muscle: Muscle,
    grouped: Boolean,
    level: Int?,
    last: String?,
    feeling: WorkoutReview.Feeling?,
    isManual: Boolean,
    onSelect: () -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val activity = last ?: if (isManual) null else "No activity"
    val stateText = listOfNotNull(
        level?.let { "$it%" } ?: "No estimate",
        activity,
        feeling?.rawValue,
        if (isManual) "Manual" else null,
    ).joinToString(", ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("muscle.${muscle.rawValue}")
            .semantics(mergeDescendants = true) {
                contentDescription = if (muscle == Muscle.core) "Core, abs and obliques" else muscle.rawValue
                stateDescription = stateText
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onSelect)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!largeType) {
            MusclePortrait(
                muscle = muscle,
                level = level,
                modifier = Modifier.size(45.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (grouped && muscle == Muscle.core) "Abs & obliques" else muscle.rawValue,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            WrapRow(spacing = 7.dp, lineSpacing = 3.dp) {
                if (activity != null) {
                    Text(
                        text = activity,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
                if (feeling != null) {
                    Text(
                        text = feeling.rawValue,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (feeling == WorkoutReview.Feeling.sore) Brand.caution else Brand.success,
                    )
                }
                if (isManual) {
                    Text(
                        text = "Manual",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Brand.accent,
                    )
                }
            }
            if (largeType) {
                RecoveryRowEstimate(level = level, alignEnd = false)
            }
        }
        if (!largeType) {
            RecoveryRowEstimate(level = level, alignEnd = true)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun RecoveryRowEstimate(
    level: Int?,
    alignEnd: Boolean,
) {
    Column(
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (level != null) {
            Text(
                text = "$level%",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
            )
            RecoveryMeter(
                level = level,
                modifier = Modifier.width(68.dp),
            )
        } else {
            Text(
                text = "—",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.secondary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MuscleHistorySheet(
    muscle: Muscle,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    val rev = rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val largeType = LocalDensity.current.fontScale > 1.3f

    var adjustingRecovery by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(50f) }
    var clock by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            clock = Instant.now()
        }
    }

    val now = maxOf(clock, Instant.now())
    val replica = LocalReplica.current
    val log = remember(replica, rev) { replica?.trainingLog(store.log) ?: store.log }
    val recoveryActivities = remember(rev, replica, healthState) {
        if (replica == null) store.recoveryActivities else emptyList()
    }
    val activeOverride = remember(rev, muscle, now) {
        store.log.activeRecoveryOverride(muscle, now)
    }
    val currentLevel = remember(rev, replica, recoveryActivities, muscle, now) {
        log.recovery(now, recoveryActivities)[muscle]
    }
    val latestFeeling = remember(rev, replica, recoveryActivities, muscle, now) {
        log.recentFeelings(now, recoveryActivities)[muscle]
    }
    val sessions = remember(rev, replica, muscle) {
        (listOfNotNull(store.log.active) + log.history).filter { session ->
            session.workingSets.any { it.exercise.muscle == muscle }
        }
    }
    val recentHealth = remember(rev, replica, recoveryActivities, muscle, now) {
        HealthMatches(log.history, recoveryActivities).standalone
            .filter { it.recoveryPoints(now)[muscle] != null }
    }
    val dateTimeFormatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
    }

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
                        text = muscle.rawValue,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                actions = {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("muscleHistory.done"),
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
    ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Recovery summary & manual 48h adjustment card
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!largeType) {
                                    MusclePortrait(
                                        muscle = muscle,
                                        level = currentLevel,
                                        modifier = Modifier.size(82.dp),
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(
                                        text = "Estimated recovery",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.secondary,
                                    )
                                    Text(
                                        text = currentLevel?.let { "$it%" } ?: "No estimate",
                                        style = if (currentLevel == null) {
                                            MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                        } else {
                                            MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold).tabular
                                        },
                                        color = Brand.text,
                                    )
                                    if (currentLevel != null) {
                                        RecoveryMeter(
                                            level = currentLevel,
                                            modifier = Modifier.width(140.dp),
                                        )
                                    }
                                    if (activeOverride != null) {
                                        Text(
                                            text = "Manual",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                            modifier = Modifier.testTag("manualRecoveryBadge"),
                                        )
                                    }
                                }
                            }

                            if (latestFeeling != null) {
                                Rule()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("muscle.feeling"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Latest Journal check-in",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = latestFeeling.rawValue,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (latestFeeling == WorkoutReview.Feeling.sore) Brand.caution else Brand.success,
                                    )
                                }
                            }

                            Rule()

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("manualRecoveryToggle")
                                    .clickable(role = Role.Button) {
                                        if (!adjustingRecovery) {
                                            sliderValue = (activeOverride?.value ?: currentLevel ?: 50).toFloat()
                                        }
                                        adjustingRecovery = !adjustingRecovery
                                    },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (adjustingRecovery) Icons.Outlined.Cancel else Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = if (adjustingRecovery) "Cancel adjustment" else "Adjust recovery",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.accent,
                                )
                            }

                            if (adjustingRecovery) {
                                val snappedValue = ((sliderValue / 5f).roundToInt() * 5).coerceIn(0, 100)
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Set recovery",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                        Spacer(modifier = Modifier.weight(1f))
                                        Text(
                                            text = "$snappedValue%",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                            color = Brand.accent,
                                        )
                                    }
                                    Slider(
                                        value = sliderValue,
                                        onValueChange = { raw ->
                                            sliderValue = ((raw / 5f).roundToInt() * 5).coerceIn(0, 100).toFloat()
                                        },
                                        valueRange = 0f..100f,
                                        steps = 19,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Brand.accent,
                                            activeTrackColor = Brand.accent,
                                            inactiveTrackColor = Brand.separator,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("manualRecoverySlider")
                                            .semantics {
                                                contentDescription = "Manual recovery"
                                                stateDescription = "$snappedValue%"
                                            },
                                    )
                                    val applyShape = remember { PlateShape(7.dp) }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clip(applyShape)
                                            .background(Brand.accent, applyShape)
                                            .testTag("applyManualRecovery")
                                            .clickable(role = Role.Button) {
                                                if (store.setRecoveryOverride(snappedValue, muscle)) {
                                                    adjustingRecovery = false
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Apply",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.onAccent,
                                        )
                                    }
                                }
                            }

                            if (activeOverride != null) {
                                Rule()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("resetManualRecovery")
                                        .clickable(role = Role.Button) {
                                            store.setRecoveryOverride(null, muscle)
                                            adjustingRecovery = false
                                        },
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = "Reset to estimate",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.danger,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = "Your adjustment lasts for 48 hours or until you log a new work set for ${muscle.rawValue.lowercase()}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                if (recentHealth.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Recent activity from Health Connect")
                        Panel(padding = 0.dp) {
                            recentHealth.forEachIndexed { idx, workout ->
                                if (idx > 0) Rule()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = workout.activity.activityIcon(),
                                            contentDescription = null,
                                            tint = Brand.success,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = workout.review?.focusTitle ?: workout.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                        )
                                    }
                                    Text(
                                        text = "${dateTimeFormatter.format(workout.endedAt)} · ${formatDuration(workout.duration)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                        }
                    }
                }

                if (sessions.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Available here")
                        Panel(padding = 0.dp) {
                            val gym = store.log.gym
                            if (gym != null) {
                                val options = Exercise.entries.filter {
                                    it.muscle == muscle &&
                                        gym.supports(it) &&
                                        store.log.preferences[it] != Preference.excluded
                                }
                                if (options.isEmpty()) {
                                    Text(
                                        text = "No matching lifts for this gym and your preferences.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.secondary,
                                        modifier = Modifier.padding(14.dp),
                                    )
                                } else {
                                    options.forEachIndexed { idx, exercise ->
                                        if (idx > 0) Rule()
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WatchExerciseButton(exercise = exercise) {
                                                actions.openExerciseGuide(exercise)
                                            }
                                            Text(
                                                text = exercise.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = Brand.text,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Text(
                            text = "No work sets logged yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                sessions.forEach { session ->
                    val matchingLifts = session.plan.lifts.filter { it.exercise.muscle == muscle }
                    val nonEmptyLifts = matchingLifts.mapNotNull { lift ->
                        val sets = session.workingSets.filter { it.exercise == lift.exercise }
                        if (sets.isEmpty()) null else lift to sets
                    }
                    if (nonEmptyLifts.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel(dateTimeFormatter.format(session.startedAt))
                            Panel(padding = 0.dp) {
                                nonEmptyLifts.forEachIndexed { idx, (lift, sets) ->
                                    if (idx > 0) Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        WatchExerciseButton(exercise = lift.exercise) {
                                            actions.openExerciseGuide(lift.exercise)
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = lift.exercise.title,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.text,
                                            )
                                            val summary = sets.joinToString("  ·  ") { set ->
                                                set.actual.description(lift.exercise, session.plan.gym.unit)
                                            }
                                            Text(
                                                text = summary,
                                                style = MaterialTheme.typography.bodySmall.tabular,
                                                color = Brand.secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
}

@Composable
private fun StrengthScoresCard(
    scores: StrengthScores,
    onShowTrends: () -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val cardShape = remember { RoundedCornerShape(18.dp) }
    val buttonShape = remember { RoundedCornerShape(11.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("strengthScoresCard")
            .clip(cardShape)
            .background(Brand.surface, cardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FitRowOrColumn(
            horizontalSpacing = 6.dp,
            verticalSpacing = 4.dp,
            leading = { SectionHeading("Strength scores") },
            trailing = {
                if (scores.hasData) {
                    Text(
                        text = "${scores.overall}/100",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = Brand.accent,
                        modifier = Modifier.semantics {
                            contentDescription = "Overall ${scores.overall} out of 100"
                        },
                    )
                }
            },
        )

        if (scores.hasData) {
            Text(
                text = "Based on your estimated one-rep max, training history and recent progress.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            val groups = if (scores.lifts.any { it.exercise.isCore }) {
                TrainingGroup.entries
            } else {
                TrainingGroup.splitGroups
            }

            if (largeType) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    groups.forEach { group ->
                        GroupStrengthScoreCell(
                            group = group,
                            scores = scores,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    groups.forEach { group ->
                        GroupStrengthScoreCell(
                            group = group,
                            scores = scores,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            scores.lifts.take(3).forEach { lift ->
                Rule()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = lift.exercise.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    WrapRow(spacing = 12.dp, lineSpacing = 3.dp) {
                        Text(
                            text = "Latest ${lift.latestOneRM.formatLoadLabel()} ${lift.unit.rawValue}",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                        )
                        if (abs(lift.trendDelta) >= 0.05) {
                            Text(
                                text = String.format(Locale.US, "%+.1f %s", lift.trendDelta, lift.unit.rawValue),
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = if (lift.trendDelta > 0) Brand.success else Brand.caution,
                            )
                        }
                        Text(
                            text = "PR ${lift.bestOneRM.formatLoadLabel()} ${lift.unit.rawValue}",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("openStrengthTrends")
                    .clip(buttonShape)
                    .background(Brand.raised, buttonShape)
                    .clickable(role = Role.Button, onClick = onShowTrends)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ShowChart,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "View all lifts",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        } else {
            Text(
                text = "Log a weighted work set to see your personal scores and best lifts.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun GroupStrengthScoreCell(
    group: TrainingGroup,
    scores: StrengthScores,
    modifier: Modifier = Modifier,
) {
    val trained = scores.lifts.any { it.exercise.muscle.group == group }
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape)
                .background(if (trained) Brand.color(group) else Brand.separator),
        )
        Text(
            text = group.rawValue,
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
        Text(
            text = if (trained) "${scores.byGroup[group] ?: 0}" else "—",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = Brand.text,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StrengthTrendsSheet(
    scores: StrengthScores,
    unit: WeightUnit,
    onDismiss: () -> Unit,
) {
    val dateFormatter = remember {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
    }
    val barShape = remember { PlateShape(2.dp) }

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
                        text = "Strength trends",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                actions = {
                    TextButton(onClick = onDismiss) {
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
    ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IndexLabel("Personal lift PRs & estimated 1RM")

                Panel(padding = 0.dp) {
                    scores.lifts.forEachIndexed { idx, lift ->
                        if (idx > 0) Rule()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FitRowOrColumn(
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 4.dp,
                                leading = {
                                    Text(
                                        text = lift.exercise.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                },
                                trailing = {
                                    Text(
                                        text = "PR ${lift.bestOneRM.formatLoadLabel()} ${unit.rawValue}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                        color = Brand.accent,
                                    )
                                },
                            )
                            WrapRow(spacing = 10.dp, lineSpacing = 4.dp) {
                                Text(
                                    text = "Latest ${lift.latestOneRM.formatLoadLabel()} ${unit.rawValue}",
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                    color = Brand.text,
                                )
                                if (abs(lift.trendDelta) >= 0.05) {
                                    Text(
                                        text = String.format(Locale.US, "(%+.1f %s)", lift.trendDelta, unit.rawValue),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                        color = if (lift.trendDelta > 0) Brand.success else Brand.caution,
                                    )
                                }
                                Text(
                                    text = "Best set ${lift.bestSetLoad.formatLoadLabel()} ${unit.rawValue} × ${lift.bestSetReps}",
                                    style = MaterialTheme.typography.labelSmall.tabular,
                                    color = Brand.secondary,
                                )
                            }
                            if (lift.points.size >= 2) {
                                val recent = lift.points.takeLast(12)
                                val maxRM = max(recent.maxOfOrNull { it.oneRM } ?: 1.0, 1.0)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clearAndSetSemantics {},
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    recent.forEach { point ->
                                        val h = max(6.0, (point.oneRM / maxRM) * 28.0).dp
                                        Box(
                                            modifier = Modifier
                                                .widthIn(min = 10.dp, max = 16.dp)
                                                .height(h)
                                                .background(Brand.color(lift.exercise.muscle.group), barShape),
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = "${lift.sessionCount} sessions",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Brand.secondary,
                                    )
                                }
                            } else {
                                Text(
                                    text = "1 session · ${dateFormatter.format(lift.bestSetDate)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "Estimated 1RM uses completed working sets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecoveryMethodSheet(
    showHealthConnectSection: Boolean,
    onDismiss: () -> Unit,
) {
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
                        text = "Recovery estimates",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                actions = {
                    TextButton(onClick = onDismiss) {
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
    ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MethodInfoSection(
                    title = "Reading the map",
                    paragraphs = listOf(
                        "Tap a muscle on either figure or in the list to see its history and adjust its estimate.",
                        "Warmer colors show lower recovery. Blue shows higher recovery. Gray areas have no estimate.",
                        "Tap the abs or obliques on the front view to see Core. The figure follows the Sex setting in your strength profile. Changing it keeps the same recovery estimates.",
                        "This is a rough training estimate. It cannot measure readiness or diagnose an injury.",
                    ),
                )
                MethodInfoSection(
                    title = "Work sets",
                    paragraphs = listOf(
                        "Each work set subtracts 10 points minus your reps in reserve from its primary muscle. We use 2 if you skip effort. The effect fades evenly over 48 hours. Warm-ups don’t count.",
                        "Core exercises such as crunches, plank shoulder taps and leg raises count toward Core, whichever training day you do them on.",
                    ),
                )
                MethodInfoSection(
                    title = "Journal check-ins",
                    paragraphs = listOf(
                        "Your effort rating adjusts that workout’s effect. A 5 keeps the estimate unchanged. Each step above or below 5 changes its effect by 8%.",
                        "Sore gives the muscle at least 40 points of fatigue from that workout. Fine removes just that workout’s effect. Both fade over 48 hours. The list shows your latest response.",
                    ),
                )
                if (showHealthConnectSection) {
                    MethodInfoSection(
                        title = "Health Connect",
                        paragraphs = listOf(
                            "Recent activity counts by duration and type. A one-hour run contributes 30 points to legs, a ride contributes 20 and a walk contributes 8. Each workout is capped at 40 points per affected muscle and fades over 48 hours.",
                            "Core Training counts toward Core automatically. You can choose a different focus in Journal. Core Training and strength workouts with a focus start at 24 points per hour.",
                            "For matching Health Connect and Hearth Fit workouts, only your logged sets count. Turn off Use for recovery in Health Connect settings to keep imports in Journal only.",
                        ),
                    )
                }
                MethodInfoSection(
                    title = "Manual adjustments",
                    paragraphs = listOf(
                        "Your adjustment stays active for 48 hours or until you log a new work set for that muscle. Tap Reset to estimate to end it sooner.",
                    ),
                )
            }
        }
}

@Composable
private fun MethodInfoSection(
    title: String,
    paragraphs: List<String>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IndexLabel(title)
        Panel(padding = 14.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                paragraphs.forEachIndexed { idx, text ->
                    if (idx > 0) Rule()
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.text,
                    )
                }
            }
        }
    }
}

private fun latestActivityMap(
    history: List<app.hearthfit.core.TrainingSession>,
    active: app.hearthfit.core.TrainingSession?,
    at: Instant,
    activities: List<HealthWorkout>,
    linked: Map<UUID, HealthWorkout>,
): Map<Muscle, Instant> {
    val result = LinkedHashMap<Muscle, Instant>()
    val allSessions = history + listOfNotNull(active)
    for (session in allSessions) {
        for (set in session.workingSets) {
            if (!set.loggedAt.isAfter(at)) {
                val muscle = set.exercise.muscle
                val current = result[muscle]
                if (current == null || set.loggedAt.isAfter(current)) {
                    result[muscle] = set.loggedAt
                }
            }
        }
    }
    for (session in history) {
        val review = session.review ?: linked[session.id]?.review ?: continue
        val end = session.finishedAt ?: continue
        if (WorkoutReview.remaining(end, at) <= 0.0) continue
        for (muscle in review.feelings.keys) {
            val current = result[muscle]
            if (current == null || end.isAfter(current)) {
                result[muscle] = end
            }
        }
    }
    for (workout in activities) {
        for (muscle in workout.muscles) {
            val current = result[muscle]
            if (current == null || workout.endedAt.isAfter(current)) {
                result[muscle] = workout.endedAt
            }
        }
    }
    return result
}

private fun formatElapsed(since: Instant, now: Instant): String {
    val minutes = max(0L, Duration.between(since, now).toMinutes())
    if (minutes == 0L) return "Just now"
    if (minutes < 60L) return "$minutes min ago"
    val hours = minutes / 60L
    if (hours < 24L) return "$hours hr ago"
    return if (hours < 48L) "1 day ago" else "${hours / 24L} days ago"
}

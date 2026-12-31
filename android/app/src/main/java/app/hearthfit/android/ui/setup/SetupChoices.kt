package app.hearthfit.android.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.android.ui.today.SplitMark
import app.hearthfit.android.ui.today.parseNumberOrNull
import app.hearthfit.core.Exercise
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.HealthScope
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.PlannedLift
import app.hearthfit.core.Split
import app.hearthfit.core.StrengthAnalytics
import app.hearthfit.core.StrengthReference
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingMethod
import app.hearthfit.core.TrainingRotation
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WeightSuggestion
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.loadLabel
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun SetupChoice(
    title: String,
    detail: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val shape = remember { PlateShape(10.dp) }
    val bgColor = if (selected) Brand.accent.copy(alpha = 0.09f) else Brand.surface
    val borderColor = if (selected) Brand.accent else Brand.separator

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, borderColor, shape)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(13.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!largeType) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Brand.accent else Brand.secondary,
                modifier = Modifier.size(26.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
        Icon(
            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
            contentDescription = null,
            tint = if (selected) Brand.accent else Brand.control,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
fun TrainingGoals(
    goal: TrainingGoal,
    onSelect: (TrainingGoal) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        SetupChoice(
            title = "Balanced",
            detail = "Mix strength and muscle work.",
            icon = Icons.Rounded.Balance,
            selected = goal == TrainingGoal.balanced,
            onClick = { onSelect(TrainingGoal.balanced) },
            modifier = Modifier.testTag("setup.goal.${TrainingGoal.balanced.rawValue}"),
        )
        SetupChoice(
            title = "Build strength",
            detail = "Lift heavier for fewer reps.",
            icon = Icons.Rounded.FitnessCenter,
            selected = goal == TrainingGoal.strength,
            onClick = { onSelect(TrainingGoal.strength) },
            modifier = Modifier.testTag("setup.goal.${TrainingGoal.strength.rawValue}"),
        )
        SetupChoice(
            title = "Build muscle",
            detail = "Add reps before adding weight.",
            icon = Icons.Rounded.TrendingUp,
            selected = goal == TrainingGoal.hypertrophy,
            onClick = { onSelect(TrainingGoal.hypertrophy) },
            modifier = Modifier.testTag("setup.goal.${TrainingGoal.hypertrophy.rawValue}"),
        )
    }
}

@Composable
fun ScheduleChoices(
    setup: TrainingSetup,
    next: Split,
    onSetupChange: (TrainingSetup) -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val haptics = LocalHapticFeedback.current
    var showDurationMenu by remember { mutableStateOf(false) }

    val scheduleExplanation = when (setup.days) {
        1 -> "Train push, pull and legs in one session."
        2 -> "Alternate upper and lower body. ${next.shortTitle} is next."
        else -> "Start with ${next.shortTitle.lowercase()} and rotate through all three days. Pick up where you left off each week."
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeading("How many days a week?")

        if (largeType) {
            WrapRow(spacing = 6.dp, lineSpacing = 6.dp) {
                TrainingSetup.dayOptions.forEach { count ->
                    DayOptionButton(
                        count = count,
                        selected = count == setup.days,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSetupChange(setup.copy(days = count))
                        },
                        modifier = Modifier.widthIn(min = 60.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TrainingSetup.dayOptions.forEach { count ->
                    DayOptionButton(
                        count = count,
                        selected = count == setup.days,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSetupChange(setup.copy(days = count))
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Panel {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                SplitMark(
                    method = setup.method,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = setup.method.rawValue,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        modifier = Modifier.testTag("setup.split"),
                    )
                    Text(
                        text = scheduleExplanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }

        FitRowOrColumn(
            horizontalSpacing = 12.dp,
            verticalSpacing = 6.dp,
            leading = {
                Text(
                    text = "Time per workout",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            },
            trailing = {
                Box {
                    val pickerShape = PlateShape(7.dp)
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(pickerShape)
                            .background(Brand.surface, pickerShape)
                            .testTag("setup.duration")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Time per workout"
                                stateDescription = "${setup.minutes} minutes"
                                role = Role.DropdownList
                            }
                            .clickable(role = Role.DropdownList) { showDurationMenu = true }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "${setup.minutes} min",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                            color = Brand.accent,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showDurationMenu,
                        onDismissRequest = { showDurationMenu = false },
                        containerColor = Brand.surface,
                    ) {
                        listOf(20, 30, 45, 60).forEach { minutes ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "$minutes min",
                                        color = if (minutes == setup.minutes) Brand.accent else Brand.text,
                                        fontWeight = if (minutes == setup.minutes) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    showDurationMenu = false
                                    onSetupChange(setup.copy(minutes = minutes))
                                },
                            )
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun DayOptionButton(
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = remember { PlateShape(7.dp) }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 46.dp)
            .clip(shape)
            .background(if (selected) Brand.accent else Brand.surface, shape)
            .testTag("setup.days.$count")
            .semantics {
                contentDescription = "$count ${if (count == 1) "day" else "days"} per week"
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "$count",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = if (selected) Brand.onAccent else Brand.text,
        )
    }
}

data class BenchmarkInput(
    val lift: Exercise,
    val weight: String,
    val reps: String,
    val unit: WeightUnit,
) {
    constructor(lift: Exercise, reference: StrengthReference?, unit: WeightUnit) : this(
        lift = lift,
        weight = reference?.load?.loadLabel ?: "",
        reps = reference?.reps?.toString() ?: "",
        unit = reference?.unit ?: unit,
    )

    val isEmpty: Boolean get() = weight.isEmpty() && reps.isEmpty()

    val reference: StrengthReference?
        get() {
            val load = weight.parseNumberOrNull() ?: return null
            if (reps.isEmpty() || !reps.all { it in '0'..'9' }) return null
            val count = reps.toIntOrNull() ?: return null
            val candidate = StrengthReference(load = load, unit = unit, reps = count)
            return if (candidate.isValid) candidate else null
        }

    val invalid: Boolean get() = !isEmpty && reference == null

    val issue: String
        get() {
            if (weight.isEmpty()) return "Add the weight or clear this set."
            if (reps.isEmpty()) return "Add the reps or clear this set."
            val count = reps.toIntOrNull()
            if (count != null && count in 1..999) {
                return "Enter 0.25 to 2,000 with up to two decimal places."
            }
            return "Enter a whole number of reps from 1 to 999."
        }
}

@Composable
fun BenchmarkFields(
    sets: List<BenchmarkInput>,
    showEstimate: Boolean,
    onUpdateSet: (Int, BenchmarkInput) -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Enter a recent comfortable set, including the bar. Leave any lift you haven’t tried blank. No max test needed.",
            style = MaterialTheme.typography.bodyMedium,
            color = Brand.secondary,
        )

        sets.forEachIndexed { index, set ->
            Panel(padding = 13.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionHeading(set.lift.title, modifier = Modifier.weight(1f))
                        if (!set.isEmpty) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("setup.clear.${set.lift.rawValue}")
                                    .semantics {
                                        contentDescription = "Clear ${set.lift.title}"
                                        role = Role.Button
                                    }
                                    .clickable(role = Role.Button) {
                                        onUpdateSet(index, set.copy(weight = "", reps = ""))
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Cancel,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    val fieldShape = PlateShape(7.dp)
                    val inputStyle = MaterialTheme.typography.bodyLarge.copy(color = Brand.text).tabular
                    var showUnitMenu by remember(set.lift) { mutableStateOf(false) }

                    val weightBox: @Composable (Modifier) -> Unit = { boxModifier ->
                        Row(
                            modifier = boxModifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(fieldShape)
                                .background(Brand.raised, fieldShape)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (set.weight.isEmpty()) {
                                    Text("Weight", style = inputStyle.copy(color = Brand.secondary))
                                }
                                BasicTextField(
                                    value = set.weight,
                                    onValueChange = { onUpdateSet(index, set.copy(weight = it)) },
                                    singleLine = true,
                                    textStyle = inputStyle,
                                    cursorBrush = SolidColor(Brand.accent),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Decimal,
                                        imeAction = ImeAction.Next,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("setup.weight.${set.lift.rawValue}")
                                        .semantics {
                                            contentDescription = "${set.lift.title} weight in ${set.unit.rawValue}"
                                        },
                                )
                            }
                            Box {
                                Row(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                        .testTag("setup.unit.${set.lift.rawValue}")
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = "${set.lift.title} units"
                                            stateDescription = set.unit.rawValue
                                            role = Role.DropdownList
                                        }
                                        .clickable(role = Role.DropdownList) { showUnitMenu = true },
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = set.unit.rawValue,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.accent,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = Brand.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showUnitMenu,
                                    onDismissRequest = { showUnitMenu = false },
                                    containerColor = Brand.surface,
                                ) {
                                    WeightUnit.entries.forEach { u ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = u.rawValue,
                                                    color = if (u == set.unit) Brand.accent else Brand.text,
                                                )
                                            },
                                            onClick = {
                                                showUnitMenu = false
                                                onUpdateSet(index, set.copy(unit = u))
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val repsBox: @Composable (Modifier) -> Unit = { boxModifier ->
                        Box(
                            modifier = boxModifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(fieldShape)
                                .background(Brand.raised, fieldShape)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (set.reps.isEmpty()) {
                                Text("Reps", style = inputStyle.copy(color = Brand.secondary))
                            }
                            BasicTextField(
                                value = set.reps,
                                onValueChange = { onUpdateSet(index, set.copy(reps = it)) },
                                singleLine = true,
                                textStyle = inputStyle,
                                cursorBrush = SolidColor(Brand.accent),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = if (index < sets.lastIndex) ImeAction.Next else ImeAction.Done,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup.reps.${set.lift.rawValue}")
                                    .semantics {
                                        contentDescription = "${set.lift.title} reps"
                                    },
                            )
                        }
                    }

                    if (largeType) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            weightBox(Modifier.fillMaxWidth())
                            repsBox(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            weightBox(Modifier.weight(1f))
                            Text("×", color = Brand.secondary)
                            repsBox(Modifier.width(92.dp))
                        }
                    }

                    val ref = set.reference
                    if (set.invalid) {
                        Text(
                            text = set.issue,
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.caution,
                        )
                    } else if (ref != null && showEstimate && ref.reps <= 12) {
                        val estimate = StrengthAnalytics.estimatedOneRM(ref.load, ref.reps)
                        Text(
                            text = "Estimated 1-rep max · ${estimate.loadLabel} ${ref.unit.rawValue}",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                            modifier = Modifier.testTag("setup.estimate.${set.lift.rawValue}"),
                        )
                    }
                }
            }
        }

        Text(
            text = "These sets help estimate other weights. Your logged workouts take priority. You can edit familiar sets in Strength profile.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

/**
 * Optional Health Connect card shown on the plan review step of setup.
 */
@Composable
fun SetupHealthCheck(
    method: TrainingMethod,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val scope = rememberCoroutineScope()
    val largeType = LocalDensity.current.fontScale > 1.3f
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { store.health.refreshStatusOnResume(store) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        scope.launch { store.health.refreshStatusOnResume(store) }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val diagnostics = healthState.diagnostics
    val availability = store.health.availability
    if (availability != HealthConnectAvailability.Available) {
        val unavailableMessage = when (availability) {
            HealthConnectAvailability.UpdateRequired ->
                diagnostics.inlineReason
                    ?: "Health Connect update required before Hearth Fit can read records."
            HealthConnectAvailability.Error ->
                diagnostics.inlineReason ?: "Health Connect client initialization failed."
            HealthConnectAvailability.NotInstalled,
            HealthConnectAvailability.Available ->
                "Health Connect is not installed or unavailable on this device. You can still log every set."
        }
        Row(
            modifier = modifier
                .fillMaxWidth()
                .testTag("setup.healthUnavailable"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = if (availability == HealthConnectAvailability.UpdateRequired || availability == HealthConnectAvailability.Error) {
                    Brand.caution
                } else {
                    Brand.secondary
                },
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp),
            )
            Text(
                text = unavailableMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (availability == HealthConnectAvailability.UpdateRequired || availability == HealthConnectAvailability.Error) {
                    Brand.caution
                } else {
                    Brand.secondary
                },
            )
        }
        return
    }

    val enabled = store.log.health?.importWorkouts == true
    val needsAction = !enabled || healthState.readPrompt == WorkoutReadPrompt.needed
    val explicitIssue = healthState.readingIssue
        ?: diagnostics.inlineReason.takeIf {
            diagnostics.failureKind == HealthConnectFailureKind.ReadError ||
                (enabled && diagnostics.failureKind == HealthConnectFailureKind.PermissionMissing)
        }

    val statusText = when {
        healthState.busy -> "Checking workout access…"
        explicitIssue != null -> explicitIssue
        !enabled -> when (healthState.readPrompt) {
            WorkoutReadPrompt.needed -> "Optional · Android will ask to read workouts"
            WorkoutReadPrompt.unnecessary -> "Import is off · No new prompt expected"
            else -> "Optional · Read workouts from Health Connect"
        }
        healthState.readPrompt == WorkoutReadPrompt.needed -> "Review workout access to resume import"
        healthState.lastRead == null -> "Workout access hasn’t been checked yet"
        healthState.workouts.isEmpty() -> "Connected · 0 workouts found"
        else -> {
            val count = healthState.workouts.size
            "$count ${if (count == 1) "workout" else "workouts"} visible · Read only"
        }
    }

    val detailText = when {
        explicitIssue != null ->
            "Check Health Connect permissions for Hearth Fit or try again. You can finish setup either way."
        enabled && !needsAction && !healthState.busy && diagnostics.historyPermissionMissing ->
            diagnostics.inlineReason ?: "Health Connect history permission (>30 days) is off — showing the last 30 days."
        enabled && !needsAction && !healthState.busy && healthState.workouts.isEmpty() ->
            "Connected to Health Connect — no workouts found in the readable window yet. You can finish setup either way."
        enabled && healthState.reviewIssue != null -> healthState.reviewIssue!!
        enabled && healthState.workouts.isNotEmpty() ->
            if (store.log.health?.useForRecovery == false) {
                "Review workouts in Journal. Using them for planning is off in Options."
            } else {
                "Use your training days to guide the plan. You can edit reviews in Journal."
            }
        else -> "Record in your watch or fitness app. Hearth Fit only reads workouts. You can connect later."
    }

    var reviewingWorkout by remember { mutableStateOf<HealthWorkout?>(null) }

    Panel(modifier = modifier, padding = 14.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Health Connect",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                if (healthState.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Brand.accent,
                    )
                }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
                modifier = Modifier.testTag("setup.healthStatus"),
            )

            val earliest = healthState.earliestReadDate
            if (enabled && earliest != null && healthState.readingIssue == null) {
                val fmt = remember {
                    DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
                        .withZone(ZoneId.systemDefault())
                }
                Text(
                    text = "History starts ${fmt.format(earliest)}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("setup.healthLimit"),
                )
            }

            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
                modifier = Modifier.testTag("setup.healthDetail"),
            )

            val actionLabel = if (needsAction) {
                if (enabled) "Review access" else "Connect"
            } else {
                "Check again"
            }
            val actionIcon = if (needsAction) Icons.Rounded.AddCircleOutline else Icons.Rounded.Refresh

            val onPrimaryClick: () -> Unit = {
                if (needsAction) {
                    actions.requestHealthPermissions(includeMetrics = false) { granted ->
                        scope.launch {
                            if (granted) {
                                store.health.set(HealthScope.read, true, store)
                            } else {
                                store.health.checkSetupAccess(store)
                            }
                        }
                    }
                } else {
                    scope.launch {
                        store.health.checkSetupAccess(store)
                    }
                }
            }

            if (largeType) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HealthActionTextButton(
                        label = actionLabel,
                        icon = actionIcon,
                        enabled = !healthState.busy,
                        onClick = onPrimaryClick,
                        modifier = Modifier.testTag("setup.healthAction"),
                    )
                    HealthActionTextButton(
                        label = "Options",
                        icon = Icons.Rounded.Tune,
                        enabled = true,
                        onClick = { actions.openHealthSettings() },
                        modifier = Modifier.testTag("setup.healthOptions"),
                    )
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HealthActionTextButton(
                        label = actionLabel,
                        icon = actionIcon,
                        enabled = !healthState.busy,
                        onClick = onPrimaryClick,
                        modifier = Modifier.testTag("setup.healthAction"),
                    )
                    HealthActionTextButton(
                        label = "Options",
                        icon = Icons.Rounded.Tune,
                        enabled = true,
                        onClick = { actions.openHealthSettings() },
                        modifier = Modifier.testTag("setup.healthOptions"),
                    )
                }
            }

            val workout = store.setupStrengthWorkout
            if (workout != null) {
                Rule()
                val fmt = remember {
                    DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.getDefault())
                        .withZone(ZoneId.systemDefault())
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("setup.classifyStrength")
                        .clickable(role = Role.Button) { reviewingWorkout = workout }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "Latest strength workout",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = "${fmt.format(workout.startedAt)} · ${workout.source}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        Text(
                            text = workout.review?.focusTitle?.let { "$it · Edit review" } ?: "What did you train?",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    reviewingWorkout?.let { workout ->
        QuickStrengthReviewDialog(
            workout = workout,
            method = method,
            onDismiss = { reviewingWorkout = null },
            onSave = { splitChoice ->
                val review = if (splitChoice == null) null else WorkoutReview(split = splitChoice)
                store.health.reviewWorkout(workout.id, review, store)
                reviewingWorkout = null
            },
        )
    }
}

@Composable
private fun HealthActionTextButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) Brand.accent else Brand.secondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) Brand.accent else Brand.secondary,
        )
    }
}

@Composable
private fun QuickStrengthReviewDialog(
    workout: HealthWorkout,
    method: TrainingMethod,
    onDismiss: () -> Unit,
    onSave: (Split?) -> Unit,
) {
    var selectedSplit by remember(workout.id) { mutableStateOf(workout.review?.split) }
    val splitOptions = remember(method) {
        (method.days + listOf(Split.push, Split.pull, Split.legs, Split.upper, Split.lower, Split.full)).distinct()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Brand.surface,
        titleContentColor = Brand.text,
        textContentColor = Brand.secondary,
        shape = PlateShape(12.dp),
        title = {
            Text(
                text = "What did you train?",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Classifying this workout lets Hearth Fit recommend the right day next.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
                WrapRow(spacing = 8.dp, lineSpacing = 8.dp) {
                    splitOptions.forEach { option ->
                        val isSelected = selectedSplit == option
                        val shape = PlateShape(6.dp)
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(shape)
                                .background(if (isSelected) Brand.accent else Brand.raised, shape)
                                .clickable(role = Role.RadioButton) {
                                    selectedSplit = if (isSelected) null else option
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = option.rawValue,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isSelected) Brand.onAccent else Brand.text,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selectedSplit) }) {
                Text("Save", color = Brand.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Brand.secondary)
            }
        },
    )
}

val WeightSuggestion.setupSource: String
    get() = when (val b = basis) {
        is WeightSuggestion.Basis.History -> "From your logged sets"
        is WeightSuggestion.Basis.Reference -> "From your familiar set"
        is WeightSuggestion.Basis.Related -> "Estimated from ${b.exercise.title.lowercase()}"
        WeightSuggestion.Basis.Profile -> "Estimated from your strength profile"
        WeightSuggestion.Basis.Starter -> "Starter estimate"
    }

fun PlannedLift.trainingSummary(unit: WeightUnit): String {
    val working = sets.filterNot { it.isWarmup }
    val reps = working.map { it.reps }
    val pattern = if (reps.toSet().size == 1) {
        "${reps.size} × ${reps.firstOrNull() ?: 0}"
    } else {
        reps.joinToString(", ") + " reps"
    }
    val weight = working.maxOfOrNull { it.load }
    if (weight == null || weight <= 0.0) {
        return "$pattern · ${exercise.equipmentLabel}"
    }
    val prefix = if (working.all { it.load == weight }) "" else "Up to "
    val each = if (exercise.perHand) " each" else ""
    return "$pattern · $prefix${exercise.loadDisplay(weight, unit)}$each"
}

val TrainingRotation.reason: String
    get() = "You marked ${completed.shortTitle} in Journal. Your plan suggests ${next.shortTitle} next."

package app.hearthfit.android.ui.today

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.motion.MovementThumbnail
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.AdaptationChange
import app.hearthfit.core.AdaptedLift
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.GymChange
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.Muscle
import app.hearthfit.core.RoutineAdaptation
import app.hearthfit.core.RoutineReloadMode
import app.hearthfit.core.SavedRoutine
import app.hearthfit.core.SetTarget
import app.hearthfit.core.WorkoutExportFormatter
import app.hearthfit.core.WorkoutPlan
import app.hearthfit.core.WorkoutTiming
import app.hearthfit.core.loadLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

@Composable
fun RoutineAdaptSheet(
    routine: SavedRoutine,
    onDismiss: () -> Unit,
    onApplied: (() -> Unit)? = null,
) {
    RoutineAdaptSheetContent(
        routine = routine,
        gymChange = null,
        onDismiss = onDismiss,
        onApplied = onApplied,
    )
}

@Composable
fun RoutineAdaptSheet(
    change: GymChange,
    onDismiss: () -> Unit,
    onApplied: (() -> Unit)? = null,
) {
    RoutineAdaptSheetContent(
        routine = change.draft,
        gymChange = change,
        onDismiss = onDismiss,
        onApplied = onApplied,
    )
}

@Composable
private fun RoutineAdaptSheetContent(
    routine: SavedRoutine,
    gymChange: GymChange?,
    onDismiss: () -> Unit,
    onApplied: (() -> Unit)?,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f

    var mode by remember(routine.id, gymChange?.id) {
        mutableStateOf(if (gymChange != null) RoutineReloadMode.adapt else routine.defaultMode)
    }
    var overrides by remember(routine.id, gymChange?.id) { mutableStateOf<Map<UUID, Exercise>>(emptyMap()) }
    var weights by remember(routine.id, gymChange?.id) { mutableStateOf<Map<Exercise, Double>>(emptyMap()) }
    var recoverySnapshot by remember(routine.id, gymChange?.id) { mutableStateOf<Map<Muscle, Int>?>(null) }
    var applyError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(routine.id, gymChange?.id) {
        if (recoverySnapshot == null) {
            recoverySnapshot = store.recoverySnapshot()
        }
    }

    val adaptation: RoutineAdaptation? = if (gymChange != null) {
        gymChange.preview(log = store.log, replacements = overrides, weights = weights)
    } else {
        store.adaptRoutine(routine = routine, mode = mode, overrides = overrides, recovery = recoverySnapshot)
    }

    fun applyRoutine(current: RoutineAdaptation, start: Boolean) {
        if (!store.applyRoutine(current)) {
            applyError = "Couldn’t load this routine for ${current.targetGym.name}. Review your equipment or exclusions and try again."
            return
        }
        if (start) {
            store.start()
            if (store.log.active == null) {
                applyError = store.message ?: "Check the weights for this gym."
                store.message = null
                return
            }
        }
        onApplied?.invoke()
        onDismiss()
    }

    fun showGuide(current: RoutineAdaptation, focus: Exercise? = null) {
        val movementRoutine = MovementRoutine.from(
            lifts = current.plannedLifts,
            split = current.routine.split,
            minutes = current.routine.minutes,
            focus = focus,
            unit = current.targetGym.unit,
            unresolved = current.unconfirmedExercises,
        ) ?: return
        val canStart = gymChange == null && current.readyToStart && store.log.active == null
        actions.openGuide(
            GuideRequest(
                routine = movementRoutine,
                onStartWorkout = if (canStart) {
                    { applyRoutine(current, start = true) }
                } else {
                    null
                },
            ),
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("adapt.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (gymChange == null) routine.name else "Change gym",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.width(64.dp))
            }
            Rule()

            if (adaptation == null) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FitnessCenter,
                            contentDescription = null,
                            tint = Brand.secondary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "No gym selected",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = "Select a gym before loading this routine.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.secondary,
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (gymChange != null) {
                            Text(
                                text = "Use ${gymChange.target.name} today?",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = Brand.text,
                            )
                            Text(
                                text = "Review changes to ${routine.name} before switching. Your saved routines and training rotation stay the same.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                            )
                            GymComparisonCard(
                                change = gymChange,
                                adaptation = adaptation,
                                overrides = overrides,
                                onOverride = { id, replacement ->
                                    overrides = if (replacement == null) overrides - id else overrides + (id to replacement)
                                },
                                onWeightChange = { ex, load -> weights = weights + (ex to load) },
                                onWatch = { target -> showGuide(adaptation, focus = target) },
                                previewSets = { ex -> store.preview(ex)?.sets },
                            )
                        } else {
                            // Header card
                            Panel {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val source = routine.sourceGymName
                                        if (!source.isNullOrEmpty() && source != adaptation.targetGym.name) {
                                            Text(
                                                text = source,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = Brand.secondary,
                                            )
                                            Icon(
                                                imageVector = Icons.Rounded.ArrowForward,
                                                contentDescription = null,
                                                tint = Brand.secondary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                        Text(
                                            text = adaptation.targetGym.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                        )
                                    }
                                    Text(
                                        text = "Original routine stays unchanged.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                        modifier = Modifier.testTag("routineOriginalIntactNote"),
                                    )
                                }
                            }

                            // Export / Copy for Bevel actions
                            RoutineExportActions(
                                routine = routine,
                                adaptation = adaptation,
                                currentGym = store.log.gym,
                            )

                            // Reload mode selector
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                IndexLabel("Reload mode")
                                SegmentedPlateChoice(
                                    options = RoutineReloadMode.entries.map { it to it.label },
                                    selected = mode,
                                    onSelect = { mode = it },
                                    tagPrefix = "adapt.mode",
                                )
                                Text(
                                    text = mode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }

                            SummaryBanner(adaptation = adaptation)

                            // Lifts section
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (adaptation.canApply) {
                                    Row(
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("adapt.preview")
                                            .clickable(role = Role.Button) { showGuide(adaptation) }
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayCircle,
                                            contentDescription = null,
                                            tint = Brand.accent,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = "Preview routine",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                    }
                                }
                                Rule()
                                adaptation.lifts.forEach { lift ->
                                    AdaptedLiftRow(
                                        lift = lift,
                                        adaptation = adaptation,
                                        isGymChange = false,
                                        hasOverride = overrides[lift.original.id] != null,
                                        onOverride = { replacement ->
                                            overrides = if (replacement == null) {
                                                overrides - lift.original.id
                                            } else {
                                                overrides + (lift.original.id to replacement)
                                            }
                                        },
                                        onWeightChange = { ex, load -> weights = weights + (ex to load) },
                                        onWatch = { target -> showGuide(adaptation, focus = target) },
                                    )
                                    Rule()
                                }
                            }
                        }
                    }
                }

                // Bottom actions
                if (gymChange != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brand.canvas),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Rule()
                        Column(
                            modifier = Modifier
                                .widthIn(max = 640.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            MainActionButton(
                                text = "Use ${gymChange.target.name}",
                                enabled = adaptation.canApply && store.log.active == null,
                                onClick = {
                                    if (!store.applyGymChange(gymChange, adaptation)) {
                                        applyError = store.message ?: "The plan changed. Close this preview and try again."
                                        return@MainActionButton
                                    }
                                    onDismiss()
                                    onApplied?.invoke()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("adapt.applyGymChange"),
                            )
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("adapt.keepGym"),
                            ) {
                                Text("Keep ${gymChange.source.name}", color = Brand.accent)
                            }
                        }
                    }
                } else {
                    ActionBar(
                        summary = {
                            if (store.log.active != null) {
                                Text(
                                    text = "Finish your active workout first.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.caution,
                                )
                            } else {
                                val count = adaptation.plannedLifts.size
                                Text(
                                    text = "$count ${if (count == 1) "lift" else "lifts"} · ${routine.minutes} min",
                                    style = MaterialTheme.typography.bodyMedium.tabular,
                                    color = Brand.text,
                                )
                            }
                        },
                        action = {
                            val enabled = adaptation.canApply && store.log.active == null
                            if (adaptation.readyToStart) {
                                if (largeType) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        TextButton(
                                            onClick = { applyRoutine(adaptation, start = false) },
                                            enabled = enabled,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 46.dp)
                                                .testTag("adapt.apply"),
                                        ) {
                                            Text("Load into Today", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                        }
                                        MainActionButton(
                                            text = "Start workout",
                                            enabled = enabled,
                                            onClick = { applyRoutine(adaptation, start = true) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("adapt.start"),
                                        )
                                    }
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(
                                            onClick = { applyRoutine(adaptation, start = false) },
                                            enabled = enabled,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 46.dp)
                                                .testTag("adapt.apply"),
                                        ) {
                                            Text("Load", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                        }
                                        MainActionButton(
                                            text = "Start workout",
                                            enabled = enabled,
                                            onClick = { applyRoutine(adaptation, start = true) },
                                            modifier = Modifier.testTag("adapt.start"),
                                        )
                                    }
                                }
                            } else {
                                MainActionButton(
                                    text = "Load into Today",
                                    enabled = enabled,
                                    onClick = { applyRoutine(adaptation, start = false) },
                                    modifier = Modifier.testTag("adapt.apply"),
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    applyError?.let { error ->
        AlertDialog(
            onDismissRequest = { applyError = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            shape = PlateShape(12.dp),
            title = { Text("Hearth Fit") },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = { applyError = null }) {
                    Text("OK", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

@Composable
private fun RoutineExportActions(
    routine: SavedRoutine,
    adaptation: RoutineAdaptation,
    currentGym: Gym?,
) {
    val actions = LocalAppActions.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val largeType = LocalDensity.current.fontScale > 1.3f
    var copied by remember { mutableStateOf(false) }

    fun buildDocument() = if (adaptation.plannedLifts.isNotEmpty()) {
        WorkoutExportFormatter.format(
            plan = WorkoutPlan(
                gym = adaptation.targetGym,
                split = adaptation.routine.split,
                minutes = adaptation.routine.minutes,
                lifts = adaptation.plannedLifts,
            ),
            title = routine.name,
            unresolved = adaptation.unconfirmedExercises,
        )
    } else {
        WorkoutExportFormatter.format(routine = routine, gym = currentGym)
    }

    val copyShape = remember { PlateShape(7.dp) }
    val copyBtn: @Composable (Modifier) -> Unit = { mod ->
        Row(
            modifier = mod
                .defaultMinSize(minHeight = 44.dp)
                .clip(copyShape)
                .background(if (copied) Brand.success else Brand.accent, copyShape)
                .testTag("copyForBevel")
                .clickable(role = Role.Button) {
                    val doc = buildDocument()
                    clipboard.setText(AnnotatedString(doc.plainText))
                    copied = true
                    scope.launch {
                        delay(2000)
                        copied = false
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = null,
                tint = Brand.onAccent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (copied) "Copied" else "Copy for Bevel",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.onAccent,
            )
        }
    }

    val shareBtn: @Composable (Modifier) -> Unit = { mod ->
        Row(
            modifier = mod
                .defaultMinSize(minHeight = 44.dp)
                .clip(copyShape)
                .background(Brand.raised, copyShape)
                .border(0.8.dp, Brand.separator, copyShape)
                .testTag("shareRoutineText")
                .clickable(role = Role.Button) {
                    val doc = buildDocument()
                    actions.shareText(doc.title, doc.plainText)
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = null,
                tint = Brand.text,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Share",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
        }
    }

    if (largeType) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyBtn(Modifier.fillMaxWidth())
            shareBtn(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyBtn(Modifier.weight(1f))
            shareBtn(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SummaryBanner(adaptation: RoutineAdaptation) {
    val icon = when {
        !adaptation.canApply -> Icons.Rounded.Warning
        adaptation.hasChanges -> Icons.Rounded.Autorenew
        else -> Icons.Rounded.CheckCircle
    }
    val tint = when {
        !adaptation.canApply -> Brand.danger
        adaptation.hasChanges -> Brand.accent
        else -> Brand.success
    }
    val shape = remember { PlateShape(7.dp) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brand.surface, shape)
            .border(0.7.dp, Brand.separator, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("routineAdaptSummary"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = adaptation.summary,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
    }
}

@Composable
private fun GymComparisonCard(
    change: GymChange,
    adaptation: RoutineAdaptation,
    overrides: Map<UUID, Exercise>,
    onOverride: (UUID, Exercise?) -> Unit,
    onWeightChange: (Exercise, Double) -> Unit,
    onWatch: (Exercise) -> Unit,
    previewSets: (Exercise) -> List<SetTarget>?,
) {
    val single = change.original.lifts.size == 1 && adaptation.lifts.size == 1
    val restoring = !change.original.hasSameLineup(change.draft)

    Panel(padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (single) {
                val current = change.original.lifts.first()
                IndexLabel("Current · ${change.source.name}")
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MovementThumbnail(
                        exercise = current.exercise,
                        modifier = Modifier
                            .size(width = 54.dp, height = 45.dp)
                            .clip(PlateShape(6.dp)),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = current.exercise.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = formatAdaptedSetSummary(
                                sets = previewSets(current.exercise) ?: current.sets,
                                exercise = current.exercise,
                                topLoad = current.topLoad,
                                gym = change.source,
                            ),
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                        )
                    }
                }
            } else if (!restoring || adaptation.hasChanges) {
                SummaryBanner(adaptation = adaptation)
            }

            Rule()
            IndexLabel(
                text = if (restoring) "Original lineup · ${change.target.name}" else "Proposed · ${change.target.name}",
                tint = Brand.accent,
            )

            adaptation.lifts.forEachIndexed { index, lift ->
                if (index > 0) Rule()
                AdaptedLiftRow(
                    lift = lift,
                    adaptation = adaptation,
                    isGymChange = true,
                    hasOverride = overrides[lift.original.id] != null,
                    onOverride = { replacement -> onOverride(lift.original.id, replacement) },
                    onWeightChange = onWeightChange,
                    onWatch = onWatch,
                )
            }

            if (adaptation.canApply) {
                val timing = WorkoutTiming(adaptation.plannedLifts, change.draft.minutes)
                Rule()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Estimated time",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.text,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "${timing.estimatedMinutes} min",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = if (timing.estimatedMinutes > change.draft.minutes) Brand.caution else Brand.text,
                    )
                }
            }
        }
    }
}

@Composable
private fun AdaptedLiftRow(
    lift: AdaptedLift,
    adaptation: RoutineAdaptation,
    isGymChange: Boolean,
    hasOverride: Boolean,
    onOverride: (Exercise?) -> Unit,
    onWeightChange: (Exercise, Double) -> Unit,
    onWatch: (Exercise) -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val group = (lift.exercise ?: lift.original.exercise).muscle.group
    val tint = if (lift.exercise == null) Brand.secondary else Brand.color(group)
    var showSwapMenu by remember(lift.original.id) { mutableStateOf(false) }

    val titleString = when (val change = lift.change) {
        is AdaptationChange.Substituted -> if (isGymChange) {
            change.replacement.title
        } else {
            "${lift.original.exercise.title} → ${change.replacement.title}"
        }
        is AdaptationChange.Omitted -> "${lift.original.exercise.title} · Skipped"
        AdaptationChange.Kept, is AdaptationChange.KeptWeightUpdated -> lift.original.exercise.title
    }

    val controls: @Composable () -> Unit = {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            lift.exercise?.let { target ->
                WatchExerciseButton(
                    exercise = target,
                    compact = true,
                    onClick = { onWatch(target) },
                )
            }
            if (lift.alternatives.isNotEmpty() || hasOverride) {
                Box {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("adapt.swap.${lift.original.exercise.rawValue}")
                            .semantics {
                                contentDescription = "Swap ${lift.original.exercise.title}"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { showSwapMenu = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = showSwapMenu,
                        onDismissRequest = { showSwapMenu = false },
                        containerColor = Brand.surface,
                    ) {
                        if (hasOverride) {
                            DropdownMenuItem(
                                text = { Text("Reset to automatic", color = Brand.accent) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Undo,
                                        contentDescription = null,
                                        tint = Brand.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    showSwapMenu = false
                                    onOverride(null)
                                },
                            )
                            HorizontalDivider(color = Brand.separator)
                        }
                        lift.alternatives.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${option.title} · ${option.equipmentLabel}",
                                        color = Brand.text,
                                    )
                                },
                                onClick = {
                                    showSwapMenu = false
                                    onOverride(option)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .testTag("adaptedLift.${lift.original.exercise.rawValue}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val mainContent: @Composable (Modifier) -> Unit = { mod ->
            Column(
                modifier = mod,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isGymChange && adaptation.lifts.size > 1 && lift.change is AdaptationChange.Substituted) {
                    Text(
                        text = "In place of ${lift.original.exercise.title}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val targetExercise = lift.exercise
                    if (isGymChange && targetExercise != null) {
                        MovementThumbnail(
                            exercise = targetExercise,
                            modifier = Modifier
                                .size(width = 54.dp, height = 45.dp)
                                .clip(PlateShape(6.dp)),
                        )
                    }
                    if (lift.original.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = Brand.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = titleString,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (lift.exercise == null) Brand.secondary else Brand.text,
                    )
                }
                lift.exercise?.let { target ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatAdaptedSetSummary(
                                sets = lift.sets,
                                exercise = target,
                                topLoad = lift.topLoad,
                                gym = adaptation.targetGym,
                            ),
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                        )
                        if (lift.needsWeightReview) {
                            Text(
                                text = "Review weight",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.caution,
                            )
                        }
                    }
                    if (!isGymChange) {
                        Text(
                            text = target.equipmentLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }

        if (largeType) {
            mainContent(Modifier.fillMaxWidth())
            controls()
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                mainContent(Modifier.weight(1f))
                controls()
            }
        }

        if (isGymChange) {
            val target = lift.exercise
            val top = lift.topLoad
            val range = target?.let { adaptation.targetGym.range(it) }
            if (target != null && top != null && range != null) {
                val index = range.indexAtOrBelow(top)
                val unit = adaptation.targetGym.unit.rawValue
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gymWeight.${target.rawValue}"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (target.perHand) "Top weight per hand" else "Top weight",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        Text(
                            text = "${top.loadLabel} $unit",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold).tabular,
                            color = Brand.text,
                        )
                    }
                    StepperIconButton(
                        icon = Icons.Rounded.Remove,
                        contentDescription = "Decrease ${target.title} weight",
                        enabled = index > 0,
                        onClick = { onWeightChange(target, range.load((index - 1).coerceAtLeast(0))) },
                    )
                    StepperIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "Increase ${target.title} weight",
                        enabled = index < range.lastIndex,
                        onClick = { onWeightChange(target, range.load((index + 1).coerceAtMost(range.lastIndex))) },
                    )
                }
            }
        }

        lift.change.reason?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = reasonColorFor(lift.change),
                modifier = Modifier.testTag("adaptReason.${lift.original.exercise.rawValue}"),
            )
        }
    }
}

@Composable
private fun reasonColorFor(change: AdaptationChange): Color = when (change) {
    is AdaptationChange.Omitted -> Brand.danger
    is AdaptationChange.Substituted -> Brand.caution
    is AdaptationChange.KeptWeightUpdated -> Brand.accent
    AdaptationChange.Kept -> Brand.secondary
}

private fun formatAdaptedSetSummary(
    sets: List<SetTarget>,
    exercise: Exercise,
    topLoad: Double?,
    gym: Gym,
): String {
    val working = sets.filterNot { it.isWarmup }
    val warmups = sets.size - working.size
    val repsList = working.map { it.reps }
    val repsText = if (repsList.isNotEmpty() && repsList.all { it == repsList.first() }) {
        "${working.size} × ${repsList.first()}"
    } else {
        repsList.joinToString(", ") + " reps"
    }
    val structureText = if (warmups > 0) {
        "$warmups warm-up${if (warmups == 1) "" else "s"} + $repsText"
    } else {
        repsText
    }
    if (topLoad == null) return structureText
    if (exercise.offersAddedWeight || (exercise.allowsAddedWeight && topLoad > 1e-7)) {
        return "$structureText · ${exercise.loadDisplay(topLoad, gym.unit)}"
    }
    val unit = gym.unit.rawValue + if (exercise.perHand) " each" else ""
    val workLoads = working.map { it.load }
    val firstLoad = workLoads.firstOrNull()
    if (firstLoad != null && workLoads.size > 1 && !workLoads.all { abs(it - firstLoad) < 1e-6 }) {
        return "$structureText · ${workLoads.joinToString(", ") { it.loadLabel }} $unit"
    }
    return "$structureText · ${topLoad.loadLabel} $unit"
}

private val RoutineAdaptation.unconfirmedExercises: Set<Exercise>
    get() = lifts.mapNotNull { lift ->
        val exercise = lift.exercise ?: return@mapNotNull null
        if (lift.needsWeightReview || (targetGym.range(exercise) != null && lift.topLoad == null)) {
            exercise
        } else {
            null
        }
    }.toSet()

private val RoutineAdaptation.readyToStart: Boolean
    get() = canApply && unconfirmedExercises.isEmpty()

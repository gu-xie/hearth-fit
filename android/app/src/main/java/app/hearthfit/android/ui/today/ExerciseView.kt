package app.hearthfit.android.ui.today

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.RatingControls
import app.hearthfit.android.ui.components.SetDiagram
import app.hearthfit.android.ui.components.displayLabel
import app.hearthfit.android.ui.motion.ActiveMovement
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.setup.StrengthProfileLink
import app.hearthfit.android.ui.setup.displayDescription
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.ExerciseTier
import app.hearthfit.core.Gym
import app.hearthfit.core.LoadRange
import app.hearthfit.core.LoadingScheme
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.Preference
import app.hearthfit.core.StrengthAnalytics
import app.hearthfit.core.TrainingError
import app.hearthfit.core.TrainingLog
import app.hearthfit.core.WeightSuggestion
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.graphemeCount
import app.hearthfit.core.loadLabel
import app.hearthfit.core.tier
import java.text.DecimalFormatSymbols
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

fun String.parseNumberOrNull(): Double? {
    val decimalSep = DecimalFormatSymbols.getInstance().decimalSeparator.toString()
    val normalized = trim().replace(decimalSep, ".")
    if (normalized.isEmpty()) return null
    if (!normalized.all { it in '0'..'9' || it == '.' }) return null
    val amount = normalized.toDoubleOrNull() ?: return null
    return if (amount.isFinite()) amount else null
}

@Composable
fun WeightSetupView(
    gym: Gym,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f

    var edits by remember { mutableStateOf<Map<Exercise, String>>(emptyMap()) }
    var swaps by remember { mutableStateOf<Map<Exercise, Exercise>>(emptyMap()) }

    val draft = remember(store.exercises, swaps) { store.exercises.map { swaps[it] ?: it } }
    val lifts = remember(draft, gym) { draft.filter { gym.range(it) != null } }

    fun initial(lift: Exercise): String =
        (store.loads[lift] ?: store.suggestions[lift]?.load)?.loadLabel ?: ""

    val values: Map<Exercise, Double> = remember(lifts, edits, store.loads, store.suggestions, gym) {
        buildMap {
            for (lift in lifts) {
                val range = gym.range(lift) ?: continue
                val amount = (edits[lift] ?: initial(lift)).parseNumberOrNull()
                if (amount != null && range.contains(amount)) {
                    put(lift, amount)
                }
            }
        }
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
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("weights.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                if (!largeType) {
                    Text(
                        text = "Top weights",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        val chosen = values
                        for (exercise in store.exercises) {
                            swaps[exercise]?.let { replacement ->
                                store.replace(exercise, replacement)
                            }
                        }
                        store.useWeights(chosen)
                        onDismiss()
                    },
                    enabled = values.size == lifts.size,
                    modifier = Modifier.testTag("weights.apply"),
                ) {
                    Text(
                        text = "Apply",
                        color = if (values.size == lifts.size) Brand.accent else Brand.secondary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Rule()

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
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Panel(padding = 12.dp) {
                            StrengthProfileLink()
                        }
                        Text(
                            text = "Check each top weight. Start lighter or swap a lift if you’re unsure. You can edit every set.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    if (swaps.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            IndexLabel("Swaps for today")
                            Panel(padding = 14.dp) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val swappedItems = store.exercises.mapNotNull { lift ->
                                        swaps[lift]?.let { lift to it }
                                    }
                                    swappedItems.forEachIndexed { idx, (lift, alternative) ->
                                        if (idx > 0) Rule()
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${lift.title} → ${alternative.title}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = Brand.text,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(
                                                onClick = { swaps = swaps - lift },
                                                modifier = Modifier.testTag("undoWeightSwap.${lift.rawValue}"),
                                            ) {
                                                Text("Undo", color = Brand.accent)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    lifts.forEach { lift ->
                        val range = gym.range(lift) ?: return@forEach
                        val initVal = initial(lift)
                        val currentText = edits[lift] ?: initVal
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = lift.title,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        WatchExerciseButton(
                                            exercise = lift,
                                            compact = true,
                                            onClick = { actions.openExerciseGuide(lift) },
                                        )
                                    }
                                    val suggestion = store.suggestions[lift]
                                    if (suggestion != null && store.loads[lift] == null) {
                                        SuggestionDetail(suggestion = suggestion, lift = lift)
                                    } else {
                                        Text(
                                            text = if (store.isReplay) "From this journal entry" else "Chosen for today",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                    }
                                }

                                WeightInput(
                                    input = currentText,
                                    onInputChange = { edits = edits + (lift to it) },
                                    range = range,
                                    unit = gym.unit,
                                    exercise = lift,
                                )

                                val confirmedValue = values[lift]
                                if (confirmedValue != null && lift.heavy) {
                                    RampPreview(exercise = lift, gym = gym, top = confirmedValue)
                                }

                                val editedStr = edits[lift]
                                if (editedStr != null && editedStr != initVal && initVal.isNotEmpty()) {
                                    TextButton(
                                        onClick = { edits = edits - lift },
                                        modifier = Modifier.testTag("restoreWeight.${lift.rawValue}"),
                                    ) {
                                        Text("Restore $initVal ${gym.unit.rawValue}", color = Brand.accent)
                                    }
                                }

                                if (confirmedValue == null) {
                                    val replacement = store.planner?.weightReviewReplacement(lift, draft)
                                    if (replacement != null) {
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("weightSwap.${lift.rawValue}")
                                                .clickable(role = Role.Button) {
                                                    swaps = swaps + (lift to replacement)
                                                }
                                                .padding(vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.SwapHoriz,
                                                contentDescription = null,
                                                tint = Brand.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "Swap for ${replacement.title.lowercase()}",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.accent,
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
}

@Composable
fun SuggestionDetail(
    suggestion: WeightSuggestion,
    lift: Exercise,
    modifier: Modifier = Modifier,
) {
    val dateFmt = remember {
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
            .withZone(ZoneId.systemDefault())
    }
    val source = when (val b = suggestion.basis) {
        is WeightSuggestion.Basis.History ->
            "${dateFmt.format(b.date)} · ${b.reference.displayDescription(lift.perHand)}"
        is WeightSuggestion.Basis.Reference ->
            "Familiar set · ${b.reference.displayDescription(lift.perHand)}"
        is WeightSuggestion.Basis.Related ->
            "From ${b.exercise.title.lowercase()} · ${b.reference.displayDescription(b.exercise.perHand)}"
        WeightSuggestion.Basis.Profile ->
            "Estimate from your strength profile"
        WeightSuggestion.Basis.Starter ->
            "Starter estimate"
    }

    val reason = remember(suggestion) {
        if (suggestion.load == null) {
            "Below this gym’s minimum. Swap the lift or choose a weight yourself."
        } else {
            val details = mutableListOf<String>()
            when (suggestion.change) {
                WeightSuggestion.Change.progress ->
                    details.add("One step up after two full sessions with reps to spare.")
                WeightSuggestion.Change.missedReps ->
                    details.add("Lighter to allow for the target reps.")
                WeightSuggestion.Change.highEffort ->
                    details.add("Lighter after a set with no reps left.")
                WeightSuggestion.Change.returning ->
                    details.add("Lighter after eight weeks away.")
                WeightSuggestion.Change.repeatLoad -> {
                    val step = suggestion.cappedStep
                    val load = suggestion.load
                    if (step != null && load != null && load > 0.0) {
                        val pct = String.format(Locale.US, "%.1f%%", (step / load - 1.0) * 100.0)
                        details.add(
                            "Two sessions qualified. The next step is ${step.loadLabel}, a $pct increase. The planner caps increases at 10%.",
                        )
                    }
                }
            }
            if (suggestion.light) details.add("Reduced for a light day.")
            if (suggestion.roundedDown) details.add("Rounded down to fit this gym.")
            details.joinToString(" ")
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = source,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium).tabular,
            color = Brand.accent,
            modifier = Modifier.testTag("source.${lift.rawValue}"),
        )
        if (reason.isNotEmpty()) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = if (suggestion.load == null) Brand.caution else Brand.secondary,
            )
        }
    }
}

@Composable
fun ExerciseView(
    gym: Gym,
    startInSwaps: Boolean = false,
    exercise: Exercise,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val fontScale = LocalDensity.current.fontScale

    var showingSwaps by remember(exercise) { mutableStateOf(startInSwaps) }
    var edited by remember(exercise) { mutableStateOf<String?>(null) }
    var preferenceNote by remember(exercise) { mutableStateOf("") }
    var loadedNote by remember(exercise) { mutableStateOf(false) }

    LaunchedEffect(exercise) {
        if (!loadedNote) {
            preferenceNote = store.log.preferenceNotes?.get(exercise) ?: ""
            loadedNote = true
        }
    }

    val initial = (store.loads[exercise] ?: store.suggestions[exercise]?.load)?.loadLabel ?: ""
    val currentScheme = store.log.loadingScheme(exercise)
    val replacements = store.planner?.replacements(exercise, store.exercises) ?: emptyList()
    val groupTint = Brand.color(exercise.muscle.group)

    val currentAmount: Double? = remember(edited, initial, gym, exercise) {
        val range = gym.range(exercise) ?: return@remember null
        val amount = (edited ?: initial).parseNumberOrNull() ?: return@remember null
        if (range.contains(amount)) amount else null
    }

    val showsRamp = currentAmount != null && (
        exercise.heavy ||
            currentScheme != LoadingScheme.straight ||
            (store.preview(exercise)?.warmups ?: 0) > 0
        )

    val bodyweightSummary: String? = remember(gym, exercise, store.loads, store.log.loadingSchemes, store.split) {
        if (gym.range(exercise) != null) return@remember null
        val plan = store.preview(exercise) ?: return@remember null
        val first = plan.sets.firstOrNull() ?: return@remember null
        val repList = plan.sets.filterNot { it.isWarmup }.map { it.reps }
        if (repList.all { it == first.reps }) {
            "${plan.workingSets} sets of ${first.reps} reps"
        } else {
            "${repList.joinToString(", ")} reps"
        }
    }

    val historyEntries = remember(store.log.history, exercise) {
        store.log.history
            .asSequence()
            .filter { it.finishedAt != null }
            .mapNotNull { session ->
                val work = session.workingSets.filter { it.exercise == exercise }
                if (work.isEmpty()) null else session to work
            }
            .take(5)
            .toList()
    }

    var pendingPlayback by remember(exercise) { mutableStateOf<MovementPlaybackState?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showingSwaps) {
                    IconButton(
                        onClick = { showingSwaps = false },
                        modifier = Modifier.testTag("exercise.swapBack"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Brand.text,
                        )
                    }
                    Text(
                        text = "Replace for today",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.width(48.dp))
                } else {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("exercise.close"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = Brand.text,
                        )
                    }
                    Text(
                        text = exercise.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { showingSwaps = true },
                        modifier = Modifier.testTag("exercise.swap"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Swap", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Rule()

            if (showingSwaps) {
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
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Alternatives to ${exercise.title.lowercase()} at ${gym.name}. Your exercise preferences stay the same.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.secondary,
                        )
                        Panel(padding = 14.dp, cut = 10.dp) {
                            if (replacements.isEmpty()) {
                                Text(
                                    text = "No other movement in this group fits your equipment and preferences.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            } else {
                                Column {
                                    replacements.forEachIndexed { index, replacement ->
                                        if (index > 0) Rule()
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WatchExerciseButton(
                                                exercise = replacement,
                                                onClick = { actions.openExerciseGuide(replacement) },
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("replace.${replacement.rawValue}")
                                                    .clickable(role = Role.Button) {
                                                        store.replace(exercise, replacement)
                                                        onDismiss()
                                                    },
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    Text(
                                                        text = replacement.title,
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = Brand.text,
                                                    )
                                                    Text(
                                                        text = replacement.equipmentLabel,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = Brand.secondary,
                                                    )
                                                }
                                                Icon(
                                                    imageVector = Icons.Rounded.SwapHoriz,
                                                    contentDescription = null,
                                                    tint = Brand.accent,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val heroStage: @Composable (Boolean) -> Unit = { wide ->
                    ActiveMovement(
                        exercise = exercise,
                        covered = actions.guideVisible,
                        syncedPlayback = pendingPlayback,
                        onConsumeSyncedPlayback = { pendingPlayback = null },
                        maxStageWidth = if (wide) 460.dp else 640.dp,
                        expandIdentifier = "previewExercise",
                        onDisappearState = { state ->
                            if (!actions.guideVisible) pendingPlayback = state
                        },
                        onExpand = { playback ->
                            actions.openGuide(
                                GuideRequest(
                                    routine = store.movementRoutine(focus = exercise) ?: MovementRoutine(exercise),
                                    initialPlayback = playback,
                                    onPlaybackChange = { returned ->
                                        if (returned.exercise == exercise) pendingPlayback = returned
                                    },
                                ),
                            )
                        },
                    )
                }

                val metadataChips: @Composable () -> Unit = {
                    WrapRow(spacing = 8.dp, lineSpacing = 8.dp) {
                        MetadataChip(
                            title = exercise.muscle.rawValue,
                            icon = Icons.Rounded.FitnessCenter,
                            tint = groupTint,
                        )
                        MetadataChip(
                            title = exercise.tier.rawValue,
                            icon = Icons.Rounded.BarChart,
                            tint = Brand.accent,
                            tag = "exerciseTierBadge",
                        )
                        MetadataChip(
                            title = exercise.equipmentLabel,
                            icon = Icons.Rounded.FitnessCenter,
                            tint = Brand.secondary,
                        )
                    }
                }

                val weightAndSchemeCard: @Composable (Boolean) -> Unit = { includeDiagram ->
                    WeightAndSchemeCard(
                        gym = gym,
                        exercise = exercise,
                        edited = edited,
                        initial = initial,
                        onEditedChange = { edited = it },
                        currentAmount = currentAmount,
                        showsRamp = showsRamp,
                        bodyweightSummary = bodyweightSummary,
                        currentScheme = currentScheme,
                        includeDiagram = includeDiagram,
                        onUseWeight = { amount ->
                            store.useWeights(mapOf(exercise to amount))
                            onDismiss()
                        },
                    )
                }

                val historyCard: @Composable () -> Unit = {
                    ExerciseHistoryCard(
                        exercise = exercise,
                        entries = historyEntries,
                    )
                }

                val preferenceCard: @Composable () -> Unit = {
                    ExercisePreferenceCard(
                        exercise = exercise,
                        note = preferenceNote,
                        onNoteChange = { preferenceNote = it },
                        onSave = onDismiss,
                    )
                }

                val removeCard: @Composable () -> Unit = {
                    if (exercise in store.exercises && store.exercises.size > 1) {
                        val shape = PlateShape(10.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(shape)
                                .background(Brand.surface, shape)
                                .testTag("exercise.remove")
                                .clickable(role = Role.Button) {
                                    if (store.removeDraftExercise(exercise)) {
                                        onDismiss()
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = Brand.danger,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Remove from today’s workout",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.danger,
                            )
                        }
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val wide = maxWidth >= 580.dp && fontScale <= 1.3f
                    if (wide) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 1040.dp)
                                .fillMaxSize()
                                .padding(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(0.47f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState())
                                    .padding(top = 12.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                heroStage(wide)
                                metadataChips()
                                if (currentAmount != null && showsRamp) {
                                    Panel(padding = 14.dp, cut = 10.dp) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            IndexLabel("Planned sets", tint = groupTint)
                                            RampPreview(exercise = exercise, gym = gym, top = currentAmount)
                                        }
                                    }
                                } else if (bodyweightSummary != null) {
                                    Panel(padding = 14.dp, cut = 10.dp) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            IndexLabel("Plan", tint = groupTint)
                                            Text(
                                                text = bodyweightSummary,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                                color = Brand.text,
                                            )
                                        }
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .weight(0.53f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState())
                                    .padding(top = 12.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                weightAndSchemeCard(false)
                                historyCard()
                                preferenceCard()
                                removeCard()
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 640.dp)
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 18.dp, vertical = 12.dp)
                                .padding(bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            heroStage(wide)
                            metadataChips()
                            weightAndSchemeCard(true)
                            historyCard()
                            preferenceCard()
                            removeCard()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataChip(
    title: String,
    icon: ImageVector,
    tint: Color,
    tag: String? = null,
) {
    val shape = remember { PlateShape(5.dp) }
    Row(
        modifier = Modifier
            .clip(shape)
            .background(Brand.surface, shape)
            .border(0.9.dp, tint.copy(alpha = 0.45f), shape)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
    }
}

@Composable
private fun WeightAndSchemeCard(
    gym: Gym,
    exercise: Exercise,
    edited: String?,
    initial: String,
    onEditedChange: (String) -> Unit,
    currentAmount: Double?,
    showsRamp: Boolean,
    bodyweightSummary: String?,
    currentScheme: LoadingScheme,
    includeDiagram: Boolean,
    onUseWeight: (Double) -> Unit,
) {
    val store = LocalWorkoutStore.current
    val range = gym.range(exercise)
    var showSchemeMenu by remember { mutableStateOf(false) }

    Panel(padding = 14.dp, cut = 10.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (range != null) {
                IndexLabel("Today’s weight & sets", tint = Brand.accent)
                val suggestion = store.suggestions[exercise]
                if (suggestion != null && store.loads[exercise] == null) {
                    SuggestionDetail(suggestion = suggestion, lift = exercise)
                }
                WeightInput(
                    input = edited ?: initial,
                    onInputChange = onEditedChange,
                    range = range,
                    unit = gym.unit,
                    exercise = exercise,
                )
                if (includeDiagram && currentAmount != null && showsRamp) {
                    Rule()
                    RampPreview(exercise = exercise, gym = gym, top = currentAmount)
                }
                if (currentAmount != null) {
                    MainActionButton(
                        text = "Use ${currentAmount.loadLabel} ${gym.unit.rawValue}",
                        onClick = { onUseWeight(currentAmount) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("exercise.useWeight"),
                    )
                }
                Rule()
            } else {
                if (includeDiagram && bodyweightSummary != null) {
                    IndexLabel("Today’s plan", tint = Brand.accent)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Plan",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.text,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = bodyweightSummary,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                            color = Brand.secondary,
                        )
                    }
                    Rule()
                }
                if (exercise.offersAddedWeight || (store.loads[exercise] ?: 0.0) > 1e-7) {
                    AddedWeightControls(gym = gym, exercise = exercise)
                    Rule()
                }
            }

            // Loading scheme override
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FitRowOrColumn(
                    horizontalSpacing = 10.dp,
                    verticalSpacing = 6.dp,
                    leading = {
                        Text(
                            text = "Loading scheme",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = Brand.text,
                        )
                    },
                    trailing = {
                        Box {
                            val pillShape = PlateShape(6.dp)
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clip(pillShape)
                                    .background(Brand.raised, pillShape)
                                    .testTag("exercise.loadingScheme")
                                    .clickable(role = Role.DropdownList) { showSchemeMenu = true }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = currentScheme.label,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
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
                                expanded = showSchemeMenu,
                                onDismissRequest = { showSchemeMenu = false },
                                containerColor = Brand.surface,
                            ) {
                                LoadingScheme.entries.forEach { scheme ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = scheme.label,
                                                color = if (scheme == currentScheme) Brand.accent else Brand.text,
                                                fontWeight = if (scheme == currentScheme) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            showSchemeMenu = false
                                            store.setLoadingScheme(scheme, exercise)
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
                Text(
                    text = currentScheme.summary + "." + if (exercise.heavy) {
                        " Heavy compounds always keep ascending warm-up ramps."
                    } else {
                        ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun AddedWeightControls(
    gym: Gym,
    exercise: Exercise,
) {
    val store = LocalWorkoutStore.current
    val currentLoad = store.loads[exercise] ?: 0.0
    val step = gym.addedWeightStep

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IndexLabel("Added weight · Optional", tint = Brand.accent)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = exercise.loadDisplay(currentLoad, gym.unit),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
                modifier = Modifier
                    .weight(1f)
                    .testTag("exerciseAddedWeight"),
            )
            StepperIconButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "Decrease added weight",
                enabled = currentLoad > 1e-7,
                onClick = {
                    val next = max(0.0, (round(currentLoad / step) - 1.0) * step)
                    store.useWeights(mapOf(exercise to next))
                },
                modifier = Modifier.testTag("decreaseAddedWeight"),
            )
            StepperIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "Increase added weight",
                enabled = currentLoad + step <= gym.addedWeightMaximum + 1e-7,
                onClick = {
                    val next = min(gym.addedWeightMaximum, (round(currentLoad / step) + 1.0) * step)
                    store.useWeights(mapOf(exercise to next))
                },
                modifier = Modifier.testTag("increaseAddedWeight"),
            )
        }
        val suggestion = store.suggestions[exercise]
        val suggestedLoad = suggestion?.load
        if (suggestion != null && suggestedLoad != null && suggestedLoad > 0.0) {
            SuggestionDetail(suggestion = suggestion, lift = exercise)
            if (abs(currentLoad - suggestedLoad) > 1e-6) {
                TextButton(
                    onClick = { store.useWeights(mapOf(exercise to suggestedLoad)) },
                    modifier = Modifier.testTag("acceptAddedWeightSuggestion"),
                ) {
                    Text(
                        text = "Use ${exercise.loadDisplay(suggestedLoad, gym.unit)}",
                        color = Brand.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        Text(
            text = "Bodyweight workouts start immediately without setting added weight.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun ExerciseHistoryCard(
    exercise: Exercise,
    entries: List<Pair<app.hearthfit.core.TrainingSession, List<app.hearthfit.core.LoggedSet>>>,
) {
    val dateFmt = remember {
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
            .withZone(ZoneId.systemDefault())
    }

    Panel(padding = 14.dp, cut = 10.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("exercise.history"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
                IndexLabel("Recent history")
            }

            if (entries.isEmpty()) {
                Text(
                    text = "No logged sets for ${exercise.title.lowercase()} yet. Your sets and top estimates appear here after you train.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            } else {
                entries.forEachIndexed { index, (session, sets) ->
                    if (index > 0) Rule()
                    val unit = session.plan.gym.unit
                    val bestSet = sets.maxWithOrNull(
                        compareBy<app.hearthfit.core.LoggedSet> { it.actual.load }.thenBy { it.actual.reps },
                    )
                    val bestOneRM = bestSet?.let {
                        if (it.actual.load > 0.0) StrengthAnalytics.estimatedOneRM(it.actual.load, it.actual.reps) else null
                    }
                    val setLine = sets.joinToString(" · ") { set ->
                        if (set.actual.load > 0.0) {
                            "${set.actual.load.loadLabel}×${set.actual.reps}"
                        } else {
                            "${set.actual.reps} reps"
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${dateFmt.format(session.startedAt)} · ${session.plan.gym.name}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                                modifier = Modifier.weight(1f),
                            )
                            if (bestOneRM != null && bestOneRM > 0.0) {
                                Text(
                                    text = "e1RM ${bestOneRM.loadLabel} ${unit.rawValue}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium).tabular,
                                    color = Brand.accent,
                                )
                            }
                        }
                        Text(
                            text = if (sets.any { it.actual.load > 0.0 }) "$setLine (${unit.rawValue})" else setLine,
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExercisePreferenceCard(
    exercise: Exercise,
    note: String,
    onNoteChange: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val current = store.log.preferences[exercise] ?: Preference.neutral
    val original = store.log.preferenceNotes?.get(exercise) ?: ""
    val noteTooLong = note.graphemeCount() > TrainingLog.noteLimit
    val fieldShape = remember { PlateShape(7.dp) }

    fun save(preference: Preference) {
        if (noteTooLong) return
        if (store.setPreference(preference, exercise, note = note, keepOrder = true)) {
            onSave()
        }
    }

    Panel(modifier = modifier, padding = 14.dp, cut = 10.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IndexLabel("Preference · ${current.displayLabel}", tint = Brand.secondary)
            RatingControls(
                exercise = exercise,
                current = current,
                labeled = true,
                onChange = { if (!noteTooLong) save(it) },
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .clip(fieldShape)
                    .background(Brand.raised, fieldShape)
                    .border(0.7.dp, Brand.separator, fieldShape)
                    .padding(horizontal = 11.dp, vertical = 9.dp),
            ) {
                if (note.isEmpty()) {
                    Text(
                        text = "Note (optional)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.secondary,
                    )
                }
                BasicTextField(
                    value = note,
                    onValueChange = onNoteChange,
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Brand.text),
                    cursorBrush = SolidColor(Brand.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("exercise.preferenceNote"),
                )
            }
            if (noteTooLong) {
                Text(
                    text = TrainingError.noteTooLong.errorDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.danger,
                )
            } else if (note != original) {
                TextButton(
                    onClick = { save(current) },
                    modifier = Modifier.testTag("exercise.saveNote"),
                ) {
                    Text("Save note", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(
                text = if (current == Preference.excluded) {
                    "Excluded from all new plans. Tap Exclude again to restore."
                } else {
                    "Tap again to clear. Exclude keeps it out of future plans."
                },
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
fun ExercisePreferenceSection(
    exercise: Exercise,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val original = store.log.preferenceNotes?.get(exercise) ?: ""
    var note by remember(exercise, original) { mutableStateOf(original) }

    ExercisePreferenceCard(
        exercise = exercise,
        note = note,
        onNoteChange = { note = it },
        onSave = onSave,
        modifier = modifier,
    )
}

@Composable
private fun RampPreview(
    exercise: Exercise,
    gym: Gym,
    top: Double,
) {
    val store = LocalWorkoutStore.current
    val lift = store.preview(exercise, top) ?: return
    val scheme = store.log.loadingScheme(exercise)
    val workingLoads = lift.sets.filterNot { it.isWarmup }.map { it.load }
    val showShortfall = (exercise.tier == ExerciseTier.heavyCompound && lift.warmups < 3) ||
        (scheme == LoadingScheme.rampPyramid && workingLoads.toSet().size < 2) ||
        (scheme == LoadingScheme.topSetBackOff && workingLoads.toSet().size < 2)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        SetDiagram(
            sets = lift.sets,
            unit = gym.unit,
            tint = Brand.color(exercise.muscle.group),
            exercise = exercise,
        )
        if (showShortfall) {
            Text(
                text = "There aren’t enough lower weights for a full ramp. Some loads repeat so you stay within your limit.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
fun WeightInput(
    input: String,
    onInputChange: (String) -> Unit,
    range: LoadRange,
    unit: WeightUnit,
    exercise: Exercise,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.25f

    fun shift(offset: Int) {
        val value = input.parseNumberOrNull()
        if (value == null) {
            onInputChange(range.minimum.loadLabel)
            return
        }
        val index = range.indexAtOrBelow(value)
        val delta = if (value < range.minimum || (offset < 0 && !range.contains(value))) 0 else offset
        val targetIndex = (index + delta).coerceIn(0, range.lastIndex)
        onInputChange(range.load(targetIndex).loadLabel)
    }

    val parsed = input.parseNumberOrNull()
    val invalid = input.isNotEmpty() && (parsed == null || !range.contains(parsed))

    val weightHint = remember(exercise, input, parsed, range, unit) {
        if (Equipment.barbell !in exercise.gear) {
            range.summary(unit)
        } else if (parsed == null || range.contains(parsed)) {
            val available = range.available
            if (available != null && available.size > 10) {
                "${range.shortSummary(unit)} · ${available.size} weights"
            } else {
                range.summary(unit)
            }
        } else {
            val index = range.indexAtOrBelow(parsed)
            val lower = range.load(index)
            if (parsed < lower || index == range.lastIndex) {
                "Try ${lower.loadLabel} ${unit.rawValue} with this bar."
            } else {
                "Try ${lower.loadLabel} or ${range.load(index + 1).loadLabel} ${unit.rawValue} with this bar."
            }
        }
    }

    val fieldShape = remember { PlateShape(7.dp) }
    val textStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = 21.sp,
        fontWeight = FontWeight.SemiBold,
        color = Brand.text,
    ).tabular

    val inputRow: @Composable (Modifier) -> Unit = { mod ->
        Row(
            modifier = mod
                .defaultMinSize(minHeight = 46.dp)
                .clip(fieldShape)
                .background(Brand.raised, fieldShape)
                .border(0.8.dp, if (invalid) Brand.danger else Brand.separator, fieldShape)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (input.isEmpty()) {
                    Text("Weight", style = textStyle.copy(color = Brand.secondary))
                }
                BasicTextField(
                    value = input,
                    onValueChange = onInputChange,
                    singleLine = true,
                    textStyle = textStyle,
                    cursorBrush = SolidColor(Brand.accent),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("exercise.weight.${exercise.rawValue}")
                        .semantics { contentDescription = "Weight in ${unit.rawValue}" },
                )
            }
            if (input.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("clearWeight.${exercise.rawValue}")
                        .semantics {
                            contentDescription = "Clear weight for ${exercise.title}"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { onInputChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                text = unit.rawValue + if (exercise.perHand) " each" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )
        }
    }

    val steppers: @Composable () -> Unit = {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.testTag("weightStepper.${exercise.rawValue}"),
        ) {
            StepperIconButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "Decrease weight",
                enabled = true,
                onClick = { shift(-1) },
            )
            StepperIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "Increase weight",
                enabled = true,
                onClick = { shift(1) },
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (largeType) {
            inputRow(Modifier.fillMaxWidth())
            steppers()
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                inputRow(Modifier.weight(1f))
                steppers()
            }
        }
        Text(
            text = weightHint,
            style = MaterialTheme.typography.bodySmall,
            color = if (invalid) Brand.danger else Brand.secondary,
        )
    }
}

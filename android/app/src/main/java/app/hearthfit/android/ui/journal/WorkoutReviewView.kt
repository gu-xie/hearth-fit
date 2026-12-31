package app.hearthfit.android.ui.journal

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pool
import androidx.compose.material.icons.rounded.Rowing
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.SportsGymnastics
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.Muscle
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingMethod
import app.hearthfit.core.TrainingRotation
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.graphemeCount
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlin.math.min

val TrainingRotation.reason: String
    get() = "You marked ${completed.shortTitle} in Journal. Your plan suggests ${next.shortTitle} next."

fun formatDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 60.0) return "<1 min"
    val minutes = min(1e12, seconds / 60.0).toLong()
    if (minutes < 60L) return "$minutes min"
    return if (minutes % 60L == 0L) {
        "${minutes / 60L} hr"
    } else {
        "${minutes / 60L}h ${minutes % 60L}m"
    }
}

fun HealthWorkout.Activity.activityIcon(): ImageVector = when (this) {
    HealthWorkout.Activity.run -> Icons.AutoMirrored.Rounded.DirectionsRun
    HealthWorkout.Activity.walk -> Icons.AutoMirrored.Rounded.DirectionsWalk
    HealthWorkout.Activity.ride -> Icons.AutoMirrored.Rounded.DirectionsBike
    HealthWorkout.Activity.swim -> Icons.Rounded.Pool
    HealthWorkout.Activity.row -> Icons.Rounded.Rowing
    HealthWorkout.Activity.legs -> Icons.Rounded.Stairs
    HealthWorkout.Activity.upper -> Icons.Rounded.AccessibilityNew
    HealthWorkout.Activity.mixed -> Icons.Rounded.SportsGymnastics
    HealthWorkout.Activity.strength -> Icons.Rounded.FitnessCenter
    HealthWorkout.Activity.core -> Icons.Rounded.SelfImprovement
    HealthWorkout.Activity.other -> Icons.Rounded.SelfImprovement
}

/**
 * Capture the original destination when opening the editor. A refresh can
 * remove a matched Health workout while a local session is still on screen.
 */
sealed class JournalSelection {
    data class Session(val id: UUID) : JournalSelection()
    data class Imported(val id: UUID) : JournalSelection()

    val isImported: Boolean
        get() = this is Imported
}

@Composable
fun WorkoutReviewView(
    target: JournalSelection,
    review: WorkoutReview?,
    defaultMuscles: List<Muscle>,
    modifier: Modifier = Modifier,
    prefill: WorkoutReview? = null,
    autoRating: app.hearthfit.core.WorkoutAutoRating? = null,
    isCardio: Boolean = false,
    onOpenEditor: ((JournalSelection, WorkoutReview?, List<Muscle>, WorkoutReview?) -> Unit)? = null,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    var editingTarget by remember { mutableStateOf<JournalSelection?>(null) }

    LaunchedEffect(target) {
        editingTarget = null
    }

    fun matches(source: TrainingRotation.Source): Boolean = when {
        target is JournalSelection.Session && source is TrainingRotation.Source.Local -> target.id == source.id
        target is JournalSelection.Imported && source is TrainingRotation.Source.Imported -> target.id == source.id
        else -> false
    }

    val rowTitle = when {
        review != null && autoRating != null -> "Edited · Edit"
        review != null -> "Edit workout review"
        else -> "Auto-rated · Edit"
    }

    Panel(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("review.open")
                    .clickable(role = Role.Button) {
                        if (onOpenEditor != null) {
                            onOpenEditor(target, review, defaultMuscles, prefill)
                        } else {
                            editingTarget = target
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.EditNote,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = rowTitle,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (review != null) {
                ReviewSummary(
                    review = review,
                    modifier = Modifier
                        .testTag("review.summary")
                        .semantics(mergeDescendants = true) {},
                )
                val rotation = store.rotation(store.log.method)
                if (rotation != null && matches(rotation.source)) {
                    Row(
                        modifier = Modifier.testTag("review.nextDay"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Up next in your plan · ${rotation.next.rawValue}",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = Brand.accent,
                        )
                    }
                }
            } else if (autoRating != null) {
                Text(
                    text = autoRating.summaryLine,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.text,
                    modifier = Modifier.testTag("review.autoSummary"),
                )
                if (!isCardio) {
                    Text(
                        text = "Tap Edit to adjust focus, effort, or soreness.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            } else if (!isCardio) {
                Text(
                    text = "Tap Edit to adjust focus, effort, or soreness.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }

    val openTarget = editingTarget
    if (openTarget != null) {
        WorkoutReviewEditorSheet(
            target = openTarget,
            review = review,
            defaultMuscles = defaultMuscles,
            prefill = prefill,
            isCardio = isCardio,
            onDismiss = { editingTarget = null },
        )
    }
}

@Composable
fun ReviewSummary(
    review: WorkoutReview,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        val title = listOfNotNull(
            review.focusTitle,
            review.effort?.let { "Effort $it/10" },
        ).joinToString(" · ")
        if (title.isNotEmpty()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
            )
        }
        FeelingLine(review = review, feeling = WorkoutReview.Feeling.sore, color = Brand.caution)
        FeelingLine(review = review, feeling = WorkoutReview.Feeling.fine, color = Brand.success)
        if (review.notes.isNotEmpty()) {
            if (compact) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.StickyNote2,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Notes added",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            } else {
                Text(
                    text = review.notes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.text,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun FeelingLine(
    review: WorkoutReview,
    feeling: WorkoutReview.Feeling,
    color: Color,
) {
    val names = Muscle.entries.filter { review.feelings[it] == feeling }.map { it.rawValue }
    if (names.isNotEmpty()) {
        Text(
            text = "${feeling.rawValue} · ${names.joinToString(", ")}",
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = color,
        )
    }
}

@Composable
fun SetupStrengthReview(
    workout: HealthWorkout,
    method: TrainingMethod,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val formatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .testTag("setup.classifyStrength")
            .clickable(role = Role.Button) { editing = true }
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Latest strength workout",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = "${formatter.format(workout.startedAt)} · ${workout.source}",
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
            imageVector = Icons.Outlined.EditNote,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(22.dp),
        )
    }

    if (editing) {
        WorkoutReviewEditorSheet(
            target = JournalSelection.Imported(workout.id),
            review = workout.review,
            defaultMuscles = emptyList(),
            setupMethod = method,
            onDismiss = { editing = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutReviewEditorSheet(
    target: JournalSelection,
    review: WorkoutReview?,
    defaultMuscles: List<Muscle>,
    setupMethod: TrainingMethod? = null,
    prefill: WorkoutReview? = null,
    isCardio: Boolean = false,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f
    val haptics = LocalHapticFeedback.current

    val initialDraft = remember(target, review, prefill) {
        review ?: prefill ?: WorkoutReview()
    }
    val prefilled = review == null && prefill != null && !prefill.isEmpty

    var draft by remember(initialDraft) { mutableStateOf(initialDraft) }
    var custom by remember(initialDraft) { mutableStateOf(initialDraft.customMuscles.isNotEmpty()) }
    var showAll by remember(initialDraft) { mutableStateOf(false) }
    var showCardioSoreness by remember(initialDraft, isCardio) {
        mutableStateOf(!isCardio || initialDraft.feelings.isNotEmpty())
    }
    var saveIssue by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val hasUnsavedEdits = draft != initialDraft
    val invalid = !draft.isValid || (draft.isEmpty && review == null)

    fun attemptDismiss() {
        if (hasUnsavedEdits) {
            confirmDiscard = true
        } else {
            onDismiss()
        }
    }

    fun save() {
        if (invalid) return
        val cleaned = draft.copy(notes = draft.notes.trim())
        val value = if (cleaned.isEmpty) null else cleaned
        val saved = when (target) {
            is JournalSelection.Session -> store.reviewSession(target.id, value)
            is JournalSelection.Imported -> store.health.reviewWorkout(target.id, value, store)
        }
        if (saved) {
            onDismiss()
        } else {
            saveIssue = store.message
                ?: (if (target.isImported) store.health.reviewIssue else null)
                ?: "Your edits are still here. Try saving again."
            store.message = null
        }
    }

    val focusColumns = when {
        fontScale > 1.4f -> 1
        fontScale > 1.15f -> 2
        else -> 3
    }
    val effortColumns = if (largeType) 3 else 5

    Dialog(
        onDismissRequest = { attemptDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        DialogPrivacyHost {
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
                            text = "Review workout",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = { attemptDismiss() },
                            modifier = Modifier.testTag("review.cancel"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Cancel",
                                tint = Brand.text,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { save() },
                            enabled = !invalid,
                            modifier = Modifier
                                .alpha(if (invalid) 0.4f else 1f)
                                .testTag("review.save"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Save",
                                tint = Brand.accent,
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
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (review != null && draft.isEmpty) {
                    Text(
                        text = "Save to remove this review. Your workout stays in Journal.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Brand.caution,
                    )
                }

                // Focus section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("What did you train?")
                    if (prefilled) {
                        Text(
                            text = "Pre-filled from your tracked workout. Adjust anything as needed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.accent,
                            modifier = Modifier.testTag("review.prefilledNote"),
                        )
                    }
                    if (target.isImported &&
                        store.log.health?.useForRecovery == true &&
                        (setupMethod ?: store.log.method) != TrainingMethod.fullBody
                    ) {
                        Text(
                            text = "Your latest training day guides the next workout on Today. You can always pick another day.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    val splits = listOf(Split.push, Split.pull, Split.legs, Split.upper, Split.lower, Split.full)
                    ChoiceGrid(items = splits, columns = focusColumns) { split ->
                        val isSelected = draft.split == split
                        ReviewChoiceButton(
                            title = split.rawValue,
                            selected = isSelected,
                            onClick = {
                                draft = draft.copy(
                                    split = if (isSelected) null else split,
                                    customMuscles = emptySet(),
                                )
                                custom = false
                            },
                            modifier = Modifier.testTag("review.focus.${split.rawValue}"),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("review.focus.custom")
                            .semantics(mergeDescendants = true) {
                                selected = custom
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) {
                                draft = if (custom) {
                                    draft.copy(customMuscles = emptySet())
                                } else {
                                    draft.copy(customMuscles = draft.muscles.toSet(), split = null)
                                }
                                custom = !custom
                            },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (custom) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                            contentDescription = null,
                            tint = if (custom) Brand.accent else Brand.secondary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Choose specific muscles",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (custom) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    if (custom) {
                        Text(
                            text = "Select any muscles you trained. Tap again to remove one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        ChoiceGrid(items = Muscle.entries, columns = focusColumns) { muscle ->
                            val isSelected = muscle in draft.customMuscles
                            ReviewChoiceButton(
                                title = muscle.rawValue,
                                selected = isSelected,
                                onClick = {
                                    val updated = if (isSelected) {
                                        draft.customMuscles - muscle
                                    } else {
                                        draft.customMuscles + muscle
                                    }
                                    draft = draft.copy(customMuscles = updated)
                                },
                                modifier = Modifier.testTag("review.muscle.${muscle.rawValue}"),
                            )
                        }
                    }
                }

                Rule()

                // Effort section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("Overall effort")
                    Text(
                        text = "1 is easy. 10 is all out. Tap again to clear.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                    ChoiceGrid(items = (1..10).toList(), columns = effortColumns) { score ->
                        val isSelected = draft.effort == score
                        ReviewChoiceButton(
                            title = score.toString(),
                            selected = isSelected,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                draft = draft.copy(effort = if (isSelected) null else score)
                            },
                            modifier = Modifier
                                .testTag("review.effort.$score")
                                .semantics { contentDescription = "$score out of 10" },
                        )
                    }
                }

                Rule()

                // Muscle feelings section
                val trained = draft.muscles.ifEmpty { defaultMuscles }
                val visibleMuscles = if (trained.isEmpty() || showAll) {
                    Muscle.entries
                } else {
                    Muscle.entries.filter { muscle ->
                        muscle in trained ||
                            draft.feelings[muscle] != null ||
                            (muscle == Muscle.core && !target.isImported && Muscle.core in defaultMuscles)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isCardio && !showCardioSoreness) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("review.cardioSorenessToggle")
                                .clickable(role = Role.Button) { showCardioSoreness = true },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Muscle soreness (optional)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        SectionHeading("How do your muscles feel?")
                        Text(
                            text = if (target.isImported && store.log.health?.useForRecovery != true) {
                                "Use for recovery is off. Your answers stay in Journal."
                            } else {
                                "Auto uses the estimate. Fine removes this workout’s fatigue for that muscle. Sore flags it for recovery."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        visibleMuscles.forEach { muscle ->
                            MuscleFeelingRow(
                                muscle = muscle,
                                current = draft.feelings[muscle],
                                stackLayout = largeType,
                                onSelect = { value ->
                                    val updated = draft.feelings.toMutableMap()
                                    if (value == null) updated.remove(muscle) else updated[muscle] = value
                                    draft = draft.copy(feelings = updated)
                                },
                            )
                        }
                        if (visibleMuscles.size < Muscle.entries.size) {
                            TextButton(
                                onClick = { showAll = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("review.showAll"),
                            ) {
                                Text("Show all muscles", color = Brand.accent)
                            }
                        }
                    }
                }

                Rule()

                // Notes section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("What did you do?")
                    OutlinedTextField(
                        value = draft.notes,
                        onValueChange = { draft = draft.copy(notes = it) },
                        placeholder = {
                            Text(
                                text = "Exercises, sets or other notes",
                                color = Brand.secondary,
                            )
                        },
                        minLines = 2,
                        maxLines = 7,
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
                            .testTag("review.notes"),
                    )
                    Text(
                        text = "${draft.notes.graphemeCount()} of ${WorkoutReview.noteLimit} characters",
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = if (draft.notes.graphemeCount() > WorkoutReview.noteLimit) Brand.danger else Brand.secondary,
                    )
                }

                Text(
                    text = if (target.isImported) {
                        "This review stays on this device. It’s excluded from exports and never changes Health Connect."
                    } else {
                        "This review is part of your training log. It keeps your recorded sets and training schedule intact."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )

                if (review != null) {
                    TextButton(
                        onClick = {
                            draft = WorkoutReview()
                            custom = false
                            showAll = false
                        },
                        enabled = !draft.isEmpty,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("review.clear"),
                    ) {
                        Text(
                            text = "Clear review",
                            color = if (draft.isEmpty) Brand.control else Brand.danger,
                        )
                    }
                }
            }
        }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = Brand.surface,
            title = { Text("Discard changes?", color = Brand.text) },
            text = { Text("Your review edits haven’t been saved yet.", color = Brand.secondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        onDismiss()
                    },
                ) {
                    Text("Discard", color = Brand.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text("Keep editing", color = Brand.accent)
                }
            },
        )
    }

    val issue = saveIssue
    if (issue != null) {
        AlertDialog(
            onDismissRequest = { saveIssue = null },
            containerColor = Brand.surface,
            title = { Text("Couldn’t save this review", color = Brand.text) },
            text = { Text(issue, color = Brand.secondary) },
            confirmButton = {
                TextButton(onClick = { saveIssue = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun <T> ChoiceGrid(
    items: List<T>,
    columns: Int,
    itemContent: @Composable (T) -> Unit,
) {
    val rows = items.chunked(columns.coerceAtLeast(1))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { item ->
                    Box(modifier = Modifier.weight(1f)) {
                        itemContent(item)
                    }
                }
                repeat(columns - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MuscleFeelingRow(
    muscle: Muscle,
    current: WorkoutReview.Feeling?,
    stackLayout: Boolean,
    onSelect: (WorkoutReview.Feeling?) -> Unit,
) {
    val buttons: @Composable () -> Unit = {
        Row(
            modifier = if (stackLayout) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(0.56f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(null, WorkoutReview.Feeling.fine, WorkoutReview.Feeling.sore).forEach { value ->
                val isSelected = current == value
                val label = value?.rawValue ?: "Auto"
                ReviewChoiceButton(
                    title = label,
                    selected = isSelected,
                    neutral = value == null,
                    onClick = { onSelect(if (isSelected) null else value) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("review.feeling.${muscle.rawValue}.${label.lowercase()}")
                        .semantics { contentDescription = "${muscle.rawValue}, $label" },
                )
            }
        }
    }

    if (stackLayout) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = muscle.rawValue,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
            )
            buttons()
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = muscle.rawValue,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
                modifier = Modifier.weight(1f),
            )
            buttons()
        }
    }
}

@Composable
private fun ReviewChoiceButton(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    neutral: Boolean = false,
) {
    val shape = remember { PlateShape(cut = 6.dp) }
    val fill = if (neutral) Brand.raised else Brand.accent
    val borderColor = if (neutral) Brand.control else Brand.accent
    val textColor = if (selected && !neutral) Brand.onAccent else Brand.text

    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clip(shape)
            .background(if (selected) fill else Brand.surface, shape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) borderColor else Brand.separator,
                shape = shape,
            )
            .semantics {
                this.selected = selected
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = textColor,
            textAlign = TextAlign.Center,
        )
    }
}

package app.hearthfit.android.ui.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.RatingControls
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.TrainingPage
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.Muscle
import app.hearthfit.core.Preference
import app.hearthfit.core.RoutineReloadMode
import app.hearthfit.core.SavedRoutine
import app.hearthfit.core.graphemeCount
import app.hearthfit.core.takeGraphemes
import app.hearthfit.core.Split
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.elapsed
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private sealed class SummaryReviewTarget {
    data class LocalSession(val id: UUID) : SummaryReviewTarget()
    data class ImportedHealth(val id: UUID) : SummaryReviewTarget()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutSummarySheet(session: TrainingSession) {
    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val liveConfigured by liveAccess.configuredFlow.collectAsState()
    val largeType = LocalDensity.current.fontScale > 1.3f

    var exporting by remember { mutableStateOf(false) }
    var savingRoutine by remember { mutableStateOf(false) }
    var feelDismissed by remember(session.id) { mutableStateOf(false) }
    var editingReviewTarget by remember { mutableStateOf<Pair<SummaryReviewTarget, WorkoutReview?>?>(null) }

    val current = store.log.history.firstOrNull { it.id == session.id } ?: session

    val performedExercises = remember(current) {
        current.plan.lifts
            .filter { lift -> current.workingSets.any { it.exercise == lift.exercise } }
            .map { it.exercise }
    }

    val reviewMuscles = remember(current, performedExercises) {
        val source = performedExercises.ifEmpty {
            current.plan.lifts
                .filter { lift -> current.completed.any { it.exercise == lift.exercise } }
                .map { it.exercise }
        }
        source.map { it.muscle }.distinct()
    }

    val dateFormatter = remember {
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).withZone(ZoneId.systemDefault())
    }
    val headerSubtitle = remember(current) {
        "${dateFormatter.format(current.startedAt)} · ${formatWorkoutDuration(current.elapsed)}"
    }

    val linkedWorkout = store.healthMatches.linked[current.id]
    val activeLinkedReview = if (current.review == null) linkedWorkout?.review else null

    val saveRoutineButton: @Composable () -> Unit = {
        if (performedExercises.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("saveSummaryRoutine")
                    .clickable(role = Role.Button) { savingRoutine = true },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.BookmarkBorder,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Save routine",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TrainingPage(
            modifier = Modifier.weight(1f),
            spacing = 12.dp,
            usesColumns = false,
        ) {
            // Status row: Workout saved + Live Coach + Share
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = Brand.success,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Workout saved",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.success,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (liveConfigured && store.log.strengthProfile?.age != StrengthProfile.AgeBand.under18) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("summary.liveCoach")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Open Live Coach recap"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) {
                                actions.openLiveCoach(LiveCoachRequest(recapSplit = current.plan.split))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("shareSummary")
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Share workout"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { exporting = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = null,
                        tint = Brand.text,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            // Title & gym/date/duration subtitle
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = current.plan.split.rawValue,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.8).sp,
                    ),
                    color = Brand.text,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${current.plan.gym.name} · $headerSubtitle",
                    style = MaterialTheme.typography.bodyMedium.tabular,
                    color = Brand.secondary,
                )
            }

            // Session Recap or Warm-ups saved card
            if (current.workingSets.isNotEmpty()) {
                SessionRecapCard(
                    session = current,
                    recap = store.recap(current),
                )
            } else {
                Panel {
                    IndexLabel("Warm-up sets saved", tint = Brand.accent)
                    Spacer(modifier = Modifier.height(6.dp))
                    val setWord = if (current.completed.size == 1) "set" else "sets"
                    Text(
                        text = "You logged ${current.completed.size} warm-up $setWord in ${current.plan.gym.name}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.secondary,
                    )
                }
            }

            // Workout review & Save routine
            val currentReview = current.review
            when {
                activeLinkedReview != null && linkedWorkout != null -> {
                    SummaryReviewCard(
                        review = activeLinkedReview,
                        onEdit = {
                            editingReviewTarget = SummaryReviewTarget.ImportedHealth(linkedWorkout.id) to activeLinkedReview
                        },
                    )
                    saveRoutineButton()
                }

                currentReview != null -> {
                    SummaryReviewCard(
                        review = currentReview,
                        onEdit = {
                            editingReviewTarget = SummaryReviewTarget.LocalSession(current.id) to currentReview
                        },
                    )
                    saveRoutineButton()
                }

                else -> {
                    val autoRating = remember(current) { app.hearthfit.core.WorkoutAutoRater.rate(current) }
                    if (!feelDismissed && current.completed.isNotEmpty()) {
                        val feelShape = remember { PlateShape(cut = 6.dp) }
                        Panel(modifier = Modifier.testTag("summary.feelRow")) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "How did it feel?",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "Auto ${autoRating.effort}/10",
                                        style = MaterialTheme.typography.bodySmall.tabular,
                                        color = Brand.secondary,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    app.hearthfit.core.SessionFeelAdjustment.entries.forEach { choice ->
                                        val isNeutral = choice == app.hearthfit.core.SessionFeelAdjustment.asRated
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 44.dp)
                                                .clip(feelShape)
                                                .background(if (isNeutral) Brand.accent else Brand.surface, feelShape)
                                                .border(1.dp, if (isNeutral) Brand.accent else Brand.separator, feelShape)
                                                .testTag("summary.feel.${choice.name}")
                                                .clickable(role = Role.Button) {
                                                    val updated = app.hearthfit.core.WorkoutAutoRater
                                                        .reviewForFeelAdjustment(choice, current)
                                                    if (updated != null) {
                                                        store.reviewSession(current.id, updated)
                                                    }
                                                    feelDismissed = true
                                                }
                                                .padding(horizontal = 6.dp, vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = choice.label,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (isNeutral) Brand.onAccent else Brand.text,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val rateButton: @Composable () -> Unit = {
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("review.open")
                                .clickable(role = Role.Button) {
                                    editingReviewTarget = SummaryReviewTarget.LocalSession(current.id) to null
                                },
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Auto-rated · Edit",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                            )
                        }
                    }

                    if (largeType) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            rateButton()
                            saveRoutineButton()
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            rateButton()
                            Spacer(modifier = Modifier.weight(1f))
                            saveRoutineButton()
                        }
                    }
                }
            }

            // Rate lifts panel
            val loggedLifts = remember(current) {
                current.plan.lifts.filter { lift -> current.completed.any { it.exercise == lift.exercise } }
            }
            if (loggedLifts.isNotEmpty()) {
                Panel {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading("Rate lifts")
                        Text(
                            text = "Rate lifts for future workouts. Tap again to clear.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        loggedLifts.forEach { lift ->
                            val workCount = current.workingSets.count { it.exercise == lift.exercise }
                            val countLabel = if (workCount > 0) {
                                "$workCount ${if (workCount == 1) "work set" else "work sets"} logged"
                            } else {
                                val total = current.completed.count { it.exercise == lift.exercise }
                                "$total warm-up ${if (total == 1) "set" else "sets"} logged"
                            }
                            Rule()
                            val info: @Composable (Modifier) -> Unit = { mod ->
                                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = lift.exercise.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                    Text(
                                        text = countLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                            val ratings: @Composable () -> Unit = {
                                RatingControls(
                                    exercise = lift.exercise,
                                    current = store.log.preferences[lift.exercise] ?: Preference.neutral,
                                ) { preference ->
                                    store.setPreference(preference, lift.exercise, keepOrder = true)
                                }
                            }
                            if (largeType) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    info(Modifier.fillMaxWidth())
                                    ratings()
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    info(Modifier.weight(1f))
                                    ratings()
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pinned Done button
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brand.canvas),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth(),
            ) {
                Rule()
                MainActionButton(
                    text = "Done · ${store.nextDay.shortTitle} is next",
                    onClick = { store.dismissCompletedSummary() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("summary.done"),
                )
            }
        }
    }

    // Share / Export sheet
    if (exporting) {
        ModalBottomSheet(
            onDismissRequest = { exporting = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SectionHeading("Share workout")
                WorkoutExportActions(session = current)
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(role = Role.Button) { exporting = false },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            }
        }
    }

    // Inline Save Routine sheet
    if (savingRoutine) {
        ModalBottomSheet(
            onDismissRequest = { savingRoutine = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            InlineSaveRoutineSheet(
                initialName = "${current.plan.split.shortTitle} routine",
                lifts = performedExercises,
                onCancel = { savingRoutine = false },
                onSave = { name, pinned, mode ->
                    if (store.saveSessionAsRoutine(current, name = name, pinned = pinned, defaultMode = mode)) {
                        savingRoutine = false
                    }
                },
            )
        }
    }

    // Inline Workout Review editor sheet
    val activeReviewEdit = editingReviewTarget
    if (activeReviewEdit != null) {
        ModalBottomSheet(
            onDismissRequest = { editingReviewTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            InlineWorkoutReviewEditor(
                target = activeReviewEdit.first,
                existingReview = activeReviewEdit.second,
                prefill = if (activeReviewEdit.second == null) WorkoutReview.prefill(current) else null,
                defaultMuscles = reviewMuscles,
                onDismiss = { editingReviewTarget = null },
            )
        }
    }
}

@Composable
private fun SummaryReviewCard(
    review: WorkoutReview,
    onEdit: () -> Unit,
) {
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("review.open")
                    .clickable(role = Role.Button, onClick = onEdit),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Edit workout review",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            val titleParts = listOfNotNull(
                review.focusTitle,
                review.effort?.let { "Effort $it/10" },
            )
            if (titleParts.isNotEmpty()) {
                Text(
                    text = titleParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.text,
                )
            }
            val soreMuscles = Muscle.entries.filter { review.feelings[it] == WorkoutReview.Feeling.sore }
            if (soreMuscles.isNotEmpty()) {
                Text(
                    text = "Sore · ${soreMuscles.joinToString(", ") { it.rawValue }}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.caution,
                )
            }
            val fineMuscles = Muscle.entries.filter { review.feelings[it] == WorkoutReview.Feeling.fine }
            if (fineMuscles.isNotEmpty()) {
                Text(
                    text = "Fine · ${fineMuscles.joinToString(", ") { it.rawValue }}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.success,
                )
            }
            if (review.notes.isNotEmpty()) {
                Text(
                    text = review.notes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.text,
                )
            }
        }
    }
}

@Composable
private fun InlineSaveRoutineSheet(
    initialName: String,
    lifts: List<Exercise>,
    onCancel: () -> Unit,
    onSave: (name: String, pinned: Set<Exercise>, mode: RoutineReloadMode) -> Unit,
) {
    var name by remember { mutableStateOf(initialName.takeGraphemes(SavedRoutine.nameLimit)) }
    var pinned by remember { mutableStateOf<Set<Exercise>>(emptySet()) }
    var defaultMode by remember { mutableStateOf(RoutineReloadMode.adapt) }

    val trimmed = name.trim()
    val canSave = trimmed.graphemeCount() in 1..SavedRoutine.nameLimit && lifts.isNotEmpty()
    val chipShape = remember { PlateShape(cut = 6.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Save routine",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                modifier = Modifier.semantics { heading() },
            )

            Panel {
                IndexLabel("Name")
                Spacer(modifier = Modifier.height(6.dp))
                BasicTextField(
                    value = name,
                    onValueChange = { raw ->
                        name = raw.replace("\n", "").takeGraphemes(SavedRoutine.nameLimit)
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Medium,
                        color = Brand.text,
                    ),
                    cursorBrush = SolidColor(Brand.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 40.dp)
                        .testTag("routineNameField"),
                )
            }
            Text(
                text = "Saved routines stay local and are never overwritten when you adapt them to another gym.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("When reusing")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RoutineReloadMode.entries.forEach { mode ->
                        val active = defaultMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(chipShape)
                                .background(if (active) Brand.accent else Brand.surface, chipShape)
                                .border(0.9.dp, if (active) Brand.accent else Brand.separator, chipShape)
                                .clickable(role = Role.Button) { defaultMode = mode }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (active) Brand.onAccent else Brand.text,
                            )
                        }
                    }
                }
                Text(
                    text = defaultMode.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                IndexLabel("Pin priority lifts")
                Panel {
                    lifts.forEachIndexed { idx, exercise ->
                        if (idx > 0) Rule(modifier = Modifier.padding(vertical = 6.dp))
                        val isPinned = exercise in pinned
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("routinePin.${exercise.rawValue}"),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = exercise.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "${exercise.muscle.rawValue} · ${exercise.equipmentLabel}",
                                    style = MaterialTheme.typography.bodySmall,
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

        ActionBar(
            summary = {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 46.dp)
                        .testTag("routineSaveCancel")
                        .clickable(role = Role.Button, onClick = onCancel),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            },
            action = {
                MainActionButton(
                    text = "Save",
                    enabled = canSave,
                    onClick = { onSave(trimmed, pinned, defaultMode) },
                    modifier = Modifier.testTag("routineSaveConfirm"),
                )
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InlineWorkoutReviewEditor(
    target: SummaryReviewTarget,
    existingReview: WorkoutReview?,
    prefill: WorkoutReview?,
    defaultMuscles: List<Muscle>,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val haptics = LocalHapticFeedback.current
    val startDraft = remember(target, existingReview, prefill) {
        existingReview ?: prefill ?: WorkoutReview()
    }
    var draft by remember(target, existingReview) { mutableStateOf(startDraft) }
    var custom by remember(target, existingReview) { mutableStateOf(startDraft.customMuscles.isNotEmpty()) }
    var showAllMuscles by remember(target, existingReview) { mutableStateOf(false) }
    var saveIssue by remember { mutableStateOf<String?>(null) }

    val prefilled = existingReview == null && prefill != null && !prefill.isEmpty
    val invalid = !draft.isValid || (draft.isEmpty && existingReview == null)
    val isImported = target is SummaryReviewTarget.ImportedHealth

    fun save() {
        if (invalid) return
        val cleaned = draft.copy(notes = draft.notes.trim())
        val review = if (cleaned.isEmpty) null else cleaned
        val saved = when (target) {
            is SummaryReviewTarget.LocalSession -> store.reviewSession(target.id, review)
            is SummaryReviewTarget.ImportedHealth -> store.health.reviewWorkout(target.id, review, store)
        }
        if (saved) {
            onDismiss()
        } else {
            saveIssue = store.message
                ?: (if (isImported) store.health.reviewIssue else null)
                ?: "Your edits are still here. Try saving again."
            store.message = null
        }
    }

    val chipShape = remember { PlateShape(cut = 6.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Review workout",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                modifier = Modifier.semantics { heading() },
            )

            if (existingReview != null && draft.isEmpty) {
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
                val reviewSplits = listOf(Split.push, Split.pull, Split.legs, Split.upper, Split.lower, Split.full)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    reviewSplits.forEach { split ->
                        val isSelected = draft.split == split
                        ReviewChoiceChip(
                            title = split.rawValue,
                            selected = isSelected,
                            tag = "review.focus.${split.rawValue}",
                            onClick = {
                                draft = draft.copy(
                                    split = if (isSelected) null else split,
                                    customMuscles = emptySet(),
                                )
                                custom = false
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("review.focus.custom")
                        .clickable(role = Role.Button) {
                            if (custom) {
                                draft = draft.copy(customMuscles = emptySet())
                            } else {
                                draft = draft.copy(customMuscles = draft.muscles.toSet(), split = null)
                            }
                            custom = !custom
                        },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (custom) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Choose specific muscles",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (custom) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Muscle.entries.forEach { muscle ->
                            val isSelected = muscle in draft.customMuscles
                            ReviewChoiceChip(
                                title = muscle.rawValue,
                                selected = isSelected,
                                tag = "review.muscle.${muscle.rawValue}",
                                onClick = {
                                    val next = if (isSelected) {
                                        draft.customMuscles - muscle
                                    } else {
                                        draft.customMuscles + muscle
                                    }
                                    draft = draft.copy(customMuscles = next)
                                },
                            )
                        }
                    }
                }
            }

            Rule()

            // Effort 1-10
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeading("Overall effort")
                Text(
                    text = "1 is easy. 10 is all out. Tap again to clear.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
                for (row in listOf(1..5, 6..10)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { score ->
                            val isSelected = draft.effort == score
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clip(chipShape)
                                    .background(if (isSelected) Brand.accent else Brand.surface, chipShape)
                                    .border(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) Brand.accent else Brand.separator,
                                        shape = chipShape,
                                    )
                                    .testTag("review.effort.$score")
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = "$score out of 10"
                                        selected = isSelected
                                        role = Role.Button
                                    }
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        draft = draft.copy(effort = if (isSelected) null else score)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = score.toString(),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                    color = if (isSelected) Brand.onAccent else Brand.text,
                                )
                            }
                        }
                    }
                }
            }

            Rule()

            // Muscle feelings
            val trained = draft.muscles.ifEmpty { defaultMuscles }
            val visibleMuscles = if (trained.isEmpty() || showAllMuscles) {
                Muscle.entries
            } else {
                Muscle.entries.filter {
                    it in trained || draft.feelings[it] != null || (it == Muscle.core && !isImported && Muscle.core in defaultMuscles)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeading("How do your muscles feel?")
                Text(
                    text = if (isImported && store.log.health?.useForRecovery != true) {
                        "Use for recovery is off. Your answers stay in Journal."
                    } else {
                        "Auto uses the estimate. Fine removes this workout’s fatigue for that muscle. Sore flags it for recovery."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
                visibleMuscles.forEach { muscle ->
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
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(null, WorkoutReview.Feeling.fine, WorkoutReview.Feeling.sore).forEach { value ->
                                val isSelected = draft.feelings[muscle] == value
                                val label = value?.rawValue ?: "Auto"
                                val neutral = value == null
                                val fill = if (neutral) Brand.raised else Brand.accent
                                val borderColor = if (neutral) Brand.control else Brand.accent
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 54.dp, minHeight = 40.dp)
                                        .clip(chipShape)
                                        .background(if (isSelected) fill else Brand.surface, chipShape)
                                        .border(
                                            width = if (isSelected) 2.dp else 1.dp,
                                            color = if (isSelected) borderColor else Brand.separator,
                                            shape = chipShape,
                                        )
                                        .testTag("review.feeling.${muscle.rawValue}.${label.lowercase(Locale.ROOT)}")
                                        .clickable(role = Role.Button) {
                                            val updated = draft.feelings.toMutableMap()
                                            if (isSelected || value == null) {
                                                updated.remove(muscle)
                                            } else {
                                                updated[muscle] = value
                                            }
                                            draft = draft.copy(feelings = updated)
                                        }
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isSelected && !neutral) Brand.onAccent else Brand.text,
                                    )
                                }
                            }
                        }
                    }
                }
                if (visibleMuscles.size < Muscle.entries.size) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("review.showAll")
                            .clickable(role = Role.Button) { showAllMuscles = true },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = "Show all muscles",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
            }

            Rule()

            // Notes
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeading("What did you do?")
                Panel {
                    BasicTextField(
                        value = draft.notes,
                        onValueChange = { draft = draft.copy(notes = it) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Brand.text),
                        cursorBrush = SolidColor(Brand.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 64.dp)
                            .testTag("review.notes"),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.TopStart) {
                                if (draft.notes.isEmpty()) {
                                    Text(
                                        text = "Exercises, sets or other notes",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.secondary,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
                Text(
                    text = "${draft.notes.graphemeCount()} of ${WorkoutReview.noteLimit} characters",
                    style = MaterialTheme.typography.labelSmall.tabular,
                    color = if (draft.notes.graphemeCount() > WorkoutReview.noteLimit) Brand.danger else Brand.secondary,
                )
            }

            Text(
                text = if (isImported) {
                    "This review stays on this device. It’s excluded from exports and never changes Health Connect."
                } else {
                    "This review is part of your training log. It keeps your recorded sets and training schedule intact."
                },
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            if (existingReview != null) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .alpha(if (draft.isEmpty) 0.4f else 1f)
                        .testTag("review.clear")
                        .clickable(enabled = !draft.isEmpty, role = Role.Button) {
                            draft = WorkoutReview()
                            custom = false
                            showAllMuscles = false
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "Clear review",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.danger,
                    )
                }
            }
        }

        ActionBar(
            summary = {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 46.dp)
                        .testTag("review.cancel")
                        .clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            },
            action = {
                MainActionButton(
                    text = "Save",
                    enabled = !invalid,
                    onClick = ::save,
                    modifier = Modifier.testTag("review.save"),
                )
            },
        )
    }

    if (saveIssue != null) {
        AlertDialog(
            onDismissRequest = { saveIssue = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            title = { Text("Couldn’t save this review") },
            text = { Text(saveIssue ?: "") },
            confirmButton = {
                TextButton(onClick = { saveIssue = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun ReviewChoiceChip(
    title: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val shape = remember { PlateShape(cut = 6.dp) }
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 42.dp)
            .clip(shape)
            .background(if (selected) Brand.accent else Brand.surface, shape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Brand.accent else Brand.separator,
                shape = shape,
            )
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) Brand.onAccent else Brand.text,
        )
    }
}

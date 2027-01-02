package app.hearthfit.android.ui.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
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
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.LoadRange
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.loadLabel
import app.hearthfit.core.suggestion

private enum class ActiveAddFilter(val label: String) {
    All("All"),
    Push("Push"),
    Pull("Pull"),
    Legs("Legs"),
    Core("Core");

    fun matches(lift: Exercise): Boolean = when (this) {
        All -> true
        Push -> !lift.isCore && lift.muscle.group == TrainingGroup.push
        Pull -> !lift.isCore && lift.muscle.group == TrainingGroup.pull
        Legs -> !lift.isCore && lift.muscle.group == TrainingGroup.legs
        Core -> lift.isCore
    }
}

private sealed class ActivePlanSubpage {
    data object Plan : ActivePlanSubpage()
    data object PickExercise : ActivePlanSubpage()
    data class ConfirmWeight(val exercise: Exercise, val range: LoadRange, val initialLoad: Double) : ActivePlanSubpage()
}

@Composable
fun ActivePlanSheet(
    initialSwap: Exercise? = null,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)

    val addingFirst = remember { store.log.active?.plan?.isEmptyCustom == true }
    var replacing by remember { mutableStateOf(initialSwap) }
    var subpage by remember {
        mutableStateOf<ActivePlanSubpage>(
            if (initialSwap == null && !addingFirst) ActivePlanSubpage.Plan else ActivePlanSubpage.PickExercise
        )
    }
    fun returnToPlan() {
        if (initialSwap != null || addingFirst) onDismiss()
        else {
            replacing = null
            subpage = ActivePlanSubpage.Plan
        }
    }
    var actionError by remember { mutableStateOf<String?>(null) }

    val session = store.log.active

    when (val page = subpage) {
        ActivePlanSubpage.Plan -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brand.canvas)
                    .navigationBarsPadding(),
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Workout plan",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = Brand.text,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .testTag("closeActivePlan")
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Done",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
                Rule()

                if (session == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FitnessCenter,
                            contentDescription = null,
                            tint = Brand.secondary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "No active workout",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = "Start a workout to adjust its lineup.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                } else {
                    val lifts = session.plan.lifts
                    val firstUnstarted = session.firstUnstartedLiftIndex
                    val eligibleAdditions = store.eligibleActiveAdditions

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IndexLabel("Session lifts")

                        Panel(padding = 12.dp) {
                            lifts.forEachIndexed { index, lift ->
                                if (index > 0) {
                                    Rule(modifier = Modifier.padding(vertical = 8.dp))
                                }
                                val locked = index < firstUnstarted
                                val done = session.completed.count { it.exercise == lift.exercise } >= lift.sets.size

                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 4.dp, height = 28.dp)
                                                .background(
                                                    Brand.color(lift.exercise.muscle.group),
                                                    PlateShape(2.dp),
                                                ),
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = lift.exercise.title,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    color = Brand.text,
                                                )
                                                if (lift.supersetID != null) {
                                                    Text(
                                                        text = "Superset",
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontWeight = FontWeight.SemiBold,
                                                        ),
                                                        color = Brand.onAccent,
                                                        modifier = Modifier
                                                            .background(Brand.accent, PlateShape(3.dp))
                                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "${lift.exercise.equipmentLabel} · ${lift.workingSets} work sets",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.secondary,
                                            )
                                        }

                                        if (locked) {
                                            Text(
                                                text = if (done) "Done" else "In progress",
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = if (done) Brand.success else Brand.accent,
                                            )
                                        } else {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                val canMoveUp = index > firstUnstarted
                                                Box(
                                                    modifier = Modifier
                                                        .size(44.dp)
                                                        .alpha(if (canMoveUp) 1f else 0.35f)
                                                        .testTag("moveLiftUp.${lift.exercise.rawValue}")
                                                        .semantics(mergeDescendants = true) {
                                                            contentDescription = "Move ${lift.exercise.title} up"
                                                            role = Role.Button
                                                        }
                                                        .clickable(enabled = canMoveUp, role = Role.Button) {
                                                            if (!store.moveActiveLift(index, index - 1)) {
                                                                actionError = store.message ?: "Couldn’t reorder this lift."
                                                                store.message = null
                                                            }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ArrowUpward,
                                                        contentDescription = null,
                                                        tint = Brand.accent,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }

                                                val canMoveDown = index + 1 < lifts.size
                                                Box(
                                                    modifier = Modifier
                                                        .size(44.dp)
                                                        .alpha(if (canMoveDown) 1f else 0.35f)
                                                        .testTag("moveLiftDown.${lift.exercise.rawValue}")
                                                        .semantics(mergeDescendants = true) {
                                                            contentDescription = "Move ${lift.exercise.title} down"
                                                            role = Role.Button
                                                        }
                                                        .clickable(enabled = canMoveDown, role = Role.Button) {
                                                            if (!store.moveActiveLift(index, index + 1)) {
                                                                actionError = store.message ?: "Couldn’t reorder this lift."
                                                                store.message = null
                                                            }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ArrowDownward,
                                                        contentDescription = null,
                                                        tint = Brand.accent,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }

                                                if (lifts.size > 1) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(44.dp)
                                                            .testTag("removeLift.${lift.exercise.rawValue}")
                                                            .semantics(mergeDescendants = true) {
                                                                contentDescription = "Remove ${lift.exercise.title}"
                                                                role = Role.Button
                                                            }
                                                            .clickable(role = Role.Button) {
                                                                if (!store.removeActiveLift(index)) {
                                                                    actionError = store.message ?: "Couldn’t remove this lift."
                                                                    store.message = null
                                                                }
                                                            },
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.DeleteOutline,
                                                            contentDescription = null,
                                                            tint = Brand.danger,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (session.canSwapLift(index) && eligibleAdditions.isNotEmpty()) {
                                        TextButton(
                                            modifier = Modifier.testTag("active.swap.${lift.exercise.rawValue}"),
                                            onClick = {
                                                replacing = lift.exercise
                                                subpage = ActivePlanSubpage.PickExercise
                                            },
                                        ) {
                                            Text("Swap", color = Brand.accent)
                                        }
                                    }
                                    if (!locked && index + 1 < lifts.size) {
                                        val next = lifts[index + 1]
                                        val paired = lift.supersetID != null && next.supersetID == lift.supersetID
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("toggleSuperset.${lift.exercise.rawValue}")
                                                .clickable(role = Role.Button) {
                                                    if (!store.toggleActiveSuperset(index)) {
                                                        actionError = store.message ?: "Couldn’t update this superset."
                                                        store.message = null
                                                    }
                                                },
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = if (paired) Icons.Rounded.LinkOff else Icons.Rounded.Link,
                                                contentDescription = null,
                                                tint = if (paired) Brand.accent else Brand.secondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = if (paired) {
                                                    "Unpair superset with ${next.exercise.title}"
                                                } else {
                                                    "Superset with ${next.exercise.title}"
                                                },
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = if (paired) Brand.accent else Brand.secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = "Started lifts stay locked so your logged sets stay intact. Pair two adjacent upcoming lifts to alternate working sets round by round.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )

                        Panel(padding = 4.dp) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .alpha(if (eligibleAdditions.isNotEmpty()) 1f else 0.45f)
                                    .testTag("addActiveLift")
                                    .clickable(enabled = eligibleAdditions.isNotEmpty(), role = Role.Button) {
                                        subpage = ActivePlanSubpage.PickExercise
                                    }
                                    .padding(horizontal = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AddCircle,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "Add exercise",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.accent,
                                )
                            }
                        }

                        if (eligibleAdditions.isEmpty()) {
                            Text(
                                text = "Every eligible lift for ${session.plan.gym.name} is already in this workout.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                        }
                    }
                }
            }
        }

        ActivePlanSubpage.PickExercise -> {
            if (session == null) {
                subpage = ActivePlanSubpage.Plan
            } else {
                val original = replacing
                InlineAddActiveLiftPicker(
                    replacing = original,
                    gym = session.plan.gym,
                    light = session.plan.split == Split.light,
                    eligible = store.eligibleActiveAdditions.sortedBy {
                        it.muscle.group != original?.muscle?.group
                    },
                    suggestedLoadFor = { ex ->
                        if (session.plan.gym.range(ex) != null) {
                            store.log.suggestion(ex, session.plan.gym, light = session.plan.split == Split.light)?.load
                        } else {
                            null
                        }
                    },
                    onPreview = { ex -> actions.openExerciseGuide(ex) },
                    onSelect = { exercise ->
                        val range = session.plan.gym.range(exercise)
                        if (range != null) {
                            val initial = store.log.suggestion(
                                lift = exercise,
                                gym = session.plan.gym,
                                light = session.plan.split == Split.light,
                            )?.load ?: range.minimum
                            subpage = ActivePlanSubpage.ConfirmWeight(exercise, range, initial)
                        } else if (store.addActiveLift(exercise, replacing = original)) {
                            returnToPlan()
                        } else {
                            actionError = store.message ?: "Couldn’t add this exercise."
                            store.message = null
                        }
                    },
                    onBack = ::returnToPlan,
                )
            }
        }

        is ActivePlanSubpage.ConfirmWeight -> {
            if (session == null) {
                subpage = ActivePlanSubpage.Plan
            } else {
                ConfirmActiveLiftWeightPane(
                    swapping = replacing != null,
                    exercise = page.exercise,
                    gym = session.plan.gym,
                    range = page.range,
                    initialLoad = page.initialLoad,
                    onCancel = { subpage = ActivePlanSubpage.PickExercise },
                    onConfirm = { load ->
                        if (store.addActiveLift(page.exercise, topLoad = load, replacing = replacing)) {
                            returnToPlan()
                        } else {
                            actionError = store.message ?: "Couldn’t add this exercise."
                            store.message = null
                        }
                    },
                )
            }
        }
    }

    if (actionError != null) {
        AlertDialog(
            onDismissRequest = { actionError = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            title = { Text("Hearth Fit") },
            text = { Text(actionError ?: "") },
            confirmButton = {
                TextButton(onClick = { actionError = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun InlineAddActiveLiftPicker(
    replacing: Exercise?,
    gym: Gym,
    light: Boolean,
    eligible: List<Exercise>,
    suggestedLoadFor: (Exercise) -> Double?,
    onPreview: (Exercise) -> Unit,
    onSelect: (Exercise) -> Unit,
    onBack: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ActiveAddFilter.All) }

    val matches = remember(eligible, search, filter) {
        eligible.filter { filter.matches(it) && it.matchesLibrarySearch(search) }
    }
    val searchShape = remember { PlateShape(cut = 7.dp) }
    val chipShape = remember { PlateShape(cut = 6.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = replacing?.let { "Swap ${it.title}" } ?: "Add exercise",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Back",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }

        // Search input
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .clip(searchShape)
                .background(Brand.surface, searchShape)
                .border(0.8.dp, Brand.separator, searchShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(18.dp),
            )
            BasicTextField(
                value = search,
                onValueChange = { search = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Brand.text),
                cursorBrush = SolidColor(Brand.accent),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (search.isEmpty()) {
                            Text(
                                text = "Exercise, muscle or equipment",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                            )
                        }
                        inner()
                    }
                },
            )
            if (search.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Cancel,
                    contentDescription = "Clear search",
                    tint = Brand.secondary,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { search = "" },
                )
            }
        }

        // Filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActiveAddFilter.entries.forEach { option ->
                val active = filter == option
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(chipShape)
                        .background(if (active) Brand.accent else Brand.surface, chipShape)
                        .border(0.8.dp, if (active) Brand.accent else Brand.separator, chipShape)
                        .semantics(mergeDescendants = true) {
                            selected = active
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { filter = option }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (active) Brand.onAccent else Brand.text,
                    )
                }
            }
        }

        Rule()

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (matches.isEmpty()) {
                item {
                    Text(
                        text = if (eligible.isEmpty()) "No other exercises fit this gym and your preferences."
                            else "No eligible exercises match this search.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.secondary,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            } else {
                items(matches, key = { it.rawValue }) { exercise ->
                    val suggested = remember(exercise, light) { suggestedLoadFor(exercise) }
                    val shape = remember { PlateShape(cut = 7.dp) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(Brand.surface, shape)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WatchExerciseButton(
                            exercise = exercise,
                            onClick = { onPreview(exercise) },
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable(role = Role.Button) { onSelect(exercise) },
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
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
                            if (suggested != null && suggested > 0.0) {
                                Text(
                                    text = "Suggested ~${suggested.loadLabel} ${gym.unit.rawValue}",
                                    style = MaterialTheme.typography.labelSmall.tabular,
                                    color = Brand.accent,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("pickActiveLift.${exercise.rawValue}")
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (replacing == null) "Add ${exercise.title}" else "Swap for ${exercise.title}"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) { onSelect(exercise) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (replacing == null) Icons.Rounded.Add else Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmActiveLiftWeightPane(
    swapping: Boolean,
    exercise: Exercise,
    gym: Gym,
    range: LoadRange,
    initialLoad: Double,
    onCancel: () -> Unit,
    onConfirm: (Double) -> Unit,
) {
    var input by remember(exercise) { mutableStateOf(initialLoad.loadLabel) }
    val parsed = parseWeightNumber(input)
    val valid = parsed != null && range.contains(parsed)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IndexLabel("Starting weight", tint = Brand.accent)
            Text(
                text = exercise.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
            )
            Panel(padding = 12.dp) {
                WeightInputField(
                    input = input,
                    onInputChange = { input = it },
                    range = range,
                    unit = gym.unit,
                    exercise = exercise,
                )
            }
            Text(
                text = exercise.weightInstructions,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        ActionBar(
            summary = {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 46.dp)
                        .clickable(role = Role.Button, onClick = onCancel),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "Back",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            },
            action = {
                MainActionButton(
                    text = if (swapping) "Swap" else "Add",
                    enabled = valid,
                    onClick = {
                        val value = parseWeightNumber(input)
                        if (value != null && range.contains(value)) {
                            onConfirm(value)
                        }
                    },
                    modifier = Modifier.testTag("confirmAddActiveLift"),
                )
            },
        )
    }
}

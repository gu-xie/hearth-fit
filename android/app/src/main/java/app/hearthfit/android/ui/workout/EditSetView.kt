package app.hearthfit.android.ui.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.LoadRange
import app.hearthfit.core.LoggedSet
import app.hearthfit.core.SetPosition
import app.hearthfit.core.SetTarget
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.isFiniteDouble
import app.hearthfit.core.loadLabel
import kotlinx.coroutines.delay
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Captures the exact set when the editor opens so a rest expiry or superset switch
 * while editing cannot mutate a different set.
 */
data class SetEdit(
    val id: UUID = UUID.randomUUID(),
    val action: Action,
    val label: String,
) {
    sealed class Action {
        data class Log(val position: SetPosition, val target: SetTarget) : Action()
        data class Prepare(val position: SetPosition, val target: SetTarget) : Action()
        data class Correct(val workout: UUID, val last: LoggedSet) : Action()
    }

    val exercise: Exercise
        get() = when (action) {
            is Action.Log -> action.position.exercise
            is Action.Prepare -> action.position.exercise
            is Action.Correct -> action.last.exercise
        }

    val entry: LoggedSet?
        get() = (action as? Action.Correct)?.last

    val target: SetTarget
        get() = when (action) {
            is Action.Log -> action.target
            is Action.Prepare -> action.target
            is Action.Correct -> action.last.actual
        }

    val preparing: Boolean
        get() = action is Action.Prepare

    val title: String
        get() = when (action) {
            is Action.Log -> "Edit set"
            is Action.Prepare -> "Adjust next set"
            is Action.Correct -> "Edit logged set"
        }
}

@Composable
fun LoggedSetButton(
    set: LoggedSet,
    unit: WeightUnit,
    label: String,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val amount = if (set.actual.load == 0.0) {
        set.actual.description(unit)
    } else {
        set.actual.description(set.exercise, unit)
    }
    val effort = set.repsInReserve?.let { count ->
        " · ${if (count == 4) "4+" else count.toString()} in reserve"
    }.orEmpty()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .testTag("active.editLastSet")
            .semantics(mergeDescendants = true) {
                contentDescription = "Edit last set"
                stateDescription = "${set.exercise.title}, $label, $amount$effort"
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onEdit),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = Brand.success,
            modifier = Modifier.size(20.dp),
        )
        if (compact && largeType) {
            Text(
                text = "Edit last set",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
            )
        } else {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Logged $amount",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (compact) set.exercise.title else "${set.exercise.title} · $label$effort",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
            Text(
                text = "Edit",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
                modifier = Modifier.padding(end = if (compact) 6.dp else 0.dp),
            )
        }
    }
}

@Composable
fun EditSetView(
    edit: SetEdit,
    gym: Gym,
    onPrepared: () -> Unit,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    var loadText by remember(edit.id) { mutableStateOf(edit.target.load.loadLabel) }
    var repsText by remember(edit.id) { mutableStateOf(edit.target.reps.toString()) }
    var effort by remember(edit.id) { mutableStateOf(edit.entry?.repsInReserve) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val exercise = edit.exercise
    val parsedWeight = parseWeightNumber(loadText)
    val parsedReps = repsText.trim().toIntOrNull()
    val valid = parsedWeight != null &&
        parsedReps != null &&
        parsedReps in 1..999 &&
        gym.allowsLoad(parsedWeight, exercise)

    // Live rest countdown badge while editing
    val deadline = store.log.active?.restUntil
    var restSeconds by remember(deadline) { mutableIntStateOf(remainingSecondsUntil(deadline)) }
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        while (true) {
            val remaining = remainingSecondsUntil(deadline)
            restSeconds = remaining
            if (remaining <= 0) break
            delay(1000L)
        }
    }

    fun submit() {
        val weight = parseWeightNumber(loadText) ?: return
        val count = repsText.trim().toIntOrNull() ?: return
        if (!valid) return

        val saved = when (val action = edit.action) {
            is SetEdit.Action.Prepare -> {
                val ok = store.save { it.preparingNext(action.position, load = weight, reps = count) }
                if (ok) onPrepared()
                ok
            }

            is SetEdit.Action.Log -> {
                store.save { it.recording(action.position, load = weight, reps = count, effort = effort) }
            }

            is SetEdit.Action.Correct -> {
                store.save {
                    it.correctingLastSet(
                        workout = action.workout,
                        expected = action.last,
                        load = weight,
                        reps = count,
                        effort = effort,
                    )
                }
            }
        }
        if (saved) {
            onDismiss()
        } else {
            errorMessage = store.message ?: "Check the set values and try again."
            store.message = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Heading
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IndexLabel(text = edit.title, tint = Brand.accent)
                    Spacer(modifier = Modifier.weight(1f))
                    if (deadline != null && restSeconds > 0) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("editingRestTime"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = String.format(Locale.US, "%d:%02d", restSeconds / 60, restSeconds % 60),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = Brand.accent,
                            )
                        }
                    }
                }
                Text(
                    text = exercise.title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = Brand.text,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = edit.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.secondary,
                )
            }

            // Weight editor
            val range = gym.range(exercise)
            if (range != null) {
                Panel(padding = 12.dp) {
                    IndexLabel("Weight")
                    Spacer(modifier = Modifier.height(4.dp))
                    WeightInputField(
                        input = loadText,
                        onInputChange = { loadText = it },
                        range = range,
                        unit = gym.unit,
                        exercise = exercise,
                    )
                }
            } else if (exercise.offersAddedWeight || edit.target.load > 0.0) {
                AddedWeightEditor(
                    exercise = exercise,
                    gym = gym,
                    currentLoad = parsedWeight ?: 0.0,
                    onChange = { next -> loadText = next.loadLabel },
                )
            }

            // Reps editor
            Panel(padding = 12.dp) {
                IndexLabel("Reps")
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = repsText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(3)
                            repsText = digits
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = Brand.text,
                        ).tabular,
                        cursorBrush = SolidColor(Brand.accent),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("editReps"),
                        decorationBox = { inner ->
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (repsText.isEmpty()) {
                                    Text(
                                        text = "Reps",
                                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.control,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    CompactStepperPair(
                        canDecrement = (parsedReps ?: 1) > 1,
                        canIncrement = (parsedReps ?: 1) < 999,
                        decrementLabel = "Decrease reps",
                        incrementLabel = "Increase reps",
                        onDecrement = {
                            val current = (parsedReps ?: 1).coerceIn(1, 999)
                            repsText = (current - 1).coerceAtLeast(1).toString()
                        },
                        onIncrement = {
                            val current = (parsedReps ?: 0).coerceIn(0, 999)
                            repsText = (current + 1).coerceAtMost(999).toString()
                        },
                    )
                }
                if (parsedReps == null || parsedReps !in 1..999) {
                    Text(
                        text = "Enter 1 to 999 reps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.danger,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            if (edit.preparing) {
                Text(
                    text = "This updates the target. Log the set after you lift.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            } else {
                ReservePicker(
                    selected = effort,
                    onSelect = { effort = it },
                )
            }
        }

        // Bottom action bar
        val (saveLabel, saveTag) = when (edit.action) {
            is SetEdit.Action.Prepare -> "Use target" to "useNextTarget"
            is SetEdit.Action.Correct -> "Save changes" to "saveLastSet"
            is SetEdit.Action.Log -> "Log set" to "logEditedSet"
        }

        ActionBar(
            summary = {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 46.dp)
                        .testTag("cancelSetEdit")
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
                    text = saveLabel,
                    enabled = valid,
                    onClick = ::submit,
                    modifier = Modifier.testTag(saveTag),
                )
            },
        )
    }

    if (errorMessage != null) {
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            title = { Text("Couldn’t save set") },
            text = { Text(errorMessage ?: "") },
            confirmButton = {
                TextButton(onClick = { errorMessage = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun AddedWeightEditor(
    exercise: Exercise,
    gym: Gym,
    currentLoad: Double,
    onChange: (Double) -> Unit,
) {
    val step = gym.addedWeightStep
    val maxLoad = gym.addedWeightMaximum
    Panel(padding = 12.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editAddedWeight"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IndexLabel("Added weight")
                Text(
                    text = exercise.loadDisplay(currentLoad, gym.unit),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.text,
                )
            }
            CompactStepperPair(
                canDecrement = currentLoad > 0.0,
                canIncrement = currentLoad < maxLoad,
                decrementLabel = "Decrease added weight",
                incrementLabel = "Increase added weight",
                onDecrement = {
                    val next = max(0.0, round((currentLoad - step) * 100.0) / 100.0)
                    onChange(next)
                },
                onIncrement = {
                    val next = min(maxLoad, round((currentLoad + step) * 100.0) / 100.0)
                    onChange(next)
                },
            )
        }
    }
}

@Composable
private fun ReservePicker(
    selected: Int?,
    onSelect: (Int?) -> Unit,
) {
    val options: List<Int?> = listOf(null, 0, 1, 2, 3, 4)
    val shape = remember { PlateShape(cut = 6.dp) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            text = "Reps in reserve · Optional",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editReserve"),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            options.forEach { value ->
                val isSelected = selected == value
                val label = when (value) {
                    null -> "–"
                    4 -> "4+"
                    else -> value.toString()
                }
                val desc = when (value) {
                    null -> "No reserve recorded"
                    4 -> "4 or more reps in reserve"
                    1 -> "1 rep in reserve"
                    else -> "$value reps in reserve"
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(shape)
                        .background(if (isSelected) Brand.accent else Brand.surface, shape)
                        .border(
                            width = if (isSelected) 1.5.dp else 0.8.dp,
                            color = if (isSelected) Brand.accent else Brand.separator,
                            shape = shape,
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = desc
                            this.selected = isSelected
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = if (isSelected) Brand.onAccent else Brand.text,
                    )
                }
            }
        }
        Text(
            text = "How many more reps could you have done?",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

@Composable
internal fun WeightInputField(
    input: String,
    onInputChange: (String) -> Unit,
    range: LoadRange,
    unit: WeightUnit,
    exercise: Exercise,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val parsed = parseWeightNumber(input)
    val invalidInput = input.isNotEmpty() && (parsed == null || !range.contains(parsed))

    fun shift(offset: Int) {
        val current = parseWeightNumber(input)
        if (current == null) {
            onInputChange(range.minimum.loadLabel)
            return
        }
        val idx = range.indexAtOrBelow(current)
        val delta = if (current < range.minimum || (offset < 0 && !range.contains(current))) 0 else offset
        onInputChange(range.load(idx + delta).loadLabel)
    }

    val hintText = remember(input, range, unit, exercise) {
        if (Equipment.barbell !in exercise.gear) {
            range.summaryText(unit)
        } else if (parsed != null && !range.contains(parsed)) {
            val idx = range.indexAtOrBelow(parsed)
            val lower = range.load(idx)
            if (parsed < lower || idx == range.lastIndex) {
                "Try ${lower.loadLabel} ${unit.rawValue} with this bar."
            } else {
                "Try ${lower.loadLabel} or ${range.load(idx + 1).loadLabel} ${unit.rawValue} with this bar."
            }
        } else {
            val avail = range.available
            if (avail != null && avail.size > 10) {
                "${range.shortSummaryText(unit)} · ${avail.size} weights"
            } else {
                range.summaryText(unit)
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val textFieldRow: @Composable (Modifier) -> Unit = { rowMod ->
            Row(
                modifier = rowMod,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { raw ->
                        val cleaned = raw.filter { it.isDigit() || it == '.' || it == ',' }.take(8)
                        onInputChange(cleaned)
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = Brand.text,
                    ).tabular,
                    cursorBrush = SolidColor(Brand.accent),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("weight.${exercise.rawValue}"),
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (input.isEmpty()) {
                                Text(
                                    text = "Weight",
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.control,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (input.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("clearWeight.${exercise.rawValue}")
                            .semantics(mergeDescendants = true) {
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
                            modifier = Modifier.size(20.dp),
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

        val stepperRow: @Composable () -> Unit = {
            CompactStepperPair(
                canDecrement = parsed == null || range.indexAtOrBelow(parsed) > 0 || !range.contains(parsed),
                canIncrement = parsed == null || range.indexAtOrBelow(parsed) < range.lastIndex,
                decrementLabel = "Decrease weight",
                incrementLabel = "Increase weight",
                onDecrement = { shift(-1) },
                onIncrement = { shift(1) },
            )
        }

        if (largeType) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                textFieldRow(Modifier.fillMaxWidth())
                stepperRow()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                textFieldRow(Modifier.weight(1f))
                stepperRow()
            }
        }

        Text(
            text = hintText,
            style = MaterialTheme.typography.bodySmall,
            color = if (invalidInput) Brand.danger else Brand.secondary,
        )
    }
}

@Composable
internal fun CompactStepperPair(
    canDecrement: Boolean,
    canIncrement: Boolean,
    decrementLabel: String,
    incrementLabel: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    val shape = remember { PlateShape(cut = 6.dp) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .alpha(if (canDecrement) 1f else 0.38f)
                .clip(shape)
                .background(Brand.raised, shape)
                .border(0.8.dp, Brand.separator, shape)
                .semantics(mergeDescendants = true) {
                    contentDescription = decrementLabel
                    role = Role.Button
                }
                .clickable(enabled = canDecrement, role = Role.Button, onClick = onDecrement),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Remove,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(44.dp)
                .alpha(if (canIncrement) 1f else 0.38f)
                .clip(shape)
                .background(Brand.raised, shape)
                .border(0.8.dp, Brand.separator, shape)
                .semantics(mergeDescendants = true) {
                    contentDescription = incrementLabel
                    role = Role.Button
                }
                .clickable(enabled = canIncrement, role = Role.Button, onClick = onIncrement),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

internal fun parseWeightNumber(text: String): Double? {
    val localeSep = DecimalFormatSymbols.getInstance().decimalSeparator
    val normalized = text.trim()
        .replace(localeSep, '.')
        .replace(',', '.')
    if (normalized.isEmpty()) return null
    if (!normalized.all { it.isDigit() || it == '.' }) return null
    val amount = normalized.toDoubleOrNull() ?: return null
    return if (amount.isFiniteDouble()) amount else null
}

internal fun LoadRange.shortSummaryText(unit: WeightUnit): String {
    val upper = load(lastIndex)
    val label = if (lastIndex == 0) minimum.loadLabel else "${minimum.loadLabel}–${upper.loadLabel}"
    return "$label ${unit.rawValue}"
}

internal fun LoadRange.summaryText(unit: WeightUnit): String {
    available?.let { list ->
        return list.joinToString(" · ") { it.loadLabel } + " " + unit.rawValue
    }
    return "${shortSummaryText(unit)} in ${increment.loadLabel} ${unit.rawValue} steps"
}

internal fun remainingSecondsUntil(until: Instant?): Int {
    if (until == null) return 0
    val ms = Duration.between(Instant.now(), until).toMillis()
    if (ms <= 0L) return 0
    return ceil(ms.toDouble() / 1000.0).toInt().coerceAtLeast(0)
}

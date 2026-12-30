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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Equipment
import app.hearthfit.core.Gym
import app.hearthfit.core.LoadRange
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.loadLabel
import kotlin.math.min

@Composable
fun InventoryEditor(
    item: Equipment,
    gym: Gym,
    onDismiss: () -> Unit,
    onApply: (Gym) -> Unit,
) {
    val initialRange = gym.inventory(item) ?: return
    val unit = gym.unit
    val largeType = LocalDensity.current.fontScale > 1.3f

    var single by remember(gym.id, item) { mutableStateOf(gym.singleDumbbell == true) }
    var exact by remember(gym.id, item) { mutableStateOf(initialRange.available != null) }
    var minimum by remember(gym.id, item) { mutableStateOf(initialRange.minimum.loadLabel) }
    var maximum by remember(gym.id, item) { mutableStateOf(initialRange.maximum.loadLabel) }
    var step by remember(gym.id, item) {
        val initialStep = if (initialRange.available == null) {
            initialRange.increment
        } else if (unit == WeightUnit.lb) {
            5.0
        } else {
            2.5
        }
        mutableStateOf(initialStep.loadLabel)
    }
    var values by remember(gym.id, item) { mutableStateOf(initialRange.available ?: emptyList()) }
    var selectedPlates by remember(gym.id, item) { mutableStateOf(gym.effectiveBarPlates.toSet()) }
    var limitPairs by remember(gym.id, item) { mutableStateOf(gym.barPlatePairs != null) }
    var pairs by remember(gym.id, item) { mutableStateOf(gym.barPlatePairs ?: emptyMap()) }
    var usePlateIncrements by remember(gym.id, item) {
        mutableStateOf(gym.usePlateIncrements ?: (gym.bar == Gym.defaultBar(unit)))
    }
    var customPlate by remember(gym.id, item) { mutableStateOf("") }
    var addition by remember(gym.id, item) { mutableStateOf("") }

    val plateSizes: List<Double>? = remember(selectedPlates, customPlate) {
        val sizes = selectedPlates.toMutableSet()
        if (customPlate.isNotEmpty()) {
            val parsed = customPlate.parseNumberOrNull() ?: return@remember null
            sizes.add(parsed)
        }
        Gym.normalizeBarPlates(sizes.toList())
    }

    val pendingEntry = addition.trim()

    val result: LoadRange? = remember(exact, pendingEntry, values, item, usePlateIncrements, minimum, maximum, step, unit) {
        if (exact) {
            if (pendingEntry.isNotEmpty()) {
                val parsed = pendingEntry.parseNumberOrNull() ?: return@remember null
                LoadRange.exact(values + parsed)
            } else {
                LoadRange.exact(values)
            }
        } else {
            val inc = if (item == Equipment.barbell && usePlateIncrements) {
                Gym.defaultBar(unit).increment
            } else {
                step.parseNumberOrNull()
            }
            val minVal = minimum.parseNumberOrNull()
            val maxVal = maximum.parseNumberOrNull()
            if (minVal == null || maxVal == null || inc == null) return@remember null
            val range = LoadRange(minimum = minVal, increment = inc, maximum = maxVal)
            if (range.isValid) range else null
        }
    }

    val updatedGym: Gym? = remember(gym, result, item, single, plateSizes, limitPairs, pairs, exact, usePlateIncrements) {
        val r = result ?: return@remember null
        var updated = gym.withInventory(r, item)
        if (item == Equipment.dumbbells) {
            updated = updated.copy(singleDumbbell = single)
        }
        if (item == Equipment.barbell) {
            val sizes = plateSizes ?: return@remember null
            updated = updated.copy(
                barPlates = sizes,
                barPlatePairs = if (limitPairs) sizes.associateWith { pairs[it] ?: 1 } else null,
                usePlateIncrements = !exact && usePlateIncrements,
            )
        }
        if (updated.isValid) updated else null
    }

    val explanation = when (item) {
        Equipment.barbell -> if (exact) {
            "Include the empty bar first. Only totals you can load with these plates will be offered."
        } else {
            "Maximum includes the bar and both sides. Only totals you can load will be offered."
        }
        Equipment.dumbbells -> if (single) {
            "Only exercises you can do with one dumbbell will appear. Enter its weight or adjustable settings."
        } else {
            "Enter the weight of one dumbbell at each size you own."
        }
        Equipment.kettlebell -> "Enter each kettlebell size you own. One size is fine."
        else -> "Enter the numbers on this station’s weight stack."
    }

    fun addExactWeight() {
        if (pendingEntry.isEmpty()) return
        val all = result?.available ?: return
        values = all
        addition = ""
    }

    fun togglePlate(plate: Double) {
        if (plate in selectedPlates) {
            if (selectedPlates.size <= 1) return
            selectedPlates = selectedPlates - plate
        } else {
            selectedPlates = selectedPlates + plate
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
                    modifier = Modifier.testTag("inventory.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { updatedGym?.let(onApply) },
                    enabled = updatedGym != null,
                    modifier = Modifier.testTag("inventory.apply"),
                ) {
                    Text(
                        text = "Apply",
                        color = if (updatedGym != null) Brand.accent else Brand.secondary,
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
                    if (item == Equipment.barbell) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("Which plates are available in ${unit.rawValue}?")
                            Panel(padding = 14.dp) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    val options = remember(selectedPlates, gym.effectiveBarPlates, unit) {
                                        (selectedPlates + Gym.selectableBarPlates(unit) + gym.effectiveBarPlates)
                                            .sortedDescending()
                                    }
                                    WrapRow(spacing = 8.dp, lineSpacing = 8.dp) {
                                        options.forEach { plate ->
                                            val isSelected = plate in selectedPlates
                                            val shape = PlateShape(6.dp)
                                            Row(
                                                modifier = Modifier
                                                    .widthIn(min = if (largeType) 120.dp else 72.dp)
                                                    .defaultMinSize(minHeight = 44.dp)
                                                    .clip(shape)
                                                    .background(
                                                        color = if (isSelected) Brand.accent else Brand.raised,
                                                        shape = shape,
                                                    )
                                                    .border(
                                                        width = 0.8.dp,
                                                        color = if (isSelected) Brand.accent else Brand.separator,
                                                        shape = shape,
                                                    )
                                                    .testTag("inventory.barPlate.${plate.loadLabel}")
                                                    .semantics(mergeDescendants = true) {
                                                        contentDescription = "${plate.loadLabel} ${unit.rawValue} plate"
                                                        stateDescription = if (isSelected) "Selected" else "Not selected"
                                                        selected = isSelected
                                                        role = Role.Checkbox
                                                    }
                                                    .clickable(role = Role.Checkbox) { togglePlate(plate) }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = plate.loadLabel,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                                    color = if (isSelected) Brand.onAccent else Brand.text,
                                                )
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = Brand.onAccent,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Rule()

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        NumberPlateField(
                                            value = customPlate,
                                            onValueChange = { customPlate = it },
                                            placeholder = "Other plate",
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("inventory.customPlate"),
                                            onDone = {
                                                val sizes = plateSizes ?: return@NumberPlateField
                                                selectedPlates = sizes.toSet()
                                                customPlate = ""
                                            },
                                        )
                                        Text(
                                            text = unit.rawValue,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.secondary,
                                        )
                                        TextButton(
                                            onClick = {
                                                val sizes = plateSizes ?: return@TextButton
                                                selectedPlates = sizes.toSet()
                                                customPlate = ""
                                            },
                                            enabled = customPlate.isNotEmpty() && plateSizes != null,
                                            modifier = Modifier.testTag("inventory.addPlate"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AddCircleOutline,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text("Add")
                                        }
                                    }

                                    Rule()

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Set pair counts",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Switch(
                                            checked = limitPairs,
                                            onCheckedChange = { limitPairs = it },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Brand.onAccent,
                                                checkedTrackColor = Brand.accent,
                                            ),
                                            modifier = Modifier.testTag("inventory.limitPlatePairs"),
                                        )
                                    }

                                    if (limitPairs) {
                                        selectedPlates.sortedDescending().forEach { size ->
                                            val count = pairs[size] ?: 1
                                            Rule()
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 44.dp)
                                                    .testTag("inventory.platePairs.${size.loadLabel}"),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = "${size.loadLabel} ${unit.rawValue} · $count ${if (count == 1) "pair" else "pairs"}",
                                                    style = MaterialTheme.typography.bodyMedium.tabular,
                                                    color = Brand.text,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                StepperIconButton(
                                                    icon = Icons.Rounded.Remove,
                                                    contentDescription = "Decrease ${size.loadLabel} pairs",
                                                    enabled = count > 1,
                                                    onClick = { pairs = pairs + (size to (count - 1).coerceAtLeast(1)) },
                                                )
                                                StepperIconButton(
                                                    icon = Icons.Rounded.Add,
                                                    contentDescription = "Increase ${size.loadLabel} pairs",
                                                    enabled = count < 99,
                                                    onClick = { pairs = pairs + (size to (count + 1).coerceAtMost(99)) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Text(
                                text = if (limitPairs) {
                                    "One pair means one plate on each side of the bar."
                                } else {
                                    "Select each size you have. Set pair counts if you have a limited number of plates."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                        }
                    }

                    if (item == Equipment.dumbbells) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("How many?")
                            SegmentedPlateChoice(
                                options = listOf(false to "A pair", true to "Just one"),
                                selected = single,
                                onSelect = { single = it },
                                tagPrefix = "inventory.dumbbellCount",
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Weights in ${unit.rawValue}")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (item == Equipment.barbell) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Use plate increments",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Switch(
                                            checked = usePlateIncrements,
                                            onCheckedChange = { checked ->
                                                usePlateIncrements = checked
                                                if (checked) exact = false
                                            },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Brand.onAccent,
                                                checkedTrackColor = Brand.accent,
                                            ),
                                            modifier = Modifier.testTag("inventory.usePlateIncrements"),
                                        )
                                    }
                                }

                                if (item != Equipment.barbell || !usePlateIncrements) {
                                    SegmentedPlateChoice(
                                        options = listOf(false to "Even steps", true to "Exact weights"),
                                        selected = exact,
                                        onSelect = { exact = it },
                                        tagPrefix = "inventory.mode",
                                    )
                                }

                                if (exact) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        NumberPlateField(
                                            value = addition,
                                            onValueChange = { addition = it },
                                            placeholder = "Weight",
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("inventory.weight"),
                                            onDone = ::addExactWeight,
                                        )
                                        Text(
                                            text = unit.rawValue,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.secondary,
                                        )
                                        TextButton(
                                            onClick = ::addExactWeight,
                                            enabled = pendingEntry.isNotEmpty() && result != null,
                                            modifier = Modifier.testTag("inventory.addWeight"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AddCircleOutline,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text("Add")
                                        }
                                    }

                                    if (values.isNotEmpty()) {
                                        WrapRow(spacing = 8.dp, lineSpacing = 8.dp) {
                                            values.forEach { weight ->
                                                val chipShape = PlateShape(7.dp)
                                                Row(
                                                    modifier = Modifier
                                                        .widthIn(min = if (largeType) 130.dp else 78.dp)
                                                        .defaultMinSize(minHeight = 44.dp)
                                                        .clip(chipShape)
                                                        .background(Brand.accent.copy(alpha = 0.11f), chipShape)
                                                        .semantics(mergeDescendants = true) {
                                                            contentDescription = "Remove ${weight.loadLabel} ${unit.rawValue}"
                                                            role = Role.Button
                                                        }
                                                        .clickable(role = Role.Button) {
                                                            values = values.filterNot { it == weight }
                                                        }
                                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = weight.loadLabel,
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                                                        color = Brand.text,
                                                    )
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = null,
                                                        tint = Brand.secondary,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                values = emptyList()
                                                addition = ""
                                            },
                                            modifier = Modifier.testTag("inventory.clearList"),
                                        ) {
                                            Text("Clear list", color = Brand.danger)
                                        }
                                    }
                                } else {
                                    LabeledNumberRow(
                                        label = if (item == Equipment.barbell) "Empty bar" else "Lightest",
                                        value = minimum,
                                        onValueChange = { minimum = it },
                                        tag = "inventory.minimum",
                                    )
                                    if (item != Equipment.barbell || !usePlateIncrements) {
                                        Rule()
                                        LabeledNumberRow(
                                            label = if (item == Equipment.barbell) "Total increment" else "Increment",
                                            value = step,
                                            onValueChange = { step = it },
                                            tag = "inventory.step",
                                        )
                                    }
                                    Rule()
                                    LabeledNumberRow(
                                        label = "Maximum",
                                        value = maximum,
                                        onValueChange = { maximum = it },
                                        tag = "inventory.maximum",
                                    )
                                }
                            }
                        }
                        Text(
                            text = explanation,
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    if (updatedGym != null && result != null) {
                        val available = if (item == Equipment.barbell) updatedGym.barbellRange else result
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inventory.count"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Available weights",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.text,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = "${available.lastIndex + 1}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                        color = Brand.secondary,
                                    )
                                }
                                if (item == Equipment.barbell) {
                                    val examples = (0..min(4, available.lastIndex)).map { available.load(it).loadLabel }
                                    val suffix = if (available.lastIndex > 4) " … ${unit.rawValue}" else " ${unit.rawValue}"
                                    Text(
                                        text = examples.joinToString(" · ") + suffix,
                                        style = MaterialTheme.typography.bodySmall.tabular,
                                        color = Brand.secondary,
                                        modifier = Modifier.testTag("inventory.platePreview"),
                                    )
                                } else if (!exact) {
                                    Text(
                                        text = available.summary(unit),
                                        style = MaterialTheme.typography.bodySmall.tabular,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                        }
                    } else if (item == Equipment.barbell && plateSizes == null) {
                        Text(
                            text = "Enter a plate from 0.25 to 100 with up to two decimal places.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.danger,
                        )
                    } else {
                        Text(
                            text = if (exact) {
                                "Add at least one weight from 0.25 to 2,000 with up to two decimal places."
                            } else {
                                "Use 0.25 to 2,000 with up to two decimal places. Check the lightest weight and maximum."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.danger,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> SegmentedPlateChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
) {
    val containerShape = remember { PlateShape(8.dp) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(Brand.raised, containerShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val itemShape = PlateShape(6.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(itemShape)
                    .background(if (isSelected) Brand.accent else Brand.raised, itemShape)
                    .testTag("$tagPrefix.$label")
                    .semantics {
                        this.selected = isSelected
                        role = Role.Tab
                    }
                    .clickable(role = Role.Tab) { onSelect(value) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isSelected) Brand.onAccent else Brand.text,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun LabeledNumberRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        NumberPlateField(
            value = value,
            onValueChange = onValueChange,
            placeholder = label,
            textAlign = TextAlign.End,
            modifier = Modifier
                .widthIn(min = 92.dp, max = 140.dp)
                .testTag(tag),
        )
    }
}

@Composable
internal fun NumberPlateField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    fractional: Boolean = true,
    textAlign: TextAlign = TextAlign.Start,
    onDone: (() -> Unit)? = null,
) {
    val shape = remember { PlateShape(6.dp) }
    val style = MaterialTheme.typography.bodyLarge.copy(
        color = Brand.text,
        textAlign = textAlign,
    ).tabular

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(shape)
            .background(Brand.raised, shape)
            .border(0.8.dp, Brand.separator, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = if (textAlign == TextAlign.End) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = style.copy(color = Brand.secondary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Brand.accent),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (fractional) KeyboardType.Decimal else KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun StepperIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = remember { PlateShape(6.dp) }
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(shape)
            .background(Brand.raised, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) Brand.accent else Brand.control.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        )
    }
}

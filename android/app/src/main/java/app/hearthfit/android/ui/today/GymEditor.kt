package app.hearthfit.android.ui.today

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.outlined.Adjust
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.EquipmentGlyph
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.GymChange
import app.hearthfit.core.LoadRange
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.loadLabel

@Composable
fun GymEditorSheet(
    gym: Gym,
    onDismiss: () -> Unit,
    onUse: ((Gym) -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        EditGymView(
            initialGym = gym,
            onDismiss = onDismiss,
            onUse = onUse,
        )
    }
}

@Composable
fun EditGymView(
    initialGym: Gym,
    onDismiss: () -> Unit,
    onUse: ((Gym) -> Unit)? = null,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f
    val haptics = LocalHapticFeedback.current

    var gym by remember(initialGym.id) { mutableStateOf(initialGym) }
    var pendingChange by remember { mutableStateOf<GymChange?>(null) }
    var editingInventory by remember { mutableStateOf<Equipment?>(null) }
    var otherUnits by remember { mutableStateOf<Gym?>(null) }
    var showPresets by remember { mutableStateOf(false) }

    val availableCount = remember(gym, store.log.preferences) {
        Exercise.entries.count { gym.supports(it) && store.log.preferences[it] != app.hearthfit.core.Preference.excluded }
    }

    fun changeUnits(targetUnit: WeightUnit) {
        if (targetUnit == gym.unit) return
        val previous = gym
        var next = gym.withSwitchedUnit(targetUnit)
        val saved = otherUnits
        if (saved != null && saved.unit == targetUnit) {
            next = next.restoringRanges(saved)
        }
        otherUnits = previous
        gym = next
    }

    fun selectEquipment(items: Set<Equipment>) {
        gym = gym.copy(equipment = items)
    }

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
                modifier = Modifier.testTag("gym.cancel"),
            ) {
                Text("Cancel", color = Brand.accent)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "Equipment",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = {
                    val cleaned = gym.copy(name = gym.name.trim())
                    if (onUse != null) {
                        onUse(cleaned)
                        onDismiss()
                    } else {
                        val review = store.gymChange(cleaned)
                        if (review != null) {
                            pendingChange = review
                        } else if (store.choose(cleaned)) {
                            onDismiss()
                        }
                    }
                },
                enabled = gym.isValid,
                modifier = Modifier.testTag("gym.save"),
            ) {
                Text(
                    text = if (onUse == null) "Save" else "Use gym",
                    color = if (gym.isValid) Brand.accent else Brand.secondary,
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
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // Identity (Name + Units)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val nameBox: @Composable (Modifier) -> Unit = { mod ->
                        val shape = PlateShape(7.dp)
                        val style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = Brand.text,
                        )
                        Box(
                            modifier = mod
                                .defaultMinSize(minHeight = 46.dp)
                                .clip(shape)
                                .background(Brand.surface, shape)
                                .border(0.8.dp, Brand.separator, shape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (gym.name.isEmpty()) {
                                Text("Gym name", style = style.copy(color = Brand.secondary))
                            }
                            BasicTextField(
                                value = gym.name,
                                onValueChange = { gym = gym.copy(name = it) },
                                singleLine = true,
                                textStyle = style,
                                cursorBrush = SolidColor(Brand.accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gym.name"),
                            )
                        }
                    }

                    val unitPicker: @Composable (Modifier) -> Unit = { mod ->
                        SegmentedPlateChoice(
                            options = WeightUnit.entries.map { it to it.rawValue },
                            selected = gym.unit,
                            onSelect = ::changeUnits,
                            tagPrefix = "gym.unit",
                            modifier = mod,
                        )
                    }

                    if (largeType) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            nameBox(Modifier.fillMaxWidth())
                            unitPicker(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            nameBox(Modifier.weight(1f))
                            unitPicker(Modifier.width(120.dp))
                        }
                    }

                    Text(
                        text = if (otherUnits == null) {
                            "Select what you have. Tap the weights on a selected item to fine-tune them."
                        } else {
                            "Check the weights in ${gym.unit.rawValue} before saving. Switch back to restore your previous values."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }

                // Exercise count + Presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "$availableCount exercises",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold).tabular,
                            color = Brand.text,
                            modifier = Modifier.testTag("availableExercises"),
                        )
                        Text(
                            text = if (gym.equipment.isEmpty()) {
                                "Bodyweight only"
                            } else {
                                "${gym.equipment.size} selected + bodyweight"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    Box {
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("gym.presets")
                                .clickable(role = Role.Button) { showPresets = true }
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Layers,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Presets",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                            )
                        }
                        DropdownMenu(
                            expanded = showPresets,
                            onDismissRequest = { showPresets = false },
                            containerColor = Brand.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Full gym", color = Brand.text) },
                                onClick = {
                                    showPresets = false
                                    selectEquipment(Equipment.entries.toSet())
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Home gym", color = Brand.text) },
                                onClick = {
                                    showPresets = false
                                    selectEquipment(
                                        setOf(
                                            Equipment.dumbbells,
                                            Equipment.bench,
                                            Equipment.kettlebell,
                                            Equipment.resistanceBand,
                                        ),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Barbell setup", color = Brand.text) },
                                onClick = {
                                    showPresets = false
                                    selectEquipment(
                                        setOf(
                                            Equipment.barbell,
                                            Equipment.rack,
                                            Equipment.bench,
                                            Equipment.pullUpBar,
                                        ),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Bodyweight only", color = Brand.text) },
                                onClick = {
                                    showPresets = false
                                    selectEquipment(emptySet())
                                },
                            )
                        }
                    }
                }

                // Equipment groups
                EquipmentGroupSection(
                    name = "Free weights",
                    items = listOf(
                        Equipment.dumbbells,
                        Equipment.barbell,
                        Equipment.kettlebell,
                        Equipment.bench,
                        Equipment.rack,
                        Equipment.pullUpBar,
                        Equipment.dipBar,
                    ),
                    gym = gym,
                    largeType = largeType,
                    onToggle = { item ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = if (item in gym.equipment) gym.equipment - item else gym.equipment + item
                        selectEquipment(next)
                    },
                    onEditInventory = { editingInventory = it },
                )

                if (Equipment.barbell in gym.equipment) {
                    PlateInventoryPrompt(
                        gym = gym,
                        onEdit = { editingInventory = Equipment.barbell },
                    )
                }

                EquipmentGroupSection(
                    name = "Bands & cables",
                    items = listOf(Equipment.resistanceBand, Equipment.lowCable, Equipment.highCable),
                    note = "Choose both cables for an adjustable pulley with a straight bar.",
                    gym = gym,
                    largeType = largeType,
                    onToggle = { item ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = if (item in gym.equipment) gym.equipment - item else gym.equipment + item
                        selectEquipment(next)
                    },
                    onEditInventory = { editingInventory = it },
                )

                EquipmentGroupSection(
                    name = "Upper body machines",
                    items = listOf(
                        Equipment.chestPressMachine,
                        Equipment.latPulldownMachine,
                        Equipment.rowMachine,
                    ),
                    gym = gym,
                    largeType = largeType,
                    onToggle = { item ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = if (item in gym.equipment) gym.equipment - item else gym.equipment + item
                        selectEquipment(next)
                    },
                    onEditInventory = { editingInventory = it },
                )

                EquipmentGroupSection(
                    name = "Lower body machines",
                    items = listOf(
                        Equipment.legPressMachine,
                        Equipment.legExtensionMachine,
                        Equipment.legCurlMachine,
                    ),
                    gym = gym,
                    largeType = largeType,
                    onToggle = { item ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = if (item in gym.equipment) gym.equipment - item else gym.equipment + item
                        selectEquipment(next)
                    },
                    onEditInventory = { editingInventory = it },
                )

                Text(
                    text = if (onUse == null) {
                        "Saving selects this gym. Your past workouts keep their equipment and weights."
                    } else {
                        "You can keep adjusting this gym until you finish setup."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }

    pendingChange?.let { review ->
        RoutineAdaptSheet(
            change = review,
            onDismiss = { pendingChange = null },
            onApplied = {
                pendingChange = null
                onDismiss()
            },
        )
    }

    editingInventory?.let { item ->
        InventoryEditor(
            item = item,
            gym = gym,
            onDismiss = { editingInventory = null },
            onApply = { updated ->
                gym = updated
                editingInventory = null
            },
        )
    }
}

@Composable
private fun EquipmentGroupSection(
    name: String,
    items: List<Equipment>,
    gym: Gym,
    largeType: Boolean,
    onToggle: (Equipment) -> Unit,
    onEditInventory: (Equipment) -> Unit,
    note: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeading(name, modifier = Modifier.weight(1f))
            IndexLabel("${items.count { it in gym.equipment }} / ${items.size}")
        }
        if (note != null) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
        if (largeType) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items.forEach { item ->
                    EquipmentTile(
                        item = item,
                        gym = gym,
                        fillHeight = false,
                        onToggle = { onToggle(item) },
                        onEditInventory = { onEditInventory(item) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            val rows = items.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { item ->
                            EquipmentTile(
                                item = item,
                                gym = gym,
                                fillHeight = true,
                                onToggle = { onToggle(item) },
                                onEditInventory = { onEditInventory(item) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EquipmentTile(
    item: Equipment,
    gym: Gym,
    fillHeight: Boolean,
    onToggle: () -> Unit,
    onEditInventory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val on = item in gym.equipment
    val tint = if (on) Brand.accent else Brand.secondary
    val shape = remember { PlateShape(7.dp) }
    val bgColor = if (on) Brand.accent.copy(alpha = 0.085f) else Brand.surface
    val borderColor = if (on) Brand.accent.copy(alpha = 0.65f) else Brand.separator

    Column(
        modifier = modifier
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, borderColor, shape),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fillHeight) Modifier.weight(1f) else Modifier)
                .testTag("gym.equipment.${item.rawValue}")
                .semantics(mergeDescendants = true) {
                    contentDescription = item.label
                    selected = on
                    role = Role.Checkbox
                }
                .clickable(role = Role.Checkbox, onClick = onToggle)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                EquipmentGlyph(
                    item = item,
                    color = tint,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(modifier = Modifier.weight(1f))
                Icon(
                    imageVector = if (on) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
        }

        val rawRange = if (on) gym.inventory(item) else null
        if (on && rawRange != null) {
            val range = if (item == Equipment.barbell) gym.barbellRange else rawRange
            val summaryText = if (item == Equipment.dumbbells && gym.singleDumbbell == true) {
                "1 · ${range.shortSummary(gym.unit)}"
            } else {
                range.shortSummary(gym.unit)
            }
            Rule()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("gym.inventory.${item.rawValue}")
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Edit weights for ${item.label}"
                        stateDescription = range.shortSummary(gym.unit)
                        role = Role.Button
                    }
                    .clickable(role = Role.Button, onClick = onEditInventory)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.accent,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

fun LoadRange.shortSummary(unit: WeightUnit): String {
    val upper = load(lastIndex)
    val label = if (lastIndex == 0) minimum.loadLabel else "${minimum.loadLabel}–${upper.loadLabel}"
    return "$label ${unit.rawValue}"
}

fun LoadRange.summary(unit: WeightUnit): String {
    val exactList = available
    if (exactList != null) {
        return exactList.joinToString(" · ") { it.loadLabel } + " " + unit.rawValue
    }
    return "${shortSummary(unit)} in ${increment.loadLabel} ${unit.rawValue} steps"
}

@Composable
fun PlateInventoryPrompt(
    gym: Gym,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .testTag("gym.configurePlates")
            .clickable(role = Role.Button, onClick = onEdit)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Adjust,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = if (gym.barPlates == null) "Which plates do you have?" else "Barbell plates",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
            )
            Text(
                text = gym.effectiveBarPlates.joinToString(" · ") { it.loadLabel } + " " + gym.unit.rawValue,
                style = MaterialTheme.typography.bodySmall.tabular,
                color = Brand.secondary,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(16.dp),
        )
    }
}

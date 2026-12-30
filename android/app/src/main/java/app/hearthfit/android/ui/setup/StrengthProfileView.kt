package app.hearthfit.android.ui.setup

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.android.ui.today.NumberPlateField
import app.hearthfit.android.ui.today.SegmentedPlateChoice
import app.hearthfit.android.ui.today.StepperIconButton
import app.hearthfit.android.ui.today.parseNumberOrNull
import app.hearthfit.core.Exercise
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.takeGraphemes
import app.hearthfit.core.StrengthReference
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.loadLabel
import app.hearthfit.core.trialWeight

fun StrengthReference.displayDescription(perHand: Boolean): String =
    "${load.loadLabel} ${unit.rawValue}${if (perHand) " each" else ""} × $reps"

@Composable
fun PreferredNameField(
    name: String?,
    onNameChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
) {
    val text = name ?: ""
    val style = MaterialTheme.typography.bodyLarge.copy(color = Brand.text)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Preferred name, optional" },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (text.isEmpty()) {
            Text(
                text = "Name",
                style = style.copy(color = Brand.secondary),
            )
        }
        BasicTextField(
            value = text,
            onValueChange = { value ->
                val singleLine = value.filter { it != '\n' && it != '\r' && it != '\t' }
                val capped = singleLine.takeGraphemes(StrengthProfile.nameLimit)
                onNameChange(capped.ifEmpty { null })
            },
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Brand.accent),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("profile.name"),
        )
    }
}

@Composable
fun ProfileContextChoices(
    profile: StrengthProfile,
    onProfileChange: (StrengthProfile) -> Unit,
    modifier: Modifier = Modifier,
    sideBySide: Boolean = false,
) {
    if (sideBySide) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OptionalDropdownField(
                label = "Age range",
                valueLabel = profile.age?.rawValue ?: "Skip",
                options = listOf(null to "Skip") + StrengthProfile.AgeBand.entries.map { it to it.rawValue },
                onSelect = { onProfileChange(profile.copy(age = it)) },
                sideBySide = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("profile.age"),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(40.dp)
                    .background(Brand.separator),
            )
            OptionalDropdownField(
                label = "Sex",
                valueLabel = profile.sex?.rawValue ?: "Skip",
                options = listOf(null to "Skip") + StrengthProfile.Sex.entries.map { it to it.rawValue },
                onSelect = { onProfileChange(profile.copy(sex = it)) },
                sideBySide = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("profile.sex"),
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OptionalDropdownField(
                label = "Age range",
                valueLabel = profile.age?.rawValue ?: "Skip",
                options = listOf(null to "Skip") + StrengthProfile.AgeBand.entries.map { it to it.rawValue },
                onSelect = { onProfileChange(profile.copy(age = it)) },
                sideBySide = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile.age"),
            )
            Rule()
            OptionalDropdownField(
                label = "Sex",
                valueLabel = profile.sex?.rawValue ?: "Skip",
                options = listOf(null to "Skip") + StrengthProfile.Sex.entries.map { it to it.rawValue },
                onSelect = { onProfileChange(profile.copy(sex = it)) },
                sideBySide = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile.sex"),
            )
        }
    }
}

@Composable
private fun <T> OptionalDropdownField(
    label: String,
    valueLabel: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
    sideBySide: Boolean,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        if (sideBySide) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = label
                        stateDescription = valueLabel
                        role = Role.DropdownList
                    }
                    .clickable(role = Role.DropdownList) { expanded = true },
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = Brand.secondary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = valueLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.accent,
                    )
                    Icon(
                        imageVector = Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = label
                        stateDescription = valueLabel
                        role = Role.DropdownList
                    }
                    .clickable(role = Role.DropdownList) { expanded = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = valueLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.accent,
                    )
                    Icon(
                        imageVector = Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Brand.surface,
        ) {
            options.forEach { (option, optionLabel) ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = optionLabel,
                            color = if (optionLabel == valueLabel) Brand.accent else Brand.text,
                            fontWeight = if (optionLabel == valueLabel) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
fun StrengthProfileSheet(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    StrengthProfileView(
        initialProfile = store.log.strengthProfile,
        unit = store.log.gym?.unit ?: WeightUnit.lb,
        onDismiss = onDismiss,
    )
}

@Composable
fun StrengthProfileView(
    initialProfile: StrengthProfile?,
    unit: WeightUnit,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    var profile by remember(initialProfile) { mutableStateOf(initialProfile ?: StrengthProfile()) }
    var editingLift by remember { mutableStateOf<Exercise?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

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
                    modifier = Modifier.testTag("profile.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Strength profile",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        if (store.setStrengthProfile(profile)) onDismiss()
                    },
                    modifier = Modifier.testTag("profile.save"),
                ) {
                    Text("Save", color = Brand.accent, fontWeight = FontWeight.SemiBold)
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
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // Preferred name
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Preferred name (optional)")
                        Panel(padding = 14.dp) {
                            PreferredNameField(
                                name = profile.preferredName,
                                onNameChange = { profile = profile.copy(preferredName = it) },
                            )
                        }
                    }

                    // Starting weights
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Starting weights")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OptionalDropdownField(
                                    label = "Experience",
                                    valueLabel = profile.experience.rawValue,
                                    options = StrengthProfile.Experience.entries.map { it to it.rawValue },
                                    onSelect = { profile = profile.copy(experience = it) },
                                    sideBySide = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("profile.experience"),
                                )
                                Rule()
                                ProfileContextChoices(
                                    profile = profile,
                                    onProfileChange = { profile = it },
                                    sideBySide = false,
                                )
                            }
                        }
                        Text(
                            text = if (profile.age == StrengthProfile.AgeBand.under18) {
                                "Enter familiar weights or choose them yourself. First-time estimates are for adults."
                            } else {
                                "Your lifting history takes priority over first-time weight estimates."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                        Text(
                            text = "Sex also selects the figure in Muscles. Choose Skip for a neutral figure.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    // Familiar lifts
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("What you’ve lifted before")
                        val existingReferences = remember(profile.references) {
                            Exercise.entries.filter { profile.references[it] != null }
                        }
                        val nextAvailable = remember(profile.references, unit) {
                            Exercise.entries.firstOrNull {
                                it.trialWeight(unit) != null && profile.references[it] == null
                            }
                        }
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                existingReferences.forEachIndexed { index, lift ->
                                    val value = profile.references[lift] ?: return@forEachIndexed
                                    if (index > 0) Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("reference.${lift.rawValue}")
                                            .clickable(role = Role.Button) { editingLift = lift }
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = lift.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = value.displayDescription(lift.perHand),
                                            style = MaterialTheme.typography.bodyMedium.tabular,
                                            color = Brand.secondary,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Brand.secondary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (nextAvailable != null) {
                                    if (existingReferences.isNotEmpty()) Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("profile.addReference")
                                            .clickable(role = Role.Button) { editingLift = nextAvailable }
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            tint = Brand.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = "Add a familiar lift",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = "Add a recent, comfortable set. We’ll use it for that lift and estimate a few close variations. No max test needed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    // Privacy + Clear
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(15.dp),
                                )
                                Text(
                                    text = "Saved on this device. Your JSON export includes these details.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                            if (store.log.strengthProfile != null) {
                                Rule()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("profile.clear")
                                        .clickable(role = Role.Button) { confirmClear = true },
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = "Clear strength profile",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.danger,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            shape = PlateShape(12.dp),
            title = {
                Text(
                    text = "Clear strength profile?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            },
            text = {
                Text("Remove the profile and familiar lifts? Logged workouts will stay.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        if (store.setStrengthProfile(null)) onDismiss()
                    },
                ) {
                    Text("Clear profile", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel", color = Brand.accent)
                }
            },
        )
    }

    editingLift?.let { targetLift ->
        ReferenceEditorDialog(
            initialLift = targetLift,
            profile = profile,
            defaultUnit = unit,
            onDismiss = { editingLift = null },
            onSave = { lift, ref ->
                val updated = profile.references.toMutableMap()
                if (ref == null) updated.remove(lift) else updated[lift] = ref
                profile = profile.copy(references = updated)
                editingLift = null
            },
        )
    }
}

@Composable
private fun ReferenceEditorDialog(
    initialLift: Exercise,
    profile: StrengthProfile,
    defaultUnit: WeightUnit,
    onDismiss: () -> Unit,
    onSave: (Exercise, StrengthReference?) -> Unit,
) {
    val original = profile.references[initialLift]
    val updating = original != null

    var lift by remember(initialLift) { mutableStateOf(initialLift) }
    var input by remember(initialLift) { mutableStateOf(original?.load?.loadLabel ?: "") }
    var unit by remember(initialLift) { mutableStateOf(original?.unit ?: defaultUnit) }
    var reps by remember(initialLift) { mutableIntStateOf(original?.reps ?: if (initialLift.heavy) 5 else 10) }
    var showLiftPicker by remember { mutableStateOf(false) }

    val availableLifts = remember(profile.references, unit) {
        Exercise.entries.filter { it.trialWeight(unit) != null && profile.references[it] == null }
    }

    val parsedReference = remember(input, unit, reps) {
        StrengthReference(load = input.parseNumberOrNull() ?: 0.0, unit = unit, reps = reps)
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
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Familiar set",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { onSave(lift, parsedReference) },
                    enabled = parsedReference.isValid,
                    modifier = Modifier.testTag("reference.save"),
                ) {
                    Text(
                        text = if (updating) "Update" else "Add",
                        color = if (parsedReference.isValid) Brand.accent else Brand.secondary,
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
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (updating) {
                                Text(
                                    text = lift.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                            } else {
                                Box {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("reference.lift")
                                            .clickable(role = Role.DropdownList) { showLiftPicker = true },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Exercise",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = lift.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.UnfoldMore,
                                            contentDescription = null,
                                            tint = Brand.accent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showLiftPicker,
                                        onDismissRequest = { showLiftPicker = false },
                                        containerColor = Brand.surface,
                                    ) {
                                        availableLifts.forEach { option ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = option.title,
                                                        color = if (option == lift) Brand.accent else Brand.text,
                                                    )
                                                },
                                                onClick = {
                                                    showLiftPicker = false
                                                    lift = option
                                                    input = ""
                                                    reps = if (option.heavy) 5 else 10
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            Rule()

                            SegmentedPlateChoice(
                                options = WeightUnit.entries.map { it to it.rawValue },
                                selected = unit,
                                onSelect = { unit = it },
                                tagPrefix = "reference.unit",
                            )

                            Rule()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (lift.perHand) "Per hand" else "Total weight",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                NumberPlateField(
                                    value = input,
                                    onValueChange = { input = it },
                                    placeholder = "Weight",
                                    textAlign = TextAlign.End,
                                    modifier = Modifier
                                        .widthIn(min = 90.dp, max = 130.dp)
                                        .testTag("reference.weight"),
                                )
                                Text(
                                    text = unit.rawValue,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.secondary,
                                )
                            }

                            Rule()

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("reference.reps"),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "$reps reps",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                StepperIconButton(
                                    icon = Icons.Rounded.Remove,
                                    contentDescription = "Decrease reps",
                                    enabled = reps > 1,
                                    onClick = { reps = (reps - 1).coerceAtLeast(1) },
                                )
                                StepperIconButton(
                                    icon = Icons.Rounded.Add,
                                    contentDescription = "Increase reps",
                                    enabled = reps < 50,
                                    onClick = { reps = (reps + 1).coerceAtMost(50) },
                                )
                            }
                        }
                    }

                    Text(
                        text = lift.weightInstructions,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )

                    if (updating) {
                        Panel(padding = 10.dp) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("reference.remove")
                                    .clickable(role = Role.Button) { onSave(lift, null) },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = "Remove lift",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.danger,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StrengthProfileLink(
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f
    var showing by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .testTag("strengthProfile")
            .clickable(role = Role.Button) { showing = true }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!largeType) {
            Icon(
                imageVector = Icons.Rounded.FitnessCenter,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = "Strength profile",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        if (store.log.strengthProfile == null && fontScale <= 1.15f) {
            Text(
                text = "Optional",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(18.dp),
        )
    }

    if (showing) {
        StrengthProfileSheet(onDismiss = { showing = false })
    }
}

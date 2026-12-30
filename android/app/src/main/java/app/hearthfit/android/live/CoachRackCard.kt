package app.hearthfit.android.live

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.LoadRange
import app.hearthfit.core.TravelDraft
import app.hearthfit.core.TravelRack
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.loadLabel
import app.hearthfit.core.travelDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun CoachRackCard(
    initialLabels: List<Double>,
    initialUnit: WeightUnit,
    onStopLive: () -> Unit,
    onConfirm: (TravelDraft) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var labels by remember(initialLabels) { mutableStateOf(initialLabels) }
    var unit by remember(initialUnit) { mutableStateOf(initialUnit) }
    var selected by remember(initialLabels, initialUnit) { mutableStateOf(emptySet<Double>()) }
    var reading by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<TravelDraft?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            scanJob?.cancel()
            scanJob = null
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scanJob?.cancel()
        scanJob = scope.launch {
            reading = true
            try {
                val values = RackOcr.read(context, uri)
                labels = values
                selected = emptySet()
                message = if (values.isEmpty()) {
                    "No clear labels found. Add pairs by hand."
                } else {
                    "Select only the pairs you can verify."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                message = "Couldn’t read this photo. Add pairs by hand."
            } finally {
                reading = false
            }
        }
    }

    fun addPair() {
        val parsed = manual.trim().replace(",", ".").toDoubleOrNull()
        if (parsed == null || LoadRange.exact(listOf(parsed)) == null || labels.size >= 60) {
            message = "Enter a valid weight with up to two decimal places. Maximum 60 labels."
            return
        }
        if (parsed !in labels) {
            labels = labels + parsed
        }
        selected = selected + parsed
        manual = ""
        message = null
        focusManager.clearFocus()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("One workout · Travel rack", tint = Brand.accent)

        val activePreview = preview
        if (activePreview != null) {
            TravelWeightsReview(
                initialDraft = activePreview,
                onConfirm = onConfirm,
                onBack = { preview = null },
            )
        } else {
            Text(
                text = "Check the pairs",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
            )
            Text(
                text = "Choose a photo or enter weights. Check both dumbbells and the unit. Only selected pairs count.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.text,
            )
            OutlinedButton(
                onClick = {
                    onStopLive()
                    photoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Read a rack photo", color = Brand.accent, fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = "Photo text is read on this device. Opening Photos stops Live.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            if (reading) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = Brand.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Checking labels…",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }

            val units = WeightUnit.entries
            CoachSegmentedChoice(
                options = units.map { it.rawValue },
                selectedIndex = units.indexOf(unit).coerceAtLeast(0),
                onSelect = { idx ->
                    val chosen = units[idx]
                    if (chosen != unit) {
                        unit = chosen
                        selected = emptySet()
                    }
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = manual,
                    onValueChange = { manual = it },
                    label = { Text("Per dumbbell") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (manual.isNotBlank()) addPair() },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Brand.accent,
                        unfocusedBorderColor = Brand.separator,
                        focusedLabelColor = Brand.accent,
                        unfocusedLabelColor = Brand.secondary,
                        focusedTextColor = Brand.text,
                        unfocusedTextColor = Brand.text,
                        cursorColor = Brand.accent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = ::addPair,
                    enabled = manual.isNotBlank(),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(
                        text = "Add pair",
                        color = if (manual.isNotBlank()) Brand.accent else Brand.secondary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            val sortedLabels = remember(labels) { labels.toSet().sorted() }
            if (sortedLabels.isNotEmpty()) {
                val chipShape = remember { PlateShape(cut = 6.dp) }
                WrapRow(spacing = 8.dp, lineSpacing = 8.dp) {
                    sortedLabels.forEach { weight ->
                        val isSelected = weight in selected
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 104.dp, minHeight = 44.dp)
                                .clip(chipShape)
                                .background(
                                    if (isSelected) Brand.accent.copy(alpha = 0.14f) else Brand.raised,
                                    chipShape,
                                )
                                .semantics { this.selected = isSelected }
                                .clickable(role = Role.Checkbox) {
                                    selected = if (isSelected) selected - weight else selected + weight
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isSelected) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (isSelected) Brand.accent else Brand.control,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "${weight.loadLabel} ${unit.rawValue}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ).tabular,
                                color = Brand.text,
                            )
                        }
                    }
                }
            }

            message?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.caution,
                )
            }

            MainActionButton(
                text = "Preview ${store.split.shortTitle} day",
                enabled = selected.isNotEmpty() && !reading,
                onClick = {
                    try {
                        preview = store.travelDraft(TravelRack.create(unit, selected.sorted()))
                        message = null
                    } catch (_: Throwable) {
                        message = "Check your pins and exercises. Travel mode needs a regular plan that works with these pairs."
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun TravelWeightsReview(
    initialDraft: TravelDraft,
    onConfirm: (TravelDraft) -> Unit,
    onBack: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    var draft by remember(initialDraft) { mutableStateOf(initialDraft) }
    val gym = draft.planner.gym
    val plan = runCatching { draft.plan(store.log) }.getOrNull()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Review working weights",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )

        draft.exercises.forEach { exercise ->
            val available = gym.range(exercise)?.available
            var expanded by remember(exercise) { mutableStateOf(false) }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = exercise.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                if (available != null) {
                    val chosen = draft.weights[exercise]
                    val currentLabel = chosen?.let {
                        "${it.loadLabel} ${gym.unit.rawValue}${if (exercise.perHand) " each" else ""}"
                    } ?: "Choose weight"

                    Box {
                        OutlinedButton(
                            onClick = { expanded = true },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                        ) {
                            Text(
                                text = currentLabel,
                                color = if (chosen != null) Brand.accent else Brand.secondary,
                                style = MaterialTheme.typography.bodyMedium.tabular,
                            )
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = null,
                                tint = Brand.accent,
                            )
                        }
                        DropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false },
                            containerColor = Brand.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Choose weight", color = Brand.secondary) },
                                onClick = {
                                    draft = draft.copy(weights = draft.weights - exercise)
                                    expanded = false
                                },
                            )
                            available.forEach { value ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "${value.loadLabel} ${gym.unit.rawValue}${if (exercise.perHand) " each" else ""}",
                                            style = MaterialTheme.typography.bodyMedium.tabular,
                                            color = Brand.text,
                                        )
                                    },
                                    onClick = {
                                        draft = draft.copy(weights = draft.weights + (exercise to value))
                                        expanded = false
                                    },
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Bodyweight",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }

        if (plan != null) {
            Text(
                text = "About ${plan.timing.estimatedMinutes} min · ${plan.timing.workSets} work sets · ${plan.timing.warmups} warm-ups",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium).tabular,
                color = if (plan.timing.estimatedMinutes > plan.minutes) Brand.caution else Brand.text,
            )
        }

        Text(
            text = "Your usual gym returns after you end this workout.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )

        MainActionButton(
            text = "Start travel workout",
            enabled = plan != null,
            onClick = { onConfirm(draft) },
            modifier = Modifier.fillMaxWidth(),
        )

        TextButton(
            onClick = onBack,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp),
        ) {
            Text("Review equipment", color = Brand.accent, fontWeight = FontWeight.Medium)
        }
    }
}

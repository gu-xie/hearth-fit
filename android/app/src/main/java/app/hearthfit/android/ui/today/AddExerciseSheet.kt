package app.hearthfit.android.ui.today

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.loadLabel
import app.hearthfit.core.suggestion
import app.hearthfit.core.tier

private enum class AddExerciseFilter(val label: String) {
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

@Composable
fun AddExerciseSheet(
    exercises: List<Exercise>,
    selected: Set<Exercise>,
    gym: Gym,
    light: Boolean,
    canRemoveLast: Boolean = true,
    onAdd: (Exercise) -> Unit,
    onRemove: ((Exercise) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(AddExerciseFilter.All) }

    val filtered = remember(exercises, filter, search) {
        exercises.filter { lift ->
            filter.matches(lift) && lift.matchesLibrarySearch(search)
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
                Spacer(modifier = Modifier.width(64.dp))
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Add exercises",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("addExercise.done"),
                ) {
                    Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            }

            // Search bar
            val searchShape = remember { PlateShape(8.dp) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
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
                Box(modifier = Modifier.weight(1f)) {
                    if (search.isEmpty()) {
                        Text(
                            text = "Exercise, muscle or equipment",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.secondary,
                        )
                    }
                    BasicTextField(
                        value = search,
                        onValueChange = { search = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Brand.text),
                        cursorBrush = SolidColor(Brand.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("addExercise.search"),
                    )
                }
                if (search.isNotEmpty()) {
                    IconButton(
                        onClick = { search = "" },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = Brand.secondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Filter chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AddExerciseFilter.entries.forEach { option ->
                    val isActive = filter == option
                    val chipShape = PlateShape(6.dp)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(chipShape)
                            .background(if (isActive) Brand.accent else Brand.surface, chipShape)
                            .border(
                                width = 0.8.dp,
                                color = if (isActive) Brand.accent else Brand.separator,
                                shape = chipShape,
                            )
                            .testTag("addExercise.filter.${option.label}")
                            .semantics {
                                this.selected = isActive
                                role = Role.Tab
                            }
                            .clickable(role = Role.Tab) { filter = option }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isActive) Brand.onAccent else Brand.text,
                        )
                    }
                }
            }

            Rule()

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                text = "No eligible exercises match this search or filter.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                    } else {
                        itemsIndexed(filtered, key = { _, lift -> lift.rawValue }) { index, lift ->
                            val isAdded = lift in selected
                            val disableRemove = isAdded && (!canRemoveLast && selected.size <= 1)
                            val tint = Brand.color(lift.muscle.group)
                            val suggestedLoad = remember(lift, gym, light, store.log) {
                                if (gym.range(lift) != null) {
                                    store.log.suggestion(lift = lift, gym = gym, light = light)?.load
                                } else {
                                    null
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Brand.surface),
                            ) {
                                if (index > 0) Rule()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WatchExerciseButton(
                                        exercise = lift,
                                        onClick = { actions.openExerciseGuide(lift) },
                                    )

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = lift.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.text,
                                            )
                                            if (lift.isCore) {
                                                Text(
                                                    text = "Core",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = tint,
                                                    modifier = Modifier
                                                        .background(tint.copy(alpha = 0.14f), PlateShape(3.dp))
                                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = if (lift.isCore) {
                                                "${lift.equipmentLabel} · ${lift.tier.rawValue}"
                                            } else {
                                                "${lift.muscle.rawValue} · ${lift.equipmentLabel} · ${lift.tier.rawValue}"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                        if (suggestedLoad != null && suggestedLoad > 0.0) {
                                            Text(
                                                text = "Suggested ~${suggestedLoad.loadLabel} ${gym.unit.rawValue}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium).tabular,
                                                color = Brand.accent,
                                            )
                                        }
                                    }

                                    val canClick = !(disableRemove || (isAdded && onRemove == null))
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .testTag("addExercise.pick.${lift.rawValue}")
                                            .semantics {
                                                contentDescription = if (isAdded) "Remove ${lift.title}" else "Add ${lift.title}"
                                                stateDescription = if (isAdded) "Added" else "Not added"
                                                role = Role.Button
                                            }
                                            .clickable(enabled = canClick, role = Role.Button) {
                                                if (isAdded) onRemove?.invoke(lift) else onAdd(lift)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (isAdded) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
                                            contentDescription = null,
                                            tint = when {
                                                !canClick -> Brand.control.copy(alpha = 0.4f)
                                                isAdded -> Brand.success
                                                else -> Brand.accent
                                            },
                                            modifier = Modifier.size(24.dp),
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

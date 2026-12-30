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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.Muscle
import app.hearthfit.core.Preference
import app.hearthfit.core.RoutineReloadMode
import app.hearthfit.core.SavedRoutine
import app.hearthfit.core.Split
import app.hearthfit.core.graphemeCount
import app.hearthfit.core.takeGraphemes

@Composable
fun SaveRoutineSheet(
    initialName: String,
    lifts: List<Exercise>,
    initialPinned: Set<Exercise> = emptySet(),
    onSave: (String, Set<Exercise>, RoutineReloadMode) -> Boolean,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName.takeGraphemes(SavedRoutine.nameLimit)) }
    var pinned by remember(lifts, initialPinned) { mutableStateOf(initialPinned.intersect(lifts.toSet())) }
    var defaultMode by remember { mutableStateOf(RoutineReloadMode.adapt) }

    val trimmedName = name.trim()
    val canSave = trimmedName.graphemeCount() in 1..SavedRoutine.nameLimit && lifts.isNotEmpty()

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
                    modifier = Modifier.testTag("routineSaveCancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Save routine",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        if (onSave(trimmedName, pinned, defaultMode)) onDismiss()
                    },
                    enabled = canSave,
                    modifier = Modifier.testTag("routineSaveConfirm"),
                ) {
                    Text(
                        text = "Save",
                        color = if (canSave) Brand.accent else Brand.secondary,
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
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel("Name")
                        Panel(padding = 14.dp) {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (name.isEmpty()) {
                                    Text(
                                        text = "Routine name",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Brand.secondary,
                                    )
                                }
                                BasicTextField(
                                    value = name,
                                    onValueChange = { updated ->
                                        name = updated.replace("\n", "").replace("\r", "").takeGraphemes(SavedRoutine.nameLimit)
                                    },
                                    maxLines = 3,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Brand.text),
                                    cursorBrush = SolidColor(Brand.accent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("routineNameField"),
                                )
                            }
                        }
                        Text(
                            text = "Saved routines stay local and are never overwritten when you adapt them to another gym.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel("When reusing")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SegmentedPlateChoice(
                                    options = RoutineReloadMode.entries.map { it to it.label },
                                    selected = defaultMode,
                                    onSelect = { defaultMode = it },
                                    tagPrefix = "saveRoutine.mode",
                                )
                                Text(
                                    text = defaultMode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IndexLabel("Pin priority lifts")
                        Panel(padding = 14.dp) {
                            Column {
                                lifts.forEachIndexed { index, exercise ->
                                    val isPinned = exercise in pinned
                                    if (index > 0) Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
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
                                            modifier = Modifier.testTag("routinePin.${exercise.rawValue}"),
                                        )
                                    }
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
            }
        }
    }
}

@Composable
fun RoutinesView(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    var selectedRoutine by remember { mutableStateOf<SavedRoutine?>(null) }
    var replacingDay by remember { mutableStateOf<Split?>(null) }
    var renamingRoutine by remember { mutableStateOf<SavedRoutine?>(null) }
    var renameText by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }

    val planDays = remember(store.log.method, store.nextDay) {
        val days = store.log.method.days
        val nextIdx = days.indexOf(store.nextDay)
        if (nextIdx >= 0) days.drop(nextIdx) + days.take(nextIdx) else days
    }

    fun loadDay(day: Split) {
        store.switchTo(day)
        onDismiss()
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
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { creating = true },
                    enabled = store.log.gym != null,
                    modifier = Modifier.testTag("routines.create"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "New routine",
                        tint = if (store.log.gym != null) Brand.accent else Brand.secondary,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Routines",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("routines.done"),
                ) {
                    Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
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
                    if (store.savedRoutines.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("Saved routines")
                            Panel(padding = 0.dp) {
                                store.savedRoutines.forEachIndexed { index, routine ->
                                    if (index > 0) Rule()
                                    SavedRoutineRow(
                                        routine = routine,
                                        onClick = { selectedRoutine = routine },
                                        onRename = {
                                            renameText = routine.name
                                            renamingRoutine = routine
                                        },
                                        onDelete = { store.deleteRoutine(routine.id) },
                                    )
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Your plan · ${store.log.minutes} min")
                        Panel(padding = 0.dp) {
                            planDays.forEachIndexed { index, day ->
                                if (index > 0) Rule()
                                RoutineDayRow(
                                    day = day,
                                    isCurrent = store.split == day && !store.isReplay,
                                    isNext = day == store.nextDay,
                                    onClick = {
                                        when {
                                            store.split == day && !store.isReplay -> onDismiss()
                                            store.hasCustomizedDraft -> replacingDay = day
                                            else -> loadDay(day)
                                        }
                                    },
                                )
                            }
                        }
                        Text(
                            text = "Choose a day to preview the lifts and start your workout on Today.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("This workout only")
                        Panel(padding = 0.dp) {
                            listOf(Split.fresh, Split.light).forEachIndexed { index, day ->
                                if (index > 0) Rule()
                                RoutineDayRow(
                                    day = day,
                                    isCurrent = store.split == day && !store.isReplay,
                                    isNext = false,
                                    onClick = {
                                        when {
                                            store.split == day && !store.isReplay -> onDismiss()
                                            store.hasCustomizedDraft -> replacingDay = day
                                            else -> loadDay(day)
                                        }
                                    },
                                )
                            }
                        }
                        if (store.savedRoutines.isEmpty()) {
                            Text(
                                text = "Save a routine from Today or Journal to reuse it at any gym.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        CustomRoutineBuilderSheet(
            onLoadedToday = {
                creating = false
                onDismiss()
            },
            onDismiss = { creating = false },
        )
    }

    selectedRoutine?.let { routine ->
        RoutineAdaptSheet(
            routine = routine,
            onDismiss = { selectedRoutine = null },
            onApplied = {
                selectedRoutine = null
                onDismiss()
            },
        )
    }

    replacingDay?.let { day ->
        AlertDialog(
            onDismissRequest = { replacingDay = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            shape = PlateShape(12.dp),
            title = { Text("Change today’s workout?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text("${day.rawValue} will replace your current plan on Today. Your saved routines and history stay unchanged.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        replacingDay = null
                        loadDay(day)
                    },
                ) {
                    Text("Load ${day.rawValue}", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { replacingDay = null }) {
                    Text("Keep current workout", color = Brand.accent)
                }
            },
        )
    }

    renamingRoutine?.let { target ->
        val shape = PlateShape(7.dp)
        AlertDialog(
            onDismissRequest = { renamingRoutine = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            shape = PlateShape(12.dp),
            title = { Text("Rename routine", fontWeight = FontWeight.SemiBold) },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(Brand.raised, shape)
                        .border(0.8.dp, Brand.separator, shape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        value = renameText,
                        onValueChange = { renameText = it.replace("\n", "").takeGraphemes(SavedRoutine.nameLimit) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Brand.text),
                        cursorBrush = SolidColor(Brand.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameText.trim().takeGraphemes(SavedRoutine.nameLimit)
                        if (trimmed.isNotEmpty()) {
                            store.updateRoutine(target.copy(name = trimmed))
                        }
                        renamingRoutine = null
                    },
                ) {
                    Text("Save", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingRoutine = null }) {
                    Text("Cancel", color = Brand.secondary)
                }
            },
        )
    }
}

@Composable
private fun SavedRoutineRow(
    routine: SavedRoutine,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val pinnedCount = routine.lifts.count { it.pinned }
    var menuOpen by remember(routine.id) { mutableStateOf(false) }

    val subtitleParts = listOfNotNull(
        routine.sourceGymName?.takeIf { it.isNotEmpty() },
        routine.defaultMode.label,
    ).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .testTag("routines.row.${routine.name}")
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = routine.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                if (pinnedCount > 0) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            Text(
                text = "${routine.lifts.size} ${if (routine.lifts.size == 1) "lift" else "lifts"} · ${routine.split.shortTitle} · ${routine.minutes} min",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = Brand.secondary,
            )
            Text(
                text = subtitleParts,
                style = MaterialTheme.typography.labelSmall,
                color = Brand.secondary,
            )
        }

        Box {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.testTag("routines.menu.${routine.name}"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "More options for ${routine.name}",
                    tint = Brand.secondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = Brand.surface,
            ) {
                DropdownMenuItem(
                    text = { Text("Rename", color = Brand.text) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Edit, contentDescription = null, tint = Brand.accent, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = Brand.danger) },
                    leadingIcon = {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = Brand.danger, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier
                .padding(end = 8.dp)
                .size(18.dp),
        )
    }
}

@Composable
private fun RoutineDayRow(
    day: Split,
    isCurrent: Boolean,
    isNext: Boolean,
    onClick: () -> Unit,
) {
    val title = if (isNext) "${day.rawValue} · Up next" else day.rawValue
    val detail = when (day) {
        Split.full -> "Push · Pull · Legs"
        Split.upper -> "Chest · Shoulders · Back · Arms"
        Split.push, Split.pull, Split.legs, Split.lower ->
            Muscle.entries.filter { it.group in day.groups }.joinToString(" · ") { it.rawValue }
        Split.fresh -> "Prioritize the most recovered muscles."
        Split.light -> "Two shorter sets per lift, without heavy barbell work."
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .testTag("routines.day.${day.rawValue}")
            .semantics(mergeDescendants = true) {
                selected = isCurrent
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (isCurrent) Brand.accent else Brand.text,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
        Icon(
            imageVector = if (isCurrent) Icons.Rounded.CheckCircle else Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = if (isCurrent) Brand.accent else Brand.secondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun CustomRoutineBuilderSheet(
    onLoadedToday: () -> Unit,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    val splitOptions = remember { listOf(Split.full, Split.push, Split.pull, Split.legs, Split.upper, Split.lower) }
    val minuteOptions = remember { listOf(20, 30, 45, 60) }

    var name by remember { mutableStateOf("") }
    var split by remember { mutableStateOf(Split.full) }
    var minutes by remember { mutableIntStateOf(30) }
    var defaultMode by remember { mutableStateOf(RoutineReloadMode.adapt) }
    var exercises by remember { mutableStateOf<List<Exercise>>(emptyList()) }
    var pinned by remember { mutableStateOf<Set<Exercise>>(emptySet()) }
    var addingExercises by remember { mutableStateOf(false) }
    var showSplitMenu by remember { mutableStateOf(false) }
    var showMinutesMenu by remember { mutableStateOf(false) }

    val trimmedName = name.trim()
    val canSave = store.log.gym != null &&
        trimmedName.graphemeCount() in 1..SavedRoutine.nameLimit &&
        exercises.isNotEmpty()

    val eligibleExercises = remember(store.log.gym, store.log.preferences, split) {
        val gym = store.log.gym ?: return@remember emptyList()
        Exercise.entries.filter {
            gym.supports(it) &&
                store.log.preferences[it] != Preference.excluded &&
                !(split == Split.light && it.heavy)
        }
    }

    fun save(loadToday: Boolean): SavedRoutine? {
        val saved = store.saveCustomRoutine(
            name = trimmedName,
            split = split,
            minutes = minutes,
            exercises = exercises,
            pinned = pinned,
            defaultMode = defaultMode,
        ) ?: return null
        if (loadToday) {
            val adaptation = store.adaptRoutine(saved, saved.defaultMode)
            if (adaptation != null) {
                store.applyRoutine(adaptation)
            }
        }
        return saved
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
                    modifier = Modifier.testTag("cancelCustomRoutine"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "New routine",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { if (save(loadToday = false) != null) onDismiss() },
                    enabled = canSave,
                    modifier = Modifier.testTag("saveCustomRoutine"),
                ) {
                    Text(
                        text = "Save",
                        color = if (canSave) Brand.accent else Brand.secondary,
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
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Details")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 40.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (name.isEmpty()) {
                                        Text(
                                            text = "Routine name",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = Brand.secondary,
                                        )
                                    }
                                    BasicTextField(
                                        value = name,
                                        onValueChange = {
                                            name = it.replace("\n", "").replace("\r", "").takeGraphemes(SavedRoutine.nameLimit)
                                        },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Brand.text),
                                        cursorBrush = SolidColor(Brand.accent),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("customRoutineName"),
                                    )
                                }
                                Rule()
                                Box {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clickable(role = Role.DropdownList) { showSplitMenu = true },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Split", style = MaterialTheme.typography.bodyMedium, color = Brand.text, modifier = Modifier.weight(1f))
                                        Text(split.rawValue, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = Brand.accent)
                                        Icon(Icons.Rounded.UnfoldMore, contentDescription = null, tint = Brand.accent, modifier = Modifier.size(16.dp))
                                    }
                                    DropdownMenu(
                                        expanded = showSplitMenu,
                                        onDismissRequest = { showSplitMenu = false },
                                        containerColor = Brand.surface,
                                    ) {
                                        splitOptions.forEach { option ->
                                            DropdownMenuItem(
                                                text = { Text(option.rawValue, color = if (option == split) Brand.accent else Brand.text) },
                                                onClick = {
                                                    showSplitMenu = false
                                                    split = option
                                                },
                                            )
                                        }
                                    }
                                }
                                Rule()
                                Box {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clickable(role = Role.DropdownList) { showMinutesMenu = true },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Duration", style = MaterialTheme.typography.bodyMedium, color = Brand.text, modifier = Modifier.weight(1f))
                                        Text("$minutes min", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular, color = Brand.accent)
                                        Icon(Icons.Rounded.UnfoldMore, contentDescription = null, tint = Brand.accent, modifier = Modifier.size(16.dp))
                                    }
                                    DropdownMenu(
                                        expanded = showMinutesMenu,
                                        onDismissRequest = { showMinutesMenu = false },
                                        containerColor = Brand.surface,
                                    ) {
                                        minuteOptions.forEach { value ->
                                            DropdownMenuItem(
                                                text = { Text("$value min", color = if (value == minutes) Brand.accent else Brand.text) },
                                                onClick = {
                                                    showMinutesMenu = false
                                                    minutes = value
                                                },
                                            )
                                        }
                                    }
                                }
                                Rule()
                                SegmentedPlateChoice(
                                    options = RoutineReloadMode.entries.map { it to it.label },
                                    selected = defaultMode,
                                    onSelect = { defaultMode = it },
                                    tagPrefix = "customRoutine.mode",
                                )
                            }
                        }
                        Text(
                            text = "Weighted lifts are saved without placeholder weights and reviewed when you start.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Exercises (${exercises.size})")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (exercises.isEmpty()) {
                                    Text(
                                        text = "Add one or more exercises to build this routine.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Brand.secondary,
                                    )
                                } else {
                                    exercises.forEachIndexed { index, lift ->
                                        if (index > 0) Rule()
                                        val isPinned = lift in pinned
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(width = 4.dp, height = 28.dp)
                                                        .background(Brand.color(lift.muscle.group), PlateShape(2.dp)),
                                                )
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Text(
                                                        text = lift.title,
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = Brand.text,
                                                    )
                                                    Text(
                                                        text = "${lift.muscle.rawValue} · ${lift.equipmentLabel}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = Brand.secondary,
                                                    )
                                                }
                                                if (isPinned) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.PushPin,
                                                        contentDescription = null,
                                                        tint = Brand.accent,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                                        .semantics {
                                                            contentDescription = if (isPinned) "Unpin ${lift.title}" else "Pin ${lift.title}"
                                                            role = Role.Button
                                                        }
                                                        .clickable(role = Role.Button) {
                                                            pinned = if (isPinned) pinned - lift else pinned + lift
                                                        }
                                                        .padding(horizontal = 4.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(
                                                        imageVector = if (isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                                        contentDescription = null,
                                                        tint = if (isPinned) Brand.accent else Brand.secondary,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Text(
                                                        text = if (isPinned) "Pinned" else "Pin",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = if (isPinned) Brand.accent else Brand.secondary,
                                                    )
                                                }
                                                Spacer(modifier = Modifier.weight(1f))
                                                IconButton(
                                                    onClick = {
                                                        if (index > 0) {
                                                            val copy = exercises.toMutableList()
                                                            val tmp = copy[index]
                                                            copy[index] = copy[index - 1]
                                                            copy[index - 1] = tmp
                                                            exercises = copy
                                                        }
                                                    },
                                                    enabled = index > 0,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ArrowUpward,
                                                        contentDescription = "Move ${lift.title} up",
                                                        tint = if (index > 0) Brand.text else Brand.control.copy(alpha = 0.4f),
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        if (index + 1 < exercises.size) {
                                                            val copy = exercises.toMutableList()
                                                            val tmp = copy[index]
                                                            copy[index] = copy[index + 1]
                                                            copy[index + 1] = tmp
                                                            exercises = copy
                                                        }
                                                    },
                                                    enabled = index + 1 < exercises.size,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ArrowDownward,
                                                        contentDescription = "Move ${lift.title} down",
                                                        tint = if (index + 1 < exercises.size) Brand.text else Brand.control.copy(alpha = 0.4f),
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        exercises = exercises.filterNot { it == lift }
                                                        pinned = pinned - lift
                                                    },
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.DeleteOutline,
                                                        contentDescription = "Remove ${lift.title}",
                                                        tint = Brand.danger,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Rule()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("customRoutineAddExercises")
                                        .clickable(enabled = store.log.gym != null, role = Role.Button) {
                                            addingExercises = true
                                        }
                                        .padding(vertical = 6.dp),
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
                                        text = "Add exercises",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.accent,
                                    )
                                }
                            }
                        }
                    }

                    MainActionButton(
                        text = "Save & Load Today",
                        enabled = canSave && store.log.active == null,
                        onClick = {
                            if (save(loadToday = true) != null) {
                                onLoadedToday()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("saveAndLoadCustomRoutine"),
                    )
                }
            }
        }
    }

    if (addingExercises) {
        val currentGym = store.log.gym
        if (currentGym != null) {
            AddExerciseSheet(
                exercises = eligibleExercises,
                selected = exercises.toSet(),
                gym = currentGym,
                light = split == Split.light,
                canRemoveLast = true,
                onAdd = { lift ->
                    if (lift !in exercises) {
                        exercises = exercises + lift
                    }
                },
                onRemove = { lift ->
                    exercises = exercises.filterNot { it == lift }
                    pinned = pinned - lift
                },
                onDismiss = { addingExercises = false },
            )
        }
    }
}

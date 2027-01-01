package app.hearthfit.android.ui.setup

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.SteelBar
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.AdaptiveColumns
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.HearthSignature
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.TrainingPage
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.android.ui.today.GymEditorSheet
import app.hearthfit.android.ui.today.InventoryEditor
import app.hearthfit.android.ui.today.PlateInventoryPrompt
import app.hearthfit.android.ui.today.SplitMark
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.Preference
import app.hearthfit.core.SetupPlan
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.TrainingSetup

private enum class SetupStep(val title: String) {
    Profile("Your training profile"),
    Training("How do you want to train?"),
    GymChoice("Where are you lifting?"),
    Strength("What have you lifted?"),
    Plan("Your first workout"),
}

@Composable
fun WelcomeView(onFinished: () -> Unit = {}) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)

    val reduceMotion = isReduceMotionEnabled()
    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f

    var step by remember { mutableStateOf(SetupStep.Profile) }
    var setup by remember { mutableStateOf(TrainingSetup(store.log)) }
    var gyms by remember { mutableStateOf(store.log.gyms) }
    var sets by remember {
        mutableStateOf(
            TrainingSetup.benchmarks.map { lift ->
                BenchmarkInput(
                    lift = lift,
                    reference = setup.profile?.references?.get(lift),
                    unit = setup.gym.unit,
                )
            },
        )
    }
    var editingGym by remember { mutableStateOf<Gym?>(null) }
    var editingPlates by remember { mutableStateOf(false) }
    var assembled by remember { mutableStateOf(false) }

    val steps = SetupStep.entries
    val nextStep = steps.firstOrNull { it.ordinal > step.ordinal }
    val actionTitle = when (nextStep) {
        SetupStep.Plan -> "See my plan"
        null -> "Finish setup"
        else -> "Continue"
    }

    fun selectGym(gym: Gym) {
        setup = setup.copy(gym = gym)
        sets = sets.map { entry -> if (entry.isEmpty) entry.copy(unit = gym.unit) else entry }
    }

    fun stageGym(gym: Gym) {
        val idx = gyms.indexOfFirst { it.id == gym.id }
        gyms = if (idx >= 0) {
            gyms.toMutableList().apply { this[idx] = gym }
        } else {
            gyms + gym
        }
        selectGym(gym)
    }

    fun advance() {
        if (step == SetupStep.Profile) {
            setup = setup.withDetails(setup.details.normalized)
        }
        if (step == SetupStep.Strength) {
            if (sets.any { it.invalid }) return
            val refs = (setup.profile ?: StrengthProfile()).references.toMutableMap()
            for (set in sets) {
                val ref = set.reference
                if (ref != null) refs[set.lift] = ref else refs.remove(set.lift)
            }
            val updatedProfile = (setup.profile ?: StrengthProfile()).copy(references = refs)
            setup = setup.copy(profile = if (updatedProfile == StrengthProfile()) null else updatedProfile)
        }
        if (nextStep != null) {
            step = nextStep
        } else {
            if (store.finishSetup(setup)) onFinished()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Progress bar
            val currentCount = steps.count { it.ordinal <= step.ordinal }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 4.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HearthSignature(scale = 0.80f)
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Step $currentCount of ${steps.size}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = Brand.secondary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    steps.forEach { item ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .background(
                                    color = if (item.ordinal <= step.ordinal) Brand.accent else Brand.separator,
                                    shape = PlateShape(2.dp),
                                ),
                        )
                    }
                }
            }

            // Step content
            val heading = when {
                step != SetupStep.Plan -> step.title
                setup.details.normalized.preferredName != null -> "Your plan, ${setup.details.normalized.preferredName}"
                store.log.history.isEmpty() && store.rotation(setup.method) == null -> step.title
                else -> "Your next workout"
            }

            key(step) {
                TrainingPage(
                    modifier = Modifier.weight(1f),
                    spacing = if (step == SetupStep.Profile) 12.dp else 18.dp,
                    usesColumns = true,
                ) { wide ->
                    Text(
                        text = heading,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.7).sp,
                        ),
                        color = Brand.text,
                        modifier = Modifier.semantics { heading() },
                    )

                    when (step) {
                        SetupStep.Profile -> {
                            LaunchedEffect(Unit) { assembled = true }
                            AdaptiveColumns(
                                isWide = wide,
                                leading = {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (!largeType) {
                                            SteelBar(
                                                draftingLines = true,
                                                assembly = if (assembled || reduceMotion) 1f else 0f,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(50.dp),
                                            )
                                        }
                                        SectionHeading("Preferred name (optional)")
                                        val nameShape = PlateShape(10.dp)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 50.dp)
                                                .clip(nameShape)
                                                .background(Brand.surface, nameShape)
                                                .border(1.dp, Brand.separator, nameShape)
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                            contentAlignment = Alignment.CenterStart,
                                        ) {
                                            PreferredNameField(
                                                name = setup.details.preferredName,
                                                onNameChange = { updatedName ->
                                                    setup = setup.withDetails(setup.details.copy(preferredName = updatedName))
                                                },
                                            )
                                        }
                                        Text(
                                            text = "Your name appears on Today. Your profile is saved here and in any JSON backup you export.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                    }
                                },
                                trailing = {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        SectionHeading("How familiar are you with lifting?")
                                        SetupChoice(
                                            title = StrengthProfile.Experience.new.rawValue,
                                            detail = "I’m learning the movements.",
                                            icon = Icons.Rounded.DirectionsWalk,
                                            selected = setup.details.experience == StrengthProfile.Experience.new,
                                            onClick = {
                                                setup = setup.withDetails(setup.details.copy(experience = StrengthProfile.Experience.new))
                                            },
                                            modifier = Modifier.testTag("setup.experience.${StrengthProfile.Experience.new.rawValue}"),
                                        )
                                        SetupChoice(
                                            title = StrengthProfile.Experience.regular.rawValue,
                                            detail = "I lift consistently and know the basics.",
                                            icon = Icons.Rounded.CalendarMonth,
                                            selected = setup.details.experience == StrengthProfile.Experience.regular,
                                            onClick = {
                                                setup = setup.withDetails(setup.details.copy(experience = StrengthProfile.Experience.regular))
                                            },
                                            modifier = Modifier.testTag("setup.experience.${StrengthProfile.Experience.regular.rawValue}"),
                                        )
                                        SetupChoice(
                                            title = StrengthProfile.Experience.experienced.rawValue,
                                            detail = "I’m comfortable planning my own lifts.",
                                            icon = Icons.Rounded.FitnessCenter,
                                            selected = setup.details.experience == StrengthProfile.Experience.experienced,
                                            onClick = {
                                                setup = setup.withDetails(setup.details.copy(experience = StrengthProfile.Experience.experienced))
                                            },
                                            modifier = Modifier.testTag("setup.experience.${StrengthProfile.Experience.experienced.rawValue}"),
                                        )
                                        Panel(padding = 12.dp) {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                ProfileContextChoices(
                                                    profile = setup.details,
                                                    onProfileChange = { setup = setup.withDetails(it) },
                                                    sideBySide = !largeType,
                                                )
                                                Text(
                                                    text = if (setup.details.age == StrengthProfile.AgeBand.under18) {
                                                        "Enter familiar weights. Estimates are for adults. Sex selects the figure in Muscles. Skip shows a neutral figure."
                                                    } else {
                                                        "These optional details help estimate starting weights. Sex also selects the figure in Muscles. Skip shows a neutral figure."
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Brand.secondary,
                                                    modifier = Modifier.testTag("setup.profileGuidance"),
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }

                        SetupStep.Training -> {
                            AdaptiveColumns(
                                isWide = wide,
                                leading = {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        SectionHeading("Training goal")
                                        TrainingGoals(
                                            goal = setup.goal,
                                            onSelect = { setup = setup.copy(goal = it) },
                                        )
                                    }
                                },
                                trailing = {
                                    ScheduleChoices(
                                        setup = setup,
                                        next = store.nextDay(setup.method),
                                        onSetupChange = { setup = it },
                                    )
                                },
                            )
                        }

                        SetupStep.GymChoice -> {
                            AdaptiveColumns(
                                isWide = wide,
                                leading = {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = "Choose a gym and customize its equipment and weights. Only the selected gym changes when you finish setup.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Brand.secondary,
                                        )
                                        gyms.forEach { gym ->
                                            SetupChoice(
                                                title = gym.name,
                                                detail = gym.equipmentSummary,
                                                icon = if (gym.equipment.isEmpty()) Icons.Rounded.SelfImprovement else Icons.Rounded.FitnessCenter,
                                                selected = setup.gym.id == gym.id,
                                                onClick = { selectGym(gym) },
                                                modifier = Modifier.testTag("setup.${gym.name}"),
                                            )
                                        }
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("setup.custom")
                                                .clickable(role = Role.Button) {
                                                    var candidate = "My gym"
                                                    var num = 2
                                                    while (gyms.any { it.name == candidate }) {
                                                        candidate = "My gym $num"
                                                        num += 1
                                                    }
                                                    editingGym = Gym(name = candidate, equipment = emptySet(), unit = setup.gym.unit)
                                                }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AddCircleOutline,
                                                contentDescription = null,
                                                tint = Brand.accent,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Text(
                                                text = "Choose my equipment",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.accent,
                                            )
                                        }
                                    }
                                },
                                trailing = {
                                    val currentGym = setup.gym
                                    val available = Exercise.entries.count {
                                        currentGym.supports(it) && store.log.preferences[it] != Preference.excluded
                                    }
                                    Panel(padding = 15.dp) {
                                        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                            if (Equipment.barbell in currentGym.equipment) {
                                                PlateInventoryPrompt(
                                                    gym = currentGym,
                                                    onEdit = { editingPlates = true },
                                                )
                                                Rule()
                                            }
                                            IndexLabel("Available at ${currentGym.name}")
                                            Text(
                                                text = "$available exercises · ${currentGym.unit.rawValue}",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold).tabular,
                                                color = Brand.text,
                                                modifier = Modifier.testTag("setup.available"),
                                            )
                                            Text(
                                                text = if (currentGym.equipment.isEmpty()) {
                                                    "Bodyweight only"
                                                } else {
                                                    Equipment.entries
                                                        .filter { it in currentGym.equipment }
                                                        .joinToString(" · ") { item ->
                                                            if (item == Equipment.dumbbells && currentGym.singleDumbbell == true) {
                                                                "One dumbbell"
                                                            } else {
                                                                item.label
                                                            }
                                                        }
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.secondary,
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 46.dp)
                                                    .testTag("setup.editGym")
                                                    .clickable(role = Role.Button) { editingGym = currentGym }
                                                    .padding(vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Tune,
                                                    contentDescription = null,
                                                    tint = Brand.accent,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Text(
                                                    text = "Customize equipment",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = Brand.accent,
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }

                        SetupStep.Strength -> {
                            BenchmarkFields(
                                sets = sets,
                                showEstimate = setup.profile?.age != StrengthProfile.AgeBand.under18,
                                onUpdateSet = { index, updated ->
                                    sets = sets.toMutableList().apply { this[index] = updated }
                                },
                            )
                        }

                        SetupStep.Plan -> {
                            val plan = store.setupPlan(setup)
                            if (plan != null) {
                                AdaptiveColumns(
                                    isWide = wide,
                                    leading = {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            SetupPlanSummaryCard(
                                                plan = plan,
                                                setup = setup,
                                                onToggleStartWithSuggestions = {
                                                    setup = setup.copy(startWithSuggestions = it)
                                                },
                                            )
                                            SetupHealthCheck(method = setup.method)
                                        }
                                    },
                                    trailing = {
                                        SetupPlanLiftsList(
                                            plan = plan,
                                            onPreviewLift = { row ->
                                                val lifts = plan.rows.mapNotNull { it.lift }
                                                val routine = if (lifts.size == plan.rows.size) {
                                                    MovementRoutine.from(
                                                        lifts = lifts,
                                                        split = plan.day,
                                                        minutes = plan.minutes,
                                                        focus = row.id,
                                                        unit = plan.gym.unit,
                                                    ) ?: MovementRoutine(row.id)
                                                } else {
                                                    MovementRoutine(row.id)
                                                }
                                                actions.openGuide(GuideRequest(routine = routine))
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Footer
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brand.canvas),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Rule()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (step != SetupStep.Profile) {
                            val backShape = PlateShape(9.dp)
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(backShape)
                                    .background(Brand.surface, backShape)
                                    .testTag("setup.back")
                                    .semantics {
                                        contentDescription = "Back"
                                        role = Role.Button
                                    }
                                    .clickable(role = Role.Button) {
                                        steps.getOrNull(step.ordinal - 1)?.let { step = it }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ChevronLeft,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        MainActionButton(
                            onClick = ::advance,
                            enabled = !(step == SetupStep.Strength && sets.any { it.invalid }),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 50.dp)
                                .testTag("setup.next"),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = actionTitle,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                )
                                if (!largeType) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingGym?.let { gymToEdit ->
        GymEditorSheet(
            gym = gymToEdit,
            onDismiss = { editingGym = null },
            onUse = { updated ->
                stageGym(updated)
                editingGym = null
            },
        )
    }

    if (editingPlates) {
        InventoryEditor(
            item = Equipment.barbell,
            gym = setup.gym,
            onDismiss = { editingPlates = false },
            onApply = { updated ->
                stageGym(updated)
                editingPlates = false
            },
        )
    }
}

@Composable
private fun SetupPlanSummaryCard(
    plan: SetupPlan,
    setup: TrainingSetup,
    onToggleStartWithSuggestions: (Boolean) -> Unit,
) {
    val store = LocalWorkoutStore.current
    val rotation = store.rotation(setup.method)
    val hasWeighted = plan.rows.any { plan.gym.range(it.id) != null }
    val weightGuidance = when {
        plan.rows.any { it.lift == null } ->
            "Some lifts need a weight. On Today, tap Review weights to choose a load or swap a lift."
        setup.startWithSuggestions ->
            "On Today, tap a lift to edit it or Start workout to use the weights below."
        else ->
            "Review your weights in a separate step before starting."
    }

    Panel(padding = 14.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SplitMark(method = setup.method)
                Text(
                    text = setup.method.rawValue,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }

            if (rotation != null) {
                Row(
                    modifier = Modifier.testTag("setup.rotation"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Book,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(16.dp),
                    )
                    Text(
                        text = rotation.reason,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.text,
                    )
                }
            }

            Text(
                text = "${setup.goal.label} · ${setup.days} ${if (setup.days == 1) "day" else "days"} a week · ${setup.details.experience.rawValue}",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
                modifier = Modifier.testTag("setup.experienceSummary"),
            )

            Text(
                text = "${plan.gym.name} · ${plan.minutes} min · ${plan.rows.size} ${if (plan.rows.size == 1) "lift" else "lifts"}",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
            )

            if (hasWeighted) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Start with shown weights",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = setup.startWithSuggestions,
                        onCheckedChange = onToggleStartWithSuggestions,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Brand.onAccent,
                            checkedTrackColor = Brand.accent,
                        ),
                        modifier = Modifier.testTag("setup.quickStart"),
                    )
                }
                Text(
                    text = weightGuidance,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("setup.weightGuidance"),
                )
            } else if (plan.rows.isNotEmpty()) {
                Text(
                    text = "No weights to enter. On Today, tap Guide to see the lifts or Start workout to begin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "Saved on this device. No account required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun SetupPlanLiftsList(
    plan: SetupPlan,
    onPreviewLift: (SetupPlan.Row) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeading(
            title = "${plan.day.rawValue} · Up next",
            modifier = Modifier.padding(bottom = 10.dp),
        )
        if (plan.rows.isEmpty()) {
            Text(
                text = "No lifts match this day. Choose another gym, or finish setup to change your exclusions in Settings.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )
        }
        plan.rows.forEach { row ->
            Rule()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .testTag("setup.lift.${row.id.rawValue}")
                    .clickable(role = Role.Button) { onPreviewLift(row) }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = row.id.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Text(
                        text = row.lift?.trainingSummary(plan.gym.unit) ?: "Choose a weight on Today",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = if (row.lift == null) Brand.caution else Brand.secondary,
                    )
                    val suggestion = row.suggestion
                    if (suggestion != null && plan.gym.range(row.id) != null) {
                        Text(
                            text = suggestion.setupSource,
                            style = MaterialTheme.typography.labelSmall,
                            color = Brand.secondary,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.PlayCircleOutline,
                    contentDescription = "Watch ${row.id.title}",
                    tint = Brand.accent,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Text(
            text = "As you log sets, your actual weights, reps and effort guide future suggestions.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

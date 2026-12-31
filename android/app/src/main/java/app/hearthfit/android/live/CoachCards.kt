package app.hearthfit.android.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.CoachPair
import app.hearthfit.core.CoachPlan
import app.hearthfit.core.CoachPriority
import app.hearthfit.core.CoachSet
import app.hearthfit.core.Exercise
import app.hearthfit.core.GuideClip
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.Split
import app.hearthfit.core.StationNote
import app.hearthfit.core.StrengthReference
import app.hearthfit.core.WeightSuggestion
import app.hearthfit.core.WorkoutTiming
import app.hearthfit.core.loadLabel
import app.hearthfit.core.suggestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun CoachExerciseThumbnail(
    exercise: Exercise,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, exercise) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(MovementGuide.coverAssetPath(exercise)).use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(1.2f)
            .background(Brand.raised),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.FitnessCenter,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
internal fun CoachSegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = remember { PlateShape(cut = 6.dp) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brand.raised, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selectedIndex
            val itemShape = remember { PlateShape(cut = 5.dp) }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(itemShape)
                    .background(if (active) Brand.surface else Color.Transparent, itemShape)
                    .semantics { selected = active }
                    .clickable(role = Role.RadioButton) { onSelect(index) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) Brand.accent else Brand.secondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun CoachStepperRow(
    label: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    decrementDescription: String = "Decrease",
    incrementDescription: String = "Increase",
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val buttonShape = remember { PlateShape(cut = 6.dp) }
            IconButton(
                onClick = onDecrement,
                enabled = canDecrement,
                modifier = Modifier
                    .size(44.dp)
                    .clip(buttonShape)
                    .background(Brand.raised, buttonShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = decrementDescription,
                    tint = if (canDecrement) Brand.accent else Brand.secondary.copy(alpha = 0.45f),
                )
            }
            IconButton(
                onClick = onIncrement,
                enabled = canIncrement,
                modifier = Modifier
                    .size(44.dp)
                    .clip(buttonShape)
                    .background(Brand.raised, buttonShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = incrementDescription,
                    tint = if (canIncrement) Brand.accent else Brand.secondary.copy(alpha = 0.45f),
                )
            }
        }
    }
}

@Composable
fun CoachPlanCard(
    plan: CoachPlan,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var original by remember(plan) { mutableStateOf(false) }
    val lineup = if (original) plan.original else plan.exercises

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("Today only", tint = Brand.accent)
        Text(
            text = "${plan.originalMinutes} → ${plan.request.minutes} minutes",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold).tabular,
            color = Brand.text,
        )
        CoachSegmentedChoice(
            options = listOf("Original", "Proposed"),
            selectedIndex = if (original) 0 else 1,
            onSelect = { original = (it == 0) },
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lineup.forEachIndexed { index, lift ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = String.format(Locale.US, "%02d", index + 1),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Brand.accent,
                    )
                    Text(
                        text = lift.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                    )
                    if (lift in plan.pins) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = Brand.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    if (!original && index in plan.lifts.indices && plan.lifts[index].warmups > 0) {
                        Text(
                            text = "${plan.lifts[index].warmups} warm-ups",
                            style = MaterialTheme.typography.labelSmall,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }
        if (!original) {
            val timing = plan.timing
            Text(
                text = "About ${timing.estimatedMinutes} min · ${timing.workSets} work sets · ${timing.warmups} warm-ups",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                color = Brand.text,
            )
            if (plan.exercises.any { it.heavy }) {
                Text(
                    text = "Heavy sets keep ${WorkoutTiming.heavyRest} seconds of rest.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.text,
                )
            }
            Text(
                text = "Review weights in Today. Your usual time and gym stay the same.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            MainActionButton(
                text = "Use for today",
                onClick = onConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("coachApplyPlan"),
            )
        }
    }
}

@Composable
fun CoachPairCard(
    pair: CoachPair,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifts = pair.before.lifts
    val thumbShape = remember { PlateShape(cut = 6.dp) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("While you wait", tint = Brand.accent)
        Text(
            text = "Pair these lifts?",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = Brand.text,
        )
        listOf(pair.first, pair.second).forEach { i ->
            if (i in lifts.indices) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoachExerciseThumbnail(
                        exercise = lifts[i].exercise,
                        modifier = Modifier
                            .width(66.dp)
                            .clip(thumbShape),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${if (i == pair.first) "A1" else "A2"} · ${lifts[i].exercise.title}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = "${lifts[i].workingSets} work sets",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }
        val nextIndex = lifts.indices.firstOrNull { it >= pair.index && it != pair.first && it != pair.second }
        if (nextIndex != null) {
            Text(
                text = "Then ${lifts[nextIndex].exercise.title}",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
            )
        }
        Text(
            text = "Only unstarted lifts move. Completed sets, warm-ups and the running rest timer stay in place.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
        MainActionButton(
            text = "Pair for now",
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun CoachSetCard(
    initialValue: CoachSet,
    onConfirm: (CoachSet) -> Unit,
    modifier: Modifier = Modifier,
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    val gym = value.gym
    val lift = value.position.exercise
    val range = gym.range(lift)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("Check your set", tint = Brand.accent)
        Text(
            text = lift.title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = Brand.text,
        )

        if (range != null) {
            val index = range.indexAtOrBelow(value.load)
            CoachStepperRow(
                label = "${value.load.loadLabel} ${gym.unit.rawValue}${if (lift.perHand) " each" else ""}",
                canDecrement = index > 0,
                canIncrement = index < range.lastIndex,
                onDecrement = {
                    val next = max(0, index - 1)
                    value = value.copy(load = range.load(next))
                },
                onIncrement = {
                    val next = min(range.lastIndex, index + 1)
                    value = value.copy(load = range.load(next))
                },
                decrementDescription = "Decrease weight",
                incrementDescription = "Increase weight",
            )
        } else if (lift.offersAddedWeight || value.load > 0.0) {
            val step = gym.addedWeightStep
            val maxAdded = gym.addedWeightMaximum
            CoachStepperRow(
                label = "Added ${value.load.loadLabel} ${gym.unit.rawValue}",
                canDecrement = value.load > 0.0,
                canIncrement = value.load + step <= maxAdded + 1e-7,
                onDecrement = {
                    val raw = max(0.0, value.load - step)
                    val snapped = ((raw / step).roundToInt() * step * 100.0).roundToInt() / 100.0
                    value = value.copy(load = max(0.0, snapped))
                },
                onIncrement = {
                    val raw = min(maxAdded, value.load + step)
                    val snapped = ((raw / step).roundToInt() * step * 100.0).roundToInt() / 100.0
                    value = value.copy(load = min(maxAdded, snapped))
                },
                decrementDescription = "Decrease added weight",
                incrementDescription = "Increase added weight",
            )
        } else {
            Text(
                text = "Bodyweight",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
        }

        CoachStepperRow(
            label = "${value.reps} reps",
            canDecrement = value.reps > 1,
            canIncrement = value.reps < 999,
            onDecrement = { value = value.copy(reps = max(1, value.reps - 1)) },
            onIncrement = { value = value.copy(reps = min(999, value.reps + 1)) },
            decrementDescription = "Decrease reps",
            incrementDescription = "Increase reps",
        )

        Text(
            text = "Reps in reserve",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = Brand.text,
        )
        val rirOptions = listOf<Int?>(null, 0, 1, 2, 3, 4)
        val rirLabels = listOf("–", "0", "1", "2", "3", "4+")
        CoachSegmentedChoice(
            options = rirLabels,
            selectedIndex = rirOptions.indexOf(value.effort).coerceAtLeast(0),
            onSelect = { idx -> value = value.copy(effort = rirOptions[idx]) },
        )

        Rule()
        MainActionButton(
            text = "Log ${if (value.position.target.isWarmup) "warm-up" else "set"}",
            onClick = { onConfirm(value) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("coachLogSet"),
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
fun CoachGuideCard(
    clip: GuideClip,
    onOpenFull: ((GuideClip) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val actions = LocalAppActions.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reduceMotion = isReduceMotionEnabled()
    val guide = remember(clip.exercise) { actions.guideFor(clip.exercise) } ?: return

    var whole by remember(clip) { mutableStateOf(false) }
    var isReady by remember(clip) { mutableStateOf(false) }
    var isPlaying by remember(clip) { mutableStateOf(false) }
    var failed by remember(clip) { mutableStateOf(false) }

    val player = remember(clip) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            volume = 0f
        }
    }

    fun configureAndPlay(autoplay: Boolean) {
        val startMs = if (whole) 0L else max(0L, (clip.start * 1000.0).toLong())
        val rawEndMs = if (whole) {
            (guide.clock.duration * 1000.0).toLong()
        } else {
            (clip.end * 1000.0).toLong()
        }
        val endMs = if (rawEndMs > startMs) rawEndMs else C.TIME_END_OF_SOURCE
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse("asset:///${guide.movieAssetPath(clip.angle)}"))
            .setClippingConfiguration(clipping)
            .build()
        isReady = false
        failed = false
        player.setMediaItem(mediaItem)
        player.setPlaybackSpeed(if (!whole && clip.halfSpeed) 0.5f else 1.0f)
        player.prepare()
        player.seekTo(0L)
        player.playWhenReady = autoplay
    }

    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> isReady = true
                    Player.STATE_ENDED -> {
                        isPlaying = false
                        player.playWhenReady = false
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                failed = true
                isPlaying = false
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                player.pause()
            }
        }
        player.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }

    var initialized by remember(clip) { mutableStateOf(false) }
    LaunchedEffect(clip, whole) {
        val autoplay = if (!initialized) !reduceMotion else true
        initialized = true
        configureAndPlay(autoplay = autoplay)
    }

    val angleLabel = guide.angles.getOrElse(clip.angle) { guide.angles.firstOrNull().orEmpty() }
    val clipShape = remember { PlateShape(cut = 8.dp) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IndexLabel("Offline guide · $angleLabel", tint = Brand.accent)
        Text(
            text = clip.exercise.title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
        val segment = clip.phase
        if (segment != null && segment in guide.phase.indices) {
            CoachSegmentedChoice(
                options = listOf(
                    guide.phase[segment] + if (clip.halfSpeed) " · ½×" else "",
                    "Full rep · 1×",
                ),
                selectedIndex = if (whole) 1 else 0,
                onSelect = { whole = (it == 1) },
            )
            if (!whole && segment in guide.cues.indices) {
                Text(
                    text = guide.cues[segment],
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.text,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.2f)
                .clip(clipShape)
                .background(Brand.raised),
            contentAlignment = Alignment.Center,
        ) {
            CoachExerciseThumbnail(
                exercise = clip.exercise,
                modifier = Modifier.fillMaxSize(),
            )
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(AndroidColor.TRANSPARENT)
                        this.player = player
                    }
                },
                update = { view ->
                    if (view.player !== player) view.player = player
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (isReady && !failed) 1f else 0f),
            )
            if (failed) {
                val pillShape = PlateShape(cut = 6.dp)
                Text(
                    text = "This demo is unavailable.",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.text,
                    modifier = Modifier
                        .clip(pillShape)
                        .background(Brand.surface, pillShape)
                        .border(0.75.dp, Brand.separator, pillShape)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainActionButton(
                onClick = {
                    if (isPlaying) {
                        player.pause()
                    } else {
                        configureAndPlay(autoplay = true)
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isPlaying) "Pause" else "Replay")
            }
            if (onOpenFull != null) {
                OutlinedButton(
                    onClick = {
                        player.pause()
                        onOpenFull(clip)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 46.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Fullscreen,
                        contentDescription = "Full screen preview",
                        tint = Brand.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun CoachWeightCard(
    exercise: Exercise,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    val gyms = store.log.gyms.filter { it.supports(exercise) }
    var comparing by remember(exercise) { mutableStateOf<UUID?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    val selectedId = comparing ?: store.log.selectedGymID
    val gym = gyms.firstOrNull { it.id == selectedId } ?: gyms.firstOrNull()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("Planner suggestion", tint = Brand.accent)
        Text(
            text = exercise.title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )

        if (gyms.size > 1 && gym != null) {
            Box {
                OutlinedButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Text("Compare gym: ${gym.name}", color = Brand.accent)
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDown,
                        contentDescription = null,
                        tint = Brand.accent,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Brand.surface,
                ) {
                    gyms.forEach { candidate ->
                        DropdownMenuItem(
                            text = { Text(candidate.name, color = Brand.text) },
                            onClick = {
                                comparing = candidate.id
                                menuExpanded = false
                            },
                        )
                    }
                }
            }
        }

        if (gym != null) {
            val light = (store.log.active?.plan?.split ?: store.split) == Split.light
            Text(
                text = gym.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
            )
            val reason = store.log.suggestion(
                lift = exercise,
                gym = gym,
                light = light,
                at = store.coachDate,
            )
            if (reason != null) {
                reason.load?.let { weight ->
                    Text(
                        text = "${weight.loadLabel} ${gym.unit.rawValue}${if (exercise.perHand) " each" else ""}",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).tabular,
                        color = Brand.text,
                    )
                }
                CoachSuggestionDetail(suggestion = reason, lift = exercise)
            } else {
                Text(
                    text = "No weighted suggestion for this exercise.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.secondary,
                )
            }
        } else {
            Text(
                text = "This lift isn’t available at your saved gyms.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )
        }

        Text(
            text = "Based on your local log. Comparing gyms leaves your current gym and targets unchanged.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun CoachSuggestionDetail(
    suggestion: WeightSuggestion,
    lift: Exercise,
) {
    val dateFormatter = remember { DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()) }

    val source = when (val basis = suggestion.basis) {
        is WeightSuggestion.Basis.History -> {
            val formattedDate = dateFormatter.format(basis.date.atZone(ZoneId.systemDefault()))
            "$formattedDate · ${basis.reference.formatReference(lift.perHand)}"
        }
        is WeightSuggestion.Basis.Reference ->
            "Familiar set · ${basis.reference.formatReference(lift.perHand)}"
        is WeightSuggestion.Basis.Related ->
            "From ${basis.exercise.title.lowercase(Locale.getDefault())} · ${basis.reference.formatReference(basis.exercise.perHand)}"
        WeightSuggestion.Basis.Profile -> "Estimate from your strength profile"
        WeightSuggestion.Basis.Starter -> "Starter estimate"
    }

    val reason = buildString {
        if (suggestion.load == null) {
            append("Below this gym’s minimum. Swap the lift or choose a weight yourself.")
        } else {
            val parts = mutableListOf<String>()
            when (suggestion.change) {
                WeightSuggestion.Change.progress ->
                    parts.add("One step up after two full sessions with reps to spare.")
                WeightSuggestion.Change.missedReps ->
                    parts.add("Lighter to allow for the target reps.")
                WeightSuggestion.Change.highEffort ->
                    parts.add("Lighter after a set with no reps left.")
                WeightSuggestion.Change.returning ->
                    parts.add("Lighter after eight weeks away.")
                WeightSuggestion.Change.repeatLoad -> {
                    val step = suggestion.cappedStep
                    val load = suggestion.load
                    if (step != null && load != null && load > 0.0) {
                        val pct = String.format(Locale.getDefault(), "%.1f%%", (step / load - 1.0) * 100.0)
                        parts.add(
                            "Two sessions qualified. The next step is ${step.loadLabel}, a $pct increase. The planner caps increases at 10%.",
                        )
                    }
                }
            }
            if (suggestion.light) parts.add("Reduced for a light day.")
            if (suggestion.roundedDown) parts.add("Rounded down to fit this gym.")
            append(parts.joinToString(" "))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = source,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = Brand.accent,
            modifier = Modifier.testTag("source.${lift.rawValue}"),
        )
        if (reason.isNotEmpty()) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = if (suggestion.load == null) Brand.caution else Brand.secondary,
            )
        }
    }
}

private fun StrengthReference.formatReference(perHand: Boolean): String =
    "${load.loadLabel} ${unit.rawValue}${if (perHand) " each" else ""} × $reps"

@Composable
fun CoachPriorityCard(
    priority: CoachPriority,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val recent = priority.completion(store.log)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("Next ${priority.split.shortTitle} only", tint = Brand.accent)
        Text(
            text = "Move ${priority.exercise.title} up?",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = Brand.text,
        )
        if (recent.planned > 0) {
            Text(
                text = "When it came last, you reached this lift in ${recent.finished} of ${recent.planned} recent workouts.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.text,
            )
        }
        Text(
            text = "The planner will try it after the opener, respecting pins and equipment. The priority clears after you log work for this lift on a matching day.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
        val existing = store.log.coachPriority
        if (existing != null && existing != priority) {
            Text(
                text = "Replaces your priority for ${existing.exercise.title}.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.caution,
            )
        }
        MainActionButton(
            text = "Try next ${priority.split.shortTitle}",
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun CoachMachineCard(
    initialNote: StationNote,
    onConfirm: (StationNote) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)

    var note by remember(initialNote) { mutableStateOf(initialNote) }
    var gripExpanded by remember { mutableStateOf(false) }
    val exists = store.log.stationNotes?.any { it.id == note.id } == true

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel(store.log.gym?.name ?: "This gym", tint = Brand.accent)
        Text(
            text = note.exercise.title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = Brand.text,
        )
        OutlinedTextField(
            value = note.station,
            onValueChange = { note = note.copy(station = it) },
            label = { Text("Machine location") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand.accent,
                unfocusedBorderColor = Brand.separator,
                focusedLabelColor = Brand.accent,
                unfocusedLabelColor = Brand.secondary,
                focusedTextColor = Brand.text,
                unfocusedTextColor = Brand.text,
                cursorColor = Brand.accent,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        CoachStepperRow(
            label = "Seat ${note.seat}",
            canDecrement = note.seat > 1,
            canIncrement = note.seat < 99,
            onDecrement = { note = note.copy(seat = max(1, note.seat - 1)) },
            onIncrement = { note = note.copy(seat = min(99, note.seat + 1)) },
            decrementDescription = "Decrease seat number",
            incrementDescription = "Increase seat number",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Grip",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
            )
            Box {
                TextButton(
                    onClick = { gripExpanded = true },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(
                        text = note.grip.rawValue.replaceFirstChar { it.uppercaseChar() },
                        color = Brand.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDown,
                        contentDescription = null,
                        tint = Brand.accent,
                    )
                }
                DropdownMenu(
                    expanded = gripExpanded,
                    onDismissRequest = { gripExpanded = false },
                    containerColor = Brand.surface,
                ) {
                    StationNote.Grip.entries.forEach { grip ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = grip.rawValue.replaceFirstChar { it.uppercaseChar() },
                                    color = Brand.text,
                                )
                            },
                            onClick = {
                                note = note.copy(grip = grip)
                                gripExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Text(
            text = "Shown before set one at this gym. This note doesn’t change your load.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
        MainActionButton(
            text = if (exists) "Replace setup" else "Save setup",
            enabled = note.isValid,
            onClick = { onConfirm(note) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun CoachRestCard(
    seconds: Int,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IndexLabel("Rest timer", tint = Brand.accent)
        Text(
            text = if (seconds == 0) {
                "Skip this rest?"
            } else {
                "Adjust rest by ${if (seconds > 0) "+" else ""}$seconds seconds?"
            },
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
        MainActionButton(
            text = "Confirm rest change",
            onClick = onConfirm,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Confirm rest change" },
        )
    }
}

package app.hearthfit.android.live

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Scale
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.CoachCommand
import app.hearthfit.core.CoachPair
import app.hearthfit.core.CoachPlanRequest
import app.hearthfit.core.CoachReview
import app.hearthfit.core.CoachServices
import app.hearthfit.core.LiveConversation
import app.hearthfit.core.LiveError
import app.hearthfit.core.SetPosition
import app.hearthfit.core.SetTarget
import app.hearthfit.core.Split
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.loadLabel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.Locale

@Composable
fun LiveCoachButton(
    recap: Split? = null,
    edited: Pair<SetPosition, SetTarget>? = null,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val hasKeyOrExpired by liveAccess.hasKeyOrExpiredCacheFlow.collectAsState()

    if (hasKeyOrExpired && store.log.strengthProfile?.age != StrengthProfile.AgeBand.under18) {
        IconButton(
            onClick = {
                actions.openLiveCoach(
                    LiveCoachRequest(
                        recapSplit = recap,
                        editedTarget = edited,
                    ),
                )
            },
            modifier = modifier
                .size(44.dp)
                .testTag("openLiveCoach")
                .semantics { contentDescription = "Live Coach. Opens voice controls with the microphone off." },
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = Brand.accent,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveCoachSheet(
    request: LiveCoachRequest,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    val actions = LocalAppActions.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    rememberStoreRevision(store)
    val hasKeyOrExpired by liveAccess.hasKeyOrExpiredCacheFlow.collectAsState()
    val isCacheExpired by liveAccess.isCacheExpiredFlow.collectAsState()

    val liveScope = remember(request) { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    val review = remember(request, store, actions) {
        CoachReview(
            store = store,
            recap = request.recapSplit,
            edited = request.editedTarget,
            guide = { exercise -> actions.guideFor(exercise) },
        )
    }
    val live = remember(review, liveScope) {
        LiveConversation(review = review, scope = liveScope)
    }

    val liveState by live.snapshot.collectAsState()
    val reviewRevision by review.revision.collectAsState()
    val proposal by review.proposalFlow.collectAsState()
    val notice by review.noticeFlow.collectAsState()

    var pendingPermission by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingPermission?.complete(granted)
        pendingPermission = null
    }

    val scrollState = rememberScrollState()

    // Lock draft replanning while Live Coach is open on a draft workout, and guarantee cleanup.
    DisposableEffect(store, live, liveScope) {
        var draftLocked = false
        if (store.log.active == null) {
            store.beginDraftSheet()
            draftLocked = true
        }
        onDispose {
            pendingPermission?.complete(false)
            pendingPermission = null
            live.stop()
            liveScope.cancel()
            if (draftLocked) {
                store.endDraftSheet()
            }
        }
    }

    // Automatically stop Live when backgrounded or interrupted by another window
    // (preserving the system RECORD_AUDIO permission dialog while in State.permission).
    DisposableEffect(lifecycleOwner, live) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> live.stop()
                Lifecycle.Event.ON_PAUSE -> {
                    if (live.state != LiveConversation.State.permission) {
                        live.stop()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Dismiss immediately if the user's API key is forgotten or revoked (keep open when expired to show notice).
    LaunchedEffect(hasKeyOrExpired) {
        if (!hasKeyOrExpired) {
            live.stop()
            onDismiss()
        }
    }

    LaunchedEffect(isCacheExpired) {
        if (isCacheExpired && live.running) {
            live.stop(LiveError.vaultCacheExpired)
        }
    }

    // Scroll back to context when a new proposal arrives.
    LaunchedEffect(proposal?.id) {
        scrollState.animateScrollTo(0)
    }

    fun startLive() {
        if (liveAccess.isCacheExpired) {
            live.stop(LiveError.vaultCacheExpired)
            return
        }
        val services = CoachServices(
            available = {
                liveAccess.configured &&
                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            },
            permission = {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    true
                } else {
                    val deferred = CompletableDeferred<Boolean>()
                    withContext(Dispatchers.Main.immediate) {
                        pendingPermission?.complete(false)
                        pendingPermission = deferred
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    deferred.await()
                }
            },
            connect = { GeminiSocket(access = liveAccess) },
            microphone = {
                CoachAudio(
                    context = context,
                    onInterrupted = { live.stop(LiveError.interrupted) },
                )
            },
        )
        live.start(services)
    }

    fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        runCatching { context.startActivity(intent) }
    }

    val micTitle = when (liveState.state) {
        LiveConversation.State.off -> "Mic off"
        LiveConversation.State.permission -> "Waiting for permission"
        LiveConversation.State.connecting -> "Connecting · Mic off"
        LiveConversation.State.listening -> "Mic on · Google Gemini"
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Live Coach",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                },
                actions = {
                    TextButton(
                        onClick = {
                            live.stop()
                            onDismiss()
                        },
                        modifier = Modifier.testTag("closeLiveCoach"),
                    ) {
                        Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Brand.canvas,
                    titleContentColor = Brand.text,
                ),
            )
        },
        bottomBar = {
            LiveCoachBottomControls(
                restUntil = store.log.active?.restUntil,
                liveState = liveState,
                micTitle = micTitle,
                startEnabled = !isCacheExpired,
                onExtendRest = { store.adjustRest(15) },
                onSkipRest = { store.skipRest() },
                onStartLive = ::startLive,
                onStopLive = { live.stop() },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Context header
                LiveCoachContextHeader(review = review)

                if (isCacheExpired) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.testTag("liveCacheExpiredBanner"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = Brand.caution,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = VAULT_CACHE_EXPIRED_MESSAGE,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = Brand.caution,
                        )
                    }
                }

                // Transient heard / reply transcripts
                if (liveState.heard.isNotEmpty() || liveState.reply.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (liveState.heard.isNotEmpty()) {
                            Text(
                                text = liveState.heard,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                                modifier = Modifier.testTag("liveHeardTranscript"),
                            )
                        }
                        if (liveState.reply.isNotEmpty()) {
                            Text(
                                text = "Gemini · ${liveState.reply}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                                modifier = Modifier.testTag("liveReplyTranscript"),
                            )
                        }
                    }
                }

                // Failure banner
                liveState.failure?.let { failure ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = Brand.caution,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = failure.errorDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.caution,
                            )
                        }
                        if (failure == LiveError.permission) {
                            TextButton(
                                onClick = ::openAppSettings,
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text("Open Android Settings", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Notice
                notice?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.text,
                        modifier = Modifier.testTag("coachNotice"),
                    )
                }

                // Active proposal review card OR Undo + shortcuts
                val currentProposal = proposal
                if (currentProposal != null) {
                    key(currentProposal.id) {
                        Panel(padding = 16.dp) {
                            when (val item = currentProposal.item) {
                                is CoachReview.Item.Plan -> CoachPlanCard(
                                    plan = item.plan,
                                    onConfirm = { review.confirm(currentProposal.id) },
                                )
                                is CoachReview.Item.Pair -> CoachPairCard(
                                    pair = item.pair,
                                    onConfirm = { review.confirm(currentProposal.id) },
                                )
                                is CoachReview.Item.Set -> CoachSetCard(
                                    initialValue = item.set,
                                    onConfirm = { editedSet ->
                                        review.confirm(currentProposal.id, set = editedSet)
                                    },
                                )
                                is CoachReview.Item.Guide -> CoachGuideCard(
                                    clip = item.clip,
                                    onOpenFull = request.onOpenGuideClip,
                                )
                                is CoachReview.Item.Weight -> CoachWeightCard(
                                    exercise = item.exercise,
                                )
                                is CoachReview.Item.Priority -> CoachPriorityCard(
                                    priority = item.priority,
                                    onConfirm = { review.confirm(currentProposal.id) },
                                )
                                is CoachReview.Item.Machine -> CoachMachineCard(
                                    initialNote = item.note,
                                    onConfirm = { editedNote ->
                                        review.confirm(currentProposal.id, machine = editedNote)
                                    },
                                )
                                is CoachReview.Item.Rack -> CoachRackCard(
                                    initialLabels = item.labels,
                                    initialUnit = item.unit,
                                    onStopLive = { live.stop() },
                                    onConfirm = { draft ->
                                        live.stop()
                                        if (review.confirm(currentProposal.id, travel = draft)) {
                                            onDismiss()
                                        }
                                    },
                                )
                                is CoachReview.Item.Rest -> CoachRestCard(
                                    seconds = item.seconds,
                                    onConfirm = { review.confirm(currentProposal.id) },
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = { review.discard() },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("coachDiscard"),
                    ) {
                        Text("Dismiss card", color = Brand.secondary, fontWeight = FontWeight.Medium)
                    }
                } else {
                    // Read reviewRevision so canUndo recomposes on undo/confirm state transitions.
                    val canUndo = remember(reviewRevision, store.log.active) { review.canUndo }
                    if (canUndo) {
                        TextButton(
                            onClick = { review.undo() },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("coachUndo"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Undo last change", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    LiveCoachShortcuts(
                        review = review,
                        running = liveState.running,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveCoachContextHeader(
    review: CoachReview,
) {
    val store = review.store
    val active = store.log.active
    val next = active?.next
    if (active != null && next != null) {
        val target = review.displayedTarget(next)
        val thumbShape = remember { PlateShape(cut = 6.dp) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoachExerciseThumbnail(
                exercise = next.exercise,
                modifier = Modifier
                    .width(66.dp)
                    .clip(thumbShape),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IndexLabel(
                    text = if (next.target.isWarmup) "Warm-up" else "Next set",
                    tint = Brand.accent,
                )
                Text(
                    text = next.exercise.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                val loadPrefix = if (target.load > 0.0) {
                    "${target.load.loadLabel} ${active.plan.gym.unit.rawValue} × "
                } else {
                    ""
                }
                Text(
                    text = "$loadPrefix${target.reps} reps",
                    style = MaterialTheme.typography.bodyMedium.tabular,
                    color = Brand.secondary,
                )
            }
        }
    } else {
        IndexLabel(
            text = review.recap?.let { "${it.shortTitle} recap" } ?: "Today · ${store.split.shortTitle}",
            tint = Brand.accent,
        )
    }
}

@Composable
private fun LiveCoachShortcuts(
    review: CoachReview,
    running: Boolean,
) {
    val store = review.store
    val next = store.log.active?.next
    val recap = review.recap

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeading(if (running) "Try saying" else "Try by voice or tap")
        when {
            next != null -> {
                val reps = review.displayedTarget(next).reps
                CoachShortcutRow(
                    text = "Draft $reps reps",
                    icon = Icons.Rounded.AddCircleOutline,
                    onClick = { review.propose(CoachCommand.DraftSet(reps = reps)) },
                )
                CoachShortcutRow(
                    text = "Show this rep at half speed",
                    icon = Icons.Rounded.SmartDisplay,
                    onClick = { review.propose(CoachCommand.Guide(halfSpeed = true)) },
                )
                CoachShortcutRow(
                    text = "Pair two lifts at the cable",
                    icon = Icons.Rounded.SwapHoriz,
                    onClick = { review.propose(CoachCommand.Pair(CoachPair.Station.cable)) },
                )
                CoachShortcutRow(
                    text = "Why this weight?",
                    icon = Icons.Rounded.Scale,
                    onClick = { review.propose(CoachCommand.Explain()) },
                )
                if (store.log.active?.restUntil != null) {
                    CoachShortcutRow(
                        text = "Add 15 seconds to rest",
                        icon = Icons.Rounded.Timer,
                        onClick = { review.propose(CoachCommand.Rest(15)) },
                    )
                }
            }

            recap != null -> {
                val last = store.completedSummarySession?.plan?.lifts?.lastOrNull()?.exercise
                if (last != null) {
                    CoachShortcutRow(
                        text = "Move ${last.title} up next time",
                        icon = Icons.Rounded.ArrowUpward,
                        onClick = { review.propose(CoachCommand.Prioritize(last, recap)) },
                    )
                }
                Text(
                    text = "You can name any eligible exercise to bring it forward once.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.text,
                )
            }

            else -> {
                CoachShortcutRow(
                    text = "I have 20 minutes today",
                    icon = Icons.Rounded.Schedule,
                    onClick = { review.propose(CoachCommand.Reshape(CoachPlanRequest(minutes = 20))) },
                )
                CoachShortcutRow(
                    text = "Review a hotel dumbbell rack",
                    icon = Icons.Rounded.PhotoLibrary,
                    onClick = { review.propose(CoachCommand.Rack(emptyList(), null)) },
                )
                CoachShortcutRow(
                    text = "Explain the first weight",
                    icon = Icons.Rounded.Scale,
                    onClick = { review.propose(CoachCommand.Explain()) },
                )
                CoachShortcutRow(
                    text = "Show the first exercise",
                    icon = Icons.Rounded.SmartDisplay,
                    onClick = { review.propose(CoachCommand.Guide(halfSpeed = false)) },
                )
            }
        }
        Text(
            text = "For a machine, say its name, location, seat number and grip. To correct a set, repeat the numbers before tapping Log.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun CoachShortcutRow(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val shape = remember { PlateShape(cut = 8.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .background(Brand.surface, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun LiveCoachBottomControls(
    restUntil: Instant?,
    liveState: LiveConversation.Snapshot,
    micTitle: String,
    startEnabled: Boolean = true,
    onExtendRest: () -> Unit,
    onSkipRest: () -> Unit,
    onStartLive: () -> Unit,
    onStopLive: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas)
            .navigationBarsPadding()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Rule()

        if (restUntil != null) {
            LiveRestCountdownRow(
                restUntil = restUntil,
                onExtend = onExtendRest,
                onSkip = onSkipRest,
            )
        }

        if (!liveState.running) {
            Text(
                text = "Start sends mic audio, including nearby voices, to Google using your paid key. Speak privately. Check each draft before saving.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val listening = liveState.state == LiveConversation.State.listening
            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag("liveMicState"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (listening) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                    contentDescription = null,
                    tint = if (listening) Brand.danger else Brand.secondary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = micTitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (listening) Brand.danger else Brand.secondary,
                )
            }

            if (liveState.running) {
                val stopShape = remember { PlateShape(cut = 8.dp) }
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 46.dp)
                        .clip(stopShape)
                        .background(Brand.danger.copy(alpha = 0.14f), stopShape)
                        .clickable(role = Role.Button, onClick = onStopLive)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .testTag("stopLive"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        tint = Brand.danger,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (listening) "Stop Live" else "Cancel",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = Brand.danger,
                    )
                }
            } else {
                MainActionButton(
                    onClick = onStartLive,
                    enabled = startEnabled,
                    modifier = Modifier.testTag("startLive"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Start Live")
                }
            }
        }
    }
}

@Composable
private fun LiveRestCountdownRow(
    restUntil: Instant,
    onExtend: () -> Unit,
    onSkip: () -> Unit,
) {
    var remainingMs by remember(restUntil) {
        mutableLongStateOf(Duration.between(Instant.now(), restUntil).toMillis().coerceAtLeast(0L))
    }

    LaunchedEffect(restUntil) {
        while (true) {
            val left = Duration.between(Instant.now(), restUntil).toMillis()
            if (left <= 0L) {
                remainingMs = 0L
                break
            }
            remainingMs = left
            delay(250L)
        }
    }

    if (remainingMs <= 0L) return

    val totalSeconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val formatted = String.format(Locale.US, "%d:%02d", minutes, seconds)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IndexLabel("Rest", tint = Brand.success)
        Text(
            text = formatted,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold).tabular,
            color = Brand.success,
            modifier = Modifier.testTag("liveRestTimer"),
        )
        Spacer(modifier = Modifier.weight(1f))
        TextButton(
            onClick = onExtend,
            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
        ) {
            Text("+15 s", color = Brand.accent, fontWeight = FontWeight.SemiBold)
        }
        TextButton(
            onClick = onSkip,
            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
        ) {
            Text("Skip", color = Brand.secondary, fontWeight = FontWeight.Medium)
        }
    }
}

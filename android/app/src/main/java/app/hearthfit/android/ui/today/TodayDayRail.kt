package app.hearthfit.android.ui.today

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.ThumbsUpDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.platform.HealthV5ReminderTime
import app.hearthfit.android.platform.MorningReminderNotification
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.health.ActionChip
import app.hearthfit.android.ui.health.ActionChipStyle
import app.hearthfit.android.ui.health.BedtimeTokenPill
import app.hearthfit.android.ui.health.ChamferedPlate
import app.hearthfit.android.ui.health.ColorBlindReadinessBadge
import app.hearthfit.android.ui.health.DailyActivityLoadBar
import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.DayRailStop
import app.hearthfit.android.ui.health.Decision
import app.hearthfit.android.ui.health.EdgeDayMode
import app.hearthfit.android.ui.health.ExpandableDisclosure
import app.hearthfit.android.ui.health.FirstWeekProgressBar
import app.hearthfit.android.ui.health.HealthIndexLabel
import app.hearthfit.android.ui.health.HealthLayout
import app.hearthfit.android.ui.health.HealthMotion
import app.hearthfit.android.ui.health.HealthStatusPill
import app.hearthfit.android.ui.health.HealthTone
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV5Copy
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.InfoBanner
import app.hearthfit.android.ui.health.LabeledReadinessGauge
import app.hearthfit.android.ui.health.NowTimeDivider
import app.hearthfit.android.ui.health.ReadinessBand
import app.hearthfit.android.ui.health.TomorrowPreview
import app.hearthfit.android.ui.health.UnifiedWorkout
import app.hearthfit.android.ui.health.VaultChoice
import app.hearthfit.android.ui.health.VaultConflict
import app.hearthfit.android.ui.health.WhyTopic
import app.hearthfit.android.ui.health.formatVaultConflictChoice
import app.hearthfit.android.ui.health.mergeWorkout
import app.hearthfit.android.ui.health.offlineCacheBannerMessage
import app.hearthfit.android.ui.health.rememberHealthColors
import app.hearthfit.android.ui.health.resolveLocalConflict
import app.hearthfit.android.ui.health.reviewWorkout
import app.hearthfit.android.ui.health.separateWorkout
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.DayPlanKind
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.Preference
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.WorkoutStore
import app.hearthfit.core.WorkoutStoreSnapshot
import app.hearthfit.core.loadLabel
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TodayDayRail(
    gym: Gym,
    store: WorkoutStore,
    snapshot: WorkoutStoreSnapshot,
    liveConfigured: Boolean,
    healthUi: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
    onUndoTriage: () -> Unit = {},
    onEnableMorningReminder: (HealthV5ReminderTime) -> Unit = {},
    onDismissMorningReminder: () -> Unit = {},
    onOpenBodyDetails: () -> Unit,
    onOpenReviewQueue: () -> Unit,
    onOpenFullWorkoutView: () -> Unit,
    onOpenGuide: (Exercise?) -> Unit,
    onOpenRoutines: () -> Unit,
    onOpenWeights: () -> Unit,
    onOpenEquipment: () -> Unit,
    onOpenExerciseDetail: (Exercise, Boolean) -> Unit,
    onStartWorkout: () -> Unit,
) {
    val actions = LocalAppActions.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val colors = rememberHealthColors()
    val fontScale = LocalDensity.current.fontScale
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp

    var showCardioRecordDialog by remember { mutableStateOf(false) }
    var swapSheetExercise by remember { mutableStateOf<Exercise?>(null) }
    var preferenceSheetExercise by remember { mutableStateOf<Exercise?>(null) }
    var originalTomorrowBeforeMove by remember { mutableStateOf<TomorrowPreview?>(null) }
    val warmupExpandedState = remember { mutableStateMapOf<Exercise, Boolean>() }
    val warmupCheckedState = remember { mutableStateMapOf<String, Boolean>() }

    // Post-workout summary screen (05-v5-post-workout.png)
    if (healthUi.showPostWorkoutSummary) {
        PostWorkoutSummaryView(
            healthUi = healthUi,
            onBack = { onUiChange(healthUi.dismissPostWorkoutSummary()) },
            onUiChange = onUiChange,
            onCoreChange = onCoreChange,
            onTriageDecision = onTriageDecision,
        )
        return
    }

    val scrollState = rememberScrollState()
    val activeSplitPill = TodayWorkoutControlsHelper.activeSplitPill(store, snapshot)
    val activeMode = TodayWorkoutControlsHelper.activeMode(store)
    val stats = remember(snapshot.revision, gym, store.minutes, snapshot.split, snapshot.dayPlanOverride) {
        TodayWorkoutControlsHelper.computeWorkoutStats(store, snapshot, gym)
    }
    val planTitle = TodayWorkoutControlsHelper.splitTitle(store, snapshot)
    val readinessScore = healthUi.readinessScore
    val scoreDate = healthUi.scoreDate
    val canUseLighter = store.canUseLighterPlan(readinessScore, scoreDate)
    val canUndoLighter = store.canUndoLighterPlan
    val effectiveIsRestDay = healthUi.edgeDayMode == EdgeDayMode.RestDay || snapshot.dayPlanOverride == DayPlanKind.rest
    val isCardioDay = snapshot.dayPlanOverride == DayPlanKind.cardio
    val effectiveWakeHeadline = HealthV5Copy.wakeVerdictHeadline(
        readinessScore = readinessScore,
        isScheduledDayOff = effectiveIsRestDay,
    )
    val wakeRationale = remember(healthUi, effectiveIsRestDay) {
        buildWakeRationale(healthUi, effectiveIsRestDay)
    }

    val phaseText = when (healthUi.dayPhase) {
        DayPhase.Morning -> "Morning"
        DayPhase.PostWorkout -> "Post-workout"
        DayPhase.Evening -> "Evening"
    }
    val headerSubtitle = remember(healthUi.scoreDate, healthUi.firstWeek, healthUi.travelNotice, phaseText) {
        val datePart = healthUi.firstWeek?.let { "Day ${it.dayNumber}" }
            ?: healthUi.scoreDate.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US))
        val travelPart = healthUi.travelNotice?.let { " · ${it.city} (${it.offsetLabel})" }.orEmpty()
        "$datePart · $phaseText$travelPart"
    }

    val canShowWakeWhy = healthUi.canExplain(WhyTopic.Readiness) ||
        healthUi.firstWeek != null ||
        healthUi.core.day != null

    val tomorrowPreview = healthUi.tomorrowPreview ?: remember(snapshot.revision, gym, healthUi.scoreDate) {
        TodayWorkoutControlsHelper.computeTomorrowPreview(store, gym, healthUi.scoreDate)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(
                        top = 10.dp,
                        bottom = if (healthUi.toastMessage != null || healthUi.canUndo) {
                            HealthLayout.scrollBottomClearance + 76.dp
                        } else {
                            HealthLayout.scrollBottomClearance
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                // Header: date/phase subtitle + Today title + quick utility actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = headerSubtitle,
                            style = HealthType.caption,
                            color = Brand.secondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Today",
                            style = HealthType.pageTitle,
                            color = Brand.text,
                            modifier = Modifier
                                .testTag("today.title")
                                .semantics { heading() },
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (liveConfigured && store.log.strengthProfile?.age != StrengthProfile.AgeBand.under18) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("today.liveCoach")
                                    .semantics {
                                        contentDescription = "Live Coach"
                                        role = Role.Button
                                    }
                                    .clickable(role = Role.Button) {
                                        actions.openLiveCoach(LiveCoachRequest())
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("today.routines")
                                .semantics {
                                    contentDescription = "Routines"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button, onClick = onOpenRoutines),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (store.savedRoutines.isEmpty()) {
                                    Icons.Outlined.BookmarkBorder
                                } else {
                                    Icons.Rounded.Bookmark
                                },
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("today.settings")
                                .semantics {
                                    contentDescription = "Training settings"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) { actions.openSettings() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = Brand.text,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))

                // 1. Wake Stop (verdict leads; all status/permission prompts appear below or as Day Rail stops)
                val wakeNodeColor = colors.readinessColors(healthUi.readinessBand).foreground
                val wakeTimeDisplay = healthUi.wakeTimeLabel?.replace(" ", "\n") ?: "—\nWake"
                DayRailStop(
                    timeLabel = wakeTimeDisplay,
                    isActive = healthUi.dayPhase == DayPhase.Morning && !healthUi.workoutExpanded,
                    showTopLine = false,
                    showBottomLine = true,
                    nodeColor = wakeNodeColor,
                    accessibilityLabel = HealthV5Copy.wakeStopA11yLabel(
                        wakeTime = healthUi.wakeTimeLabel,
                        verdict = effectiveWakeHeadline,
                        score = readinessScore,
                        band = healthUi.readinessBand,
                        verdictReason = wakeRationale,
                    ),
                ) {
                    // Wake meta row: Wake · Training estimate + badge + Why trigger (Polish #1)
                    WrapRow(
                        spacing = HealthLayout.space2,
                        lineSpacing = HealthLayout.space1,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Wake · Training estimate",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                        ColorBlindReadinessBadge(
                            band = healthUi.readinessBand,
                            testTag = "today.readinessBadge",
                        )
                        if (canShowWakeWhy) {
                            val whyLabel = if (readinessScore != null) {
                                "Why $readinessScore?"
                            } else {
                                HealthV5Copy.whyTriggerLabel(hasScore = false)
                            }
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 32.dp)
                                    .testTag("today.whyReadiness")
                                    .clickable(role = Role.Button) {
                                        onUiChange(healthUi.openWhy(WhyTopic.Readiness))
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = whyLabel,
                                    style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.accent,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }

                    val wakeFolded = healthUi.workoutExpanded || healthUi.dayPhase == DayPhase.Evening
                    ChamferedPlate(
                        cut = HealthLayout.chamferMd,
                        containerColor = Brand.surface,
                        borderColor = Brand.separator,
                        contentPadding = PaddingValues(HealthLayout.space4),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        testTag = "today.wakeCard",
                        onClick = if (wakeFolded) onOpenBodyDetails else null,
                    ) {
                        if (wakeFolded) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = effectiveWakeHeadline,
                                        style = HealthType.sectionHeading,
                                        color = Brand.text,
                                        modifier = Modifier.testTag("today.wakeVerdict"),
                                    )
                                    Text(
                                        text = "Readiness ${healthUi.readinessText} · $wakeRationale",
                                        style = HealthType.caption,
                                        color = Brand.secondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            Text(
                                text = effectiveWakeHeadline,
                                style = HealthType.verdict,
                                color = Brand.text,
                                modifier = Modifier.testTag("today.wakeVerdict"),
                            )
                            Text(
                                text = wakeRationale,
                                style = HealthType.body,
                                color = Brand.secondary,
                            )

                            val firstWeek = healthUi.firstWeek
                            if (firstWeek != null && readinessScore == null) {
                                FirstWeekProgressBar(
                                    recordedNights = firstWeek.recordedNights,
                                    accessibilityLabel = HealthV5Copy.readinessGaugeA11yLabel(
                                        score = null,
                                        band = ReadinessBand.Building,
                                        recordedNights = firstWeek.recordedNights,
                                    ),
                                    readyBannerText = if (firstWeek.nightSevenJustArrived) {
                                        HealthV5Copy.FIRST_WEEK_BASELINE_READY
                                    } else {
                                        null
                                    },
                                    captionText = HealthV5Copy.FIRST_WEEK_WAIT_EXPLAINER,
                                    modifier = Modifier.testTag("today.firstWeekProgress"),
                                )
                            } else {
                                LabeledReadinessGauge(
                                    score = readinessScore,
                                    band = healthUi.readinessBand,
                                    usualLow = healthUi.feedMeta?.usualReadinessLow,
                                    usualHigh = healthUi.feedMeta?.usualReadinessHigh,
                                    usualMidpoint = healthUi.feedMeta?.usualReadinessMidpoint,
                                    accessibilityLabel = HealthV5Copy.readinessGaugeA11yLabel(
                                        score = readinessScore,
                                        band = healthUi.readinessBand,
                                        usualLow = healthUi.feedMeta?.usualReadinessLow,
                                        usualHigh = healthUi.feedMeta?.usualReadinessHigh,
                                        recordedNights = healthUi.effectiveBaselineNights,
                                    ),
                                    emptyTrackMessage = healthUi.readinessMissingReason,
                                    modifier = Modifier.testTag("today.readinessGauge"),
                                )
                                if (firstWeek?.nightSevenJustArrived == true) {
                                    FirstWeekProgressBar(
                                        recordedNights = 7,
                                        accessibilityLabel = "7 of 7 nights recorded. Baseline ready.",
                                        readyBannerText = HealthV5Copy.FIRST_WEEK_BASELINE_READY,
                                    )
                                }
                            }

                            WrapRow(
                                spacing = HealthLayout.space3,
                                lineSpacing = HealthLayout.space1,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Readiness ${healthUi.readinessText} · Not medical advice",
                                    style = HealthType.caption,
                                    color = Brand.secondary,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Row(
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 36.dp)
                                        .testTag("today.bodyDetails")
                                        .clickable(role = Role.Button, onClick = onOpenBodyDetails)
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Body details",
                                        style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.accent,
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
                }

                // 2. Contextual Status & Permission Prompts (strictly below the Wake verdict; never modal)
                if (!healthUi.syncError.isNullOrBlank()) {
                    InfoBanner(
                        title = "Vault sync paused",
                        message = healthUi.syncError,
                        tone = HealthTone.Danger,
                        leadingIcon = Icons.Rounded.WarningAmber,
                        chamfered = true,
                        testTag = "today.banner.syncError",
                    )
                }

                healthUi.travelNotice?.let { travel ->
                    InfoBanner(
                        title = "Time zone changed · ${travel.offsetLabel} · ${travel.city}",
                        message = "Wake and bedtime are adjusting to your local clock. No data lost.",
                        tone = HealthTone.Info,
                        leadingIcon = Icons.Rounded.Public,
                        testTag = "today.travelBanner",
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = HealthV5Copy.travelBannerA11yLabel(travel.offsetHours, travel.city)
                        },
                    )
                }

                if (healthUi.core.offline) {
                    InfoBanner(
                        title = "Vault offline${healthUi.lastSyncedLabel?.let { " · Last synced $it" }.orEmpty()}",
                        message = offlineCacheBannerMessage(),
                        tone = HealthTone.Caution,
                        leadingIcon = Icons.Rounded.CloudOff,
                        chamfered = false,
                        testTag = "today.banner.offline",
                    )
                }

                if (healthUi.core.missingPermission) {
                    ChamferedPlate(
                        cut = HealthLayout.chamferMd,
                        containerColor = colors.cautionTone.surface,
                        borderColor = colors.cautionTone.border,
                        contentPadding = PaddingValues(HealthLayout.space4),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        testTag = "today.banner.permission",
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = colors.cautionTone.foreground,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                            ) {
                                Text(
                                    text = "Sleep & HRV read permission off",
                                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.cautionTone.foreground,
                                )
                                Text(
                                    text = "Grant read-only access in Health Connect. Hearth Fit reads signals only and never writes back.",
                                    style = HealthType.caption,
                                    color = Brand.text,
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            ActionChip(
                                text = "Grant read",
                                onClick = { actions.openHealthSettings() },
                                style = ActionChipStyle.Caution,
                                testTag = "today.banner.permission.action",
                            )
                        }
                    }
                }

                val hcDiagnostics = healthUi.healthConnectDiagnostics
                val hcInlineReason = hcDiagnostics.inlineReason?.takeIf { it.isNotBlank() }
                if (hcInlineReason != null && !healthUi.core.missingPermission) {
                    val hcFailureKind = hcDiagnostics.failureKind
                    val hcIsDanger = hcFailureKind == HealthConnectFailureKind.ReadError
                    val hcTone = if (hcIsDanger) colors.dangerTone else colors.cautionTone
                    val hcTitle = when (hcFailureKind) {
                        HealthConnectFailureKind.NotInstalled -> "Health Connect not installed"
                        HealthConnectFailureKind.UpdateRequired -> "Health Connect update required"
                        HealthConnectFailureKind.PermissionMissing -> "Health Connect permissions missing"
                        HealthConnectFailureKind.HistoryPermissionMissing -> "Health Connect 30-day history limit"
                        HealthConnectFailureKind.ReadError -> "Health Connect read error"
                        null -> "Health Connect"
                    }
                    val hcIcon = when (hcFailureKind) {
                        HealthConnectFailureKind.UpdateRequired -> Icons.Rounded.SystemUpdate
                        HealthConnectFailureKind.ReadError -> Icons.Rounded.WarningAmber
                        else -> Icons.Rounded.Lock
                    }
                    val hcActionLabel = when (hcFailureKind) {
                        HealthConnectFailureKind.UpdateRequired -> "Update Health Connect"
                        HealthConnectFailureKind.PermissionMissing,
                        HealthConnectFailureKind.HistoryPermissionMissing -> "Grant read"
                        else -> "Health Connect settings"
                    }
                    ChamferedPlate(
                        cut = HealthLayout.chamferMd,
                        containerColor = hcTone.surface,
                        borderColor = hcTone.border,
                        contentPadding = PaddingValues(HealthLayout.space4),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        testTag = "today.banner.healthConnect",
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = hcIcon,
                                contentDescription = null,
                                tint = hcTone.foreground,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                            ) {
                                Text(
                                    text = hcTitle,
                                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                    color = hcTone.foreground,
                                )
                                Text(
                                    text = hcInlineReason,
                                    style = HealthType.caption,
                                    color = Brand.text,
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            ActionChip(
                                text = hcActionLabel,
                                onClick = { actions.openHealthSettings() },
                                style = ActionChipStyle.Caution,
                                testTag = "today.banner.healthConnect.action",
                            )
                        }
                    }
                }

                // 3. Morning NOW divider (between Wake and Workout)
                if (healthUi.dayPhase != DayPhase.Evening) {
                    NowTimeDivider(
                        timeLabel = "7:45 AM",
                        accessibilityLabel = HealthV5Copy.nowDividerA11yLabel("7:45 AM"),
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .testTag("today.nowDivider"),
                    )
                }

                // 4. Workout Stop (Normal / Expanded / Rest / Missed / Completed + Two Workouts)
                when {
                    effectiveIsRestDay && !healthUi.workoutExpanded -> {
                        DayRailStop(
                            timeLabel = "Day\nOff",
                            isMuted = true,
                            accessibilityLabel = HealthV5Copy.restDayStopA11yLabel(),
                        ) {
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                                Text("Scheduled day off", style = HealthType.caption, color = Brand.secondary)
                                Text("· Active recovery", style = HealthType.caption, color = Brand.secondary)
                            }
                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = Brand.surface,
                                borderColor = Brand.separator,
                                testTag = "today.restDayCard",
                            ) {
                                Text("Rest Day", style = HealthType.metricMd, color = Brand.text)
                                Text(
                                    text = "Active recovery · Walk, stretch, or stay off your feet.",
                                    style = HealthType.sub,
                                    color = Brand.secondary,
                                )
                                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                    ActionChip(
                                        text = "Customize",
                                        onClick = { onUiChange(healthUi.setWorkoutExpanded(true)) },
                                        style = ActionChipStyle.Secondary,
                                        leadingIcon = Icons.Rounded.Tune,
                                        testTag = "today.customizeWorkout",
                                    )
                                    ActionChip(
                                        text = "Log workout anyway",
                                        onClick = {
                                            store.clearDayPlanOverride()
                                            onUiChange(
                                                healthUi.copy(
                                                    edgeDayMode = EdgeDayMode.None,
                                                    workoutExpanded = true,
                                                ),
                                            )
                                        },
                                        style = ActionChipStyle.Outlined,
                                        trailingIcon = Icons.Rounded.ChevronRight,
                                        testTag = "today.logWorkoutAnyway",
                                    )
                                }
                            }
                        }
                    }

                    healthUi.edgeDayMode == EdgeDayMode.MissedWorkout -> {
                        DayRailStop(
                            timeLabel = "8:00\nAM",
                            isMuted = true,
                            accessibilityLabel = HealthV5Copy.missedWorkoutStopA11yLabel(planTitle),
                        ) {
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                                Text("Planned workout", style = HealthType.caption, color = Brand.secondary)
                                Text("· Skipped · No problem", style = HealthType.caption, color = Brand.secondary)
                            }
                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = Brand.surface,
                                borderColor = Brand.separator,
                                testTag = "today.missedWorkoutCard",
                            ) {
                                Text(
                                    text = if (healthUi.missedWorkoutMovedToTomorrow) {
                                        "$planTitle · Moved to tomorrow"
                                    } else {
                                        "$planTitle · Skipped"
                                    },
                                    style = HealthType.metricMd,
                                    color = Brand.text,
                                )
                                Text(
                                    text = if (healthUi.missedWorkoutMovedToTomorrow) {
                                        "Tomorrow’s schedule is updated. Tap Undo anytime to restore."
                                    } else {
                                        "Skipped · No problem. Pick up whenever you are ready."
                                    },
                                    style = HealthType.sub,
                                    color = Brand.secondary,
                                )
                                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                    if (!healthUi.missedWorkoutMovedToTomorrow) {
                                        ActionChip(
                                            text = "Move to tomorrow",
                                            onClick = {
                                                originalTomorrowBeforeMove = healthUi.tomorrowPreview
                                                val opening = store.exercises.firstOrNull()?.title.orEmpty()
                                                onUiChange(
                                                    healthUi.moveMissedWorkoutToTomorrow(
                                                        planTitle = planTitle,
                                                        durationMinutes = stats.minutes,
                                                        totalSets = stats.totalSets,
                                                        openingSummary = opening,
                                                    ),
                                                )
                                            },
                                            style = ActionChipStyle.Secondary,
                                            testTag = "today.moveToTomorrow",
                                        )
                                        ActionChip(
                                            text = "Log anyway",
                                            onClick = onStartWorkout,
                                            style = ActionChipStyle.Outlined,
                                            trailingIcon = Icons.Rounded.ChevronRight,
                                            testTag = "today.logAnyway",
                                        )
                                    } else {
                                        ActionChip(
                                            text = "Undo",
                                            onClick = {
                                                onUiChange(healthUi.undoMoveMissedWorkout(originalTomorrowBeforeMove))
                                            },
                                            style = ActionChipStyle.Caution,
                                            testTag = "today.undoMoveToTomorrow",
                                        )
                                    }
                                }
                            }
                        }
                    }

                    (healthUi.dayPhase == DayPhase.Evening && healthUi.canonicalWorkouts.isNotEmpty()) ||
                        healthUi.edgeDayMode == EdgeDayMode.TwoWorkouts -> {
                        val primaryCompleted = healthUi.canonicalWorkouts.firstOrNull()
                        val completedTitle = primaryCompleted?.title ?: planTitle
                        val completedLoad = primaryCompleted?.load?.let(::formatOneDecimal) ?: "52.0"
                        val effort = primaryCompleted?.effort ?: 5
                        DayRailStop(
                            timeLabel = "8:00\nAM",
                            nodeColor = Brand.success,
                        ) {
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                                Text("Completed workout", style = HealthType.caption, color = Brand.secondary)
                                Text("+$completedLoad load", style = HealthType.captionTabular, color = Brand.accent)
                            }
                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = Brand.surface,
                                borderColor = Brand.separator,
                                testTag = "today.completedWorkoutCard",
                            ) {
                                WrapRow(
                                    spacing = HealthLayout.space2,
                                    lineSpacing = HealthLayout.space1,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f, fill = false),
                                    ) {
                                        Text(completedTitle, style = HealthType.metricMd, color = Brand.text)
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Completed",
                                            tint = Brand.success,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 36.dp)
                                            .testTag("today.openPostWorkoutSummary")
                                            .clickable(role = Role.Button) {
                                                onUiChange(healthUi.openPostWorkoutSummary())
                                            }
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Summary",
                                            style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = null,
                                            tint = Brand.accent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = stats.statsLine,
                                    style = HealthType.subTabular,
                                    color = Brand.secondary,
                                )
                                Row(
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                                        .clickable(enabled = primaryCompleted != null, role = Role.Button) {
                                            primaryCompleted?.let { onUiChange(healthUi.openEffortReview(it)) }
                                        }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Workout effort rating: $effort/10 · How hard did it feel?",
                                        style = HealthType.sub.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.accent,
                                    )
                                }
                            }
                        }

                        // Second workout stop (Two Workouts edge day)
                        healthUi.secondWorkout?.let { second ->
                            val totalLoad = healthUi.core.metrics?.strain
                            val secondWorkoutRecord = healthUi.canonicalWorkouts.getOrNull(1)
                            DayRailStop(
                                timeLabel = second.timeLabel.replace(" ", "\n"),
                                nodeColor = Brand.success,
                                accessibilityLabel = HealthV5Copy.secondWorkoutStopA11yLabel(
                                    title = second.title,
                                    durationMin = second.durationMinutes,
                                    distanceKm = second.distanceKm,
                                    combinedDailyLoad = totalLoad,
                                    timeLabel = second.timeLabel,
                                ),
                            ) {
                                WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                                    Text("Second workout", style = HealthType.caption, color = Brand.secondary)
                                    secondWorkoutRecord?.load?.let { load ->
                                        Text("+${formatOneDecimal(load)} load", style = HealthType.captionTabular, color = Brand.accent)
                                    }
                                }
                                ChamferedPlate(
                                    cut = HealthLayout.chamferMd,
                                    containerColor = Brand.surface,
                                    borderColor = Brand.separator,
                                    testTag = "today.secondWorkoutCard",
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(second.title, style = HealthType.metricMd, color = Brand.text)
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Completed",
                                            tint = Brand.success,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    val distPart = second.distanceKm?.let {
                                        String.format(Locale.US, " · %.1f km", it)
                                    }.orEmpty()
                                    val sourcePart = secondWorkoutRecord?.primary?.source?.takeIf { it.isNotBlank() }
                                        ?.let { " · $it" }.orEmpty()
                                    Text(
                                        text = "${second.durationMinutes} min$distPart$sourcePart",
                                        style = HealthType.subTabular,
                                        color = Brand.secondary,
                                    )
                                    if (totalLoad != null) {
                                        Text(
                                            text = "Combined daily activity load: ${formatOneDecimal(totalLoad)}",
                                            style = HealthType.subTabular.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        // Planned Workout Stop (Collapsed or Expanded 1-tap controls; also handles saved Cardio & Rest)
                        DayRailStop(
                            timeLabel = if (effectiveIsRestDay) "Day\nOff" else "8:00\nAM",
                            isActive = healthUi.workoutExpanded,
                            nodeColor = if (healthUi.workoutExpanded) Brand.accent else colors.dayRail.node,
                            accessibilityLabel = HealthV5Copy.workoutStopA11yLabel(
                                planName = planTitle,
                                mode = activeMode.label,
                                durationMin = stats.minutes ?: 0,
                                totalSets = stats.totalSets ?: 0,
                                volumeText = stats.volumeText ?: "—",
                                expanded = healthUi.workoutExpanded,
                            ),
                        ) {
                            WrapRow(
                                spacing = HealthLayout.space2,
                                lineSpacing = 2.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = when {
                                        isCardioDay -> "Cardio · Saved plan"
                                        effectiveIsRestDay -> "Scheduled day off"
                                        else -> "Workout · ${activeMode.label}"
                                    },
                                    style = HealthType.caption,
                                    color = Brand.secondary,
                                )
                                stats.totalSets?.let { totalSets ->
                                    Text(
                                        text = "0 of $totalSets sets",
                                        style = HealthType.captionTabular,
                                        color = Brand.secondary,
                                    )
                                }
                            }

                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = Brand.surface,
                                borderColor = if (healthUi.workoutExpanded) Brand.accent.copy(alpha = 0.45f) else Brand.separator,
                                contentPadding = PaddingValues(HealthLayout.space4),
                                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                                testTag = "today.workoutCard",
                            ) {
                                // Polish #3: Responsive Workout Header — stack Customize/Full view cleanly BELOW stats on narrow phones (<=416dp) or large text!
                                val stackActionsBelow = screenWidthDp <= 416.dp || fontScale >= 1.3f

                                val titleAndStats: @Composable () -> Unit = {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            text = planTitle,
                                            style = HealthType.metricMd,
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = when {
                                                isCardioDay -> "Record on watch or Peloton · merges automatically"
                                                effectiveIsRestDay -> "Active recovery · Walk, stretch, or stay off your feet"
                                                else -> stats.statsLine
                                            },
                                            style = HealthType.subTabular,
                                            color = Brand.secondary,
                                        )
                                    }
                                }

                                val headerActions: @Composable () -> Unit = {
                                    WrapRow(
                                        spacing = HealthLayout.space2,
                                        lineSpacing = HealthLayout.space1,
                                    ) {
                                        ActionChip(
                                            text = if (healthUi.workoutExpanded) "Done" else "Customize",
                                            onClick = { onUiChange(healthUi.toggleWorkoutExpanded()) },
                                            style = if (healthUi.workoutExpanded) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                                            leadingIcon = Icons.Rounded.Tune,
                                            testTag = "today.customizeWorkout",
                                        )
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                                                .testTag("today.fullView")
                                                .clickable(role = Role.Button, onClick = onOpenFullWorkoutView)
                                                .padding(horizontal = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "Full view",
                                                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.accent,
                                                maxLines = 1,
                                                softWrap = false,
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

                                if (stackActionsBelow) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                                    ) {
                                        titleAndStats()
                                        headerActions()
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            titleAndStats()
                                        }
                                        headerActions()
                                    }
                                }

                                // Criterion 31: Low-readiness non-binding lighter plan opt-in & 1-tap Undo
                                val showLighterCall =
                                    (healthUi.core.suggestLighterDay && readinessScore != null) || canUndoLighter
                                if (showLighterCall) {
                                    TodayLighterPlanCallSection(
                                        readinessScore = readinessScore,
                                        canUseLighter = canUseLighter,
                                        canUndoLighter = canUndoLighter,
                                        previewExpanded = healthUi.core.lighterPreview && !canUndoLighter,
                                        plannedDayLabel = store.nextDay.shortTitle,
                                        lighterPreview = remember(snapshot.revision, gym, store.minutes, healthUi.core.lighterPreview) {
                                            if (healthUi.core.lighterPreview && !canUndoLighter) {
                                                TodayWorkoutControlsHelper.lighterPlanPreview(store, gym)
                                            } else {
                                                emptyList()
                                            }
                                        },
                                        onUseLighterPlan = {
                                            store.useLighterPlan(readinessScore, scoreDate)
                                        },
                                        onTogglePreview = {
                                            if (healthUi.core.lighterPreview) {
                                                onCoreChange { it.copy(lighterPreview = false) }
                                            } else {
                                                onCoreChange { it.previewLighter() }
                                            }
                                        },
                                        onKeepPlanned = { onCoreChange { it.keepPlanned() } },
                                        onUndoLighterPlan = { store.undoLighterPlan() },
                                    )
                                }

                                // Collapsed quick actions + opening lift preview (preserving existing testTags!)
                                if (!healthUi.workoutExpanded) {
                                    // Onboarding v2: 2-tap Bodyweight Quick Set on fresh installs (never invents starter weights).
                                    val bwCandidate = store.quickLogCandidate?.takeIf { it.isBodyweight }
                                    if (store.needsWeights && !isCardioDay && !effectiveIsRestDay && store.log.active == null && bwCandidate != null) {
                                        var quickLogOpen by remember(bwCandidate.exercise) { mutableStateOf(false) }
                                        var quickLogReps by remember(bwCandidate.exercise) { mutableStateOf(bwCandidate.reps) }
                                        Column(
                                            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                                            modifier = Modifier.fillMaxWidth().testTag("today.quickLog.card"),
                                        ) {
                                            Text(
                                                text = "${bwCandidate.exercise.title} · Quick start",
                                                style = HealthType.sectionHeading,
                                                color = Brand.text,
                                            )
                                            Text(
                                                text = "Bodyweight first set — Hearth Fit never invents starter weights.",
                                                style = HealthType.caption,
                                                color = Brand.secondary,
                                            )
                                            if (quickLogOpen) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(PlateShape(HealthLayout.chamferSm))
                                                        .background(Brand.canvas)
                                                        .border(1.dp, Brand.separator, PlateShape(HealthLayout.chamferSm))
                                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = "${bwCandidate.exercise.title} · Bodyweight",
                                                        style = HealthType.sub,
                                                        color = Brand.text,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        ActionChip(
                                                            text = "−",
                                                            onClick = { quickLogReps = (quickLogReps - 1).coerceAtLeast(1) },
                                                            style = ActionChipStyle.Secondary,
                                                            testTag = "today.quickLog.minus",
                                                        )
                                                        Text(
                                                            text = "× $quickLogReps",
                                                            style = HealthType.sub.copy(fontFeatureSettings = "tnum"),
                                                            color = Brand.text,
                                                        )
                                                        ActionChip(
                                                            text = "+",
                                                            onClick = { quickLogReps = (quickLogReps + 1).coerceAtMost(100) },
                                                            style = ActionChipStyle.Secondary,
                                                            testTag = "today.quickLog.plus",
                                                        )
                                                    }
                                                }
                                                MainActionButton(
                                                    onClick = {
                                                        val loggedReps = quickLogReps
                                                        if (store.quickLogSet(reps = loggedReps)) {
                                                            quickLogOpen = false
                                                            onUiChange(
                                                                healthUi.withToast("Saved ${bwCandidate.exercise.title}, bodyweight × $loggedReps"),
                                                            )
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth().testTag("today.quickLog.saveSet"),
                                                ) {
                                                    Text("Save set")
                                                }
                                            } else {
                                                MainActionButton(
                                                    onClick = {
                                                        quickLogReps = bwCandidate.reps
                                                        quickLogOpen = true
                                                    },
                                                    modifier = Modifier.fillMaxWidth().testTag("today.quickLog.open"),
                                                ) {
                                                    Text("+ Log a set")
                                                }
                                            }
                                        }
                                    }

                                    WrapRow(
                                        spacing = HealthLayout.space2,
                                        lineSpacing = HealthLayout.space2,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        MainActionButton(
                                            onClick = {
                                                if (isCardioDay) {
                                                    showCardioRecordDialog = true
                                                } else {
                                                    onStartWorkout()
                                                }
                                            },
                                            modifier = Modifier.testTag("today.startWorkout"),
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Text(
                                                    when {
                                                        isCardioDay -> "Start cardio"
                                                        store.needsWeights -> "Review weights"
                                                        else -> "Start workout"
                                                    },
                                                )
                                            }
                                        }
                                        if (!isCardioDay) {
                                            ActionChip(
                                                text = "Guide",
                                                onClick = { onOpenGuide(null) },
                                                style = ActionChipStyle.Secondary,
                                                leadingIcon = Icons.Rounded.PlayCircleOutline,
                                                testTag = "today.guide",
                                            )
                                        }
                                    }

                                    // Opening lift row with quick Pin/Swap so existing instrumented tests stay green
                                    if (!isCardioDay) store.exercises.firstOrNull()?.let { firstLift ->
                                        val isHeld = firstLift in snapshot.held
                                        val nextLine = TodayWorkoutControlsHelper.formatNextLiftSummary(store, gym)
                                            ?: "Next: ${firstLift.title}"
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("today.exercise.${firstLift.rawValue}")
                                                .clickable(role = Role.Button) {
                                                    onOpenExerciseDetail(firstLift, false)
                                                },
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = nextLine,
                                                style = HealthType.sub,
                                                color = Brand.secondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(44.dp)
                                                        .testTag("today.hold.${firstLift.rawValue}")
                                                        .semantics {
                                                            contentDescription = if (isHeld) {
                                                                "Release ${firstLift.title}"
                                                            } else {
                                                                "Hold ${firstLift.title}"
                                                            }
                                                            role = Role.Button
                                                        }
                                                        .clickable(role = Role.Button) {
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            store.toggleHold(firstLift)
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = if (isHeld) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                                        contentDescription = null,
                                                        tint = if (isHeld) Brand.accent else Brand.secondary,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .size(44.dp)
                                                        .testTag("today.swap.${firstLift.rawValue}")
                                                        .semantics {
                                                            contentDescription = "Swap ${firstLift.title}"
                                                            role = Role.Button
                                                        }
                                                        .clickable(role = Role.Button) {
                                                            onOpenExerciseDetail(firstLift, true)
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.SwapHoriz,
                                                        contentDescription = null,
                                                        tint = Brand.secondary,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    // Expanded 1-tap Old-Today Controls (02-v5-today-workout-controls.png)
                                    Rule()

                                    // 1. Workout type (8 Split pills)
                                    Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                                        Text(
                                            text = "Workout type",
                                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.secondary,
                                        )
                                        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                            V5WorkoutSplitPill.entries.forEach { pill ->
                                                val selected = pill == activeSplitPill
                                                ActionChip(
                                                    text = pill.label,
                                                    onClick = {
                                                        TodayWorkoutControlsHelper.applySplitPill(pill, store)
                                                        if (pill != V5WorkoutSplitPill.Rest && healthUi.edgeDayMode == EdgeDayMode.RestDay) {
                                                            onUiChange(healthUi.copy(edgeDayMode = EdgeDayMode.None))
                                                        }
                                                    },
                                                    style = if (selected) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                                                    testTag = "today.split.${pill.name}",
                                                )
                                            }
                                        }
                                    }

                                    // 2. Session pace & mix (Normal / Quick / Light + Mix unpinned lifts)
                                    Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                                        Text(
                                            text = "Session pace & mix",
                                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.secondary,
                                        )
                                        val canMix = TodayWorkoutControlsHelper.canMixUnpinned(store, snapshot.held)
                                        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                            V5WorkoutMode.entries.forEach { mode ->
                                                val selected = mode == activeMode && snapshot.dayPlanOverride == null
                                                ActionChip(
                                                    text = mode.label,
                                                    onClick = {
                                                        TodayWorkoutControlsHelper.applyMode(mode, store)
                                                    },
                                                    style = if (selected) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                                                    testTag = "today.mode.${mode.name}",
                                                )
                                            }
                                            ActionChip(
                                                text = if (canMix) "Mix unpinned lifts" else "No exercises to mix",
                                                onClick = { store.shuffle() },
                                                style = ActionChipStyle.Secondary,
                                                enabled = canMix,
                                                leadingIcon = Icons.Rounded.Shuffle,
                                                testTag = "today.mix",
                                            )
                                        }
                                    }

                                    // Inline Undo banner inside expanded controls
                                    val undoLabel = when {
                                        canUndoLighter -> "Using lighter plan for today"
                                        store.lineupChangeLabel != null -> "Exercise changed"
                                        else -> null
                                    }
                                    if (undoLabel != null) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(PlateShape(HealthLayout.chamferSm))
                                                .background(Brand.raised)
                                                .padding(horizontal = 12.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = undoLabel,
                                                style = HealthType.sub,
                                                color = Brand.text,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(
                                                onClick = {
                                                    if (canUndoLighter) {
                                                        store.undoLighterPlan()
                                                    } else {
                                                        store.undoLineupChange()
                                                    }
                                                },
                                                modifier = Modifier.testTag("today.undoLineupChange"),
                                            ) {
                                                Text("Undo", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }

                                    // 3. Per-exercise cards with Pin / Swap / Like-Avoid / Warm-up ramp
                                    when (snapshot.dayPlanOverride) {
                                        DayPlanKind.cardio -> {
                                            ChamferedPlate(
                                                cut = HealthLayout.chamferSm,
                                                containerColor = Brand.raised,
                                                borderColor = Brand.separator,
                                                testTag = "today.cardioPlanCard",
                                            ) {
                                                Text("Cardio day saved", style = HealthType.sectionHeading, color = Brand.text)
                                                Text(
                                                    text = "Record it on your watch or Peloton — it'll merge here.",
                                                    style = HealthType.sub,
                                                    color = Brand.secondary,
                                                )
                                            }
                                        }

                                        DayPlanKind.rest -> {
                                            ChamferedPlate(
                                                cut = HealthLayout.chamferSm,
                                                containerColor = Brand.raised,
                                                borderColor = Brand.separator,
                                                testTag = "today.restPlanCard",
                                            ) {
                                                Text("Rest day saved", style = HealthType.sectionHeading, color = Brand.text)
                                                Text(
                                                    text = "Active recovery · Walk, stretch, or stay off your feet.",
                                                    style = HealthType.sub,
                                                    color = Brand.secondary,
                                                )
                                            }
                                        }

                                        null -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                                                store.exercises.forEach { lift ->
                                                    val isHeld = lift in snapshot.held
                                                    val preview = store.preview(lift)
                                                    val warmupSplit = TodayWorkoutControlsHelper.warmupSplit(store, lift)
                                                    val preference = store.log.preferences[lift] ?: Preference.neutral
                                                    val isWarmupExpanded = warmupExpandedState.getOrPut(lift) {
                                                        warmupSplit.autoExpanded
                                                    }

                                                    ExpandedExerciseControlCard(
                                                        lift = lift,
                                                        gym = gym,
                                                        plannedSummary = TodayWorkoutControlsHelper.formatPlannedSetsSummary(preview, gym.unit),
                                                        held = isHeld,
                                                        preference = preference,
                                                        warmupSplit = warmupSplit,
                                                        warmupExpanded = isWarmupExpanded,
                                                        isWarmupChecked = { idx -> warmupCheckedState["${lift.rawValue}:$idx"] == true },
                                                        onToggleWarmupChecked = { idx ->
                                                            val key = "${lift.rawValue}:$idx"
                                                            warmupCheckedState[key] = !(warmupCheckedState[key] ?: false)
                                                        },
                                                        onToggleWarmupExpanded = {
                                                            warmupExpandedState[lift] = !isWarmupExpanded
                                                        },
                                                        onOpenDetail = { onOpenExerciseDetail(lift, false) },
                                                        onTogglePin = {
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            store.toggleHold(lift)
                                                        },
                                                        onSwap = { swapSheetExercise = lift },
                                                        onPreference = { preferenceSheetExercise = lift },
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // Expanded bottom actions: Start workout / Start cardio, Guide, Weights, Equipment
                                    WrapRow(
                                        spacing = HealthLayout.space2,
                                        lineSpacing = HealthLayout.space2,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        MainActionButton(
                                            onClick = {
                                                if (isCardioDay) {
                                                    showCardioRecordDialog = true
                                                } else {
                                                    onStartWorkout()
                                                }
                                            },
                                            modifier = Modifier.testTag("today.startWorkout"),
                                        ) {
                                            Text(
                                                when {
                                                    isCardioDay -> "Start cardio"
                                                    store.needsWeights -> "Review weights"
                                                    else -> "Start workout"
                                                },
                                            )
                                        }
                                        if (!isCardioDay && !effectiveIsRestDay) {
                                            ActionChip(
                                                text = "Guide",
                                                onClick = { onOpenGuide(null) },
                                                style = ActionChipStyle.Secondary,
                                                leadingIcon = Icons.Rounded.PlayCircleOutline,
                                                testTag = "today.guide",
                                            )
                                            if (store.exercises.any { gym.range(it) != null }) {
                                                ActionChip(
                                                    text = "Weights",
                                                    onClick = onOpenWeights,
                                                    style = ActionChipStyle.Secondary,
                                                )
                                            }
                                            ActionChip(
                                                text = "Equipment",
                                                onClick = onOpenEquipment,
                                                style = ActionChipStyle.Secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Onboarding v2: Pending approval & one-time upgrade cards strictly AFTER Wake & Workout.
                val onboardingStore = LocalOnboardingV2Store.current
                val onboardingState = onboardingStore?.state?.collectAsState()?.value
                val contextForAccount = LocalContext.current
                val accountState = (contextForAccount.applicationContext as? HearthFitApplication)
                    ?.accountConnectionManager
                    ?.state
                    ?.collectAsState()
                    ?.value ?: AccountConnectionUiState()
                val pendingApproval = accountState.phase as? AccountPairingPhase.AwaitingApproval
                if (pendingApproval != null && onboardingState?.pendingApprovalCardDismissed != true) {
                    val digits = pendingApproval.matchCode.filter(Char::isDigit)
                    val formattedCode = if (digits.length == 6) "${digits.take(3)}  ${digits.drop(3)}" else pendingApproval.matchCode
                    DayRailStop(
                        timeLabel = "Sync",
                        isMuted = true,
                        nodeColor = Brand.caution,
                        accessibilityLabel = "Sync status, approval pending on ${pendingApproval.vault.deviceName}",
                    ) {
                        ChamferedPlate(
                            cut = HealthLayout.chamferMd,
                            containerColor = Brand.surface,
                            borderColor = Brand.caution.copy(alpha = 0.45f),
                            contentPadding = PaddingValues(HealthLayout.space4),
                            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            testTag = "today.stop.pendingApproval",
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Approve this phone on ${pendingApproval.vault.deviceName}",
                                    style = HealthType.sectionHeading,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { onboardingStore?.dismissPendingApprovalCard() },
                                    modifier = Modifier.testTag("today.pendingApproval.dismiss"),
                                ) {
                                    Text("Hide", color = Brand.secondary)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Matching code", style = HealthType.caption, color = Brand.secondary)
                                Text(
                                    text = formattedCode,
                                    style = HealthType.sectionHeading.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = Brand.text,
                                    modifier = Modifier.testTag("today.pendingApproval.code"),
                                )
                            }
                            Text(
                                text = "Retrying silently in the background. You can keep logging workouts locally until approved.",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                            ActionChip(
                                text = "Pair with QR or code",
                                onClick = { actions.openVaultAccount() },
                                style = ActionChipStyle.Secondary,
                                testTag = "today.pendingApproval.manualPair",
                            )
                        }
                    }
                }

                if (onboardingState?.shouldShowUpgradeLinkGoogleCard == true) {
                    DayRailStop(
                        timeLabel = "Sync",
                        isMuted = true,
                        nodeColor = Brand.secondary,
                        accessibilityLabel = "Optional sync upgrade. Link Google to find your vault from other devices.",
                    ) {
                        ChamferedPlate(
                            cut = HealthLayout.chamferMd,
                            containerColor = Brand.surface,
                            borderColor = Brand.separator,
                            contentPadding = PaddingValues(HealthLayout.space4),
                            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            testTag = "today.stop.upgradeLinkGoogle",
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Link Google to find your vault from other devices.",
                                    style = HealthType.sectionHeading,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { onboardingStore.dismissUpgradeLinkGoogleCard() },
                                    modifier = Modifier.testTag("today.upgradeLinkGoogle.dismiss"),
                                ) {
                                    Text("Dismiss", color = Brand.secondary)
                                }
                            }
                            Text(
                                text = "Your existing manual pairing still works. Link Google anytime to discover your Mac vault across devices.",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                            ActionChip(
                                text = "Link Google",
                                onClick = {
                                    onboardingStore.dismissUpgradeLinkGoogleCard()
                                    actions.startGoogleSignIn()
                                },
                                style = ActionChipStyle.Secondary,
                                testTag = "today.upgradeLinkGoogle.action",
                            )
                        }
                    }
                }

                // 5a. Not-linked / empty first-run Day Rail stop (strictly below verdict & Workout; hidden in offline mode)
                val suppressConnectionPrompts = onboardingState?.shouldSuppressConnectionPrompts == true
                val isUnlinkedEmpty = !suppressConnectionPrompts &&
                    healthUi.core.day == null &&
                    !healthUi.core.missingPermission &&
                    !healthUi.core.offline &&
                    healthUi.firstWeek == null &&
                    healthUi.core.route.workouts.isEmpty()
                if (isUnlinkedEmpty) {
                    DayRailStop(
                        timeLabel = "Vault",
                        isMuted = true,
                        nodeColor = Brand.accent,
                        accessibilityLabel = "First run, Local Vault. No health data yet. Connect your local Vault or allow read-only Health Connect signals.",
                    ) {
                        ChamferedPlate(
                            cut = HealthLayout.chamferMd,
                            containerColor = colors.info.surface,
                            borderColor = colors.info.border,
                            contentPadding = PaddingValues(HealthLayout.space4),
                            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            testTag = "today.banner.empty",
                        ) {
                            HealthIndexLabel(
                                text = "First run · Local Vault",
                                color = Brand.accent,
                            )
                            Text(
                                text = "No health data yet",
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = "Connect your local Vault or allow read-only Health Connect signals. Hearth Fit reads only and never writes back.",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                            WrapRow(
                                spacing = HealthLayout.space2,
                                lineSpacing = HealthLayout.space2,
                                modifier = Modifier.padding(top = HealthLayout.space1),
                            ) {
                                if (!healthUi.vaultConnected) {
                                    ActionChip(
                                        text = "Sign in with Google",
                                        onClick = { actions.startGoogleSignIn() },
                                        style = ActionChipStyle.Primary,
                                        testTag = "today.banner.empty.signInGoogle",
                                    )
                                    ActionChip(
                                        text = "Vault & Account",
                                        onClick = { actions.openVaultAccount() },
                                        style = ActionChipStyle.Tonal,
                                        testTag = "today.banner.empty.vaultAccount",
                                    )
                                }
                                ActionChip(
                                    text = "Health Connect settings",
                                    onClick = { actions.openHealthSettings() },
                                    style = ActionChipStyle.Tonal,
                                    testTag = "today.banner.empty.action",
                                )
                            }
                        }
                    }
                }

                // 5b. First-Morning Reminder Prompt (Tip — STRICTLY AFTER Planned Workout & morning-only! Polish #2!)
                if (
                    healthUi.dayPhase == DayPhase.Morning &&
                    healthUi.reminderPrompt.visible &&
                    !healthUi.reminderPrompt.enabled
                ) {
                    DayRailStop(
                        timeLabel = "Tip",
                        isMuted = true,
                        nodeColor = Brand.accent,
                        accessibilityLabel = HealthV5Copy.reminderPromptA11yLabel(healthUi.reminderPrompt.backupTime),
                    ) {
                        ChamferedPlate(
                            cut = HealthLayout.chamferMd,
                            containerColor = colors.info.surface,
                            borderColor = colors.info.border,
                            contentPadding = PaddingValues(HealthLayout.space4),
                            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                            testTag = "today.reminderPrompt",
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsNone,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Morning reminder",
                                    style = HealthType.indexLabel,
                                    color = Brand.accent,
                                )
                            }
                            Text(
                                text = HealthV5Copy.REMINDER_TITLE,
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = "Fires once sleep and readiness arrive, or at your backup time. Lock screen shows only \"Your day is ready\" — never health numbers.",
                                style = HealthType.sub,
                                color = Brand.secondary,
                            )
                            Text(
                                text = "Backup time",
                                style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.secondary,
                            )
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                HealthV5Copy.REMINDER_BACKUP_TIMES.forEach { timeOption ->
                                    val selected = timeOption == healthUi.reminderPrompt.backupTime
                                    ActionChip(
                                        text = timeOption,
                                        onClick = { onUiChange(healthUi.selectReminderBackupTime(timeOption)) },
                                        style = if (selected) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                                        testTag = "today.reminderTime.$timeOption",
                                    )
                                }
                            }
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                                ActionChip(
                                    text = HealthV5Copy.REMINDER_PRIMARY_CTA,
                                    onClick = {
                                        MorningReminderNotification.ensureChannel(context)
                                        val selectedTime = HealthV5ReminderTime.fromLabel(healthUi.reminderPrompt.backupTime)
                                        onEnableMorningReminder(selectedTime)
                                    },
                                    style = ActionChipStyle.Primary,
                                    testTag = "today.enableReminder",
                                )
                                ActionChip(
                                    text = HealthV5Copy.REMINDER_SECONDARY_CTA,
                                    onClick = onDismissMorningReminder,
                                    style = ActionChipStyle.Secondary,
                                    testTag = "today.dismissReminder",
                                )
                            }
                        }
                    }
                }

                // 6. PM Review / Alerts Stop (Collapsed >= 3 alerts with Polish #4 padded Review button, or 1–2 inline)
                if (healthUi.totalOpenAlerts > 0) {
                    val isCollapsedGroup = healthUi.shouldCollapseAlerts
                    val a11y = if (isCollapsedGroup) {
                        HealthV5Copy.pmAlertsStopA11yLabel(healthUi.totalOpenAlerts, healthUi.alertsExpanded)
                    } else if (healthUi.hasAnyConflict) {
                        val firstVault = healthUi.vaultConflicts.firstOrNull()
                        val firstLocal = healthUi.core.conflicts.firstOrNull()
                        if (firstVault != null) {
                            HealthV5Copy.pmConflictStopA11yLabel(
                                title = "Offline sync conflict",
                                firstDevice = firstVault.acceptedDevice,
                                firstChoice = formatVaultConflictChoice(firstVault.accepted),
                                secondDevice = firstVault.incomingDevice,
                                secondChoice = formatVaultConflictChoice(firstVault.incoming),
                            )
                        } else if (firstLocal != null) {
                            val choices = firstLocal.conflict?.choices.orEmpty()
                            HealthV5Copy.pmConflictStopA11yLabel(
                                title = firstLocal.title,
                                firstDevice = choices.getOrNull(0)?.device ?: "Device A",
                                firstChoice = choices.getOrNull(0)?.let { firstLocal.choiceLabel(it) } ?: "Merge",
                                secondDevice = choices.getOrNull(1)?.device ?: "Device B",
                                secondChoice = choices.getOrNull(1)?.let { firstLocal.choiceLabel(it) } ?: "Keep separate",
                            )
                        } else {
                            HealthV5Copy.pmConflictStopA11yLabel("Offline conflict")
                        }
                    } else {
                        val firstDup = healthUi.reviewWorkouts.firstOrNull()?.title ?: "Workout"
                        HealthV5Copy.pmDuplicateStopA11yLabel(firstDup, healthUi.totalOpenAlerts)
                    }

                    DayRailStop(
                        timeLabel = "PM\nReview",
                        nodeColor = if (healthUi.hasAnyConflict) Brand.danger else Brand.caution,
                        accessibilityLabel = a11y,
                    ) {
                        if (isCollapsedGroup) {
                            val alertSummary = buildList {
                                healthUi.reviewWorkouts.firstOrNull()?.let { add("Duplicate ${it.title}") }
                                if (healthUi.hasAnyConflict) add("Offline sync conflict")
                                healthUi.staleAlerts.firstOrNull()?.let { add(it.title) }
                            }.joinToString(" · ").ifBlank { "Tap Review to inspect open items" }

                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = colors.cautionTone.surface,
                                borderColor = colors.cautionTone.border,
                                contentPadding = PaddingValues(HealthLayout.space4),
                                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                                testTag = "today.collapsedAlerts",
                            ) {
                                val stackButton = screenWidthDp <= 360.dp || fontScale >= 1.4f
                                val headerInfo: @Composable () -> Unit = {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.WarningAmber,
                                                contentDescription = null,
                                                tint = Brand.caution,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "${healthUi.totalOpenAlerts} things to review",
                                                style = HealthType.sectionHeading,
                                                color = Brand.caution,
                                            )
                                        }
                                        Text(
                                            text = alertSummary,
                                            style = HealthType.caption,
                                            color = Brand.secondary,
                                        )
                                    }
                                }

                                // Polish #4: Generous >= 16dp horizontal padding, minHeight 48dp, single-line no-clip Review button
                                val reviewButton: @Composable () -> Unit = {
                                    val btnShape = remember { PlateShape(HealthLayout.chamferSm) }
                                    Box(
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 88.dp, minHeight = HealthLayout.minTouchTarget)
                                            .testTag("today.alertsReviewButton")
                                            .clickable(role = Role.Button) {
                                                onUiChange(healthUi.toggleAlertsExpanded())
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(btnShape)
                                                .background(Brand.caution, btnShape)
                                                .padding(horizontal = 20.dp, vertical = 10.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = if (healthUi.alertsExpanded) "Hide" else "Review",
                                                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.onCaution,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }

                                if (stackButton) {
                                    Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                                        headerInfo()
                                        reviewButton()
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                            headerInfo()
                                        }
                                        reviewButton()
                                    }
                                }

                                if (healthUi.alertsExpanded) {
                                    Rule()
                                    InlineAlertsExpansionList(
                                        healthUi = healthUi,
                                        onUiChange = onUiChange,
                                        onCoreChange = onCoreChange,
                                        onResolveVaultConflict = onResolveVaultConflict,
                                        onTriageDecision = onTriageDecision,
                                    )
                                }
                            }
                        } else {
                            // 1–2 alerts shown inline with 1-tap resolution or jump to Review Queue
                            ChamferedPlate(
                                cut = HealthLayout.chamferMd,
                                containerColor = if (healthUi.hasAnyConflict) colors.dangerTone.surface else colors.cautionTone.surface,
                                borderColor = if (healthUi.hasAnyConflict) colors.dangerTone.border else colors.cautionTone.border,
                                testTag = "today.conflictStop",
                            ) {
                                InlineAlertsExpansionList(
                                    healthUi = healthUi,
                                    onUiChange = onUiChange,
                                    onCoreChange = onCoreChange,
                                    onResolveVaultConflict = onResolveVaultConflict,
                                    onTriageDecision = onTriageDecision,
                                )
                                ActionChip(
                                    text = "Open review queue",
                                    onClick = onOpenReviewQueue,
                                    style = ActionChipStyle.Secondary,
                                    trailingIcon = Icons.Rounded.ChevronRight,
                                )
                            }
                        }
                    }
                }

                // Evening NOW divider (between Completed Workout and Bedtime)
                if (healthUi.dayPhase == DayPhase.Evening) {
                    NowTimeDivider(
                        timeLabel = "9:10 PM",
                        accessibilityLabel = HealthV5Copy.nowDividerA11yLabel("9:10 PM"),
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .testTag("today.nowDivider"),
                    )
                }

                // 7. Bedtime Stop
                val bedtimeText = healthUi.resolvedBedtimeLabel ?: "—"
                val bedtimeRailLabel = healthUi.resolvedBedtimeLabel?.uppercase(Locale.US)?.replace(" ", "\n")
                    ?: "Tonight"
                DayRailStop(
                    timeLabel = bedtimeRailLabel,
                    isActive = healthUi.dayPhase == DayPhase.Evening,
                    nodeColor = colors.dayRail.bedtimeTokenFg,
                    accessibilityLabel = HealthV5Copy.bedtimeStopA11yLabel(
                        bedtimeText = healthUi.resolvedBedtimeLabel ?: "unavailable",
                        surfaceSubtitle = healthUi.bedtimeSurfaceSubtitle,
                        goalHoursLabel = healthUi.sleepGoalHoursLabel,
                    ),
                ) {
                    WrapRow(
                        spacing = HealthLayout.space2,
                        lineSpacing = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Bedtime · Tonight", style = HealthType.caption, color = Brand.secondary)
                        Text("Goal ${healthUi.sleepGoalHoursLabel}", style = HealthType.captionTabular, color = Brand.secondary)
                    }
                    ChamferedPlate(
                        cut = HealthLayout.chamferMd,
                        containerColor = Brand.surface,
                        borderColor = Brand.separator,
                        testTag = "today.bedtimeCard",
                    ) {
                        WrapRow(
                            spacing = HealthLayout.space2,
                            lineSpacing = HealthLayout.space1,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Aim for",
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                            BedtimeTokenPill(
                                timeText = bedtimeText,
                                onClick = { onUiChange(healthUi.openBedtimeSheet()) },
                                contentDescription = "Target bedtime $bedtimeText. Edit sleep goal.",
                                testTag = "today.bedtimePill",
                            )
                        }
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .testTag("today.whyBedtime")
                                .clickable(role = Role.Button) {
                                    onUiChange(healthUi.openBedtimeSheet())
                                }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Why this time?",
                                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = healthUi.bedtimeSurfaceSubtitle,
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                }

                // 8. Tomorrow Stop (0-tap visibility; never fabricates set counts)
                DayRailStop(
                    timeLabel = "${tomorrowPreview.dayLabel.take(3)}\nNext",
                    isMuted = true,
                    showBottomLine = false,
                    accessibilityLabel = HealthV5Copy.tomorrowStopA11yLabel(
                        dayName = tomorrowPreview.dayLabel,
                        tomorrowName = tomorrowPreview.title,
                        durationMin = tomorrowPreview.durationMinutes,
                        totalSets = tomorrowPreview.totalSets,
                        openingSummary = tomorrowPreview.openingSummary,
                    ),
                ) {
                    val tomorrowStats = tomorrowPreview.statsLabel
                    WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                        Text("Tomorrow", style = HealthType.caption, color = Brand.secondary)
                        Text(
                            text = tomorrowStats,
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                    }
                    ChamferedPlate(
                        cut = HealthLayout.chamferMd,
                        containerColor = Brand.surface,
                        borderColor = Brand.separator,
                        testTag = "today.tomorrowCard",
                    ) {
                        Text(
                            text = if (tomorrowStats == "—") {
                                tomorrowPreview.title
                            } else {
                                "${tomorrowPreview.title} · $tomorrowStats"
                            },
                            style = HealthType.sectionHeading,
                            color = Brand.text,
                        )
                        if (tomorrowPreview.openingSummary.isNotBlank()) {
                            Text(
                                text = tomorrowPreview.openingSummary,
                                style = HealthType.sub,
                                color = Brand.secondary,
                            )
                        }
                    }
                }
            }
        }

        // Floating toast + Undo pill for Day Rail actions (e.g. reminder enabled, conflict/duplicate undo)
        if (!healthUi.toastMessage.isNullOrBlank() || healthUi.canUndo) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .clip(PlateShape(HealthLayout.chamferSm))
                        .background(Brand.raised)
                        .border(HealthLayout.hairline, Brand.separator, PlateShape(HealthLayout.chamferSm))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("today.toast"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = healthUi.toastMessage ?: "Change saved",
                        style = HealthType.sub,
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (healthUi.canUndo) {
                        TextButton(
                            onClick = {
                                onUndoTriage()
                                onCoreChange { it.undo() }
                                onUiChange(healthUi.dismissToast())
                            },
                            modifier = Modifier.testTag("today.toast.undo"),
                        ) {
                            Text("Undo", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        TextButton(
                            onClick = { onUiChange(healthUi.dismissToast()) },
                        ) {
                            Text("OK", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    // Cardio day Start message dialog (never launches a strength session)
    if (showCardioRecordDialog) {
        AlertDialog(
            onDismissRequest = { showCardioRecordDialog = false },
            title = {
                Text(
                    text = "Cardio session",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
            },
            text = {
                Text(
                    text = "Record it on your watch or Peloton — it'll merge here",
                    style = HealthType.body,
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showCardioRecordDialog = false },
                    modifier = Modifier.testTag("today.cardioRecordDialog.ok"),
                ) {
                    Text("OK", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            containerColor = Brand.surface,
            modifier = Modifier.testTag("today.cardioRecordDialog"),
        )
    }

    // Replacement picker sheet ("Choose a replacement")
    swapSheetExercise?.let { target ->
        val replacements = remember(snapshot.revision, target) {
            store.planner?.replacements(target, store.exercises).orEmpty()
        }
        val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { swapSheetExercise = null },
            sheetState = modalState,
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            ) {
                Text("Choose a replacement", style = HealthType.pageTitle, color = Brand.text)
                Text("Replacing ${target.title} for today", style = HealthType.sub, color = Brand.secondary)
                if (replacements.isEmpty()) {
                    Text(
                        text = "No matching replacements available for your current gym equipment.",
                        style = HealthType.body,
                        color = Brand.secondary,
                    )
                } else {
                    replacements.take(8).forEach { alt ->
                        ChamferedPlate(
                            cut = HealthLayout.chamferSm,
                            containerColor = Brand.surface,
                            borderColor = Brand.separator,
                            testTag = "replace.${alt.rawValue}",
                            onClick = {
                                store.replace(target, alt)
                                swapSheetExercise = null
                                onUiChange(healthUi.withToast("Exercise changed · Tap Undo to restore"))
                            },
                        ) {
                            Text(alt.title, style = HealthType.sectionHeading, color = Brand.text)
                            Text(alt.muscle.rawValue, style = HealthType.caption, color = Brand.secondary)
                        }
                    }
                }
                ActionChip(
                    text = "Cancel",
                    onClick = { swapSheetExercise = null },
                    style = ActionChipStyle.Secondary,
                )
            }
        }
    }

    // Like / Avoid sheet ("How often should this exercise appear?")
    preferenceSheetExercise?.let { target ->
        val currentPref = store.log.preferences[target] ?: Preference.neutral
        val currentReasons = TodayWorkoutControlsHelper.parseReasonChips(store.log.preferenceNotes?.get(target))
        var selectedPref by remember(target) { mutableStateOf(currentPref) }
        var selectedReasons by remember(target) { mutableStateOf(currentReasons) }
        val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

        ModalBottomSheet(
            onDismissRequest = { preferenceSheetExercise = null },
            sheetState = modalState,
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            ) {
                Text("How often should this exercise appear?", style = HealthType.pageTitle, color = Brand.text)
                Text(target.title, style = HealthType.sub, color = Brand.secondary)

                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    listOf(
                        Preference.preferred to "More often",
                        Preference.less to "Less often",
                        Preference.excluded to "Exclude",
                    ).forEach { (pref, label) ->
                        val active = selectedPref == pref
                        ActionChip(
                            text = label,
                            onClick = { selectedPref = pref },
                            style = if (active) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                            testTag = "today.prefOption.${pref.name}",
                        )
                    }
                }

                if (selectedPref == Preference.less || selectedPref == Preference.excluded) {
                    Text(
                        text = "Optional reason",
                        style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.secondary,
                    )
                    WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                        TodayWorkoutControlsHelper.preferenceReasons.forEach { reason ->
                            val picked = reason in selectedReasons
                            ActionChip(
                                text = reason,
                                onClick = {
                                    selectedReasons = if (picked) selectedReasons - reason else selectedReasons + reason
                                },
                                style = if (picked) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                            )
                        }
                    }
                }

                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    if (selectedPref == Preference.excluded) {
                        ActionChip(
                            text = "Swap now",
                            onClick = {
                                val swapped = TodayWorkoutControlsHelper.excludeAndSwapNow(
                                    store = store,
                                    exercise = target,
                                    replacement = null,
                                    reasons = selectedReasons,
                                )
                                preferenceSheetExercise = null
                                onUiChange(
                                    healthUi.withToast(
                                        if (swapped) "Excluded & swapped ${target.title}" else "Excluded ${target.title}",
                                    ),
                                )
                            },
                            style = ActionChipStyle.Primary,
                            testTag = "today.prefSwapNow",
                        )
                    }
                    ActionChip(
                        text = "Save",
                        onClick = {
                            store.setPreference(
                                preference = selectedPref,
                                forExercise = target,
                                note = TodayWorkoutControlsHelper.encodeReasonChips(selectedReasons),
                                keepOrder = true,
                            )
                            preferenceSheetExercise = null
                        },
                        style = if (selectedPref == Preference.excluded) ActionChipStyle.Secondary else ActionChipStyle.Primary,
                        testTag = "today.prefSave",
                    )
                    if (currentPref != Preference.neutral) {
                        ActionChip(
                            text = "Clear preference",
                            onClick = {
                                store.setPreference(
                                    preference = Preference.neutral,
                                    forExercise = target,
                                    note = null,
                                    keepOrder = true,
                                )
                                preferenceSheetExercise = null
                            },
                            style = ActionChipStyle.Secondary,
                            testTag = "today.prefClear",
                        )
                    }
                    ActionChip(
                        text = "Cancel",
                        onClick = { preferenceSheetExercise = null },
                        style = ActionChipStyle.Secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandedExerciseControlCard(
    lift: Exercise,
    gym: Gym,
    plannedSummary: String,
    held: Boolean,
    preference: Preference,
    warmupSplit: ExerciseWarmupSplit,
    warmupExpanded: Boolean,
    isWarmupChecked: (Int) -> Boolean,
    onToggleWarmupChecked: (Int) -> Unit,
    onToggleWarmupExpanded: () -> Unit,
    onOpenDetail: () -> Unit,
    onTogglePin: () -> Unit,
    onSwap: () -> Unit,
    onPreference: () -> Unit,
) {
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    val cardShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Brand.canvas, cardShape)
            .border(HealthLayout.hairline, Brand.separator, cardShape)
            .padding(HealthLayout.space3),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("today.exercise.${lift.rawValue}")
                .clickable(role = Role.Button, onClick = onOpenDetail),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(lift.title, style = HealthType.sectionHeading, color = Brand.text)
                Text(plannedSummary, style = HealthType.captionTabular, color = Brand.secondary)
            }
            if (preference != Preference.neutral) {
                HealthStatusPill(
                    text = if (preference == Preference.preferred) "More often" else preference.rawValue,
                    tone = if (preference == Preference.preferred) HealthTone.Success else HealthTone.Caution,
                )
            }
        }

        // 1-tap Pin / Swap / Like-Avoid controls
        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            ActionChip(
                text = if (held) "Pinned" else "Pin",
                onClick = onTogglePin,
                style = if (held) ActionChipStyle.Tonal else ActionChipStyle.Secondary,
                leadingIcon = if (held) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                testTag = "today.hold.${lift.rawValue}",
                modifier = Modifier.semantics {
                    contentDescription = if (held) "Release ${lift.title}" else "Hold ${lift.title}"
                },
            )
            ActionChip(
                text = "Swap",
                onClick = onSwap,
                style = ActionChipStyle.Secondary,
                leadingIcon = Icons.Rounded.SwapHoriz,
                testTag = "today.swap.${lift.rawValue}",
            )
            ActionChip(
                text = "Like / Avoid",
                onClick = onPreference,
                style = ActionChipStyle.Secondary,
                leadingIcon = Icons.Rounded.ThumbsUpDown,
                testTag = "today.preference.${lift.rawValue}",
            )
        }

        // Auto-expanded collapsible Warm-up ramp for heavy compounds
        if (warmupSplit.warmups.isNotEmpty()) {
            val warmupShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(warmupShape)
                    .background(Brand.surface, warmupShape)
                    .border(HealthLayout.hairline, Brand.separator, warmupShape)
                    .testTag("today.warmup.${lift.rawValue}"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .clickable(role = Role.Button, onClick = onToggleWarmupExpanded)
                        .padding(horizontal = HealthLayout.space3, vertical = HealthLayout.space2),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Warm-up · ${warmupSplit.warmups.size} sets · 30s rest",
                        style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (warmupExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (warmupExpanded) "Collapse warm-up" else "Expand warm-up",
                        tint = Brand.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AnimatedVisibility(
                    visible = warmupExpanded,
                    enter = expandVertically(HealthMotion.transition(reduced)) + fadeIn(HealthMotion.transition(reduced, HealthMotion.micro)),
                    exit = shrinkVertically(HealthMotion.transition(reduced)) + fadeOut(HealthMotion.transition(reduced, HealthMotion.micro)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = HealthLayout.space3, end = HealthLayout.space3, bottom = HealthLayout.space2),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = TodayWorkoutControlsHelper.formatWarmupRampSummary(warmupSplit.warmups, gym.unit),
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                        warmupSplit.warmups.forEachIndexed { idx, set ->
                            val checked = isWarmupChecked(idx)
                            val label = if (set.load > 0.0) {
                                "Warm-up ${idx + 1} · ${set.load.loadLabel} ${gym.unit.rawValue} × ${set.reps}"
                            } else {
                                "Warm-up ${idx + 1} · ${set.reps} reps"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clickable(role = Role.Checkbox) { onToggleWarmupChecked(idx) },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { onToggleWarmupChecked(idx) },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Brand.success,
                                        uncheckedColor = Brand.secondary,
                                    ),
                                )
                                Text(
                                    text = label,
                                    style = HealthType.captionTabular,
                                    color = if (checked) Brand.secondary else Brand.text,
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
private fun TodayLighterPlanCallSection(
    readinessScore: Int?,
    canUseLighter: Boolean,
    canUndoLighter: Boolean,
    previewExpanded: Boolean,
    plannedDayLabel: String,
    lighterPreview: List<Exercise>,
    onUseLighterPlan: () -> Unit,
    onTogglePreview: () -> Unit,
    onKeepPlanned: () -> Unit,
    onUndoLighterPlan: () -> Unit,
) {
    val colors = rememberHealthColors()
    val shape = remember { PlateShape(HealthLayout.chamferSm) }
    val fill = colors.cautionTone.surface.compositeOver(Brand.surface)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill, shape)
            .border(HealthLayout.hairline, colors.cautionTone.border, shape)
            .padding(HealthLayout.space3)
            .testTag("today.callCard"),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        HealthIndexLabel(
            text = "Optional lighter day",
            color = Brand.caution,
        )
        Text(
            text = if (canUndoLighter) {
                "Lighter plan active"
            } else {
                val scorePrefix = readinessScore?.let { "Readiness $it · " }.orEmpty()
                "${scorePrefix}Lighter option available"
            },
            style = HealthType.sectionHeading,
            color = Brand.text,
        )
        when {
            canUndoLighter -> {
                Text(
                    text = "Swapped to a lighter session for today. Tap Undo to restore your planned $plannedDayLabel draft.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }

            canUseLighter -> {
                Text(
                    text = "Your planned workout is never changed automatically.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }

            else -> {
                Text(
                    text = "Active workouts, confirmed drafts, and manual day selections are never altered.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("today.lighterCallProtectedNote"),
                )
            }
        }

        if (previewExpanded && !canUndoLighter && lighterPreview.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HealthLayout.radiusSm))
                    .background(Brand.surface)
                    .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                    .padding(HealthLayout.space2)
                    .testTag("today.lighterPreviewList"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                lighterPreview.forEachIndexed { index, lift ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${index + 1}. ${lift.title}",
                            style = HealthType.caption.copy(fontWeight = FontWeight.Medium),
                            color = Brand.text,
                        )
                        Text(
                            text = lift.muscle.rawValue,
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            if (canUndoLighter) {
                ActionChip(
                    text = "Undo",
                    onClick = onUndoLighterPlan,
                    style = ActionChipStyle.Caution,
                    testTag = "today.undoLighterPlan",
                )
            } else {
                if (canUseLighter) {
                    ActionChip(
                        text = "Use lighter plan",
                        onClick = onUseLighterPlan,
                        style = ActionChipStyle.Caution,
                        testTag = "today.useLighterPlan",
                    )
                }
                ActionChip(
                    text = if (previewExpanded) "Hide preview" else "Preview lighter option",
                    onClick = onTogglePreview,
                    style = ActionChipStyle.Secondary,
                    testTag = "today.previewLighterPlan",
                )
                ActionChip(
                    text = "Keep planned",
                    onClick = onKeepPlanned,
                    style = ActionChipStyle.Secondary,
                    testTag = "today.keepPlanned",
                )
            }
        }
    }
}

@Composable
private fun InlineAlertsExpansionList(
    healthUi: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
) {
    Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
        if (!healthUi.conflictError.isNullOrBlank()) {
            Text(
                text = healthUi.conflictError,
                style = HealthType.caption,
                color = Brand.danger,
            )
        }

        // #24 Vault conflicts
        healthUi.vaultConflicts.forEach { conflict ->
            val resolving = healthUi.resolvingConflictId == conflict.id
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HealthLayout.radiusSm))
                    .background(Brand.surface)
                    .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                    .padding(HealthLayout.space3)
                    .testTag("today.vaultConflict.${conflict.id}"),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Text("Offline sync conflict", style = HealthType.sectionHeading, color = Brand.danger)
                Text(
                    text = "${conflict.acceptedDevice}: ${formatVaultConflictChoice(conflict.accepted)} vs ${conflict.incomingDevice}: ${formatVaultConflictChoice(conflict.incoming)}",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    ActionChip(
                        text = if (resolving) "Saving…" else "Keep ${conflict.acceptedDevice}",
                        onClick = { onResolveVaultConflict(conflict, VaultChoice.KeepAccepted) },
                        style = ActionChipStyle.Primary,
                        enabled = !resolving,
                    )
                    ActionChip(
                        text = "Keep ${conflict.incomingDevice}",
                        onClick = { onResolveVaultConflict(conflict, VaultChoice.ApplyIncoming) },
                        style = ActionChipStyle.Secondary,
                        enabled = !resolving,
                    )
                }
            }
        }

        // #26 Local conflicts
        healthUi.core.conflicts.forEach { workout ->
            val conflict = workout.conflict ?: return@forEach
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HealthLayout.radiusSm))
                    .background(Brand.surface)
                    .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                    .padding(HealthLayout.space3),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Text("Offline conflict · ${workout.title}", style = HealthType.sectionHeading, color = Brand.danger)
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    conflict.choices.forEachIndexed { idx, choice ->
                        ActionChip(
                            text = "${choice.device}: ${workout.choiceLabel(choice)}",
                            onClick = {
                                onCoreChange { it.resolveLocalConflict(workout.ids, choice) }
                                onTriageDecision(
                                    workout,
                                    if (choice.decision is Decision.Merge) "pair" else "keep_separate",
                                )
                                onUiChange(healthUi.withToast("Applied ${choice.device} decision"))
                            },
                            style = if (idx == 0) ActionChipStyle.Primary else ActionChipStyle.Secondary,
                        )
                    }
                }
            }
        }

        // Possible duplicate workouts
        healthUi.reviewWorkouts.filter { it.conflict == null }.forEach { workout ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HealthLayout.radiusSm))
                    .background(Brand.surface)
                    .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                    .padding(HealthLayout.space3),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Text("Possible duplicate · ${workout.title}", style = HealthType.sectionHeading, color = Brand.text)
                Text(
                    text = workout.recordings.joinToString(" vs ") { "${it.source} (${it.summary})" },
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    ActionChip(
                        text = "Merge",
                        onClick = {
                            onCoreChange { it.mergeWorkout(workout.ids) }
                            onTriageDecision(workout, "pair")
                            onUiChange(healthUi.withToast("Merged ${workout.title}"))
                        },
                        style = ActionChipStyle.Primary,
                    )
                    ActionChip(
                        text = "Keep separate",
                        onClick = {
                            onCoreChange { it.separateWorkout(workout.ids) }
                            onTriageDecision(workout, "keep_separate")
                            onUiChange(healthUi.withToast("Kept ${workout.title} separate"))
                        },
                        style = ActionChipStyle.Secondary,
                    )
                }
            }
        }

        // Stale source alerts
        healthUi.staleAlerts.forEach { alert ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(HealthLayout.radiusSm))
                    .background(Brand.surface)
                    .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                    .padding(HealthLayout.space3)
                    .testTag("today.staleAlert.${alert.id}"),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Text(alert.title, style = HealthType.sectionHeading, color = Brand.text)
                Text(alert.detail, style = HealthType.caption, color = Brand.secondary)
                ActionChip(
                    text = "Mark checked",
                    onClick = { onUiChange(healthUi.resolveStaleAlert(alert.id)) },
                    style = ActionChipStyle.Secondary,
                )
            }
        }
    }
}

@Composable
private fun PostWorkoutSummaryView(
    healthUi: HealthV5UiState,
    onBack: () -> Unit,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
) {
    val colors = rememberHealthColors()
    val workout = healthUi.canonicalWorkouts.firstOrNull()
    val effort = workout?.effort ?: 5
    val activeMinutes = workout?.minutesSource?.activeMinutes ?: 52
    val workoutLoad = workout?.load ?: round((activeMinutes * effort / 5.0) * 10.0) / 10.0
    val totalDailyLoad = healthUi.core.metrics?.strain ?: workoutLoad
    val meta = workout?.let { healthUi.workoutMetaFor(it) }
    val statsLine = listOfNotNull(
        "${activeMinutes} min",
        meta?.setsSummary,
    ).joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 10.dp, bottom = HealthLayout.scrollBottomClearance),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            // Top bar with Back to Today
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .testTag("postWorkout.back")
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Brand.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Text("Today", style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold), color = Brand.accent)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Post-workout summary",
                        style = HealthType.sectionHeading,
                        color = Brand.text,
                        modifier = Modifier.testTag("postWorkout.title"),
                    )
                    Text(
                        text = "${workout?.title ?: "Workout"} · Finished",
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
            }

            // Saved session card
            ChamferedPlate(
                cut = HealthLayout.chamferMd,
                containerColor = colors.successTone.surface,
                borderColor = colors.successTone.border,
                testTag = "postWorkout.savedCard",
            ) {
                WrapRow(
                    spacing = HealthLayout.space2,
                    lineSpacing = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Brand.success,
                            modifier = Modifier.size(16.dp),
                        )
                        Text("Workout saved", style = HealthType.badgeLabel, color = Brand.success)
                    }
                    Text(
                        text = "+${formatOneDecimal(workoutLoad)} activity load",
                        style = HealthType.badgeLabel,
                        color = Brand.accent,
                    )
                }
                Text(workout?.title ?: "Workout", style = HealthType.pageTitle, color = Brand.text)
                Text(statsLine, style = HealthType.subTabular, color = Brand.secondary)
            }

            // Interactive 1–10 "How hard did it feel?" effort card (maxLines = 1, softWrap = false on X/10!)
            ChamferedPlate(
                cut = HealthLayout.chamferMd,
                containerColor = Brand.surface,
                borderColor = Brand.separator,
                testTag = "postWorkout.effortCard",
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("How hard did it feel?", style = HealthType.sectionHeading, color = Brand.text)
                        Text(
                            text = "Workout effort rating (1–10). Default is 5/10 until rated.",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                    Text(
                        text = "$effort/10",
                        style = HealthType.metricMd,
                        color = Brand.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("postWorkout.effortValue"),
                    )
                }

                // 2 rows of 5 effort buttons (1..5 and 6..10), >=48dp touch height
                listOf(1..5, 6..10).forEach { range ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        range.forEach { score ->
                            val selected = score == effort
                            val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                                    .testTag("postWorkout.effort.$score")
                                    .clip(shape)
                                    .background(if (selected) Brand.accent else Brand.raised, shape)
                                    .border(
                                        HealthLayout.hairline,
                                        if (selected) Brand.accent else Brand.separator,
                                        shape,
                                    )
                                    .clickable(role = Role.Button) {
                                        if (workout != null) {
                                            onCoreChange { it.reviewWorkout(workout.ids, score) }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = score.toString(),
                                    style = HealthType.sectionHeading,
                                    color = if (selected) Brand.onAccent else Brand.text,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                // Live formula readout + DailyActivityLoadBar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(HealthLayout.radiusSm))
                        .background(Brand.canvas)
                        .border(HealthLayout.hairline, Brand.separator, RoundedCornerShape(HealthLayout.radiusSm))
                        .padding(HealthLayout.space3),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WrapRow(spacing = HealthLayout.space2, lineSpacing = 2.dp) {
                        Text(
                            text = "$effort/10 · ${effortDescriptorLabel(effort)}",
                            style = HealthType.subTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = "+${formatOneDecimal(workoutLoad)} load",
                            style = HealthType.subTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        text = "$activeMinutes min × $effort ÷ 5 = +${formatOneDecimal(workoutLoad)} · Daily activity load: ${formatOneDecimal(totalDailyLoad)}",
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        modifier = Modifier.testTag("postWorkout.dailyLoadFormula"),
                    )
                }

                DailyActivityLoadBar(
                    liftingLoad = healthUi.strengthStrainLoad.toFloat(),
                    cardioLoad = healthUi.cardioStrainLoad.toFloat(),
                    stepsLoad = healthUi.stepsStrainLoad.toFloat(),
                    sevenDayAvg = (healthUi.core.day?.averageLoad ?: healthUi.feedMeta?.strainSevenDayAverage)?.toFloat(),
                )
            }

            // Combined source explanation + collapsed "Why this source?" + Undo merge (keep separate)
            if (workout != null && workout.recordings.size > 1) {
                ChamferedPlate(
                    cut = HealthLayout.chamferMd,
                    containerColor = Brand.surface,
                    borderColor = Brand.separator,
                    testTag = "postWorkout.combinedSourceCard",
                ) {
                    Text(
                        text = "Combined from ${workout.recordings.size} recordings",
                        style = HealthType.sectionHeading,
                        color = Brand.text,
                    )
                    Text(
                        text = "Used ${workout.primary.source} as the main recording and kept your lifting sets attached. Both originals stay saved.",
                        style = HealthType.sub,
                        color = Brand.secondary,
                    )
                    ExpandableDisclosure(
                        title = "Why this source?",
                        trailingHint = workout.primary.source,
                        initiallyExpanded = false,
                        testTag = "postWorkout.whyThisSource",
                    ) {
                        Text(
                            text = meta?.richnessSummary ?: workout.recordings.joinToString(" · ") {
                                "${it.source}: ${it.summary}"
                            },
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                    ActionChip(
                        text = "Undo merge (keep separate)",
                        onClick = {
                            onCoreChange { it.separateWorkout(workout.ids) }
                            onTriageDecision(workout, "keep_separate")
                            onUiChange(
                                healthUi.copy(postWorkoutUndoMergeDone = true)
                                    .withToast("Kept ${workout.title} recordings separate"),
                            )
                        },
                        style = ActionChipStyle.Secondary,
                        testTag = "postWorkout.undoMerge",
                    )
                }
            } else if (healthUi.postWorkoutUndoMergeDone) {
                InfoBanner(
                    title = "Recordings kept separate",
                    message = "Both source recordings are now tracked separately. Tap Undo in Health to re-merge.",
                    tone = HealthTone.Info,
                )
            }
        }
    }
}

private fun buildWakeRationale(
    healthUi: HealthV5UiState,
    isRestDay: Boolean,
): String {
    val firstWeek = healthUi.firstWeek
    if (firstWeek != null && healthUi.readinessScore == null) {
        return when {
            firstWeek.recordedNights == 0 -> "${firstWeek.subtitle} · ${HealthV5Copy.FIRST_WEEK_WAITING_FIRST_NIGHT}"
            else -> {
                val sleepPart = healthUi.core.day?.mainSleep?.asleepMinutes?.let {
                    " · Slept ${it / 60}h ${it % 60}m last night"
                }.orEmpty()
                "${firstWeek.subtitle}$sleepPart"
            }
        }
    }
    if (healthUi.travelNotice != null) {
        return healthUi.travelWakeReason()
    }
    if (isRestDay) {
        return "Scheduled day off · recovery tracked calmly"
    }
    val score = healthUi.readinessScore
    return when {
        score == null -> healthUi.readinessMissingReason ?: "No overnight readings yet"
        score >= 75 -> "Recovery above your usual range · steady overnight readings"
        score >= 55 -> "Recovery within your usual range for planned training"
        else -> "Recovery below your usual range · optional lighter plan available"
    }
}

private fun effortDescriptorLabel(effort: Int): String = when (effort) {
    1 -> "Very light"
    2 -> "Light recovery"
    3 -> "Easy steady"
    4 -> "Controlled"
    5 -> "Moderate (default)"
    6 -> "Moderately hard"
    7 -> "Hard working"
    8 -> "Very hard"
    9 -> "Near max"
    10 -> "All-out max"
    else -> "Moderate"
}

private fun formatOneDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)

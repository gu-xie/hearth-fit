package app.hearthfit.android.ui.health

import android.os.Build
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.HealthConnectFailureKind
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Health v5 Body & Recovery Drill-Down screen.
 *
 * Strictly focused on Body & Recovery signals, Trends, Review Queue, and Recorded Sources
 * (zero duplicated Today Workout or Morning Call cards).
 */
internal const val HEALTH_TRENDS_SECTION_HEADING = "Trends"

internal fun offlineCacheDeviceLabel(
    model: String? = Build.MODEL,
    manufacturer: String? = Build.MANUFACTURER,
): String {
    val cleanModel = model?.trim().orEmpty()
    val cleanManufacturer = manufacturer?.trim().orEmpty()
    return when {
        cleanModel.isEmpty() && cleanManufacturer.isEmpty() -> "this device"
        cleanModel.isEmpty() -> cleanManufacturer
        cleanManufacturer.isEmpty() -> cleanModel
        cleanModel.startsWith(cleanManufacturer, ignoreCase = true) -> cleanModel
        else -> "$cleanManufacturer $cleanModel"
    }
}

internal fun offlineCacheBannerMessage(
    model: String? = Build.MODEL,
    manufacturer: String? = Build.MANUFACTURER,
): String =
    "Showing cached readings. Local cache active on ${offlineCacheDeviceLabel(model, manufacturer)}; review choices queue locally."

@Composable
internal fun HealthV5Screen(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onSignInWithGoogle: () -> Unit = {},
    onOpenVaultAccount: () -> Unit = {},
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit = { _, _ -> },
    onRefreshConflicts: () -> Unit = {},
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
    onUndoTriage: () -> Unit = {},
) {
    // Fail-safe: if persisted HealthSession failed to load, block edits so saved decisions stay safe.
    if (!state.sessionLoadError.isNullOrBlank()) {
        HealthSessionLoadErrorScreen(
            errorMessage = state.sessionLoadError,
            onRetry = onRefreshConflicts,
        )
        return
    }

    val workout = state.core.route.selected
    val isTrends = state.showTrends
    val page = state.core.route.page
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    var progress by remember { mutableFloatStateOf(0f) }

    val handleBack: () -> Unit = {
        when {
            state.showBedtimeSheet -> onUiChange(state.dismissBedtimeSheet())
            state.activeWhyTopic != null -> onUiChange(state.dismissWhy())
            state.effortReviewWorkoutIds != null -> onUiChange(state.dismissEffortReview())
            state.showTrends -> onUiChange(state.closeTrends())
            else -> onCoreChange { it.back() }
        }
    }

    val backEnabled = state.showBedtimeSheet ||
        state.activeWhyTopic != null ||
        state.effortReviewWorkoutIds != null ||
        state.canGoBack

    if (!LocalInspectionMode.current) {
        PredictiveBackHandler(enabled = backEnabled) { events ->
            try {
                events.collect { progress = it.progress }
                handleBack()
            } finally {
                progress = 0f
            }
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (reduced) 1f else 1f - progress * 0.04f,
        animationSpec = HealthMotion.transition(reduced || progress > 0f, HealthMotion.micro),
        label = "HealthBackScale",
    )

    val bottomPadding = if (state.toastMessage != null) {
        HealthLayout.scrollBottomClearance + 72.dp
    } else {
        HealthLayout.scrollBottomClearance
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        ProvideTextStyle(HealthType.body) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
            ) {
                val fontScale = LocalDensity.current.fontScale
                val isOverview = !isTrends && page == HealthPage.Overview && workout == null
                val isWideOverview = isOverview &&
                    maxWidth >= HealthLayout.duoBreakpoint &&
                    fontScale <= 1.3f

                if (isWideOverview) {
                    HealthWideOverviewLayout(
                        state = state,
                        onUiChange = onUiChange,
                        onCoreChange = onCoreChange,
                        onPermissions = onPermissions,
                        onSignInWithGoogle = onSignInWithGoogle,
                        onOpenVaultAccount = onOpenVaultAccount,
                        onRefreshConflicts = onRefreshConflicts,
                        bottomPadding = bottomPadding,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (state.canGoBack) {
                            val detailWhyTopic = if (workout == null && !isTrends) whyTopicForPage(page) else null
                            val activeWhyTopic = detailWhyTopic?.takeIf { shouldShowWhyFor(state, it) }
                            HealthDetailTopBar(
                                title = workout?.title ?: if (isTrends) HEALTH_TRENDS_SECTION_HEADING else v5PageTitle(page),
                                subtitle = v5DetailSubtitle(isTrends, page, workout, state),
                                whyLabel = activeWhyTopic?.let { whyLabelFor(state, it) },
                                whyTestTag = activeWhyTopic?.let(::whyTestTagFor),
                                onBack = handleBack,
                                onOpenWhy = {
                                    activeWhyTopic?.let { onUiChange(state.openWhy(it)) }
                                },
                            )
                        }

                        key(isTrends, page, workout?.ids, workout?.needsReview) {
                            val scrollState = rememberScrollState()
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .verticalScroll(scrollState),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 640.dp)
                                        .fillMaxWidth()
                                        .padding(horizontal = HealthLayout.space4)
                                        .padding(top = HealthLayout.space2, bottom = bottomPadding),
                                    verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                                ) {
                                    if (workout != null) {
                                        UnifiedWorkoutDetail(
                                            workout = workout,
                                            state = state,
                                            onUiChange = onUiChange,
                                            onCoreChange = onCoreChange,
                                            onTriageDecision = onTriageDecision,
                                        )
                                    } else if (isTrends) {
                                        TrendsDetail(
                                            state = state,
                                            onUiChange = onUiChange,
                                        )
                                    } else {
                                        when (page) {
                                            HealthPage.Overview -> HealthOverviewContent(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onCoreChange = onCoreChange,
                                                onPermissions = onPermissions,
                                                onSignInWithGoogle = onSignInWithGoogle,
                                                onOpenVaultAccount = onOpenVaultAccount,
                                                onRefreshConflicts = onRefreshConflicts,
                                            )

                                            HealthPage.Readiness -> ReadinessDetail(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onPermissions = onPermissions,
                                            )

                                            HealthPage.Sleep -> SleepDetail(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onPermissions = onPermissions,
                                            )

                                            HealthPage.Strain -> StrainDetail(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onPermissions = onPermissions,
                                            )

                                            HealthPage.Vitals -> VitalsDetail(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onPermissions = onPermissions,
                                            )

                                            HealthPage.Inbox -> DuplicateTriageInbox(
                                                state = state,
                                                onUiChange = onUiChange,
                                                onCoreChange = onCoreChange,
                                                onResolveVaultConflict = onResolveVaultConflict,
                                                onRefreshConflicts = onRefreshConflicts,
                                                onTriageDecision = onTriageDecision,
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

        // Floating Undo Toast anchored cleanly above bottom edge
        val toast = state.toastMessage
        if (toast != null) {
            HealthUndoToastBar(
                message = toast,
                canUndo = state.canUndo,
                onUndo = {
                    onUndoTriage()
                    onCoreChange { it.undo() }
                    onUiChange(state.dismissToast())
                },
                onDismiss = { onUiChange(state.dismissToast()) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = HealthLayout.space4, vertical = HealthLayout.space3),
            )
        }

        // Shared Modal Sheets
        if (state.showBedtimeSheet) {
            BedtimeGoalSheet(
                state = state,
                onDismiss = { onUiChange(state.dismissBedtimeSheet()) },
                onSetSleepGoalMinutes = { minutes ->
                    onCoreChange { it.setGoal(minutes) }
                },
            )
        }

        state.activeWhyTopic?.let { topic ->
            if (shouldShowWhyFor(state, topic)) {
                WhyBottomSheet(
                    state = state,
                    topic = topic,
                    onDismiss = { onUiChange(state.dismissWhy()) },
                )
            }
        }

        state.effortReviewWorkout?.let { reviewWorkout ->
            EffortReviewBottomSheet(
                state = state,
                workout = reviewWorkout,
                onDismiss = { onUiChange(state.dismissEffortReview()) },
                onSaveEffort = { ids, effort ->
                    onCoreChange { it.reviewWorkout(ids, effort) }
                    onUiChange(
                        state.dismissEffortReview()
                            .withToast("${reviewWorkout.title} effort saved ($effort/10) · Tap Undo to restore"),
                    )
                },
            )
        }
    }
}

@Composable
private fun HealthSessionLoadErrorScreen(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .padding(HealthLayout.space6)
            .testTag("health.sessionLoadError"),
        contentAlignment = Alignment.Center,
    ) {
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            tone = HealthTone.Caution,
            contentPadding = PaddingValues(HealthLayout.space5),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = Brand.caution,
                modifier = Modifier.size(32.dp),
            )
            Text(
                text = "Couldn't load saved Health choices",
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            Text(
                text = "$errorMessage. Edits are paused so your saved sleep goal and review choices cannot be overwritten.",
                style = HealthType.body,
                color = Brand.secondary,
            )
            ActionChip(
                text = "Try again",
                onClick = onRetry,
                style = ActionChipStyle.Primary,
            )
        }
    }
}

@Composable
private fun HealthWideOverviewLayout(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onSignInWithGoogle: () -> Unit,
    onOpenVaultAccount: () -> Unit,
    onRefreshConflicts: () -> Unit,
    bottomPadding: Dp,
) {
    val leadingScroll = rememberScrollState()
    val trailingScroll = rememberScrollState()

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = HealthLayout.duoMaxWidth)
                .fillMaxSize()
                .padding(horizontal = HealthLayout.space4),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space5),
        ) {
            Column(
                modifier = Modifier
                    .weight(HealthLayout.duoLeadingFraction)
                    .fillMaxHeight()
                    .verticalScroll(leadingScroll)
                    .padding(top = HealthLayout.space2, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            ) {
                HealthOverviewContent(
                    state = state,
                    onUiChange = onUiChange,
                    onCoreChange = onCoreChange,
                    onPermissions = onPermissions,
                    onSignInWithGoogle = onSignInWithGoogle,
                    onOpenVaultAccount = onOpenVaultAccount,
                    onRefreshConflicts = onRefreshConflicts,
                )
            }

            Box(
                modifier = Modifier
                    .width(HealthLayout.duoDividerWidth)
                    .fillMaxHeight()
                    .background(Brand.separator)
                    .clearAndSetSemantics {},
            )

            Column(
                modifier = Modifier
                    .weight(HealthLayout.duoTrailingFraction)
                    .fillMaxHeight()
                    .verticalScroll(trailingScroll)
                    .padding(top = HealthLayout.space2, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HealthStatusPill(
                            text = "Inspector",
                            tone = HealthTone.Info,
                        )
                        val inspectorDateLabel = state.latestReadinessReading()
                            ?.let { HealthV5Copy.readinessDateLabel(it.date, state.scoreDate) }
                        Column {
                            Text(
                                text = "Readiness",
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = inspectorDateLabel?.let { "$it · Personal baseline" } ?: "Personal baseline",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                    }
                    if (shouldShowWhyFor(state, WhyTopic.Readiness)) {
                        WhyPill(
                            label = whyLabelFor(state, WhyTopic.Readiness),
                            onClick = { onUiChange(state.openWhy(WhyTopic.Readiness)) },
                            testTag = "health.inspector.whyReadiness",
                        )
                    }
                }

                ReadinessDetail(
                    state = state,
                    onUiChange = onUiChange,
                    onPermissions = onPermissions,
                )
            }
        }
    }
}

@Composable
private fun HealthDetailTopBar(
    title: String,
    subtitle: String,
    whyLabel: String?,
    whyTestTag: String?,
    onBack: () -> Unit,
    onOpenWhy: () -> Unit,
) {
    val colors = rememberHealthColors()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.canvas),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HealthLayout.space4, vertical = HealthLayout.space2),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(HealthLayout.minTouchTarget)
                    .clip(CircleShape)
                    .background(colors.m3SurfaceContainerHigh, CircleShape),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = Brand.text,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("health.title"),
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!whyLabel.isNullOrBlank()) {
                WhyPill(
                    label = whyLabel,
                    onClick = onOpenWhy,
                    testTag = whyTestTag,
                )
            }
        }
        Rule()
    }
}

@Composable
private fun HealthOverviewContent(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onSignInWithGoogle: () -> Unit = {},
    onOpenVaultAccount: () -> Unit = {},
    onRefreshConflicts: () -> Unit = {},
) {
    val isEmptyState = !state.core.missingPermission &&
        state.core.day == null &&
        state.core.route.workouts.isEmpty() &&
        state.firstWeek == null &&
        state.trendPoints.none { it.day != null }

    // 1. Clean Body & Recovery Header (zero duplicated Today Workout / Morning Call cards)
    HealthOverviewHeader(
        state = state,
        onStatusClick = {
            when {
                state.hasAnyConflict || state.totalOpenAlerts > 0 -> {
                    onUiChange(state.closeTrends())
                    onCoreChange { it.navigate(HealthPage.Inbox) }
                }
                state.core.missingPermission || state.healthConnectFailureKind() != null -> onPermissions()
            }
        },
    )

    // 2. Contextual State Banners
    if (!state.syncError.isNullOrBlank()) {
        InfoBanner(
            title = "Vault sync paused",
            message = state.syncError,
            tone = HealthTone.Danger,
            leadingIcon = Icons.Rounded.ErrorOutline,
            actionLabel = "Retry",
            onAction = onRefreshConflicts,
            chamfered = true,
            testTag = "health.banner.syncError",
        )
    }

    if (state.hasAnyConflict) {
        val conflictCount = state.vaultConflicts.size + state.core.conflicts.size
        InfoBanner(
            title = "Offline sync conflict · $conflictCount ${if (conflictCount == 1) "item" else "items"}",
            message = overviewConflictSummary(state),
            tone = HealthTone.Danger,
            leadingIcon = Icons.Rounded.WarningAmber,
            actionLabel = "Resolve",
            onAction = {
                onUiChange(state.closeTrends())
                onCoreChange { it.navigate(HealthPage.Inbox) }
            },
            chamfered = true,
            testTag = "health.conflictBanner",
        )
    } else if (state.core.unresolved > 0) {
        InfoBanner(
            title = "Possible duplicates waiting",
            message = "Daily totals may include possible duplicates.",
            tone = HealthTone.Caution,
            leadingIcon = Icons.Rounded.WarningAmber,
            actionLabel = "Review (${state.core.unresolved})",
            onAction = {
                onUiChange(state.closeTrends())
                onCoreChange { it.navigate(HealthPage.Inbox) }
            },
            chamfered = true,
            testTag = "health.banner.triage",
        )
    }

    if (state.core.offline) {
        InfoBanner(
            title = "Vault offline${state.lastSyncedLabel?.let { " · Last synced $it" }.orEmpty()}",
            message = offlineCacheBannerMessage(),
            tone = HealthTone.Caution,
            leadingIcon = Icons.Rounded.CloudOff,
            chamfered = false,
            testTag = "health.banner.offline",
        )
    }

    val hcInlineReason = state.healthConnectInlineReason()
    if (hcInlineReason != null) {
        val hcKind = state.healthConnectFailureKind()
        val hcTitle = when (hcKind) {
            HealthConnectFailureKind.NotInstalled -> "Health Connect not installed"
            HealthConnectFailureKind.UpdateRequired -> "Health Connect update required"
            HealthConnectFailureKind.PermissionMissing -> "Health Connect permission needed"
            HealthConnectFailureKind.HistoryPermissionMissing -> "30-day Health Connect history limit"
            HealthConnectFailureKind.ReadError -> "Health Connect read error"
            null -> "Health Connect status"
        }
        val hcTone = if (hcKind == HealthConnectFailureKind.ReadError) {
            HealthTone.Danger
        } else {
            HealthTone.Caution
        }
        val hcIcon = when (hcKind) {
            HealthConnectFailureKind.ReadError -> Icons.Rounded.ErrorOutline
            HealthConnectFailureKind.PermissionMissing,
            HealthConnectFailureKind.HistoryPermissionMissing,
            -> Icons.Rounded.Lock
            else -> Icons.Rounded.WarningAmber
        }
        val hcActionLabel = when (hcKind) {
            HealthConnectFailureKind.PermissionMissing,
            HealthConnectFailureKind.HistoryPermissionMissing,
            -> "Grant read"
            HealthConnectFailureKind.UpdateRequired -> "Update Health Connect"
            HealthConnectFailureKind.ReadError,
            HealthConnectFailureKind.NotInstalled,
            null,
            -> "Health Connect settings"
        }
        InfoBanner(
            title = hcTitle,
            message = hcInlineReason,
            tone = hcTone,
            leadingIcon = hcIcon,
            actionLabel = hcActionLabel,
            onAction = onPermissions,
            chamfered = true,
            testTag = "health.banner.healthConnect",
        )
    }

    if (state.core.missingPermission && hcInlineReason == null) {
        InfoBanner(
            title = "Sleep & HRV read permission off",
            message = "Grant read-only access in Health Connect. Hearth Fit reads signals only and never writes back.",
            tone = HealthTone.Caution,
            leadingIcon = Icons.Rounded.Lock,
            actionLabel = "Grant read",
            onAction = onPermissions,
            chamfered = true,
            testTag = "health.banner.permission",
        )
    }

    if (!state.core.missingPermission && isEmptyState) {
        EmptyFirstRunCard(
            vaultConnected = state.vaultConnected,
            onPermissions = onPermissions,
            onSignInWithGoogle = onSignInWithGoogle,
            onOpenVaultAccount = onOpenVaultAccount,
        )
    }

    // 3. Readiness Drill-Down Card (LabeledReadinessGauge / FirstWeekProgressBar — ZERO circular rings)
    OverviewReadinessCard(
        state = state,
        onOpenReadiness = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Readiness) }
        },
        onOpenWhy = { onUiChange(state.openWhy(WhyTopic.Readiness)) },
    )

    // 4. Sleep Card
    OverviewSleepCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Sleep) }
        },
        onOpenBedtimeSheet = { onUiChange(state.openBedtimeSheet()) },
        onWhy = { onUiChange(state.openWhy(WhyTopic.Sleep)) },
    )

    // 5. Heartbeat Spacing (HRV) & Resting Heart Rate Split Cards (reflow vertically at 200% font scale)
    OverviewHeartSection(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Vitals) }
        },
        onWhyHrv = { onUiChange(state.openWhy(WhyTopic.Hrv)) },
        onWhyRhr = { onUiChange(state.openWhy(WhyTopic.Rhr)) },
    )

    // 6. Daily Activity Load Card (Raw additive scale)
    OverviewActivityLoadCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Strain) }
        },
        onWhy = { onUiChange(state.openWhy(WhyTopic.Strain)) },
        onEffortReview = { workout -> onUiChange(state.openEffortReview(workout)) },
    )

    // 7. 7D / 30D / 90D Trends Entry Card
    OverviewTrendsCard(
        state = state,
        onClick = { onUiChange(state.openTrends()) },
    )

    // 8. Daily Activity Totals Card (shows em-dash when empty)
    OverviewDailyActivityCard(state = state)

    // 9. Review Queue & Recorded Sources
    OverviewReviewQueueCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Inbox) }
        },
    )

    OverviewWorkoutsSection(
        state = state,
        onOpenWorkout = { workout -> onCoreChange { it.open(workout) } },
        onEffortReview = { workout -> onUiChange(state.openEffortReview(workout)) },
    )
}

@Composable
private fun HealthOverviewHeader(
    state: HealthV5UiState,
    onStatusClick: () -> Unit,
) {
    val dateHeader = remember(state.scoreDate) {
        state.scoreDate.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
    }
    val hcKind = state.healthConnectFailureKind()
    val statusLabel = when {
        !state.syncError.isNullOrBlank() -> "Sync paused"
        state.hasAnyConflict -> "${state.vaultConflicts.size + state.core.conflicts.size} conflict"
        state.core.missingPermission -> "Permission off"
        hcKind == HealthConnectFailureKind.ReadError -> "Read error"
        hcKind == HealthConnectFailureKind.UpdateRequired -> "Update needed"
        hcKind == HealthConnectFailureKind.NotInstalled -> "Not installed"
        hcKind == HealthConnectFailureKind.PermissionMissing -> "Permission off"
        hcKind == HealthConnectFailureKind.HistoryPermissionMissing -> "30-day limit"
        state.core.offline -> "Vault offline${state.lastSyncedLabel?.let { " · $it" }.orEmpty()}"
        state.totalOpenAlerts > 0 -> "${state.totalOpenAlerts} to review"
        state.vaultConnected -> "Vault synced"
        else -> "Not linked"
    }
    val statusTone = when {
        !state.syncError.isNullOrBlank() ||
            state.hasAnyConflict ||
            hcKind == HealthConnectFailureKind.ReadError -> HealthTone.Danger
        state.core.missingPermission ||
            hcKind != null ||
            state.core.offline ||
            state.totalOpenAlerts > 0 -> HealthTone.Caution
        state.vaultConnected -> HealthTone.Success
        else -> HealthTone.Neutral
    }
    val clickable = state.hasAnyConflict ||
        state.totalOpenAlerts > 0 ||
        state.core.missingPermission ||
        hcKind != null

    WrapRow(
        spacing = HealthLayout.space2,
        lineSpacing = HealthLayout.space2,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f, fill = true),
        ) {
            Text(
                text = "Body & recovery · $dateHeader",
                style = HealthType.caption,
                color = Brand.secondary,
            )
            Text(
                text = HealthPage.Overview.title,
                style = HealthType.pageTitle,
                color = Brand.text,
                modifier = Modifier.testTag("health.title"),
            )
        }
        HealthStatusPill(
            text = statusLabel,
            tone = statusTone,
            showDot = statusTone == HealthTone.Success || statusTone == HealthTone.Danger,
            onClick = if (clickable) onStatusClick else null,
            testTag = "health.vaultStatusChip",
            modifier = Modifier.align(Alignment.CenterVertically),
        )
    }
}

@Composable
private fun EmptyFirstRunCard(
    vaultConnected: Boolean,
    onPermissions: () -> Unit,
    onSignInWithGoogle: () -> Unit,
    onOpenVaultAccount: () -> Unit,
) {
    val colors = rememberHealthColors()
    val onboardingState = LocalOnboardingV2Store.current?.state?.collectAsState()?.value
    val suppressVaultPrompts = onboardingState?.shouldSuppressConnectionPrompts == true

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.info.surface,
        borderColor = colors.info.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        testTag = "health.emptyCard",
    ) {
        HealthIndexLabel(
            text = if (suppressVaultPrompts) "On this phone" else "First run · Local Vault",
            color = Brand.accent,
        )
        Text(
            text = "No health data yet",
            style = HealthType.sectionHeading,
            color = Brand.text,
        )
        Text(
            text = if (suppressVaultPrompts) {
                "Allow read-only Health Connect signals to see sleep, heart data, and readiness locally on this phone. Hearth Fit reads only and never writes back."
            } else {
                "Sign in with Google to find your Mac vault automatically, pair manually with a code, or allow read-only Health Connect signals. Hearth Fit reads only and never writes back."
            },
            style = HealthType.caption,
            color = Brand.secondary,
        )
        WrapRow(
            spacing = HealthLayout.space2,
            lineSpacing = HealthLayout.space2,
            modifier = Modifier.padding(top = HealthLayout.space1),
        ) {
            if (!vaultConnected && !suppressVaultPrompts) {
                ActionChip(
                    text = "Sign in with Google",
                    onClick = onSignInWithGoogle,
                    style = ActionChipStyle.Primary,
                    testTag = "health.emptyCard.signInGoogle",
                )
                ActionChip(
                    text = "Manual pairing",
                    onClick = onOpenVaultAccount,
                    style = ActionChipStyle.Tonal,
                    testTag = "health.emptyCard.manualPair",
                )
            }
            ActionChip(
                text = "Health Connect settings",
                onClick = onPermissions,
                style = ActionChipStyle.Tonal,
            )
        }
    }
}

@Composable
private fun OverviewReadinessCard(
    state: HealthV5UiState,
    onOpenReadiness: () -> Unit,
    onOpenWhy: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val resolvedReadiness = if (day == null && state.firstWeek == null) {
        state.latestReadinessReading()
    } else {
        null
    }
    val score = state.readinessScore ?: resolvedReadiness?.value
    val band = if (state.readinessScore != null || resolvedReadiness == null) {
        state.readinessBand
    } else {
        HealthV5Copy.readinessBand(
            score = resolvedReadiness.value,
            baselineNights = state.effectiveBaselineNights,
            hasDayData = true,
        )
    }
    val bandColors = colors.readinessColors(band)
    val deltaText = readinessDeltaOrReasonText(state, resolvedReadiness)
    val fallbackDateLabel = resolvedReadiness?.takeIf { it.isFallback }?.let {
        HealthV5Copy.readinessDateLabel(it.date, state.scoreDate)
    }
    val fallbackTrendDay = resolvedReadiness?.let { state.trendDayFor(it.date) }
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold

    val readinessKey = day?.readinessKey
        ?: fallbackTrendDay?.hrv?.keys?.firstOrNull { it.method == HrvMethod.SDNN }
        ?: fallbackTrendDay?.hrv?.keys?.firstOrNull()
    val hrvTileValue = if (state.core.missingPermission || readinessKey == null) {
        "—"
    } else {
        val ms = day?.hrvMs?.get(readinessKey) ?: fallbackTrendDay?.hrv?.get(readinessKey)
        ms?.let { "$it ms" } ?: "—"
    }
    val rhrTileValue = (day?.restingBpm ?: fallbackTrendDay?.restingBpm)?.let { "$it bpm" } ?: "—"
    val sleepTileValue = if (state.core.missingPermission) {
        "—"
    } else {
        val minutes = day?.mainSleep?.asleepMinutes ?: fallbackTrendDay?.sleepMinutes
        minutes?.let(::formatDetailDuration) ?: "—"
    }

    ChamferedPlate(
        cut = HealthLayout.chamferLg,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onOpenReadiness,
        testTag = "health.readinessCard",
    ) {
        // Header row: preserves exact clickable "Readiness" text for tests & reflows cleanly at 200%
        WrapRow(
            spacing = HealthLayout.space2,
            lineSpacing = HealthLayout.space2,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                Text(
                    text = "Readiness",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
                Text(
                    text = "· Training estimate",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
            ColorBlindReadinessBadge(
                band = band,
                modifier = Modifier.align(Alignment.CenterVertically),
                testTag = "health.readinessBadge",
            )
            if (shouldShowWhyFor(state, WhyTopic.Readiness)) {
                WhyPill(
                    label = whyLabelFor(state, WhyTopic.Readiness),
                    onClick = onOpenWhy,
                    testTag = "health.whyReadiness",
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }

        WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
            Text(
                text = score?.toString() ?: "—",
                style = HealthType.heroMetric,
                color = if (score != null) bandColors.foreground else Brand.secondary,
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .testTag("health.readinessValue"),
            )
            Text(
                text = deltaText,
                style = HealthType.subTabular,
                color = Brand.secondary,
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .testTag("health.readinessReason"),
            )
        }

        if (fallbackDateLabel != null) {
            Text(
                text = HealthV5Copy.latestCompletedReadingNote(fallbackDateLabel),
                style = HealthType.caption,
                color = Brand.accent,
            )
        }

        ReadinessGaugeOrFirstWeek(
            state = state,
            resolvedReadiness = resolvedReadiness,
        )

        // 3 raised signal tiles (stack vertically at 200% font scale; available readings stay visible)
        if (highFontScale) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthMetricTile("HRV · 40%", hrvTileValue, valueColor = if (hrvTileValue != "—") Brand.text else Brand.secondary)
                HealthMetricTile("RHR · 30%", rhrTileValue, valueColor = if (rhrTileValue != "—") Brand.text else Brand.secondary)
                HealthMetricTile("Sleep · 30%", sleepTileValue, valueColor = if (sleepTileValue != "—") Brand.text else Brand.secondary)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthMetricTile(
                    label = "HRV · 40%",
                    value = hrvTileValue,
                    valueColor = if (hrvTileValue != "—") Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
                HealthMetricTile(
                    label = "RHR · 30%",
                    value = rhrTileValue,
                    valueColor = if (rhrTileValue != "—") Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
                HealthMetricTile(
                    label = "Sleep · 30%",
                    value = sleepTileValue,
                    valueColor = if (sleepTileValue != "—") Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        WrapRow(
            spacing = HealthLayout.space2,
            lineSpacing = HealthLayout.space1,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = HealthV5Copy.TRAINING_DISCLAIMER,
                style = HealthType.caption,
                color = Brand.secondary,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                Text(
                    text = "Readiness details",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun OverviewSleepCard(
    state: HealthV5UiState,
    onClick: () -> Unit,
    onOpenBedtimeSheet: () -> Unit,
    onWhy: () -> Unit,
) {
    val day = state.core.day
    val resolvedSleep = state.latestSleepReading()
    val dateLabel = resolvedSleep?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val isTodaySleep = resolvedSleep != null && !resolvedSleep.isFallback && day?.mainSleep != null
    val timeline = if (isTodaySleep) day?.sleepTimeline.orEmpty() else emptyList()
    val mainEntry = if (isTodaySleep) state.mainSleepEntry else null
    val napEntries = timeline.filter { it != mainEntry }
    val stages = if (isTodaySleep) state.feedMeta?.sleepStages else null

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.sleepCard",
    ) {
        CardHeaderRow(
            label = dateLabel?.let { "Sleep · $it" } ?: "Sleep",
            showWhy = state.canExplain(WhyTopic.Sleep),
            onWhy = onWhy,
            whyTag = "health.whySleep",
        )

        if (resolvedSleep != null) {
            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                Text(
                    text = formatDetailDuration(resolvedSleep.value),
                    style = HealthType.metricLg,
                    color = Brand.text,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Text(
                    text = buildString {
                        stages?.efficiencyPercent?.let { append("$it% asleep · ") }
                        append("${state.sleepGoalHoursLabel} goal")
                    },
                    style = HealthType.subTabular,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }

            if (resolvedSleep.isFallback && dateLabel != null) {
                Text(
                    text = HealthV5Copy.latestCompletedReadingNote(dateLabel),
                    style = HealthType.caption,
                    color = Brand.accent,
                )
            }

            if (stages != null && (stages.deepMinutes + stages.coreMinutes + stages.remMinutes + stages.awakeMinutes) > 0) {
                SleepStagesBar(
                    deepMinutes = stages.deepMinutes,
                    coreMinutes = stages.coreMinutes,
                    remMinutes = stages.remMinutes,
                    awakeMinutes = stages.awakeMinutes,
                    deepLabel = "Deep ${formatDetailDuration(stages.deepMinutes)}",
                    coreLabel = "Core ${formatDetailDuration(stages.coreMinutes)}",
                    remLabel = "REM ${formatDetailDuration(stages.remMinutes)}",
                    awakeLabel = "Awake ${formatDetailDuration(stages.awakeMinutes)}",
                )
            }

            if (isTodaySleep) {
                state.sleepPrimarySelectionNote?.let { note ->
                    Text(
                        text = note,
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
            }

            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                state.resolvedBedtimeLabel?.let { bedtime ->
                    BedtimeTokenPill(
                        timeText = "Bedtime $bedtime",
                        onClick = onOpenBedtimeSheet,
                        contentDescription = "Edit sleep goal and bedtime target $bedtime",
                        testTag = "health.sleep.bedtimePill",
                    )
                }
                napEntries.forEach { nap ->
                    HealthStatusPill(
                        text = "Daytime nap (${formatDetailDuration(nap.primary.asleepMinutes)}) kept separate",
                        tone = HealthTone.Info,
                    )
                }
            }
        } else {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                Text(
                    text = "—",
                    style = HealthType.metricLg,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Text(
                    text = state.emptySleepReason(),
                    style = HealthType.sub,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
            Text(
                text = "No overnight stages available.",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun OverviewHeartSection(
    state: HealthV5UiState,
    onClick: () -> Unit,
    onWhyHrv: () -> Unit,
    onWhyRhr: () -> Unit,
) {
    val colors = rememberHealthColors()
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val day = state.core.day
    val primaryKey = state.effectiveHrvKey()
    val resolvedHrv = state.latestHrvReading(primaryKey)
    val hrvDateLabel = resolvedHrv?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val primaryHrvMs = resolvedHrv?.value
    val primaryHrvSource = if (resolvedHrv != null) state.hrvSourceLabel(primaryKey) else null
    val primaryHrvMedian = if (state.core.missingPermission || primaryKey == null) {
        null
    } else {
        state.feedMeta?.hrvBaselines?.get(primaryKey)?.baselineMedianMs
            ?: day?.hrvMedian(primaryKey)
            ?: state.trendBaselineMedianForHrv(primaryKey)
    }
    val secondaryHrvEntries = if (state.core.missingPermission) {
        emptyList()
    } else {
        state.availableHrvKeys()
            .filter { it != primaryKey }
            .mapNotNull { key -> state.latestHrvReading(key)?.let { reading -> key to reading.value } }
    }

    val resolvedRhr = state.latestRhrReading()
    val rhrDateLabel = resolvedRhr?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val rhrBpm = resolvedRhr?.value
    val rhrSource = if (resolvedRhr != null && !resolvedRhr.isFallback) state.rhrSourceLabel() else null
    val rhrMedian = state.feedMeta?.rhrMeta?.baselineMedianBpm ?: state.trendBaselineMedianForRhr()

    @Composable
    fun HrvCard(modifier: Modifier) {
        ChamferedPlate(
            modifier = modifier,
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            onClick = onClick,
            testTag = "health.vitalsCard",
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                HealthIndexLabel(
                    text = "Heartbeat spacing (HRV)",
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (state.canExplain(WhyTopic.Hrv)) {
                    WhyPill(
                        onClick = onWhyHrv,
                        testTag = "health.whyHrv",
                    )
                }
            }

            Text(
                text = primaryHrvMs?.let { "$it ms" } ?: "—",
                style = HealthType.metricLg,
                color = if (primaryHrvMs != null) {
                    if (primaryKey?.method == HrvMethod.RMSSD) colors.heart.fitbitHeartbeatSpacing
                    else colors.heart.appleHeartbeatSpacing
                } else {
                    Brand.secondary
                },
            )

            Text(
                text = when {
                    state.core.missingPermission || primaryHrvMs == null -> state.emptyHrvReason(primaryKey)
                    resolvedHrv?.isFallback == true && hrvDateLabel != null ->
                        HealthV5Copy.latestCompletedReadingNote(hrvDateLabel)
                    primaryHrvMedian != null -> {
                        val delta = primaryHrvMs - primaryHrvMedian.roundToInt()
                        val sign = if (delta >= 0) "+" else ""
                        buildString {
                            append("$sign$delta vs usual ${primaryHrvMedian.roundToInt()}")
                            primaryHrvSource?.let { append(" · $it") }
                        }
                    }
                    else -> primaryHrvSource ?: primaryKey?.method?.name.orEmpty()
                },
                style = HealthType.captionTabular,
                color = if (resolvedHrv?.isFallback == true) Brand.accent else Brand.secondary,
            )

            if (secondaryHrvEntries.isNotEmpty()) {
                WrapRow(spacing = HealthLayout.space1, lineSpacing = HealthLayout.space1) {
                    secondaryHrvEntries.forEach { (key, valueMs) ->
                        HealthStatusPill(
                            text = "${state.sourceLabelFor(key)} ${key.method.name} · $valueMs ms · Separate",
                            tone = HealthTone.Info,
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun RhrCard(modifier: Modifier) {
        ChamferedPlate(
            modifier = modifier,
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            onClick = onClick,
            testTag = "health.rhrCard",
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                HealthIndexLabel(
                    text = "Resting heart rate",
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (state.canExplain(WhyTopic.Rhr)) {
                    WhyPill(
                        onClick = onWhyRhr,
                        testTag = "health.whyRhr",
                    )
                }
            }

            Text(
                text = rhrBpm?.let { "$it bpm" } ?: "—",
                style = HealthType.metricLg,
                color = if (rhrBpm != null) colors.heart.restingPulse else Brand.secondary,
            )

            Text(
                text = when {
                    rhrBpm == null -> state.emptyRhrReason()
                    resolvedRhr?.isFallback == true && rhrDateLabel != null ->
                        HealthV5Copy.latestCompletedReadingNote(rhrDateLabel)
                    rhrMedian != null -> {
                        val delta = rhrBpm - rhrMedian.roundToInt()
                        val sign = if (delta >= 0) "+" else ""
                        buildString {
                            append("$sign$delta vs usual ${rhrMedian.roundToInt()}")
                            rhrSource?.let { append(" · $it") }
                        }
                    }
                    else -> rhrSource ?: "Overnight resting measurement"
                },
                style = HealthType.captionTabular,
                color = if (resolvedRhr?.isFallback == true) Brand.accent else Brand.secondary,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Heart history",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }

    if (highFontScale) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HrvCard(Modifier.fillMaxWidth())
            RhrCard(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HrvCard(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            RhrCard(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun OverviewActivityLoadCard(
    state: HealthV5UiState,
    onClick: () -> Unit,
    onWhy: () -> Unit,
    onEffortReview: (UnifiedWorkout) -> Unit,
) {
    val totalLoad = state.core.metrics?.strain
    val sevenDayAvg = state.core.day?.averageLoad ?: state.feedMeta?.strainSevenDayAverage
    val unreviewedWorkout = state.canonicalWorkouts.firstOrNull { it.reviewedEffort == null }
    val strengthSummary = state.canonicalWorkouts
        .filter { state.isStrengthWorkout(it) }
        .mapNotNull { state.workoutMetaFor(it)?.setsSummary }
        .firstOrNull()

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.strainCard",
    ) {
        CardHeaderRow(
            label = "Daily activity load",
            showWhy = state.canExplain(WhyTopic.Strain),
            onWhy = onWhy,
            whyTag = "health.whyStrain",
        )

        if (totalLoad != null) {
            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = formatOverviewDecimal(totalLoad),
                        style = HealthType.metricLg,
                        color = Brand.accent,
                    )
                    Text(
                        text = "additive load",
                        style = HealthType.sub,
                        color = Brand.secondary,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                Text(
                    text = sevenDayAvg?.let { "7-day avg ${formatOverviewDecimal(it)}" } ?: "Building 7-day avg",
                    style = HealthType.subTabular,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }

            DailyActivityLoadBar(
                liftingLoad = state.strengthStrainLoad.toFloat(),
                cardioLoad = state.cardioStrainLoad.toFloat(),
                stepsLoad = state.stepsStrainLoad.toFloat(),
                sevenDayAvg = sevenDayAvg?.toFloat(),
                liftingLabel = buildString {
                    append("Lifting ${formatOverviewDecimal(state.strengthStrainLoad)}")
                    if (!strengthSummary.isNullOrBlank()) append(" ($strengthSummary)")
                },
                cardioLabel = "Cardio ${formatOverviewDecimal(state.cardioStrainLoad)}",
                stepsLabel = "Steps ${formatOverviewDecimal(state.stepsStrainLoad)}",
            )

            if (unreviewedWorkout != null) {
                WrapRow(
                    spacing = HealthLayout.space1,
                    lineSpacing = HealthLayout.space1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .testTag("health.overview.effortCue")
                        .clickable(role = Role.Button) { onEffortReview(unreviewedWorkout) }
                        .padding(vertical = HealthLayout.space2),
                ) {
                    Text(
                        text = "${unreviewedWorkout.title} · Effort 5/10",
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = "(default) ·",
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                    Text(
                        text = "Add review",
                        style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            }
        } else {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                Text(
                    text = "—",
                    style = HealthType.metricLg,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Text(
                    text = state.core.missingReason(Metric.Strain),
                    style = HealthType.sub,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
    }
}

@Composable
private fun OverviewTrendsCard(
    state: HealthV5UiState,
    onClick: () -> Unit,
) {
    val window = state.trendWindow
    val previewSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.Readiness, window)
    }
    val hasAnyTrendData = remember(state.trendPoints, state.trendBaselines, window) {
        state.hasAnyTrendData
    }

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.trendsCard",
    ) {
        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
            HealthIndexLabel(
                text = HEALTH_TRENDS_SECTION_HEADING,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            HealthStatusPill(
                text = "7D · 30D · 90D",
                tone = if (hasAnyTrendData) HealthTone.Info else HealthTone.Neutral,
            )
        }

        if (state.trendPoints.isEmpty() || !hasAnyTrendData) {
            Text(
                text = "No vault trend history yet",
                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = state.emptyTrendsReason(),
                style = HealthType.caption,
                color = Brand.secondary,
                modifier = Modifier.testTag("health.trends.emptyReason"),
            )
        } else if (!previewSeries.hasData) {
            Text(
                text = "Vault history available",
                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = "Open Trends to view Sleep, Heartbeat spacing, Resting HR, and Daily activity load across 7D, 30D, and 90D.",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        } else {
            TrendLineChart(
                points = previewSeries.points,
                iqrLow = previewSeries.iqrLow?.toFloat(),
                iqrHigh = previewSeries.iqrHigh?.toFloat(),
                median = previewSeries.median?.toFloat(),
                lineColor = Brand.success,
                chartHeight = 84.dp,
            )
            Text(
                text = previewSeries.directionalReadout,
                style = HealthType.sub,
                color = Brand.text,
            )
            Text(
                text = state.trendsSubtitle(),
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun OverviewDailyActivityCard(
    state: HealthV5UiState,
) {
    val day = state.core.day
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.activityCard",
    ) {
        HealthIndexLabel(text = "Daily activity")

        if (highFontScale) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthMetricTile("Steps", day?.steps?.let(::formatOverviewInt) ?: "—", valueColor = if (day?.steps != null) Brand.text else Brand.secondary)
                HealthMetricTile("Distance", day?.distanceKm?.let { "${formatOverviewDecimal(it)} km" } ?: "—", valueColor = if (day?.distanceKm != null) Brand.text else Brand.secondary)
                HealthMetricTile("Active kcal", day?.activeKcal?.let { "${formatOverviewInt(it)} kcal" } ?: "—", valueColor = if (day?.activeKcal != null) Brand.text else Brand.secondary)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthMetricTile(
                    label = "Steps",
                    value = day?.steps?.let(::formatOverviewInt) ?: "—",
                    valueColor = if (day?.steps != null) Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
                HealthMetricTile(
                    label = "Distance",
                    value = day?.distanceKm?.let { "${formatOverviewDecimal(it)} km" } ?: "—",
                    valueColor = if (day?.distanceKm != null) Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
                HealthMetricTile(
                    label = "Active kcal",
                    value = day?.activeKcal?.let { "${formatOverviewInt(it)} kcal" } ?: "—",
                    valueColor = if (day?.activeKcal != null) Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun OverviewReviewQueueCard(
    state: HealthV5UiState,
    onClick: () -> Unit,
) {
    val badgeTone = when {
        state.hasAnyConflict -> HealthTone.Danger
        state.totalOpenAlerts > 0 -> HealthTone.Caution
        else -> HealthTone.Neutral
    }
    val badgeLabel = when {
        state.hasAnyConflict -> "${state.vaultConflicts.size + state.core.conflicts.size} conflict"
        state.totalOpenAlerts > 0 -> "${state.totalOpenAlerts} to review"
        else -> "0 open"
    }
    val statusLine = when {
        state.hasAnyConflict -> "Offline sync conflict waiting for your choice"
        state.totalOpenAlerts > 0 -> "${state.totalOpenAlerts} items waiting for review"
        state.canonicalWorkouts.isNotEmpty() -> "0 open · ${state.canonicalWorkouts.size} recorded workouts"
        else -> "0 open · Originals never deleted"
    }

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        tone = if (state.hasAnyConflict) HealthTone.Danger else if (state.totalOpenAlerts > 0) HealthTone.Caution else null,
        contentPadding = PaddingValues(HealthLayout.space4),
        onClick = onClick,
        testTag = "health.inboxCard",
    ) {
        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Review queue & sources",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
                Text(
                    text = statusLine,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
            HealthStatusPill(
                text = badgeLabel,
                tone = badgeTone,
                showDot = badgeTone == HealthTone.Danger,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

@Composable
private fun OverviewWorkoutsSection(
    state: HealthV5UiState,
    onOpenWorkout: (UnifiedWorkout) -> Unit,
    onEffortReview: (UnifiedWorkout) -> Unit,
) {
    val workouts = state.canonicalWorkouts

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        HealthIndexLabel(text = "Recorded workouts")

        if (workouts.isEmpty()) {
            val emptyShape = remember { RoundedCornerShape(HealthLayout.radiusMd) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(emptyShape)
                    .background(Brand.surface, emptyShape)
                    .border(HealthLayout.hairline, Brand.separator, emptyShape)
                    .padding(HealthLayout.space4),
            ) {
                Text(
                    text = "No workouts recorded yet.",
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }
        } else {
            workouts.forEach { workout ->
                ChamferedPlate(
                    cut = HealthLayout.chamferSm,
                    containerColor = Brand.surface,
                    contentPadding = PaddingValues(HealthLayout.space4),
                    verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    onClick = { onOpenWorkout(workout) },
                    testTag = "health.workout.${workout.primary.id}",
                ) {
                    WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = workout.title,
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = "Primary: ${workout.primary.source} · ${workout.primary.summary}",
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                        }
                        workout.load?.let { loadValue ->
                            HealthStatusPill(
                                text = "+${formatOverviewDecimal(loadValue)}",
                                tone = HealthTone.Info,
                            )
                        }
                    }

                    WrapRow(
                        spacing = HealthLayout.space1,
                        lineSpacing = HealthLayout.space1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                            .clickable(role = Role.Button) { onEffortReview(workout) }
                            .padding(vertical = HealthLayout.space2),
                    ) {
                        Text(
                            text = "Effort ${workout.effort}/10",
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = "(${if (workout.reviewedEffort != null) "reviewed" else "default"}) ·",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                        Text(
                            text = if (workout.reviewedEffort != null) "Edit review" else "Add review",
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardHeaderRow(
    label: String,
    showWhy: Boolean,
    onWhy: () -> Unit,
    whyTag: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HealthIndexLabel(
            text = label,
            modifier = Modifier.weight(1f),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showWhy) {
                WhyPill(onClick = onWhy, testTag = whyTag)
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HealthUndoToastBar(
    message: String,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()

    ChamferedPlate(
        modifier = modifier.widthIn(max = 600.dp),
        cut = HealthLayout.chamferSm,
        containerColor = colors.m3SurfaceContainerHigh,
        borderColor = colors.info.border,
        contentPadding = PaddingValues(horizontal = HealthLayout.space3, vertical = HealthLayout.space2),
        testTag = "health.toast",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = HealthType.caption,
                color = Brand.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (canUndo) {
                ActionChip(
                    text = "Undo",
                    onClick = onUndo,
                    style = ActionChipStyle.Primary,
                    testTag = "health.toast.undo",
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(HealthLayout.minTouchTarget)
                    .testTag("health.toast.dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close notice",
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

private fun shouldShowWhyFor(state: HealthV5UiState, topic: WhyTopic): Boolean = when (topic) {
    WhyTopic.Readiness -> state.canExplain(WhyTopic.Readiness) ||
        state.firstWeek != null ||
        (state.core.day != null && (state.core.missingPermission || state.core.day.baselineNights in 0 until 7))
    else -> state.canExplain(topic)
}

private fun whyLabelFor(state: HealthV5UiState, topic: WhyTopic): String = when (topic) {
    WhyTopic.Readiness -> state.latestReadinessReading()?.value?.let { "Why $it?" }
        ?: HealthV5Copy.whyTriggerLabel(hasScore = false)
    else -> "Why?"
}

private fun overviewConflictSummary(state: HealthV5UiState): String {
    state.vaultConflicts.firstOrNull()?.let { conflict ->
        val a = "${conflict.acceptedDevice}: ${formatVaultConflictChoice(conflict.accepted)}"
        val b = "${conflict.incomingDevice}: ${formatVaultConflictChoice(conflict.incoming)}"
        return "$a vs $b. Both choices stay saved until you pick one — newest never wins on its own."
    }
    state.core.conflicts.firstOrNull()?.let { workout ->
        val choicesText = workout.conflict?.choices
            ?.joinToString(" vs ") { workout.choiceLabel(it) }
            .orEmpty()
        if (choicesText.isNotBlank()) {
            return "$choicesText. Both choices stay saved until you pick one — newest never wins on its own."
        }
    }
    return "Two devices made different review choices offline. Both stay saved until you pick one — newest never wins on its own."
}

private fun v5PageTitle(page: HealthPage): String = when (page) {
    HealthPage.Strain -> "Daily activity load"
    HealthPage.Vitals -> "Heart & recovery"
    HealthPage.Inbox -> "Review queue"
    else -> page.title
}

internal fun v5DetailSubtitle(
    isTrends: Boolean,
    page: HealthPage,
    workout: UnifiedWorkout?,
    state: HealthV5UiState,
): String = when {
    workout != null -> if (workout.needsReview) "Possible duplicate review" else "Recorded workout details"
    isTrends -> state.trendsSubtitle()
    page == HealthPage.Readiness -> {
        val dateLabel = state.latestReadinessReading()
            ?.let { HealthV5Copy.readinessDateLabel(it.date, state.scoreDate) }
        dateLabel?.let { "$it · Personal baseline & sleep goal" } ?: "Personal baseline & sleep goal"
    }
    page == HealthPage.Sleep -> {
        val resolvedSleep = state.latestSleepReading()
        val dateLabel = resolvedSleep?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
        when {
            resolvedSleep == null || dateLabel == null -> "Overnight stages & sleep sessions"
            resolvedSleep.isFallback -> "$dateLabel · Sleep"
            else -> "$dateLabel · Overnight stages & sleep sessions"
        }
    }
    page == HealthPage.Strain -> "Raw additive load"
    page == HealthPage.Vitals -> {
        val hrvDate = state.latestHrvReading()
            ?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
        val rhrDate = state.latestRhrReading()
            ?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
        when {
            hrvDate == null && rhrDate == null -> "SDNN & RMSSD tracked separately"
            hrvDate != null && rhrDate != null && hrvDate != rhrDate -> "HRV $hrvDate · RHR $rhrDate"
            else -> "${hrvDate ?: rhrDate} · SDNN & RMSSD tracked separately"
        }
    }
    page == HealthPage.Inbox -> "Originals never deleted"
    else -> ""
}

private fun whyTopicForPage(page: HealthPage): WhyTopic? = when (page) {
    HealthPage.Readiness -> WhyTopic.Readiness
    HealthPage.Sleep -> WhyTopic.Sleep
    HealthPage.Strain -> WhyTopic.Strain
    HealthPage.Vitals -> WhyTopic.Hrv
    else -> null
}

private fun whyTestTagFor(topic: WhyTopic): String = when (topic) {
    WhyTopic.Readiness -> "health.whyReadiness"
    WhyTopic.Sleep -> "health.whySleep"
    WhyTopic.Strain -> "health.whyStrain"
    WhyTopic.Hrv -> "health.whyHrv"
    WhyTopic.Rhr -> "health.whyRhr"
}

private fun formatOverviewDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)

private fun formatOverviewInt(value: Int): String =
    NumberFormat.getIntegerInstance(Locale.US).format(value)

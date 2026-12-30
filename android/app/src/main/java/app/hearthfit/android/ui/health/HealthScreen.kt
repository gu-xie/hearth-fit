package app.hearthfit.android.ui.health

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun HealthScreen(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onOpenToday: (previewLighter: Boolean) -> Unit = {},
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit = { _, _ -> },
    onResolveUnifiedConflict: (UnifiedConflict, UnifiedConflictChoice) -> Unit = { _, _ -> },
    onRefreshConflicts: () -> Unit = {},
) {
    // Fail-safe: if persisted HealthSession failed to load, block edits so decisions are never overwritten.
    if (!state.sessionLoadError.isNullOrBlank()) {
        HealthSessionLoadErrorScreen(
            errorMessage = state.sessionLoadError,
            onRetry = onRefreshConflicts,
        )
        return
    }

    val workout = state.core.route.selected
    val route = state.currentRoute
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    var progress by remember { mutableFloatStateOf(0f) }

    val handleBack: () -> Unit = {
        when {
            state.activeWhyTopic != null -> onUiChange(state.dismissWhy())
            state.effortReviewWorkoutIds != null -> onUiChange(state.dismissEffortReview())
            state.showTrends -> onUiChange(state.closeTrends())
            else -> onCoreChange { it.back() }
        }
    }

    val backEnabled = state.activeWhyTopic != null ||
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
                val isOverview = route == HealthV2Route.Page(HealthPage.Overview) && workout == null
                val isWideOverview = isOverview &&
                    maxWidth >= HealthLayout.duoBreakpoint &&
                    fontScale <= 1.3f

                if (isWideOverview) {
                    HealthWideOverviewLayout(
                        state = state,
                        onUiChange = onUiChange,
                        onCoreChange = onCoreChange,
                        onPermissions = onPermissions,
                        onOpenToday = onOpenToday,
                        bottomPadding = bottomPadding,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (state.canGoBack) {
                            val detailWhyTopic = if (workout == null) whyTopicForRoute(route) else null
                            HealthDetailTopBar(
                                title = workout?.title ?: routeTitle(route),
                                subtitle = routeSubtitle(route, workout),
                                whyTopic = detailWhyTopic?.takeIf { state.canExplain(it) },
                                onBack = handleBack,
                                onOpenWhy = { topic -> onUiChange(state.openWhy(topic)) },
                            )
                        }

                        key(route, workout?.ids, workout?.needsReview) {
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
                                        )
                                    } else {
                                        when (route) {
                                            HealthV2Route.Trends -> TrendsDetail(
                                                state = state,
                                                onUiChange = onUiChange,
                                            )

                                            is HealthV2Route.Page -> when (route.page) {
                                                HealthPage.Overview -> HealthOverviewContent(
                                                    state = state,
                                                    onUiChange = onUiChange,
                                                    onCoreChange = onCoreChange,
                                                    onPermissions = onPermissions,
                                                    onOpenToday = onOpenToday,
                                                )

                                                HealthPage.Readiness -> ReadinessDetail(
                                                    state = state,
                                                    onCoreChange = onCoreChange,
                                                    onPermissions = onPermissions,
                                                )

                                                HealthPage.Sleep -> SleepDetail(
                                                    state = state,
                                                    onCoreChange = onCoreChange,
                                                    onPermissions = onPermissions,
                                                )

                                                HealthPage.Strain -> StrainDetail(
                                                    state = state,
                                                    onUiChange = onUiChange,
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
                                                    onResolveUnifiedConflict = onResolveUnifiedConflict,
                                                    onRefreshConflicts = onRefreshConflicts,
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

        // Floating Undo Toast anchored cleanly above bottom edge
        val toast = state.toastMessage
        if (toast != null) {
            HealthUndoToastBar(
                message = toast,
                canUndo = state.canUndo,
                onUndo = {
                    onCoreChange { it.undo() }
                    onUiChange(state.dismissToast())
                },
                onDismiss = { onUiChange(state.dismissToast()) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = HealthLayout.space4, vertical = HealthLayout.space3),
            )
        }

        // Modal Sheets
        state.activeWhyTopic?.let { topic ->
            if (state.canExplain(topic)) {
                WhyBottomSheet(
                    breakdown = state.whyBreakdown(topic),
                    onDismiss = { onUiChange(state.dismissWhy()) },
                )
            }
        }

        state.effortReviewWorkout?.let { reviewWorkout ->
            EffortReviewBottomSheet(
                workout = reviewWorkout,
                currentDailyLoad = state.core.metrics?.strain,
                onSave = { effort ->
                    onCoreChange { it.reviewWorkout(reviewWorkout.ids, effort) }
                    onUiChange(
                        state.dismissEffortReview()
                            .withToast("${reviewWorkout.title} effort saved ($effort/10) · Tap Undo to restore"),
                    )
                },
                onDismiss = { onUiChange(state.dismissEffortReview()) },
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
                text = "Couldn't load saved Health decisions",
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            Text(
                text = "$errorMessage. Edits are paused so your saved sleep goal and triage decisions cannot be overwritten.",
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
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onOpenToday: (Boolean) -> Unit,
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
                    onOpenToday = onOpenToday,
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
                        Column {
                            Text(
                                text = "Readiness",
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = "28-day personal baseline",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                    }
                    if (state.canExplain(WhyTopic.Readiness)) {
                        WhyPill(
                            onClick = { onUiChange(state.openWhy(WhyTopic.Readiness)) },
                            testTag = "health.inspector.whyReadiness",
                        )
                    }
                }

                ReadinessDetail(
                    state = state,
                    onCoreChange = onCoreChange,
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
    whyTopic: WhyTopic?,
    onBack: () -> Unit,
    onOpenWhy: (WhyTopic) -> Unit,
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("health.title"),
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (whyTopic != null) {
                WhyPill(
                    onClick = { onOpenWhy(whyTopic) },
                    testTag = whyTestTagFor(whyTopic),
                )
            }
        }
        Rule()
    }
}

@Composable
private fun HealthOverviewContent(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
    onOpenToday: (Boolean) -> Unit,
) {
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    val isEmptyState = !state.core.missingPermission &&
        state.core.day == null &&
        state.core.route.workouts.isEmpty()

    // 1. Pixel Material 3 Header Row
    HealthOverviewHeader(
        state = state,
        onToggleMorningBrief = { onUiChange(state.toggleMorningBrief()) },
        onVaultChipClick = {
            when {
                state.hasAnyConflict || state.core.unresolved > 0 -> {
                    onUiChange(state.closeTrends())
                    onCoreChange { it.navigate(HealthPage.Inbox) }
                }
                state.core.missingPermission -> onPermissions()
            }
        },
    )

    // 2. Dismissible 3-line Morning Brief inline card
    AnimatedVisibility(
        visible = state.showMorningBrief,
        enter = expandVertically(HealthMotion.transition(reduced, HealthMotion.standard)) +
            fadeIn(HealthMotion.transition(reduced, HealthMotion.micro)),
        exit = shrinkVertically(HealthMotion.transition(reduced, HealthMotion.standard)) +
            fadeOut(HealthMotion.transition(reduced, HealthMotion.micro)),
    ) {
        MorningBriefCard(
            brief = state.morningBrief,
            suggestLighter = state.core.suggestLighterDay,
            onDismiss = { onUiChange(state.dismissMorningBrief()) },
            onOpenToday = { onOpenToday(state.core.suggestLighterDay) },
        )
    }

    // 3. Contextual State Banners
    if (state.hasAnyConflict) {
        InfoBanner(
            title = "Offline triage conflict · ${state.openConflictCount} ${if (state.openConflictCount == 1) "item" else "items"}",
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
            message = "Showing cached signals. Local cache active on Pixel; triage actions queue locally.",
            tone = HealthTone.Caution,
            leadingIcon = Icons.Rounded.CloudOff,
            chamfered = false,
            testTag = "health.banner.offline",
        )
    }

    if (state.core.missingPermission) {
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
    } else if (isEmptyState) {
        EmptyFirstRunCard(onPermissions = onPermissions)
    }

    // 4. Hero Plate: Today's Call + Chamfered Horizon Band (ZERO circular gauges)
    HeroCallAndHorizonCard(
        state = state,
        onOpenToday = onOpenToday,
        onOpenReadiness = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Readiness) }
        },
        onOpenWhy = { onUiChange(state.openWhy(WhyTopic.Readiness)) },
    )

    // 5. Sleep Card
    OverviewSleepCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Sleep) }
        },
        onWhy = { onUiChange(state.openWhy(WhyTopic.Sleep)) },
    )

    // 6. Strength-Aware Strain Card
    OverviewStrainCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Strain) }
        },
        onWhy = { onUiChange(state.openWhy(WhyTopic.Strain)) },
        onEffortReview = { workout -> onUiChange(state.openEffortReview(workout)) },
    )

    // 7. Vitals Card (HRV SDNN / RMSSD strictly separated & Resting HR)
    OverviewVitalsCard(
        state = state,
        onClick = {
            onUiChange(state.closeTrends())
            onCoreChange { it.navigate(HealthPage.Vitals) }
        },
        onWhyHrv = { onUiChange(state.openWhy(WhyTopic.Hrv)) },
        onWhyRhr = { onUiChange(state.openWhy(WhyTopic.Rhr)) },
    )

    // 8. Clarity Trends Entry Card
    OverviewTrendsCard(
        state = state,
        onClick = { onUiChange(state.openTrends()) },
    )

    // 9. Daily Activity Card (zero 0 fallbacks in empty state)
    OverviewDailyActivityCard(state = state)

    // 10. Duplicate Triage Inbox Row & Canonical Workouts List
    OverviewTriageInboxCard(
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

    // 11. Muscle Recovery Summary Footer Card (verifies clean scroll clearance above opaque nav bar)
    MuscleRecoveryFooterCard(
        state = state,
        onOpenToday = { onOpenToday(false) },
    )
}

@Composable
private fun HealthOverviewHeader(
    state: HealthV2UiState,
    onToggleMorningBrief: () -> Unit,
    onVaultChipClick: () -> Unit,
) {
    val colors = rememberHealthColors()
    val dateHeader = remember(state.scoreDate) {
        state.scoreDate.format(DateTimeFormatter.ofPattern("EEE · MMM d", Locale.US)).uppercase(Locale.US)
    }
    val vaultStatusLabel = when {
        state.hasAnyConflict -> "${state.openConflictCount} conflict"
        state.core.missingPermission -> "Permission off"
        state.core.offline -> "Vault offline${state.lastSyncedLabel?.let { " · $it" }.orEmpty()}"
        state.core.unresolved > 0 -> "${state.core.unresolved} to review"
        state.vaultConnected -> "Vault synced"
        else -> "Not linked"
    }
    val vaultTone = when {
        state.hasAnyConflict -> HealthTone.Danger
        state.core.missingPermission || state.core.offline || state.core.unresolved > 0 -> HealthTone.Caution
        state.vaultConnected -> HealthTone.Success
        else -> HealthTone.Neutral
    }
    val vaultClickable = state.hasAnyConflict || state.core.unresolved > 0 || state.core.missingPermission

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            HealthIndexLabel(text = dateHeader)
            Text(
                text = HealthPage.Overview.title,
                style = HealthType.pageTitle,
                color = Brand.text,
                modifier = Modifier.testTag("health.title"),
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
        ) {
            val active = state.showMorningBrief
            Box(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .testTag("health.morningBriefPill")
                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onToggleMorningBrief)
                    .semantics {
                        contentDescription = if (active) "Hide Morning Brief" else "Show Morning Brief"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(HealthLayout.pill)
                        .background(
                            color = if (active) Brand.accent else colors.info.surface,
                            shape = HealthLayout.pill,
                        )
                        .border(
                            width = HealthLayout.hairline,
                            color = if (active) Brand.accent else colors.info.border,
                            shape = HealthLayout.pill,
                        )
                        .padding(horizontal = HealthLayout.space3, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Morning Brief",
                        style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = if (active) Brand.onAccent else Brand.accent,
                        maxLines = 1,
                    )
                }
            }
            HealthStatusPill(
                text = vaultStatusLabel,
                modifier = Modifier.align(Alignment.CenterVertically),
                tone = vaultTone,
                showDot = vaultTone == HealthTone.Success || vaultTone == HealthTone.Danger,
                onClick = if (vaultClickable) onVaultChipClick else null,
                testTag = "health.vaultStatusChip",
            )
        }
    }
}

@Composable
private fun MorningBriefCard(
    brief: HealthV2MorningBrief,
    suggestLighter: Boolean,
    onDismiss: () -> Unit,
    onOpenToday: () -> Unit,
) {
    val colors = rememberHealthColors()

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = Brand.surface,
        borderColor = colors.info.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.morningBriefCard",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(
                text = "MORNING BRIEF · 3-LINE SUMMARY",
                color = Brand.accent,
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .testTag("health.morningBrief.dismiss"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Dismiss",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }

        MorningBriefRow(index = "01\nOVERNIGHT", text = brief.overnightLine)
        Rule()
        MorningBriefRow(index = "02\nTRAINING", text = brief.trainingCallLine)
        Rule()
        MorningBriefRow(index = "03\nVAULT", text = brief.vaultTriageLine)
        Rule()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Local summary · Zero cloud AI · Not medical advice",
                style = HealthType.caption,
                color = Brand.secondary,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onOpenToday)
                    .testTag("health.morningBrief.cta"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = if (suggestLighter) "Preview lighter option →" else "Open Today →",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = if (suggestLighter) Brand.caution else Brand.accent,
                )
            }
        }
    }
}

@Composable
private fun MorningBriefRow(
    index: String,
    text: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = index,
            style = HealthType.microLabel,
            color = Brand.secondary,
            modifier = Modifier.width(74.dp),
        )
        Text(
            text = text,
            style = HealthType.body,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EmptyFirstRunCard(
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.info.surface,
        borderColor = colors.info.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        testTag = "health.emptyCard",
    ) {
        HealthIndexLabel(
            text = "FIRST RUN · LOCAL VAULT",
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
        Row(modifier = Modifier.padding(top = HealthLayout.space1)) {
            ActionChip(
                text = "Health Connect settings",
                onClick = onPermissions,
                style = ActionChipStyle.Tonal,
            )
        }
    }
}

@Composable
private fun HeroCallAndHorizonCard(
    state: HealthV2UiState,
    onOpenToday: (Boolean) -> Unit,
    onOpenReadiness: () -> Unit,
    onOpenWhy: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val score = state.readinessScore
    val toneColor = readinessAccentColor(state.readinessTone, colors)
    val pillTone = readinessPillTone(state.readinessTone)
    val statusLabel = readinessStatusLabel(state)
    val deltaText = readinessDeltaOrReasonText(state)

    val callHeadline = when {
        state.core.suggestLighterDay -> "Today's plan · Lighter option suggested"
        state.core.offline && score != null -> "Today's plan · Full plan (cached)"
        score != null -> "Today's plan · Full plan"
        else -> "Today's plan · Plan as scheduled"
    }
    val callRationale = when {
        state.core.suggestLighterDay ->
            "Readiness is below baseline. Optional lighter plan — your workout draft stays untouched unless you choose to apply it."
        state.core.missingPermission ->
            "Readiness requires Sleep, HRV, and RHR. Available workouts, RHR, and Steps remain visible."
        state.core.offline ->
            "Showing cached signals from your local Vault. Triage actions queue locally."
        score != null ->
            "Overnight recovery supports your planned lifting session. Training call is always non-binding."
        day != null && day.baselineNights in 1 until 7 ->
            "Baseline calibrating (${day.baselineNights}/7 nights). Raw overnight sleep and vitals stay visible below."
        else ->
            "Connect your local Vault to pair overnight recovery signals with your training plan."
    }

    val readinessKey = day?.readinessKey
    val hrvTileValue = if (state.core.missingPermission || readinessKey == null) {
        "—"
    } else {
        day.hrvMs[readinessKey]?.let { "$it ms" } ?: "—"
    }
    val rhrTileValue = day?.restingBpm?.let { "$it bpm" } ?: "—"
    val sleepTileValue = if (state.core.missingPermission) {
        "—"
    } else {
        day?.mainSleep?.asleepMinutes?.let(::formatDetailDuration) ?: "—"
    }

    ChamferedPlate(
        cut = HealthLayout.chamferLg,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.heroCard",
    ) {
        // Top half: Today's Call (non-binding)
        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
            HealthIndexLabel(text = "TODAY'S CALL · NON-BINDING")
            Text(
                text = callHeadline,
                style = HealthType.metricMd,
                color = Brand.text,
            )
            Text(
                text = callRationale,
                style = HealthType.sub,
                color = Brand.secondary,
            )
            WrapRow(
                spacing = HealthLayout.space2,
                lineSpacing = HealthLayout.space2,
            ) {
                if (state.core.suggestLighterDay) {
                    ActionChip(
                        text = "Preview lighter option",
                        onClick = { onOpenToday(true) },
                        style = ActionChipStyle.Caution,
                        trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                        testTag = "health.call.previewLighter",
                    )
                    ActionChip(
                        text = "Open Today",
                        onClick = { onOpenToday(false) },
                        style = ActionChipStyle.Secondary,
                        testTag = "health.call.openPlanned",
                    )
                } else {
                    ActionChip(
                        text = "Open Today",
                        onClick = { onOpenToday(false) },
                        style = ActionChipStyle.Primary,
                        trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                        testTag = "health.call.openToday",
                    )
                }
            }
        }

        Rule()

        // Bottom half: Readiness Horizon (ZERO circular gauges)
        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space3)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .clickable(role = Role.Button, onClick = onOpenReadiness)
                        .testTag("health.readiness.header"),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Readiness",
                            style = HealthType.indexLabel,
                            color = Brand.secondary,
                            maxLines = 1,
                        )
                        HealthIndexLabel(
                            text = "HORIZON",
                            color = Brand.secondary,
                        )
                    }
                    HealthStatusPill(
                        text = statusLabel,
                        tone = pillTone,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.canExplain(WhyTopic.Readiness)) {
                        WhyPill(
                            onClick = onOpenWhy,
                            testTag = "health.whyReadiness",
                        )
                    }
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                            .clickable(role = Role.Button, onClick = onOpenReadiness)
                            .padding(start = 2.dp)
                            .testTag("health.readiness.detail"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Detail",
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = state.readinessText,
                    style = HealthType.heroMetric,
                    color = if (score != null) toneColor else Brand.secondary,
                    modifier = Modifier.testTag("health.readinessValue"),
                )
                Text(
                    text = deltaText,
                    style = HealthType.subTabular,
                    color = Brand.secondary,
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 8.dp)
                        .testTag("health.readinessReason"),
                )
            }

            ReadinessVernierOrRail(
                state = state,
                accentColor = toneColor,
            )

            // 3 raised signal tiles (available readings stay visible even when Readiness is —)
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
                    label = "SLEEP · 30%",
                    value = sleepTileValue,
                    valueColor = if (sleepTileValue != "—") Brand.text else Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Training estimate · Not medical advice",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                Text(
                    text = "Goal ${state.sleepGoalHoursLabel}",
                    style = HealthType.captionTabular,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun OverviewSleepCard(
    state: HealthV2UiState,
    onClick: () -> Unit,
    onWhy: () -> Unit,
) {
    val day = state.core.day
    val mainSleep = if (state.core.missingPermission) null else day?.mainSleep
    val timeline = if (state.core.missingPermission) emptyList() else day?.sleepTimeline.orEmpty()
    val mainEntry = timeline.maxByOrNull { it.primary.asleepMinutes }
    val napEntries = timeline.filter { it != mainEntry }
    val stages = if (state.core.missingPermission) null else state.feedMeta?.sleepStages

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.sleepCard",
    ) {
        CardHeaderRow(
            label = "SLEEP · OVERNIGHT",
            showWhy = state.canExplain(WhyTopic.Sleep),
            onWhy = onWhy,
            whyTag = "health.whySleep",
        )

        if (mainSleep != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = formatDetailDuration(mainSleep.asleepMinutes),
                    style = HealthType.metricLg,
                    color = Brand.text,
                )
                Text(
                    text = buildString {
                        stages?.efficiencyPercent?.let { append("$it% eff · ") }
                        append("${state.sleepGoalHoursLabel} goal")
                    },
                    style = HealthType.subTabular,
                    color = Brand.secondary,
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

            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                HealthStatusPill(
                    text = "Night Sleep · ${mainSleep.source}",
                    tone = HealthTone.Neutral,
                )
                napEntries.forEach { nap ->
                    HealthStatusPill(
                        text = "${formatDetailDuration(nap.primary.asleepMinutes)} Daytime Nap",
                        tone = HealthTone.Info,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "—",
                    style = HealthType.metricLg,
                    color = Brand.secondary,
                )
                Text(
                    text = state.core.missingReason(Metric.Sleep),
                    style = HealthType.sub,
                    color = Brand.secondary,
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
private fun OverviewStrainCard(
    state: HealthV2UiState,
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
            label = "STRAIN · STRENGTH-AWARE LOAD",
            showWhy = state.canExplain(WhyTopic.Strain),
            onWhy = onWhy,
            whyTag = "health.whyStrain",
        )

        if (totalLoad != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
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
                        text = "linear load",
                        style = HealthType.sub,
                        color = Brand.secondary,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
                Text(
                    text = sevenDayAvg?.let { "7d avg ${formatOverviewDecimal(it)}" } ?: "Building 7d avg",
                    style = HealthType.subTabular,
                    color = Brand.secondary,
                )
            }

            StrengthAwareStrainBar(
                strengthLoad = state.strengthStrainLoad.toFloat(),
                cardioLoad = state.cardioStrainLoad.toFloat(),
                stepsLoad = state.stepsStrainLoad.toFloat(),
                sevenDayAvg = sevenDayAvg?.toFloat(),
                strengthLabel = buildString {
                    append("Strength ${formatOverviewDecimal(state.strengthStrainLoad)}")
                    if (!strengthSummary.isNullOrBlank()) append(" ($strengthSummary)")
                },
                cardioLabel = "Cardio ${formatOverviewDecimal(state.cardioStrainLoad)}",
                stepsLabel = "Steps ${formatOverviewDecimal(state.stepsStrainLoad)}",
            )

            if (unreviewedWorkout != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .testTag("health.overview.effortCue")
                        .clickable(role = Role.Button) { onEffortReview(unreviewedWorkout) },
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${unreviewedWorkout.title} · Effort 5/10 (default) ·",
                        style = HealthType.captionTabular,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "—",
                    style = HealthType.metricLg,
                    color = Brand.secondary,
                )
                Text(
                    text = state.core.missingReason(Metric.Strain),
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun OverviewVitalsCard(
    state: HealthV2UiState,
    onClick: () -> Unit,
    onWhyHrv: () -> Unit,
    onWhyRhr: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val primaryKey = state.activeHrvKey
    val primaryHrvMs = if (state.core.missingPermission || primaryKey == null) null else day?.hrvMs?.get(primaryKey)
    val primaryHrvSource = primaryKey?.let { state.sourceLabelFor(it) }
    val primaryHrvMedian = if (state.core.missingPermission || primaryKey == null) {
        null
    } else {
        state.feedMeta?.hrvBaselines?.get(primaryKey)?.baselineMedianMs ?: day?.hrvMedian(primaryKey)
    }
    val secondaryHrvEntries = if (state.core.missingPermission) {
        emptyList()
    } else {
        state.hrvKeys
            .filter { it != primaryKey }
            .mapNotNull { key -> day?.hrvMs?.get(key)?.let { value -> key to value } }
    }

    val rhrBpm = day?.restingBpm
    val rhrMeta = state.feedMeta?.rhrMeta
    val rhrSource = rhrMeta?.sourceLabel
    val rhrMedian = rhrMeta?.baselineMedianBpm

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.vitalsCard",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(text = "VITALS · HRV & RESTING HR")
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(18.dp),
            )
        }

        // Primary HRV row + separate secondary HRV method pills (ONLY when real data exists)
        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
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
                        text = if (primaryHrvMs != null && primaryKey != null && !primaryHrvSource.isNullOrBlank()) {
                            "HRV ${primaryKey.method.name} · $primaryHrvSource"
                        } else {
                            "HRV"
                        },
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = primaryHrvMs?.let { "$it ms" } ?: "—",
                            style = HealthType.metricMd,
                            color = if (primaryHrvMs != null) colors.hrvSdnn else Brand.secondary,
                        )
                        Text(
                            text = when {
                                state.core.missingPermission -> state.core.missingReason(Metric.Hrv)
                                primaryHrvMs == null -> state.core.missingReason(Metric.Hrv)
                                primaryHrvMedian != null -> {
                                    val delta = primaryHrvMs - primaryHrvMedian.roundToInt()
                                    val sign = if (delta >= 0) "+" else ""
                                    "$sign$delta vs 28d med ${primaryHrvMedian.roundToInt()} · ${primaryKey?.method?.name.orEmpty()}"
                                }
                                else -> primaryKey?.method?.name.orEmpty()
                            },
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                }
                if (state.canExplain(WhyTopic.Hrv)) {
                    WhyPill(
                        onClick = onWhyHrv,
                        testTag = "health.whyHrv",
                    )
                }
            }

            if (secondaryHrvEntries.isNotEmpty()) {
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                    secondaryHrvEntries.forEach { (key, valueMs) ->
                        HealthStatusPill(
                            text = "${state.sourceLabelFor(key)} ${key.method.name} · $valueMs ms · Separate",
                            tone = HealthTone.Info,
                        )
                    }
                }
            }
        }

        Rule()

        // Resting HR row (stays visible even when HRV/Sleep permission is off)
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
                    text = if (rhrBpm != null && !rhrSource.isNullOrBlank()) {
                        "Resting HR · $rhrSource"
                    } else {
                        "Resting HR"
                    },
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = rhrBpm?.let { "$it bpm" } ?: "—",
                        style = HealthType.metricMd,
                        color = if (rhrBpm != null) colors.rhr else Brand.secondary,
                    )
                    Text(
                        text = when {
                            rhrBpm == null -> state.core.missingReason(Metric.RestingHr)
                            rhrMedian != null -> {
                                val delta = rhrBpm - rhrMedian.roundToInt()
                                val sign = if (delta >= 0) "+" else ""
                                "$sign$delta vs 28d med ${rhrMedian.roundToInt()}"
                            }
                            else -> "Overnight resting measurement"
                        },
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            }
            if (state.canExplain(WhyTopic.Rhr)) {
                WhyPill(
                    onClick = onWhyRhr,
                    testTag = "health.whyRhr",
                )
            }
        }
    }
}

@Composable
private fun OverviewTrendsCard(
    state: HealthV2UiState,
    onClick: () -> Unit,
) {
    val window = state.trendWindow
    val previewSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.Readiness, window)
    }

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        onClick = onClick,
        testTag = "health.trendsCard",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(text = "CLARITY TRENDS")
            Row(
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HealthStatusPill(
                    text = "7d · 30d · 90d",
                    tone = if (previewSeries.hasData) HealthTone.Info else HealthTone.Neutral,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (state.trendPoints.isEmpty() || !previewSeries.hasData) {
            Text(
                text = "No vault trend history yet",
                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = "7d, 30d, and 90d baseline trends load directly from your local Vault history.",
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
                text = "Vault history · Missing days stay blank",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun OverviewDailyActivityCard(
    state: HealthV2UiState,
) {
    val day = state.core.day
    val stepsSource = state.feedMeta?.strainContributors?.firstOrNull { it.kind == "steps" }?.sourceLabel

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.activityCard",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(text = "DAILY ACTIVITY")
            if (!stepsSource.isNullOrBlank() && day?.steps != null) {
                Text(
                    text = stepsSource,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthMetricTile(
                label = "STEPS",
                value = day?.steps?.let(::formatOverviewInt) ?: "—",
                valueColor = if (day?.steps != null) Brand.text else Brand.secondary,
                modifier = Modifier.weight(1f),
            )
            HealthMetricTile(
                label = "DISTANCE",
                value = day?.distanceKm?.let { "${formatOverviewDecimal(it)} km" } ?: "—",
                valueColor = if (day?.distanceKm != null) Brand.text else Brand.secondary,
                modifier = Modifier.weight(1f),
            )
            HealthMetricTile(
                label = "ACTIVE KCAL",
                value = day?.activeKcal?.let { "${formatOverviewInt(it)} kcal" } ?: "—",
                valueColor = if (day?.activeKcal != null) Brand.text else Brand.secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun OverviewTriageInboxCard(
    state: HealthV2UiState,
    onClick: () -> Unit,
) {
    val badgeTone = when {
        state.hasAnyConflict -> HealthTone.Danger
        state.core.unresolved > 0 -> HealthTone.Caution
        else -> HealthTone.Neutral
    }
    val badgeLabel = when {
        state.hasAnyConflict -> "${state.openConflictCount} conflict"
        state.core.unresolved > 0 -> "${state.core.unresolved} to review"
        else -> "0 open"
    }
    val statusLine = when {
        state.hasAnyConflict -> "${state.openConflictCount} offline conflict waiting for your decision"
        state.core.unresolved > 0 -> "${state.core.unresolved} possible duplicates waiting for review"
        state.canonicalWorkouts.isNotEmpty() -> "0 open · ${state.canonicalWorkouts.size} canonical workouts"
        else -> "0 open · Originals never deleted"
    }

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        tone = if (state.hasAnyConflict) HealthTone.Danger else if (state.core.unresolved > 0) HealthTone.Caution else null,
        contentPadding = PaddingValues(HealthLayout.space4),
        onClick = onClick,
        testTag = "health.inboxCard",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Duplicate triage inbox",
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
            )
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
private fun OverviewWorkoutsSection(
    state: HealthV2UiState,
    onOpenWorkout: (UnifiedWorkout) -> Unit,
    onEffortReview: (UnifiedWorkout) -> Unit,
) {
    val workouts = state.canonicalWorkouts

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        HealthIndexLabel(text = "WORKOUTS · CANONICAL")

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
                    text = "No workouts synced yet.",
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = workout.title,
                                style = HealthType.sectionHeading,
                                color = Brand.text,
                            )
                            Text(
                                text = "Primary: ${workout.primary.source} · ${workout.primary.summary}",
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        workout.load?.let { loadValue ->
                            HealthStatusPill(
                                text = "+${formatOverviewDecimal(loadValue)}",
                                tone = HealthTone.Info,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                            .clickable(role = Role.Button) { onEffortReview(workout) },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Effort ${workout.effort}/10 (${if (workout.reviewedEffort != null) "reviewed" else "default"}) ·",
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                            Text(
                                text = if (workout.reviewedEffort != null) "Edit review" else "Add review",
                                style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Brand.secondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MuscleRecoveryFooterCard(
    state: HealthV2UiState,
    onOpenToday: () -> Unit,
) {
    val summary = when {
        state.core.day == null ->
            "Muscle recovery tracks alongside your logged Hearth Fit sets on Today and Muscles."
        state.core.suggestLighterDay ->
            "Recovery signals are below baseline · Optional lighter session available on Today."
        else ->
            "Open Today to review your planned lifts and local muscle recovery alignment."
    }

    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        onClick = onOpenToday,
        testTag = "health.muscleRecoveryFooter",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(text = "MUSCLE RECOVERY · TRAINING ALIGNMENT")
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = summary,
            style = HealthType.sub,
            color = Brand.text,
        )
        Text(
            text = "All calculations run locally on device · Training estimate · Not medical advice",
            style = HealthType.caption,
            color = Brand.secondary,
        )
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
                    contentDescription = "Dismiss notification",
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

private fun overviewConflictSummary(state: HealthV2UiState): String {
    state.unifiedConflicts.firstOrNull()?.let { conflict ->
        val a = "${conflict.first.deviceId}: ${conflict.first.label}"
        val b = "${conflict.second.deviceId}: ${conflict.second.label}"
        return "$a vs $b. Both decisions stay preserved until you pick one — newest never wins silently."
    }
    state.vaultConflicts.firstOrNull()?.let { conflict ->
        val a = "${conflict.acceptedDevice}: ${formatVaultConflictChoice(conflict.accepted)}"
        val b = "${conflict.incomingDevice}: ${formatVaultConflictChoice(conflict.incoming)}"
        return "$a vs $b. Both decisions stay preserved until you pick one — newest never wins silently."
    }
    state.core.conflicts.firstOrNull()?.let { workout ->
        val choicesText = workout.conflict?.choices
            ?.joinToString(" vs ") { workout.choiceLabel(it) }
            .orEmpty()
        if (choicesText.isNotBlank()) {
            return "$choicesText. Both decisions stay preserved until you pick one — newest never wins silently."
        }
    }
    return "Two devices made different triage decisions offline. Both stay preserved until you pick one — newest never wins silently."
}

private fun routeTitle(route: HealthV2Route): String = when (route) {
    HealthV2Route.Trends -> "Clarity trends"
    is HealthV2Route.Page -> route.page.title
}

private fun routeSubtitle(route: HealthV2Route, workout: UnifiedWorkout?): String = when {
    workout != null -> if (workout.needsReview) "Possible duplicate review" else "Unified canonical workout"
    route == HealthV2Route.Trends -> "28-day IQR bands · Local readouts"
    route is HealthV2Route.Page -> when (route.page) {
        HealthPage.Readiness -> "28-day personal baseline"
        HealthPage.Sleep -> "Overnight stages & global goal"
        HealthPage.Strain -> "Strength-aware linear load"
        HealthPage.Vitals -> "SDNN & RMSSD strictly separate"
        HealthPage.Inbox -> "Non-destructive · Persists across resyncs"
        HealthPage.Overview -> ""
    }
    else -> ""
}

private fun whyTopicForRoute(route: HealthV2Route): WhyTopic? = when (route) {
    is HealthV2Route.Page -> when (route.page) {
        HealthPage.Readiness -> WhyTopic.Readiness
        HealthPage.Sleep -> WhyTopic.Sleep
        HealthPage.Strain -> WhyTopic.Strain
        HealthPage.Vitals -> WhyTopic.Hrv
        else -> null
    }
    HealthV2Route.Trends -> null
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

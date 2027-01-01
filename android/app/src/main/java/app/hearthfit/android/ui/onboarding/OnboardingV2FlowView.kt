package app.hearthfit.android.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.R
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SecureScreenEffect
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.HealthConnectAvailability

private val HEALTH_CONNECT_26_PERMISSION_LABELS: List<Pair<String, String>> = listOf(
    "Workouts (Exercise sessions)" to "Workouts",
    "Active calories burned" to "Activity",
    "Total calories burned" to "Activity",
    "Steps" to "Activity",
    "Distance" to "Activity",
    "Elevation gained" to "Activity",
    "Floors climbed" to "Activity",
    "Speed" to "Workouts",
    "Power" to "Workouts",
    "Activity intensity" to "Activity",
    "Sleep sessions & stages" to "Sleep",
    "Heart rate" to "Heart",
    "Heart rate variability (RMSSD)" to "Heart",
    "Resting heart rate" to "Heart",
    "VO2 max" to "Heart",
    "Respiratory rate" to "Vitals",
    "Blood oxygen saturation" to "Vitals",
    "Skin temperature" to "Vitals",
    "Body temperature" to "Vitals",
    "Blood pressure" to "Vitals",
    "Weight" to "Body",
    "Body fat percentage" to "Body",
    "Lean body mass" to "Body",
    "Health data history (> 30 days)" to "History",
    "Background health reads" to "Background",
    "Workout GPS routes (asked separately)" to "Routes",
)

/**
 * Full-screen root Onboarding v2 flow for fresh installs on Android.
 * Never presented as a modal; existing installations skip this flow completely (0 screens).
 */
@Composable
internal fun OnboardingV2FlowView(
    state: OnboardingV2UiState,
    accountState: AccountConnectionUiState,
    healthAvailability: HealthConnectAvailability,
    isRequestingHealth: Boolean,
    onContinueWithGoogle: () -> Unit,
    onUseOffline: () -> Unit,
    onBack: () -> Unit,
    onContinueFromVault: () -> Unit,
    onOpenManualPairing: () -> Unit,
    onContinueHealth: () -> Unit,
    onSkipHealth: () -> Unit,
    onInstallOrUpdateHealthConnect: () -> Unit,
) {
    var legalDialogMode by remember { mutableStateOf<String?>(null) }

    // System Back: from Health/Vault step back cleanly without changing pending approval;
    // from Screen 1 allow the system to leave the app without deleting any data.
    BackHandler(enabled = state.step != OnboardingV2Step.Choice) {
        onBack()
    }

    // Automatically move from Vault Connection to Health once approval finishes.
    LaunchedEffect(accountState.isPaired, state.step) {
        if (accountState.isPaired && state.step == OnboardingV2Step.VaultConnection) {
            onContinueFromVault()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .systemBarsPadding(),
    ) {
        val isWide = maxWidth >= 720.dp

        when (state.step) {
            OnboardingV2Step.Choice -> {
                OnboardingV2ChoiceScreen(
                    isWide = isWide,
                    isSigningIn = accountState.busy || accountState.phase is AccountPairingPhase.AwaitingBrowserCallback || accountState.phase is AccountPairingPhase.ExchangingCode,
                    notice = state.screen1Notice,
                    onContinueWithGoogle = onContinueWithGoogle,
                    onUseOffline = onUseOffline,
                    onOpenPrivacy = { legalDialogMode = "privacy" },
                    onOpenTerms = { legalDialogMode = "terms" },
                )
            }

            OnboardingV2Step.VaultConnection -> {
                val hasMatchingCode = accountState.phase is AccountPairingPhase.AwaitingApproval
                SecureScreenEffect(enabled = hasMatchingCode)
                OnboardingV2VaultConnectionScreen(
                    isWide = isWide,
                    stepPill = state.stepPillText,
                    accountState = accountState,
                    onBack = onBack,
                    onContinue = onContinueFromVault,
                    onPairManually = onOpenManualPairing,
                )
            }

            OnboardingV2Step.HealthPermissions -> {
                OnboardingV2HealthScreen(
                    isWide = isWide,
                    path = state.chosenPath ?: OnboardingV2Path.Offline,
                    stepPill = state.stepPillText,
                    healthAvailability = healthAvailability,
                    isRequesting = isRequestingHealth,
                    onBack = onBack,
                    onContinue = onContinueHealth,
                    onNotNow = onSkipHealth,
                    onInstallOrUpdateHealthConnect = onInstallOrUpdateHealthConnect,
                )
            }
        }
    }

    legalDialogMode?.let { mode ->
        val isPrivacy = mode == "privacy"
        AlertDialog(
            onDismissRequest = { legalDialogMode = null },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            title = { Text(if (isPrivacy) "Privacy" else "Terms") },
            text = {
                Text(
                    if (isPrivacy) {
                        "Offline mode keeps your workouts and local Health Connect reads on this phone with zero network requests and manual JSON export. If you continue with Google, your Mac vault and approved devices sync end-to-end encrypted. Hearth Fit never writes to Health Connect, never runs third-party analytics, and never sells your data."
                    } else {
                        "Hearth Fit is a personal training and readiness tracker. Readiness estimates are informational and not medical advice. You control your local training log, JSON backups, and which devices are approved on your Mac vault."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { legalDialogMode = null }) {
                    Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

// MARK: - Screen 1: Account Choice

@Composable
internal fun OnboardingV2ChoiceScreen(
    isWide: Boolean,
    isSigningIn: Boolean,
    notice: OnboardingV2Screen1Notice?,
    onContinueWithGoogle: () -> Unit,
    onUseOffline: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenTerms: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val isAccessibilityScale = fontScale >= 1.5f
    val previewToChoicesGap = if (isAccessibilityScale) 20.dp else 24.dp

    if (isWide && !isAccessibilityScale) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1180.dp)
                .testTag("onboarding.screen.choice"),
        ) {
            Column(
                modifier = Modifier
                    .weight(0.45f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            ) {
                OnboardingV2ChoiceHeader(isWide = true)
                OnboardingV2DayRailPreview()
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(Brand.separator),
            )

            Column(
                modifier = Modifier
                    .weight(0.55f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (notice != null) {
                        OnboardingV2Screen1NoticeCard(
                            notice = notice,
                            onRetryGoogle = onContinueWithGoogle,
                            onUseOffline = onUseOffline,
                        )
                    }
                    OnboardingV2EqualChoiceButtons(
                        isSigningIn = isSigningIn,
                        hideDecorativeIcons = isAccessibilityScale,
                        onContinueWithGoogle = onContinueWithGoogle,
                        onUseOffline = onUseOffline,
                    )
                    OnboardingV2ChoiceFooter(
                        onOpenPrivacy = onOpenPrivacy,
                        onOpenTerms = onOpenTerms,
                    )
                }
            }
        }
    } else {
        Layout(
            modifier = Modifier
                .fillMaxSize()
                .testTag("onboarding.screen.choice")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            content = {
                OnboardingV2ChoiceHeader()
                OnboardingV2DayRailPreview()
                Column {
                    if (notice != null) {
                        OnboardingV2Screen1NoticeCard(
                            notice = notice,
                            onRetryGoogle = onContinueWithGoogle,
                            onUseOffline = onUseOffline,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    OnboardingV2EqualChoiceButtons(
                        isSigningIn = isSigningIn,
                        hideDecorativeIcons = isAccessibilityScale,
                        onContinueWithGoogle = onContinueWithGoogle,
                        onUseOffline = onUseOffline,
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    OnboardingV2ChoiceFooter(
                        onOpenPrivacy = onOpenPrivacy,
                        onOpenTerms = onOpenTerms,
                    )
                }
            },
        ) { children, constraints ->
            // Give the rail any spare height. Its natural height wins when text grows.
            val natural = constraints.copy(minHeight = 0)
            val header = children[0].measure(natural)
            val actions = children[2].measure(natural)
            val top = header.height + (if (isAccessibilityScale) 16.dp else 20.dp).roundToPx()
            val gap = previewToChoicesGap.roundToPx()
            val remaining = constraints.minHeight - top - gap - actions.height
            val rail = children[1].measure(natural.copy(minHeight = remaining.coerceAtLeast(0)))
            val actionY = top + rail.height + gap
            layout(constraints.maxWidth, actionY + actions.height) {
                header.placeRelative(0, 0)
                rail.placeRelative(0, top)
                actions.placeRelative(0, actionY)
            }
        }
    }
}

@Composable
internal fun OnboardingV2ChoiceHeader(isWide: Boolean = false) {
    val density = LocalDensity.current
    // Convert the display cap through the platform's nonlinear font scale.
    val headline = with(density) {
        if (isWide) minOf(40f, 58.dp.toSp().value).sp else minOf(44f, 62.dp.toSp().value).sp
    }
    val lineHeight = with(density) {
        if (isWide) minOf(44f, 62.dp.toSp().value).sp else minOf(46f, 66.dp.toSp().value).sp
    }
    val badgeDp = (28f * density.fontScale.coerceIn(1f, 1.5f)).dp

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(badgeDp)
                    .clip(PlateShape(5.dp))
                    .background(Brand.accent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "HF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = Brand.onAccent,
                )
            }
            Text(
                text = "Hearth Fit",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.secondary,
            )
        }

        Text(
            text = "Your day\nstarts here",
            style = MaterialTheme.typography.displaySmall.copy(
                fontSize = headline,
                lineHeight = lineHeight,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
            ),
            color = Brand.text,
            modifier = Modifier
                .semantics { heading() }
                .testTag("onboarding.choice.headline"),
        )
    }
}

@Composable
internal fun OnboardingV2DayRailPreview() {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Brand.surface,
        border = BorderStroke(1.dp, Brand.separator),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboarding.choice.dayRailPreview"),
    ) {
        val railColor = Brand.control.copy(alpha = 0.65f)
        Column(
            modifier = Modifier.padding(16.dp).drawBehind {
                val x = 6.dp.toPx()
                drawLine(railColor, Offset(x, 10.dp.toPx()), Offset(x, size.height), 1.5.dp.toPx())
            },
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            DayRailPreviewStop(
                label = "Today · Your first workout",
                labelColor = Brand.accent,
                title = "Start with Push-Ups",
                detail = "A 30-minute workout. Log 10 bodyweight reps.",
                nodeColor = Brand.accent,
                showSevenNightSegments = false,
                showConnector = true,
            )
            DayRailPreviewStop(
                label = "Your first week",
                labelColor = Brand.accent,
                title = "Your baseline builds over 7 nights",
                detail = "Log workouts and sleep each day to get your first training estimate.",
                nodeColor = Brand.accent,
                showSevenNightSegments = true,
                showConnector = true,
            )
            DayRailPreviewStop(
                label = "Each evening",
                labelColor = Brand.colors.pull,
                title = null,
                detail = "See tonight’s bedtime and tomorrow’s workout.",
                nodeColor = Brand.colors.pull,
                showSevenNightSegments = false,
                showConnector = false,
            )
        }
    }
}

@Composable
private fun DayRailPreviewStop(
    label: String,
    labelColor: Color,
    title: String?,
    detail: String,
    nodeColor: Color,
    showSevenNightSegments: Boolean,
    showConnector: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(start = 1.dp, top = 5.dp, end = 1.dp)
                .size(10.dp)
                .clip(CircleShape)
                .background(Brand.surface)
                .border(2.dp, nodeColor, CircleShape),
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (showConnector) 16.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = labelColor,
            )
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Brand.text,
                )
            }
            if (showSevenNightSegments) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clearAndSetSemantics {}
                        .testTag("onboarding.choice.sevenNightSegments"),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    repeat(7) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Brand.raised)
                                .border(1.dp, Brand.control, RoundedCornerShape(999.dp)),
                        )
                    }
                }
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

/**
 * Measures both Screen 1 buttons and enforces mathematically identical pixel height
 * across all font scales (zero visual bias / zero preselection).
 * At accessibility scales (e.g. Android 200%), hides decorative icons equally on both buttons.
 */
@Composable
internal fun OnboardingV2EqualChoiceButtons(
    isSigningIn: Boolean,
    hideDecorativeIcons: Boolean = false,
    onContinueWithGoogle: () -> Unit,
    onUseOffline: () -> Unit,
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            OnboardingV2EqualChoiceButton(
                title = "Continue with Google",
                subtitle = "Connect to your Mac vault and sync across your devices.",
                isBusy = isSigningIn,
                hideDecorativeIcons = hideDecorativeIcons,
                tag = "onboarding.choice.google",
                onClick = onContinueWithGoogle,
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_google_g),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            OnboardingV2EqualChoiceButton(
                title = "Use offline",
                subtitle = "Keep your workouts on this phone. No account needed.",
                isBusy = false,
                hideDecorativeIcons = hideDecorativeIcons,
                tag = "onboarding.choice.offline",
                onClick = onUseOffline,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Smartphone,
                    contentDescription = null,
                    tint = Brand.text,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    ) { children, constraints ->
        val height = children.maxOf { it.maxIntrinsicHeight(constraints.maxWidth) }
        val fixed = constraints.copy(minHeight = height, maxHeight = height)
        val buttons = children.map { it.measure(fixed) }
        val spacing = 12.dp.roundToPx()
        layout(constraints.maxWidth, height * 2 + spacing) {
            buttons.forEachIndexed { index, button -> button.placeRelative(0, index * (height + spacing)) }
        }
    }
}

@Composable
private fun OnboardingV2EqualChoiceButton(
    title: String,
    subtitle: String,
    isBusy: Boolean,
    hideDecorativeIcons: Boolean,
    tag: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Brand.surface,
        border = BorderStroke(1.dp, Brand.control),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 76.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = !isBusy, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$title. $subtitle"
            }
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!hideDecorativeIcons || isBusy) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brand.raised)
                        .border(1.dp, Brand.separator, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Brand.accent,
                        )
                    } else {
                        icon()
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            if (!hideDecorativeIcons) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Brand.control,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingV2Screen1NoticeCard(
    notice: OnboardingV2Screen1Notice,
    onRetryGoogle: () -> Unit,
    onUseOffline: () -> Unit,
) {
    val tint = when (notice) {
        is OnboardingV2Screen1Notice.Cancelled -> Brand.secondary
        is OnboardingV2Screen1Notice.AccountNotAllowed,
        is OnboardingV2Screen1Notice.Error,
        -> Brand.danger
        is OnboardingV2Screen1Notice.NoNetwork -> Brand.caution
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = tint.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboarding.choice.notice"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = notice.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = notice.body,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val isPrimaryAccent = notice is OnboardingV2Screen1Notice.NoNetwork
                Surface(
                    shape = PlateShape(6.dp),
                    color = if (isPrimaryAccent) Brand.accent else Brand.raised,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(PlateShape(6.dp))
                        .clickable(role = Role.Button, onClick = onRetryGoogle)
                        .testTag("onboarding.choice.notice.retry"),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = notice.primaryRetryLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isPrimaryAccent) Brand.onAccent else Brand.text,
                        )
                    }
                }
                Surface(
                    shape = PlateShape(6.dp),
                    color = Brand.raised,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(PlateShape(6.dp))
                        .clickable(role = Role.Button, onClick = onUseOffline)
                        .testTag("onboarding.choice.notice.offline"),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Use offline",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun OnboardingV2ChoiceFooter(
    onOpenPrivacy: () -> Unit,
    onOpenTerms: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "End-to-end encrypted Mac vault sync, or phone-only with JSON export.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
            textAlign = TextAlign.Center,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Privacy",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onOpenPrivacy)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .testTag("onboarding.choice.privacy"),
            )
            Text(
                text = "·",
                style = MaterialTheme.typography.labelMedium,
                color = Brand.secondary,
            )
            Text(
                text = "Terms",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onOpenTerms)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .testTag("onboarding.choice.terms"),
            )
        }
    }
}

// MARK: - Screen 2 of 3 (Google Path Only): Vault Connection

@Composable
internal fun OnboardingV2VaultConnectionScreen(
    isWide: Boolean,
    stepPill: String,
    accountState: AccountConnectionUiState,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    onPairManually: () -> Unit,
) {
    val phase = accountState.phase
    val vaultName = when (phase) {
        is AccountPairingPhase.AwaitingApproval -> phase.vault.deviceName
        is AccountPairingPhase.VaultLanOnlyNoRelay -> phase.vault.deviceName
        is AccountPairingPhase.ApprovalDenied -> phase.vault.deviceName
        is AccountPairingPhase.ApprovalExpired -> phase.vault.deviceName
        else -> accountState.discoveredVault?.deviceName
            ?: accountState.pairedVault?.vaultName
            ?: "Mac Vault"
    }
    val matchCode = (phase as? AccountPairingPhase.AwaitingApproval)?.matchCode
    val (chipLabel, chipTint) = when (phase) {
        is AccountPairingPhase.AwaitingApproval ->
            if (phase.vaultReachable) "Waiting for approval" to Brand.accent
            else "Mac offline" to Brand.caution
        is AccountPairingPhase.DiscoveringVault, is AccountPairingPhase.ExchangingCode ->
            "Finding vault…" to Brand.accent
        is AccountPairingPhase.NoVaultLinked -> "No vault linked" to Brand.caution
        is AccountPairingPhase.VaultLanOnlyNoRelay -> "LAN-only vault" to Brand.caution
        is AccountPairingPhase.Paired -> "Approved" to Brand.success
        is AccountPairingPhase.ApprovalDenied -> "Denied" to Brand.danger
        is AccountPairingPhase.ApprovalExpired -> "Expired" to Brand.caution
        else -> "Waiting for vault" to Brand.secondary
    }
    val detailCopy = when (phase) {
        is AccountPairingPhase.AwaitingApproval ->
            if (!phase.vaultReachable) {
                "Can’t reach your Mac vault right now. Your request stays pending — continue now and Hearth Fit will keep checking in the background."
            } else {
                "Your first training estimate unlocks after 7 nights of sleep — or restores your vault history automatically once approved."
            }
        is AccountPairingPhase.NoVaultLinked ->
            "No Mac vault is linked yet. Open Hearth Fit Vault on your Mac to link it, or pair manually. Hearth Fit checks automatically when you return."
        is AccountPairingPhase.VaultLanOnlyNoRelay ->
            "Automatic pairing needs the relay. Pair manually over LAN or Tailscale, or continue locally for now."
        is AccountPairingPhase.ApprovalDenied ->
            "Approval was denied. No data was sent. You can continue locally and request approval again in Settings."
        is AccountPairingPhase.ApprovalExpired ->
            "Your approval request expired. Continue locally or request a new approval in Settings."
        is AccountPairingPhase.Paired ->
            "Approved. End-to-end encrypted sync is ready."
        else ->
            accountState.errorMessage?.takeIf { it.isNotBlank() }
                ?: accountState.statusMessage?.takeIf { it.isNotBlank() }
                ?: "Checking for your Mac vault. You can continue right away without waiting."
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("onboarding.screen.vault"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OnboardingV2TopBar(
            stepPill = stepPill,
            onBack = onBack,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = if (isWide) 560.dp else Dp.Unspecified)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Connect your Mac vault",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("onboarding.vault.headline"),
            )
            Text(
                text = "Approve this phone on your Mac vault or another paired phone. Check that both show the same code.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Brand.surface,
                border = BorderStroke(1.dp, Brand.separator),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = vaultName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = chipTint.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, chipTint.copy(alpha = 0.35f)),
                            modifier = Modifier.testTag("onboarding.vault.statusChip"),
                        ) {
                            Text(
                                text = chipLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = chipTint,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    if (matchCode != null) {
                        val digits = matchCode.filter(Char::isDigit)
                        val formatted = if (digits.length == 6) "${digits.take(3)}  ${digits.drop(3)}" else matchCode
                        val spoken = if (digits.length == 6) {
                            "6-digit matching code: ${digits.take(3).toList().joinToString(" ")}, ${digits.drop(3).toList().joinToString(" ")}"
                        } else {
                            "Matching code: $matchCode"
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Brand.canvas,
                            border = BorderStroke(1.dp, Brand.accent.copy(alpha = 0.38f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = formatted,
                                    style = MaterialTheme.typography.headlineLarge.tabular.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 3.sp,
                                    ),
                                    color = Brand.text,
                                    modifier = Modifier
                                        .semantics { contentDescription = spoken }
                                        .testTag("onboarding.vault.matchCode"),
                                )
                                Text(
                                    text = "Locally computed 6-digit matching code",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }

                    Text(
                        text = detailCopy,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.testTag("onboarding.vault.detail"),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .widthIn(max = if (isWide) 560.dp else Dp.Unspecified)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // ALWAYS enabled — never blocked by Mac offline, no vault, or network hang.
            MainActionButton(
                onClick = onContinue,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding.vault.continue"),
            ) {
                Text("Continue")
            }

            OutlinedButton(
                onClick = onPairManually,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Brand.separator),
                contentPadding = PaddingValues(vertical = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 46.dp)
                    .testTag("onboarding.vault.manualPair"),
            ) {
                Text(
                    text = "Pair with QR or code",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }
        }
    }
}

// MARK: - Screen 3 of 3 (Google) / Screen 2 of 2 (Offline): Health Connect Permissions

@Composable
internal fun OnboardingV2HealthScreen(
    isWide: Boolean,
    path: OnboardingV2Path,
    stepPill: String,
    healthAvailability: HealthConnectAvailability,
    isRequesting: Boolean,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    onNotNow: () -> Unit,
    onInstallOrUpdateHealthConnect: () -> Unit,
) {
    var expandedTypes by remember { mutableStateOf(false) }

    val baseCopy =
        "Hearth Fit can ask for 26 read permissions in Health Connect: workouts, activity, sleep, heart data, breathing, blood pressure, and body measurements, plus history older than 30 days and background reads. GPS routes are asked for separately. Hearth Fit never writes to Health Connect."
    val bodyCopy = when (path) {
        OnboardingV2Path.Google ->
            "$baseCopy Data stays on this phone and syncs end-to-end to your Mac vault after this phone is approved."
        OnboardingV2Path.Offline ->
            "$baseCopy Data stays on this phone. Nothing is sent to a vault."
    }

    val needsInstallOrUpdate = healthAvailability == HealthConnectAvailability.NotInstalled ||
        healthAvailability == HealthConnectAvailability.UpdateRequired

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("onboarding.screen.health"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OnboardingV2TopBar(
            stepPill = stepPill,
            onBack = onBack,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = if (isWide) 560.dp else Dp.Unspecified)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Let Hearth Fit read your health data.",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("onboarding.health.headline"),
            )

            Text(
                text = bodyCopy,
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
                modifier = Modifier.testTag("onboarding.health.body"),
            )

            if (needsInstallOrUpdate) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Brand.caution.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, Brand.caution.copy(alpha = 0.36f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding.health.missingBanner"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (healthAvailability == HealthConnectAvailability.UpdateRequired) {
                                "Health Connect needs an update."
                            } else {
                                "Health Connect isn’t installed yet."
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        Text(
                            text = "Install or update Health Connect from Google Play to read sleep, heart rate, and workouts, or choose Not now and start logging right away.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Brand.surface,
                border = BorderStroke(1.dp, Brand.separator),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { expandedTypes = !expandedTypes }
                            .padding(14.dp)
                            .testTag("onboarding.health.typesDisclosure"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "View all 26 read-only Health Connect permissions",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (expandedTypes) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = Brand.accent,
                        )
                    }
                    if (expandedTypes) {
                        Rule()
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HEALTH_CONNECT_26_PERMISSION_LABELS.forEach { (label, category) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "• $label",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = category,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Brand.secondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .widthIn(max = if (isWide) 560.dp else Dp.Unspecified)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (needsInstallOrUpdate) {
                MainActionButton(
                    onClick = onInstallOrUpdateHealthConnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding.health.install"),
                ) {
                    Text(
                        if (healthAvailability == HealthConnectAvailability.UpdateRequired) {
                            "Update Health Connect"
                        } else {
                            "Install Health Connect"
                        },
                    )
                }
            } else {
                MainActionButton(
                    onClick = onContinue,
                    enabled = !isRequesting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding.health.continue"),
                ) {
                    if (isRequesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Brand.onAccent,
                        )
                    } else {
                        Text("Continue")
                    }
                }
            }

            OutlinedButton(
                onClick = onNotNow,
                enabled = !isRequesting,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Brand.separator),
                contentPadding = PaddingValues(vertical = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 46.dp)
                    .testTag("onboarding.health.notNow"),
            ) {
                Text(
                    text = "Not now",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }
        }
    }
}

@Composable
private fun OnboardingV2TopBar(
    stepPill: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Brand.surface,
            border = BorderStroke(1.dp, Brand.separator),
            modifier = Modifier
                .defaultMinSize(minHeight = 38.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onBack)
                .testTag("onboarding.back"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = null,
                    tint = Brand.text,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Back",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }
        }

        if (stepPill.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Brand.surface,
                border = BorderStroke(1.dp, Brand.separator),
                modifier = Modifier.testTag("onboarding.stepPill"),
            ) {
                Text(
                    text = stepPill,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.secondary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

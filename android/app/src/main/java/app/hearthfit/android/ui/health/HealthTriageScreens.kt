package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import java.util.Locale

/**
 * Unified Canonical Workout Detail screen (Screenshot 09).
 *
 * Strictly hides deterministic richness scores on the main view — only plain-language
 * primary source explanations appear upfront, with scoring rationale tucked inside a
 * collapsed-by-default `"Why this source?"` disclosure.
 */
@Composable
internal fun UnifiedWorkoutDetail(
    workout: UnifiedWorkout,
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
) {
    val colors = rememberHealthColors()
    val workoutKey = remember(workout.ids) { workout.ids.sorted().joinToString("|") }
    var confirmingSplit by rememberSaveable(workoutKey) { mutableStateOf(false) }
    val meta = state.workoutMetaFor(workout)
    val plainReason = plainSourceReasonFor(workout, meta)
    val whyDetails = whySourceDetailsFor(workout, meta)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (workout.conflict != null) {
            LocalConflictCard(
                workout = workout,
                conflict = workout.conflict,
                whyDetails = whyDetails,
                onResolve = { choice ->
                    onCoreChange { it.resolveLocalConflict(workout.ids, choice) }
                    onUiChange(state.withToast("Applied ${choice.device} decision · Tap Undo to restore"))
                },
            )
        }

        // Primary canonical summary card
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            testTag = "health.workout.hero",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = workout.title,
                    style = HealthType.metricMd,
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                workout.load?.let { loadValue ->
                    HealthStatusPill(
                        text = "+${formatTriageDecimal(loadValue)} load",
                        tone = HealthTone.Info,
                    )
                }
            }

            Text(
                text = workoutSummaryLine(workout, meta),
                style = HealthType.subTabular,
                color = Brand.secondary,
            )

            Rule()

            Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                Text(
                    text = "Primary source: ${workout.primary.source}",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
                if (workout.manualPrimary) {
                    HealthStatusPill(
                        text = "Manual override · Persists across resyncs",
                        tone = HealthTone.Info,
                        showDot = true,
                        testTag = "health.workout.manualOverride",
                    )
                }
                if (plainReason.isNotBlank()) {
                    Text(
                        text = plainReason,
                        style = HealthType.body,
                        color = Brand.secondary,
                    )
                }
                if (workout.needsReview && !workout.reason.isNullOrBlank()) {
                    Text(
                        text = workout.reason,
                        style = HealthType.caption,
                        color = Brand.caution,
                    )
                }
            }

            ExpandableDisclosure(
                title = "Why this source?",
                trailingHint = "Details",
                initiallyExpanded = false,
                testTag = "health.workout.whySource",
            ) {
                Text(
                    text = whyDetails,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                Text(
                    text = "Original recordings are preserved intact in your local Vault.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        // Effort Review (Linear Strain) card (canonical workouts only)
        if (!workout.needsReview) {
            ChamferedPlate(
                cut = HealthLayout.chamferSm,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                    ) {
                        HealthIndexLabel(text = "EFFORT REVIEW (LINEAR STRAIN)")
                        val loadSuffix = workout.load?.let { " · +${formatTriageDecimal(it)} load" }.orEmpty()
                        val reviewTag = if (workout.reviewedEffort != null) "reviewed" else "default"
                        Text(
                            text = "Effort ${workout.effort}/10 ($reviewTag)$loadSuffix",
                            style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    ActionChip(
                        text = if (workout.reviewedEffort != null) "Edit review" else "Add review",
                        onClick = { onUiChange(state.openEffortReview(workout)) },
                        style = ActionChipStyle.Secondary,
                        testTag = "health.workout.effortReview",
                    )
                }
            }
        }

        // Field Attribution table derived strictly from real recording fields
        val attributionRows = buildFieldAttributionRows(workout)
        if (attributionRows.isNotEmpty()) {
            ChamferedPlate(
                cut = HealthLayout.chamferSm,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthIndexLabel(text = "FIELD ATTRIBUTION")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = HealthLayout.space1),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                ) {
                    Text(
                        text = "FIELD",
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "VALUE",
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        modifier = Modifier.weight(1.1f),
                    )
                    Text(
                        text = "SOURCE",
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
                attributionRows.forEach { (fieldLabel, valueText, sourceText) ->
                    Rule()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = HealthLayout.space1),
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = fieldLabel,
                            style = HealthType.caption,
                            color = Brand.secondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = valueText,
                            style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            modifier = Modifier.weight(1.1f),
                        )
                        Text(
                            text = sourceText,
                            style = HealthType.caption,
                            color = Brand.secondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Source Recordings & Primary / Split Controls
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HealthIndexLabel(text = "SOURCE RECORDINGS (${workout.recordings.size})")
            workout.recordings.forEach { recording ->
                val isPrimary = recording == workout.primary
                val recShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(recShape)
                        .background(Brand.raised, recShape)
                        .border(
                            width = HealthLayout.hairline,
                            color = if (isPrimary) colors.info.border else Brand.separator,
                            shape = recShape,
                        )
                        .padding(HealthLayout.space3),
                    verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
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
                                text = recording.source,
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = recording.summary,
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                        }
                        if (isPrimary) {
                            HealthStatusPill(
                                text = "Primary",
                                tone = HealthTone.Success,
                                showDot = true,
                            )
                        } else if (!workout.needsReview) {
                            ActionChip(
                                text = "Pick primary",
                                onClick = {
                                    onCoreChange { it.pickPrimaryFor(workout.ids, recording) }
                                    onUiChange(
                                        state.withToast(
                                            "Primary source set to ${recording.source} · Persists across resyncs",
                                        ),
                                    )
                                },
                                style = ActionChipStyle.Tonal,
                                testTag = "health.workout.pickPrimary.${recording.id}",
                            )
                        }
                    }
                    val fieldHint = plainFieldsList(recording)
                    if (fieldHint.isNotBlank()) {
                        Text(
                            text = fieldHint,
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                }
            }

            if (workout.needsReview && workout.conflict == null) {
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    ActionChip(
                        text = "Merge (Primary: ${workout.primary.source})",
                        onClick = {
                            onCoreChange { it.mergeWorkout(workout.ids, workout.primary) }
                            onUiChange(state.withToast("Merged ${workout.title} · Primary: ${workout.primary.source}"))
                        },
                        style = ActionChipStyle.Primary,
                        testTag = "health.workout.merge",
                    )
                    ActionChip(
                        text = "Keep separate",
                        onClick = {
                            onCoreChange { it.separateWorkout(workout.ids) }
                            onUiChange(state.withToast("Kept ${workout.title} as separate entries"))
                        },
                        style = ActionChipStyle.Secondary,
                        testTag = "health.workout.separate",
                    )
                }
            } else if (!workout.needsReview && workout.recordings.size > 1) {
                if (!confirmingSplit) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Not the same workout? Originals are never deleted.",
                            style = HealthType.caption,
                            color = Brand.secondary,
                            modifier = Modifier.weight(1f),
                        )
                        ActionChip(
                            text = "Split merge",
                            onClick = { confirmingSplit = true },
                            style = ActionChipStyle.Outlined,
                            testTag = "health.workout.split",
                        )
                    }
                } else {
                    val confirmShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(confirmShape)
                            .background(colors.cautionTone.surface, confirmShape)
                            .border(HealthLayout.hairline, colors.cautionTone.border, confirmShape)
                            .padding(HealthLayout.space3),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    ) {
                        Text(
                            text = "Split into ${workout.recordings.size} separate workouts?",
                            style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.caution,
                        )
                        Text(
                            text = "Each source recording becomes its own entry. Original records stay intact and you can Undo immediately.",
                            style = HealthType.caption,
                            color = Brand.text,
                        )
                        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                            ActionChip(
                                text = "Confirm split",
                                onClick = {
                                    confirmingSplit = false
                                    onCoreChange { it.separateWorkout(workout.ids) }
                                    onUiChange(state.withToast("Split ${workout.title} into separate entries · Originals intact"))
                                },
                                style = ActionChipStyle.Caution,
                                testTag = "health.workout.confirmSplit",
                            )
                            ActionChip(
                                text = "Cancel",
                                onClick = { confirmingSplit = false },
                                style = ActionChipStyle.Secondary,
                                testTag = "health.workout.cancelSplit",
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Duplicate Triage & Offline Conflict Inbox (Screenshots 10 & 11).
 * Renders BOTH #24 [VaultConflictInbox.conflicts] AND #26 local [HealthViewState.conflicts].
 */
@Composable
internal fun DuplicateTriageInbox(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit,
    onResolveUnifiedConflict: (UnifiedConflict, UnifiedConflictChoice) -> Unit = { _, _ -> },
    onRefreshConflicts: () -> Unit,
) {
    val unifiedConflicts = state.unifiedConflicts
    val unifiedSyncIds = unifiedConflicts
        .filter { it.kind == ConflictKind.SyncConflict }
        .map { it.id }
        .toSet()
    val vaultConflicts = state.vaultConflicts.filterNot { it.id in unifiedSyncIds }
    val localConflictWorkouts = state.core.conflicts
    val reviewItems = state.reviewWorkouts.filter { it.conflict == null }
    val canonicalItems = state.canonicalWorkouts

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space4),
    ) {
        InfoBanner(
            title = "Preservation guarantee",
            message = "Original source records are never deleted. Manual merge, split, and primary choices persist across resyncs.",
            tone = HealthTone.Info,
            leadingIcon = Icons.Rounded.Shield,
            testTag = "health.triage.preservation",
        )

        // Error feedback if resolving a Vault conflict failed (keeps both choices visible below)
        if (!state.conflictError.isNullOrBlank()) {
            InfoBanner(
                title = "Could not save conflict decision",
                message = "${state.conflictError}. Both choices remain preserved until resolved.",
                tone = HealthTone.Danger,
                leadingIcon = Icons.Rounded.WarningAmber,
                actionLabel = "Refresh",
                onAction = onRefreshConflicts,
                testTag = "health.triage.conflictError",
            )
        }

        // Unified Vault Conflicts (#24 SyncConflict + #32 CanonicalTriage)
        unifiedConflicts.forEach { conflict ->
            UnifiedConflictCard(
                conflict = conflict,
                isResolving = state.resolvingConflictId == conflict.id,
                onResolve = { choice -> onResolveUnifiedConflict(conflict, choice) },
            )
        }

        // #24 Legacy Vault Conflict Inbox items (when not already surfaced via UnifiedConflictInbox)
        vaultConflicts.forEach { conflict ->
            VaultConflictCard(
                conflict = conflict,
                isResolving = state.resolvingConflictId == conflict.id,
                onResolve = { choice -> onResolveVaultConflict(conflict, choice) },
            )
        }

        // #26 Local Offline Conflict items
        localConflictWorkouts.forEach { workout ->
            workout.conflict?.let { conflict ->
                val meta = state.workoutMetaFor(workout)
                LocalConflictCard(
                    workout = workout,
                    conflict = conflict,
                    whyDetails = whySourceDetailsFor(workout, meta),
                    onResolve = { choice ->
                        onCoreChange { it.resolveLocalConflict(workout.ids, choice) }
                        onUiChange(state.withToast("Applied ${choice.device} decision · Tap Undo to restore"))
                    },
                )
            }
        }

        // Needs review queue
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthIndexLabel(text = "NEEDS REVIEW (${reviewItems.size})")
            if (reviewItems.isEmpty()) {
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
                        text = "No unresolved duplicates in queue.",
                        style = HealthType.sub,
                        color = Brand.secondary,
                    )
                }
            } else {
                reviewItems.forEach { item ->
                    val meta = state.workoutMetaFor(item)
                    PossibleDuplicateCard(
                        workout = item,
                        whyDetails = whySourceDetailsFor(item, meta),
                        onMerge = { primary ->
                            onCoreChange { it.mergeWorkout(item.ids, primary) }
                            onUiChange(state.withToast("Merged ${item.title} · Primary: ${primary.source}"))
                        },
                        onSeparate = {
                            onCoreChange { it.separateWorkout(item.ids) }
                            onUiChange(state.withToast("Kept ${item.title} as separate entries"))
                        },
                        onInspect = { onCoreChange { it.open(item) } },
                    )
                }
            }
        }

        // Auto-merged & resolved history
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthIndexLabel(text = "AUTO-MERGED & RESOLVED HISTORY")
            if (canonicalItems.isEmpty()) {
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
                        text = "No resolved workouts synced yet.",
                        style = HealthType.sub,
                        color = Brand.secondary,
                    )
                }
            } else {
                canonicalItems.forEach { item ->
                    val otherSources = item.recordings
                        .filter { it != item.primary }
                        .map { it.source }
                    val subtitle = buildString {
                        append("Primary: ${item.primary.source}")
                        if (otherSources.isNotEmpty()) {
                            append(" · ${otherSources.joinToString(", ")} linked")
                        }
                    }
                    ChamferedPlate(
                        cut = HealthLayout.chamferSm,
                        containerColor = Brand.surface,
                        contentPadding = PaddingValues(HealthLayout.space3),
                        onClick = { onCoreChange { it.open(item) } },
                        testTag = "health.triage.history.${item.primary.id}",
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.title,
                                        style = HealthType.sectionHeading,
                                        color = Brand.text,
                                    )
                                    if (item.manualPrimary) {
                                        HealthStatusPill(
                                            text = "Manual",
                                            tone = HealthTone.Info,
                                        )
                                    }
                                }
                                Text(
                                    text = subtitle,
                                    style = HealthType.caption,
                                    color = Brand.secondary,
                                )
                            }
                            ActionChip(
                                text = "Inspect",
                                onClick = { onCoreChange { it.open(item) } },
                                style = ActionChipStyle.Secondary,
                                trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedConflictCard(
    conflict: UnifiedConflict,
    isResolving: Boolean,
    onResolve: (UnifiedConflictChoice) -> Unit,
) {
    val colors = rememberHealthColors()
    val largeType = LocalDensity.current.fontScale > 1.3f
    val kindCaption = when (conflict.kind) {
        ConflictKind.SyncConflict -> "Sync conflict"
        ConflictKind.CanonicalTriage -> "Canonical triage conflict"
    }
    val firstHeader = buildString {
        append(conflict.first.deviceId.uppercase(Locale.US))
        conflict.first.timestamp?.takeIf { it.isNotBlank() }?.let { append(" · ${it.uppercase(Locale.US)}") }
    }
    val secondHeader = buildString {
        append(conflict.second.deviceId.uppercase(Locale.US))
        conflict.second.timestamp?.takeIf { it.isNotBlank() }?.let { append(" · ${it.uppercase(Locale.US)}") }
    }

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.dangerTone.surface,
        borderColor = colors.dangerTone.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.unifiedConflict.${conflict.id}",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(
                text = "OFFLINE TRIAGE CONFLICT",
                color = Brand.danger,
            )
            HealthStatusPill(
                text = if (isResolving) "Saving..." else "Pick 1 decision",
                tone = HealthTone.Danger,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space1)) {
            Text(
                text = conflict.targetKey,
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            Text(
                text = kindCaption,
                style = HealthType.caption,
                color = Brand.secondary,
            )
            Text(
                text = "Two devices resolved this pair offline before syncing. Newest never wins silently — both decisions stay preserved until you choose one. Original recordings are never deleted.",
                style = HealthType.caption,
                color = Brand.text,
            )
        }

        if (largeType) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                ConflictDecisionTile(
                    header = firstHeader,
                    detail = conflict.first.label,
                    modifier = Modifier.fillMaxWidth(),
                )
                ConflictDecisionTile(
                    header = secondHeader,
                    detail = conflict.second.label,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                ConflictDecisionTile(
                    header = firstHeader,
                    detail = conflict.first.label,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                ConflictDecisionTile(
                    header = secondHeader,
                    detail = conflict.second.label,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            ActionChip(
                text = "Choose ${conflict.first.deviceId}: ${conflict.first.label}",
                onClick = { onResolve(UnifiedConflictChoice.First) },
                enabled = !isResolving,
                style = ActionChipStyle.Primary,
                testTag = "health.unifiedConflict.${conflict.id}.first",
            )
            ActionChip(
                text = "Choose ${conflict.second.deviceId}: ${conflict.second.label}",
                onClick = { onResolve(UnifiedConflictChoice.Second) },
                enabled = !isResolving,
                style = ActionChipStyle.Secondary,
                testTag = "health.unifiedConflict.${conflict.id}.second",
            )
        }

        if (isResolving) {
            Text(
                text = "Sending choice to Vault...",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun VaultConflictCard(
    conflict: VaultConflict,
    isResolving: Boolean,
    onResolve: (VaultChoice) -> Unit,
) {
    val colors = rememberHealthColors()
    val largeType = LocalDensity.current.fontScale > 1.3f
    val acceptedLabel = formatVaultConflictChoice(conflict.accepted)
    val incomingLabel = formatVaultConflictChoice(conflict.incoming)

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.dangerTone.surface,
        borderColor = colors.dangerTone.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.vaultConflict.${conflict.id}",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(
                text = "OFFLINE TRIAGE CONFLICT",
                color = Brand.danger,
            )
            HealthStatusPill(
                text = if (isResolving) "Saving..." else "Pick 1 decision",
                tone = HealthTone.Danger,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space1)) {
            Text(
                text = conflict.pair,
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            Text(
                text = "Two devices resolved this pair offline before syncing. Newest never wins silently — both decisions stay preserved until you choose one. Original recordings are never deleted.",
                style = HealthType.caption,
                color = Brand.text,
            )
        }

        if (largeType) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                ConflictDecisionTile(
                    header = conflict.acceptedDevice.uppercase(Locale.US),
                    detail = acceptedLabel,
                    modifier = Modifier.fillMaxWidth(),
                )
                ConflictDecisionTile(
                    header = conflict.incomingDevice.uppercase(Locale.US),
                    detail = incomingLabel,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                ConflictDecisionTile(
                    header = conflict.acceptedDevice.uppercase(Locale.US),
                    detail = acceptedLabel,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                ConflictDecisionTile(
                    header = conflict.incomingDevice.uppercase(Locale.US),
                    detail = incomingLabel,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            ActionChip(
                text = "Choose ${conflict.acceptedDevice}: $acceptedLabel",
                onClick = { onResolve(VaultChoice.KeepAccepted) },
                enabled = !isResolving,
                style = ActionChipStyle.Primary,
                testTag = "health.vaultConflict.keepAccepted.${conflict.id}",
            )
            ActionChip(
                text = "Choose ${conflict.incomingDevice}: $incomingLabel",
                onClick = { onResolve(VaultChoice.ApplyIncoming) },
                enabled = !isResolving,
                style = ActionChipStyle.Secondary,
                testTag = "health.vaultConflict.applyIncoming.${conflict.id}",
            )
        }

        if (isResolving) {
            Text(
                text = "Sending choice to Vault...",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun LocalConflictCard(
    workout: UnifiedWorkout,
    conflict: Conflict,
    whyDetails: String,
    onResolve: (DeviceChoice) -> Unit,
) {
    val colors = rememberHealthColors()
    val largeType = LocalDensity.current.fontScale > 1.3f

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.dangerTone.surface,
        borderColor = colors.dangerTone.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.conflict.card",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(
                text = "OFFLINE TRIAGE CONFLICT",
                color = Brand.danger,
            )
            HealthStatusPill(
                text = "Pick 1 decision",
                tone = HealthTone.Danger,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space1)) {
            Text(
                text = workout.title,
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            Text(
                text = workout.recordings.joinToString(" vs ") { "${it.source} (${it.summary})" },
                style = HealthType.captionTabular,
                color = Brand.secondary,
            )
        }

        Text(
            text = "Two devices resolved this pair offline before syncing. Newest never wins silently — both decisions stay preserved until you choose one. Original recordings are never deleted.",
            style = HealthType.caption,
            color = Brand.text,
        )

        if (largeType) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                conflict.choices.forEach { choice ->
                    ConflictDecisionTile(
                        header = "${choice.device.uppercase(Locale.US)} · ${choice.time.uppercase(Locale.US)}",
                        detail = shortDecisionLabel(workout, choice.decision),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                conflict.choices.forEach { choice ->
                    ConflictDecisionTile(
                        header = "${choice.device.uppercase(Locale.US)} · ${choice.time.uppercase(Locale.US)}",
                        detail = shortDecisionLabel(workout, choice.decision),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            conflict.choices.forEachIndexed { idx, choice ->
                ActionChip(
                    text = "Choose ${choice.device}: ${shortDecisionLabel(workout, choice.decision)}",
                    onClick = { onResolve(choice) },
                    style = if (idx == 0) ActionChipStyle.Primary else ActionChipStyle.Secondary,
                    testTag = "health.conflict.choose.${choice.device.lowercase(Locale.US)}",
                )
            }
        }

        if (whyDetails.isNotBlank()) {
            ExpandableDisclosure(
                title = "Why this source?",
                trailingHint = "Details",
                initiallyExpanded = false,
                containerColor = Brand.surface,
            ) {
                Text(
                    text = whyDetails,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun ConflictDecisionTile(
    header: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    Column(
        modifier = modifier
            .clip(shape)
            .background(Brand.surface, shape)
            .border(HealthLayout.hairline, Brand.separator, shape)
            .padding(HealthLayout.space3),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
    ) {
        Text(
            text = header,
            style = HealthType.microLabel,
            color = Brand.secondary,
        )
        Text(
            text = detail,
            style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
    }
}

@Composable
private fun PossibleDuplicateCard(
    workout: UnifiedWorkout,
    whyDetails: String,
    onMerge: (Recording) -> Unit,
    onSeparate: () -> Unit,
    onInspect: () -> Unit,
) {
    val colors = rememberHealthColors()
    val workoutKey = remember(workout.ids) { workout.ids.sorted().joinToString("|") }
    var selectedPrimaryId by rememberSaveable(workoutKey) { mutableStateOf(workout.primary.id) }
    val selectedPrimary = workout.recordings.find { it.id == selectedPrimaryId } ?: workout.primary

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = Brand.surface,
        tone = HealthTone.Caution,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        testTag = "health.triage.card.${workout.primary.id}",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(text = "POSSIBLE DUPLICATE", color = Brand.caution)
            HealthStatusPill(
                text = "${workout.recordings.size} recordings",
                tone = HealthTone.Caution,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space1)) {
            Text(
                text = workout.title,
                style = HealthType.sectionHeading,
                color = Brand.text,
            )
            if (!workout.reason.isNullOrBlank()) {
                Text(
                    text = workout.reason,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            workout.recordings.forEach { recording ->
                val isSelected = recording.id == selectedPrimary.id
                val recShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(recShape)
                        .background(Brand.raised, recShape)
                        .border(
                            width = if (isSelected) 1.5.dp else HealthLayout.hairline,
                            color = if (isSelected) colors.info.border else Brand.separator,
                            shape = recShape,
                        )
                        .clickable(role = Role.RadioButton) { selectedPrimaryId = recording.id }
                        .padding(HealthLayout.space3),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = recording.source,
                            style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                        if (isSelected) {
                            HealthStatusPill(
                                text = "Primary if merged",
                                tone = HealthTone.Info,
                            )
                        }
                    }
                    Text(
                        text = recording.summary,
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                    )
                    val fieldHint = plainFieldsList(recording)
                    if (fieldHint.isNotBlank()) {
                        Text(
                            text = fieldHint,
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            ActionChip(
                text = "Merge (${selectedPrimary.source})",
                onClick = { onMerge(selectedPrimary) },
                style = ActionChipStyle.Primary,
                testTag = "health.triage.merge.${workout.primary.id}",
            )
            ActionChip(
                text = "Keep separate",
                onClick = onSeparate,
                style = ActionChipStyle.Secondary,
                testTag = "health.triage.separate.${workout.primary.id}",
            )
            ActionChip(
                text = "Inspect",
                onClick = onInspect,
                style = ActionChipStyle.Outlined,
            )
        }

        if (whyDetails.isNotBlank()) {
            ExpandableDisclosure(
                title = "Why this source?",
                trailingHint = "Details",
                initiallyExpanded = false,
            ) {
                Text(
                    text = whyDetails,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }
    }
}

private fun shortDecisionLabel(workout: UnifiedWorkout, decision: Decision): String = when (decision) {
    Decision.Separate -> "Keep separate"
    is Decision.Merge -> {
        val src = workout.recordings.find { it.id == decision.primaryId }?.source
        if (!src.isNullOrBlank()) "Merge (Primary: $src)" else "Merge"
    }
}

private fun workoutSummaryLine(workout: UnifiedWorkout, meta: CanonicalWorkoutMeta?): String {
    val parts = buildList {
        workout.minutesSource?.activeMinutes?.let { add("${it}m") }
        if (workout.primary.summary.isNotBlank()) add(workout.primary.summary)
        meta?.setsSummary?.takeIf { it.isNotBlank() && !workout.primary.summary.contains(it) }?.let { add(it) }
    }
    return parts.joinToString(" · ")
}

private fun plainSourceReasonFor(workout: UnifiedWorkout, meta: CanonicalWorkoutMeta?): String {
    if (!meta?.plainSourceReason.isNullOrBlank()) return meta.plainSourceReason
    val primaryFields = workout.primary.fields.keys.map(::plainFieldName)
    val attachedSets = workout.sourceFor(RecordedField.CompletedSets)
        ?.takeIf { it != workout.primary }
        ?.source
    return buildString {
        if (primaryFields.isNotEmpty()) {
            append("Has ${primaryFields.joinToString(", ")}.")
        } else {
            append("Selected from available recordings for this session.")
        }
        if (attachedSets != null) {
            append(" Completed sets from $attachedSets stay attached.")
        }
    }
}

private fun whySourceDetailsFor(workout: UnifiedWorkout, meta: CanonicalWorkoutMeta?): String {
    if (!meta?.richnessSummary.isNullOrBlank()) return meta.richnessSummary
    return workout.recordings.joinToString(" · ") { rec ->
        val details = rec.fields.keys.joinToString(", ") { plainFieldName(it) }
        val suffix = if (details.isNotBlank()) " ($details)" else ""
        "${rec.source}: richness ${rec.richness} pts$suffix"
    }
}

private fun buildFieldAttributionRows(workout: UnifiedWorkout): List<Triple<String, String, String>> = buildList {
    RecordedField.entries.forEach { field ->
        val rec = workout.sourceFor(field)
        val value = rec?.fields?.get(field)
        if (rec != null && !value.isNullOrBlank()) {
            add(Triple(fieldColumnLabel(field), value, rec.source))
        }
    }
    if (!workout.needsReview) {
        val effortText = if (workout.reviewedEffort != null) {
            "${workout.effort}/10 (reviewed)"
        } else {
            "5/10 (default)"
        }
        add(Triple("Effort Review", effortText, "On device"))
    }
}

private fun fieldColumnLabel(field: RecordedField): String = when (field) {
    RecordedField.CompletedSets -> "Completed Sets"
    RecordedField.HeartRateSeries -> "Heart Rate"
    RecordedField.Distance -> "Distance"
    RecordedField.ActiveEnergy -> "Active Energy"
    RecordedField.Pauses -> "Pauses"
}

private fun plainFieldName(field: RecordedField): String = when (field) {
    RecordedField.CompletedSets -> "completed sets"
    RecordedField.HeartRateSeries -> "heart rate"
    RecordedField.Distance -> "distance"
    RecordedField.ActiveEnergy -> "active energy"
    RecordedField.Pauses -> "pauses"
}

private fun plainFieldsList(recording: Recording): String {
    if (recording.fields.isEmpty()) return ""
    return "Includes " + recording.fields.keys.joinToString(", ") { plainFieldName(it) }
}

private fun formatTriageDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)

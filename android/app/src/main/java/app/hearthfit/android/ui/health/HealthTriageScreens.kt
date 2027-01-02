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
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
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
 * Unified Canonical Workout Detail screen.
 *
 * Strictly hides richness scoring on the main view — only plain-language primary source
 * explanations appear upfront, with scoring details tucked inside a collapsed-by-default
 * `"Why this source?"` disclosure.
 */
@Composable
internal fun UnifiedWorkoutDetail(
    workout: UnifiedWorkout,
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
) {
    val colors = rememberHealthColors()
    val workoutKey = remember(workout.ids) { workout.ids.sorted().joinToString("|") }
    var confirmingSplit by rememberSaveable(workoutKey) { mutableStateOf(false) }
    val meta = state.workoutMetaFor(workout)
    val plainReason = plainSourceReasonFor(workout, meta)
    val whyDetails = whySourceDetailsFor(workout, meta)
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (workout.conflict != null) {
            WorkoutChoiceCard(workout) { decision ->
                val choice = workout.conflict.choices.first { it.decision == decision }
                onCoreChange { it.resolveLocalConflict(workout.ids, choice) }
                onTriageDecision(workout, if (decision is Decision.Merge) "pair" else "keep_separate")
            }
        }

        // Primary canonical summary card
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            testTag = "health.workout.hero",
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                Text(
                    text = workout.title,
                    style = HealthType.metricMd,
                    color = Brand.text,
                    modifier = Modifier.align(Alignment.CenterVertically),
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
                        text = "Manual choice · Kept across syncs",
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
                    text = "Original recordings stay intact in your local Vault.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        // Effort Review card (canonical workouts only)
        if (!workout.needsReview) {
            ChamferedPlate(
                cut = HealthLayout.chamferSm,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                val loadSuffix = workout.load?.let { " · +${formatTriageDecimal(it)} load" }.orEmpty()
                val reviewTag = if (workout.reviewedEffort != null) "reviewed" else "default"
                HealthIndexLabel(text = "How hard did it feel?")
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    Text(
                        text = "Effort ${workout.effort}/10",
                        style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    Text(
                        text = "($reviewTag)$loadSuffix",
                        style = HealthType.subTabular,
                        color = Brand.secondary,
                        modifier = Modifier.align(Alignment.CenterVertically),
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

        // Recorded fields attribution derived strictly from real recording fields
        val attributionRows = buildFieldAttributionRows(workout)
        if (attributionRows.isNotEmpty()) {
            ChamferedPlate(
                cut = HealthLayout.chamferSm,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthIndexLabel(text = "Recorded details")
                attributionRows.forEachIndexed { idx, (fieldLabel, valueText, sourceText) ->
                    if (idx > 0) Rule()
                    if (highFontScale) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = HealthLayout.space1),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = fieldLabel,
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                            Text(
                                text = valueText,
                                style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = sourceText,
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                    } else {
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
        }

        // Source Recordings & Primary / Split Controls
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HealthIndexLabel(text = "Recorded sources (${workout.recordings.size})")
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
                    WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                    onTriageDecision(workout, "pair")
                                    onUiChange(
                                        state.withToast(
                                            "Primary source set to ${recording.source} · Kept across syncs",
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
                        text = SyncCopy.merge,
                        onClick = {
                            onCoreChange { it.mergeWorkout(workout.ids, workout.primary) }
                            onTriageDecision(workout, "pair")
                            onUiChange(state.withToast("Merged ${workout.title} · Primary: ${workout.primary.source}"))
                        },
                        style = ActionChipStyle.Primary,
                        testTag = "health.workout.merge",
                    )
                    ActionChip(
                        text = "Keep separate",
                        onClick = {
                            onCoreChange { it.separateWorkout(workout.ids) }
                            onTriageDecision(workout, "keep_separate")
                            onUiChange(state.withToast("Kept ${workout.title} as separate entries"))
                        },
                        style = ActionChipStyle.Secondary,
                        testTag = "health.workout.separate",
                    )
                }
            } else if (!workout.needsReview && workout.recordings.size > 1) {
                if (!confirmingSplit) {
                    Column(verticalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                        Text(
                            text = "Not the same workout? Original recordings are never deleted.",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                        ActionChip(
                            text = "Undo merge (keep separate)",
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
                            text = "Each recording becomes its own entry. Original records stay intact and you can undo right away.",
                            style = HealthType.caption,
                            color = Brand.text,
                        )
                        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                            ActionChip(
                                text = "Confirm split",
                                onClick = {
                                    confirmingSplit = false
                                    onCoreChange { it.separateWorkout(workout.ids) }
                                    onTriageDecision(workout, "keep_separate")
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

@Composable
internal fun DuplicateTriageInbox(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit = { _, _ -> },
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().background(Brand.raised, RoundedCornerShape(12.dp)).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Shield, null, tint = Brand.secondary, modifier = Modifier.size(16.dp))
            Text(SyncCopy.reviewInfo, style = syncDetail, color = Brand.secondary)
        }
        ReviewChoices(state, onUiChange, onCoreChange, onResolveVaultConflict, onTriageDecision, "health")
        if (state.reviewChoices.isEmpty() && state.reviewWorkouts.isEmpty()) Text(SyncCopy.nothingToReview, style = syncBody, color = Brand.secondary)
    }
}

@Composable
internal fun ReviewChoices(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit,
    onTriageDecision: (UnifiedWorkout, String) -> Unit,
    prefix: String,
) {
    val saved = LocalSyncStatus.current.savedChoices
    val offline = LocalSyncStatus.current.caution || state.core.offline
    state.reviewChoices.forEach { conflict ->
        val merge = conflict.mergeChoice ?: return@forEach
        DuplicateCard(
            conflict.acceptedDeviceLabel, conflict.incomingDeviceLabel,
            listOf(
                "${conflict.acceptedDeviceLabel} · ${if (merge == VaultChoice.KeepAccepted) SyncCopy.merge else SyncCopy.keepSeparate}",
                "${conflict.incomingDeviceLabel} · ${if (merge == VaultChoice.ApplyIncoming) SyncCopy.merge else SyncCopy.keepSeparate}",
            ),
            tag = "$prefix.vaultConflict.${conflict.id}", saved = conflict.id in saved,
            enabled = state.resolvingConflictId == null,
        ) { merging ->
            val choice = if (merging) merge else if (merge == VaultChoice.KeepAccepted) {
                VaultChoice.ApplyIncoming
            } else VaultChoice.KeepAccepted
            onResolveVaultConflict(conflict, choice)
        }
    }
    state.reviewWorkouts.forEach { workout ->
        WorkoutChoiceCard(workout) { decision ->
            onCoreChange { current ->
                val choice = workout.conflict?.choices?.firstOrNull { it.decision == decision }
                when {
                    choice != null -> current.resolveLocalConflict(workout.ids, choice)
                    decision is Decision.Merge -> current.mergeWorkout(workout.ids)
                    else -> current.separateWorkout(workout.ids)
                }
            }
            val merge = decision is Decision.Merge
            onTriageDecision(workout, if (merge) "pair" else "keep_separate")
            val message = when {
                offline -> SyncCopy.choiceSaved
                merge -> SyncCopy.merge
                else -> SyncCopy.keepSeparate
            }
            onUiChange(state.withToast(message))
        }
    }
}

@Composable
private fun WorkoutChoiceCard(workout: UnifiedWorkout, resolve: (Decision) -> Unit) {
    val choices = workout.conflict?.choices.orEmpty()
    val recordings = workout.recordings
    fun name(index: Int): String {
        val recording = recordings.getOrNull(index)
        return deviceLabel(choices.getOrNull(index)?.device ?: recording?.source, recording?.id.orEmpty())
    }
    val merges = choices.filter { it.decision is Decision.Merge }
    val bothMerge = choices.isNotEmpty() && merges.size == choices.size
    DuplicateCard(
        name(0), name(1),
        recordings.map { recording ->
            val time = recording.startMinute.takeIf { it in 0..1439 }?.let {
                String.format(Locale.US, "%02d:%02d", it / 60, it % 60)
            }
            val minutes = recording.activeMinutes?.let { SyncCopy.minutes(it.toString()) }
            listOfNotNull(deviceLabel(recording.source, recording.id), time, minutes).joinToString(" · ")
        },
        tag = "health.conflict.card",
        firstAction = if (bothMerge) name(0) else SyncCopy.merge,
        secondAction = if (bothMerge) name(1) else SyncCopy.keepSeparate,
    ) { first ->
        resolve(when {
            bothMerge -> choices[if (first) 0 else 1].decision
            first -> merges.firstOrNull()?.decision ?: Decision.Merge(workout.primary.id)
            else -> Decision.Separate
        })
    }
}

@Composable
private fun DuplicateCard(
    first: String, second: String, recordings: List<String>, tag: String,
    saved: Boolean = false, enabled: Boolean = true,
    firstAction: String = SyncCopy.merge, secondAction: String = SyncCopy.keepSeparate,
    choose: (Boolean) -> Unit,
) {
    SyncPanel(Modifier.testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(SyncCopy.duplicate, style = syncBody, color = Brand.text)
            Text(SyncCopy.duplicateBody(first, second), style = syncDetail, color = Brand.secondary)
            recordings.forEach { line ->
                Text(line, style = syncDetail, color = Brand.text,
                    modifier = Modifier.fillMaxWidth().background(Brand.raised, RoundedCornerShape(8.dp)).padding(10.dp))
            }
            if (saved) {
                Text(SyncCopy.choiceSaved, style = syncDetail, color = Brand.secondary)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(firstAction, secondAction).forEachIndexed { index, label ->
                        Button(onClick = { choose(index == 0) }, enabled = enabled,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("$tag.$index"),
                            shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (index == 0) Brand.accent else Brand.raised,
                                contentColor = if (index == 0) Brand.onAccent else Brand.text,
                            )) {
                            Text(label, style = syncBody)
                        }
                    }
                }
            }
        }
    }
}

private fun workoutSummaryLine(workout: UnifiedWorkout, meta: HealthV5WorkoutMeta?): String {
    val parts = buildList {
        workout.minutesSource?.activeMinutes?.let { add("${it} min") }
        if (workout.primary.summary.isNotBlank()) add(workout.primary.summary)
        meta?.setsSummary?.takeIf { it.isNotBlank() && !workout.primary.summary.contains(it) }?.let { add(it) }
    }
    return parts.joinToString(" · ")
}

private fun plainSourceReasonFor(workout: UnifiedWorkout, meta: HealthV5WorkoutMeta?): String {
    if (!meta?.plainSourceReason.isNullOrBlank()) return meta.plainSourceReason
    val primaryFields = workout.primary.fields.keys.map(::plainFieldName)
    val attachedSets = workout.sourceFor(RecordedField.CompletedSets)
        ?.takeIf { it != workout.primary }
        ?.source
    return buildString {
        if (primaryFields.isNotEmpty()) {
            append("Recorded ${primaryFields.joinToString(", ")}.")
        } else {
            append("Selected from available recordings for this session.")
        }
        if (attachedSets != null) {
            append(" Completed sets from $attachedSets stay attached.")
        }
    }
}

private fun whySourceDetailsFor(workout: UnifiedWorkout, meta: HealthV5WorkoutMeta?): String {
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
        add(Triple("Effort rating", effortText, "On device"))
    }
}

private fun fieldColumnLabel(field: RecordedField): String = when (field) {
    RecordedField.CompletedSets -> "Completed sets"
    RecordedField.HeartRateSeries -> "Heart rate"
    RecordedField.Distance -> "Distance"
    RecordedField.ActiveEnergy -> "Active energy"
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

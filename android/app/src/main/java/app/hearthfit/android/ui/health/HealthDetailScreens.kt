package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_SLEEP_GOAL = 360
private const val MAX_SLEEP_GOAL = 600
private const val SLEEP_GOAL_STEP = 15

/**
 * Readiness Detail screen (Screenshot 03 inspector).
 * Includes full Horizon Vernier or 7-night Calibration Rail, 40/30/30 signal rows,
 * and the single global editable Sleep Goal (6.0h–10.0h in 0.25h increments; no weekday/weekend split)
 * wired through #26's [HealthViewState.setGoal].
 */
@Composable
internal fun ReadinessDetail(
    state: HealthV2UiState,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val score = state.readinessScore
    val toneColor = readinessAccentColor(state.readinessTone, colors)
    val pillTone = readinessPillTone(state.readinessTone)
    val statusLabel = readinessStatusLabel(state)
    val deltaText = readinessDeltaOrReasonText(state)

    val readinessKey = day?.readinessKey
    val hrvVal = if (state.core.missingPermission || readinessKey == null) null else day.hrvMs[readinessKey]
    val hrvSource = readinessKey?.let { state.sourceLabelFor(it) }
    val hrvMedian = if (state.core.missingPermission || readinessKey == null) {
        null
    } else {
        state.feedMeta?.hrvBaselines?.get(readinessKey)?.baselineMedianMs ?: day.hrvMedian(readinessKey)
    }
    val rhrVal = day?.restingBpm
    val rhrSource = state.feedMeta?.rhrMeta?.sourceLabel
    val rhrMedian = state.feedMeta?.rhrMeta?.baselineMedianBpm
    val sleepVal = if (state.core.missingPermission) null else day?.mainSleep?.asleepMinutes

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.readinessText,
                    style = HealthType.heroMetric,
                    color = if (score != null) toneColor else Brand.secondary,
                    modifier = Modifier.testTag("health.readinessValue"),
                )
                HealthStatusPill(
                    text = statusLabel,
                    tone = pillTone,
                )
            }

            Text(
                text = deltaText,
                style = HealthType.subTabular,
                color = Brand.secondary,
                modifier = Modifier.testTag("health.readinessReason"),
            )

            ReadinessVernierOrRail(
                state = state,
                accentColor = toneColor,
            )

            Text(
                text = "No partial readiness scoring: if any of HRV, RHR, or Sleep is missing or under 7 nights, Readiness shows — while available signals remain visible.",
                style = HealthType.caption,
                color = Brand.secondary,
            )

            if (state.core.missingPermission) {
                ActionChip(
                    text = "Grant Health Connect read",
                    onClick = onPermissions,
                    style = ActionChipStyle.Caution,
                    leadingIcon = Icons.Rounded.Lock,
                )
            }
        }

        // Weighted inputs (40% / 30% / 30%) — zero hardcoded baselines or fabricated sources
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HealthIndexLabel(text = "WEIGHTED INPUTS (LOCAL FORMULA)")

            WeightedSignalRow(
                label = readinessKey?.let { "Overnight HRV (${it.method.name})" } ?: "Overnight HRV",
                value = hrvVal?.let { "$it ms" } ?: "—",
                detail = when {
                    state.core.missingPermission -> "40% weight · Health Connect permission required"
                    hrvVal == null -> "40% weight · ${state.core.missingReason(Metric.Hrv)}"
                    else -> buildList {
                        add("40% weight")
                        hrvMedian?.let { add("28d med ${it.roundToInt()} ms") }
                        hrvSource?.let { add(it) }
                    }.joinToString(" · ")
                },
            )

            Rule()

            WeightedSignalRow(
                label = "Overnight Resting HR",
                value = rhrVal?.let { "$it bpm" } ?: "—",
                detail = when {
                    rhrVal == null -> "30% weight · ${state.core.missingReason(Metric.RestingHr)}"
                    else -> buildList {
                        add("30% weight")
                        rhrMedian?.let { add("28d med ${it.roundToInt()} bpm") }
                        rhrSource?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString(" · ")
                },
            )

            Rule()

            WeightedSignalRow(
                label = "Main Sleep Duration",
                value = sleepVal?.let(::formatDetailDuration) ?: "—",
                detail = when {
                    state.core.missingPermission -> "30% weight · Health Connect permission required"
                    sleepVal == null -> "30% weight · ${state.core.missingReason(Metric.Sleep)}"
                    else -> buildList {
                        add("30% weight")
                        add("Global goal ${state.sleepGoalHoursLabel}")
                        day?.mainSleep?.source?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString(" · ")
                },
            )
        }

        // Single Global Editable Sleep Goal (6.0h–10.0h in 0.25h steps)
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            testTag = "health.sleepGoal.card",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    HealthIndexLabel(text = "GLOBAL SLEEP GOAL")
                    Text(
                        text = "One target across all days (no weekday/weekend split)",
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
                Text(
                    text = state.sleepGoalHoursLabel,
                    style = HealthType.metricMd,
                    color = Brand.accent,
                    modifier = Modifier.testTag("health.sleepGoal.value"),
                )
            }

            val totalSteps = ((MAX_SLEEP_GOAL - MIN_SLEEP_GOAL) / SLEEP_GOAL_STEP) - 1
            Slider(
                value = state.core.goalMinutes.toFloat(),
                onValueChange = { raw ->
                    val stepsFromMin = ((raw - MIN_SLEEP_GOAL) / SLEEP_GOAL_STEP.toFloat()).roundToInt()
                    val snapped = (MIN_SLEEP_GOAL + stepsFromMin * SLEEP_GOAL_STEP)
                        .coerceIn(MIN_SLEEP_GOAL, MAX_SLEEP_GOAL)
                    if (snapped != state.core.goalMinutes) {
                        onCoreChange { it.setGoal(snapped) }
                    }
                },
                valueRange = MIN_SLEEP_GOAL.toFloat()..MAX_SLEEP_GOAL.toFloat(),
                steps = totalSteps,
                colors = SliderDefaults.colors(
                    thumbColor = Brand.accent,
                    activeTrackColor = Brand.accent,
                    inactiveTrackColor = colors.horizon.track,
                    activeTickColor = Brand.canvas.copy(alpha = 0.35f),
                    inactiveTickColor = colors.horizon.tick,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("health.sleepGoal.slider"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2)) {
                    ActionChip(
                        text = "-15m",
                        onClick = {
                            val next = (state.core.goalMinutes - SLEEP_GOAL_STEP).coerceAtLeast(MIN_SLEEP_GOAL)
                            onCoreChange { it.setGoal(next) }
                        },
                        style = ActionChipStyle.Secondary,
                        enabled = state.core.goalMinutes > MIN_SLEEP_GOAL,
                        testTag = "health.sleepGoal.minus",
                    )
                    ActionChip(
                        text = "+15m",
                        onClick = {
                            val next = (state.core.goalMinutes + SLEEP_GOAL_STEP).coerceAtMost(MAX_SLEEP_GOAL)
                            onCoreChange { it.setGoal(next) }
                        },
                        style = ActionChipStyle.Secondary,
                        enabled = state.core.goalMinutes < MAX_SLEEP_GOAL,
                        testTag = "health.sleepGoal.plus",
                    )
                }
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                        .testTag("health.sleepGoal.reset")
                        .clickable(
                            enabled = state.core.goalMinutes != DEFAULT_SLEEP_GOAL,
                            role = Role.Button,
                            onClick = { onCoreChange { it.setGoal(DEFAULT_SLEEP_GOAL) } },
                        )
                        .padding(horizontal = HealthLayout.space2),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Reset 8.0h",
                        style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                        color = if (state.core.goalMinutes != DEFAULT_SLEEP_GOAL) Brand.accent else Brand.secondary,
                    )
                }
            }
        }

        Text(
            text = "Training estimate · Not medical advice",
            style = HealthType.caption,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun WeightedSignalRow(
    label: String,
    value: String,
    detail: String,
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
                text = label,
                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            Text(
                text = detail,
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
        Text(
            text = value,
            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
            color = if (value != "—") Brand.text else Brand.secondary,
        )
    }
}

/**
 * Sleep Detail screen: stages bar + minute breakdown when real stages exist,
 * Night Sleep (showing overlap collapse ONLY when `entry.records.size > 1`),
 * and daytime naps strictly separate.
 */
@Composable
internal fun SleepDetail(
    state: HealthV2UiState,
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val mainSleep = if (state.core.missingPermission) null else day?.mainSleep
    val timeline = if (state.core.missingPermission) emptyList() else day?.sleepTimeline.orEmpty()
    val mainEntry = timeline.maxByOrNull { it.primary.asleepMinutes }
    val stages = if (state.core.missingPermission) null else state.feedMeta?.sleepStages

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = mainSleep?.asleepMinutes?.let(::formatDetailDuration) ?: "—",
                    style = HealthType.heroMetric,
                    color = if (mainSleep != null) Brand.text else Brand.secondary,
                )
                Column(horizontalAlignment = Alignment.End) {
                    val goalLine = buildString {
                        stages?.efficiencyPercent?.let { append("$it% eff · ") }
                        append("${state.sleepGoalHoursLabel} goal")
                    }
                    Text(
                        text = goalLine,
                        style = HealthType.subTabular,
                        color = Brand.secondary,
                    )
                    stages?.inBedMinutes?.let { inBed ->
                        Text(
                            text = "${formatDetailDuration(inBed)} in bed",
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                    }
                }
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
                    barHeight = 12.dp,
                )
            } else if (mainSleep == null) {
                Text(
                    text = state.core.missingReason(Metric.Sleep),
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
                Text(
                    text = "No overnight stages available.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                if (state.core.missingPermission) {
                    ActionChip(
                        text = "Grant Health Connect read",
                        onClick = onPermissions,
                        style = ActionChipStyle.Caution,
                        leadingIcon = Icons.Rounded.Lock,
                    )
                }
            }
        }

        if (stages != null && (stages.deepMinutes + stages.coreMinutes + stages.remMinutes + stages.awakeMinutes) > 0) {
            val totalStageMin = (stages.deepMinutes + stages.coreMinutes + stages.remMinutes + stages.awakeMinutes)
                .coerceAtLeast(1)
            val deepPct = ((stages.deepMinutes * 100f) / totalStageMin).roundToInt()
            val corePct = ((stages.coreMinutes * 100f) / totalStageMin).roundToInt()
            val remPct = ((stages.remMinutes * 100f) / totalStageMin).roundToInt()
            val awakePct = ((stages.awakeMinutes * 100f) / totalStageMin).roundToInt()

            ChamferedPlate(
                cut = HealthLayout.chamferSm,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthIndexLabel(text = "STAGE BREAKDOWN")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                ) {
                    HealthMetricTile(
                        label = "DEEP · $deepPct%",
                        value = formatDetailDuration(stages.deepMinutes),
                        dotColor = colors.sleepDeep,
                        modifier = Modifier.weight(1f),
                    )
                    HealthMetricTile(
                        label = "CORE · $corePct%",
                        value = formatDetailDuration(stages.coreMinutes),
                        dotColor = colors.sleepCore,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                ) {
                    HealthMetricTile(
                        label = "REM · $remPct%",
                        value = formatDetailDuration(stages.remMinutes),
                        dotColor = colors.sleepRem,
                        modifier = Modifier.weight(1f),
                    )
                    HealthMetricTile(
                        label = "AWAKE · $awakePct%",
                        value = formatDetailDuration(stages.awakeMinutes),
                        dotColor = colors.sleepAwake,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthIndexLabel(text = "SLEEP SESSIONS")
            if (timeline.isEmpty()) {
                val shape = remember { RoundedCornerShape(HealthLayout.radiusMd) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(Brand.surface, shape)
                        .border(HealthLayout.hairline, Brand.separator, shape)
                        .padding(HealthLayout.space4),
                ) {
                    Text(
                        text = if (state.core.missingPermission) {
                            "Health Connect permission required to read sleep sessions."
                        } else {
                            "No sleep sessions synced yet."
                        },
                        style = HealthType.sub,
                        color = Brand.secondary,
                    )
                }
            } else {
                timeline.forEach { entry ->
                    val isMain = entry == mainEntry
                    val collapsedSources = if (entry.records.size > 1) {
                        entry.records.map { it.source }.distinct().filter { it != entry.primary.source }
                    } else {
                        emptyList()
                    }
                    ChamferedPlate(
                        cut = HealthLayout.chamferSm,
                        containerColor = Brand.surface,
                        contentPadding = PaddingValues(HealthLayout.space4),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                        testTag = "health.sleep.entry.${entry.primary.id}",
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
                                Text(
                                    text = if (isMain) "Night Sleep" else "Daytime Nap",
                                    style = HealthType.sectionHeading,
                                    color = Brand.text,
                                )
                                HealthStatusPill(
                                    text = if (isMain) "Main sleep" else "Separate nap",
                                    tone = if (isMain) HealthTone.Success else HealthTone.Info,
                                )
                            }
                            Text(
                                text = formatDetailDuration(entry.primary.asleepMinutes),
                                style = HealthType.metricMd,
                                color = Brand.text,
                            )
                        }
                        Text(
                            text = "${formatSleepWindow(entry.primary.startMinute, entry.primary.endMinute)} · Primary: ${entry.primary.source}",
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                        if (collapsedSources.isNotEmpty()) {
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                                collapsedSources.forEach { src ->
                                    HealthStatusPill(
                                        text = "$src overlap collapsed",
                                        tone = HealthTone.Neutral,
                                    )
                                }
                            }
                            Text(
                                text = "Overlapping sleep from ${collapsedSources.joinToString(", ")} is collapsed into this single entry so sleep is never double-counted.",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        } else if (!isMain) {
                            Text(
                                text = "Logged separately from main overnight sleep.",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Global sleep goal: ${state.sleepGoalHoursLabel} · Training estimate · Not medical advice",
                style = HealthType.caption,
                color = Brand.secondary,
                modifier = Modifier.weight(1f),
            )
            ActionChip(
                text = "Edit goal",
                onClick = { onCoreChange { it.navigate(HealthPage.Readiness) } },
                style = ActionChipStyle.Outlined,
            )
        }
    }
}

/**
 * Strength-Aware Linear Strain Detail screen (Screenshot 07).
 * Transparent raw additive formula — explicitly NOT WHOOP 0–21 — with interactive Effort Review cues.
 */
@Composable
internal fun StrainDetail(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
) {
    val colors = rememberHealthColors()
    val totalLoad = state.core.metrics?.strain
    val sevenDayAvg = state.core.day?.averageLoad ?: state.feedMeta?.strainSevenDayAverage
    val stepsCount = state.core.day?.steps
    val stepsSource = state.feedMeta?.strainContributors?.firstOrNull { it.kind == "steps" }?.sourceLabel

    val strengthWorkouts = state.canonicalWorkouts.filter { state.isStrengthWorkout(it) }
    val cardioWorkouts = state.canonicalWorkouts.filterNot { state.isStrengthWorkout(it) }
    val strengthSummary = strengthWorkouts.mapNotNull { state.workoutMetaFor(it)?.setsSummary }.firstOrNull()
    val cardioSummary = cardioWorkouts.mapNotNull { workout ->
        state.workoutMetaFor(workout)?.distanceKm?.let { "${formatDetailDecimal(it)} km" }
            ?: workout.sourceFor(RecordedField.Distance)?.fields?.get(RecordedField.Distance)
    }.firstOrNull()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = totalLoad?.let(::formatDetailDecimal) ?: "—",
                        style = HealthType.heroMetric,
                        color = if (totalLoad != null) Brand.accent else Brand.secondary,
                    )
                    Text(
                        text = "daily load",
                        style = HealthType.sub,
                        color = Brand.secondary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                HealthStatusPill(
                    text = sevenDayAvg?.let { "7d avg ${formatDetailDecimal(it)}" } ?: "Building 7d avg",
                    tone = HealthTone.Neutral,
                )
            }

            if (totalLoad != null) {
                StrengthAwareStrainBar(
                    strengthLoad = state.strengthStrainLoad.toFloat(),
                    cardioLoad = state.cardioStrainLoad.toFloat(),
                    stepsLoad = state.stepsStrainLoad.toFloat(),
                    sevenDayAvg = sevenDayAvg?.toFloat(),
                    showLegend = false,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                ) {
                    HealthMetricTile(
                        label = "Strength",
                        value = "+${formatDetailDecimal(state.strengthStrainLoad)}",
                        dotColor = colors.strainStrength,
                        supporting = strengthSummary,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    HealthMetricTile(
                        label = "Cardio",
                        value = "+${formatDetailDecimal(state.cardioStrainLoad)}",
                        dotColor = colors.strainCardio,
                        supporting = cardioSummary,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    HealthMetricTile(
                        label = "Steps",
                        value = "+${formatDetailDecimal(state.stepsStrainLoad)}",
                        dotColor = colors.strainSteps,
                        supporting = stepsCount?.let { "${formatDetailInt(it)} steps" },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            } else {
                Text(
                    text = state.core.missingReason(Metric.Strain),
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Raw linear load compared with 7-day average · Never rescaled to 0–21",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                Text(
                    text = "Training estimate · Not medical advice",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        // Transparent Formula card
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthIndexLabel(text = "TRANSPARENT FORMULA")
            Text(
                text = "Load = (Active min × Effort / 5) + (Steps / 1,000)",
                style = HealthType.bodyTabular.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Brand.accent,
            )
            Text(
                text = "Strength sessions link directly to your Hearth Fit completed sets & volume and default to Effort 5/10 until reviewed.",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }

        // Additive Breakdown card
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HealthIndexLabel(text = "ADDITIVE BREAKDOWN")

            val canonical = state.canonicalWorkouts
            if (canonical.isEmpty() && stepsCount == null) {
                Text(
                    text = "No workouts or steps recorded yet.",
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            } else {
                canonical.forEachIndexed { idx, workout ->
                    if (idx > 0) Rule()
                    val isStrength = state.isStrengthWorkout(workout)
                    val meta = state.workoutMetaFor(workout)
                    val accent = if (isStrength) colors.strainStrength else colors.strainCardio
                    val activeMin = workout.minutesSource?.activeMinutes
                    val loadValue = workout.load
                    val detailPrefix = meta?.setsSummary
                        ?: meta?.distanceKm?.let { "${formatDetailDecimal(it)} km" }
                        ?: workout.sourceFor(RecordedField.Distance)?.fields?.get(RecordedField.Distance)
                    val mathLine = buildString {
                        if (!detailPrefix.isNullOrBlank()) append("$detailPrefix · ")
                        if (activeMin != null && loadValue != null) {
                            append("${activeMin}m × ${workout.effort} / 5 = +${formatDetailDecimal(loadValue)}")
                        } else {
                            append(workout.primary.summary)
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${workout.title} · ${if (isStrength) "Strength" else "Cardio"}",
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = loadValue?.let { "+${formatDetailDecimal(it)}" } ?: "—",
                                style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                                color = if (loadValue != null) accent else Brand.secondary,
                            )
                        }
                        Text(
                            text = mathLine,
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                                .testTag("health.strain.effort.${workout.primary.id}")
                                .clickable(role = Role.Button) {
                                    onUiChange(state.openEffortReview(workout))
                                },
                            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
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
                    }
                }

                if (stepsCount != null) {
                    if (canonical.isNotEmpty()) Rule()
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
                                text = "Daily Steps (${formatDetailInt(stepsCount)})",
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            val stepsDetail = buildString {
                                append("${formatDetailInt(stepsCount)} / 1,000")
                                stepsSource?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                            }
                            Text(
                                text = stepsDetail,
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                        }
                        Text(
                            text = "+${formatDetailDecimal(state.stepsStrainLoad)}",
                            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                            color = colors.strainSteps,
                        )
                    }
                }

                if (totalLoad != null) {
                    Rule()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Daily Total",
                            style = HealthType.sectionHeading,
                            color = Brand.text,
                        )
                        Text(
                            text = "${formatDetailDecimal(totalLoad)} load",
                            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                            color = Brand.text,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Vitals Detail screen (HRV SDNN vs RMSSD strictly separated + Resting HR + 28d IQR mini-trends).
 * Zero hardcoded baselines or fabricated device names when data is absent.
 */
@Composable
internal fun VitalsDetail(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val hrvKeys = state.hrvKeys
    val activeKey = state.activeHrvKey

    val hrvValue = if (state.core.missingPermission || activeKey == null) null else day?.hrvMs?.get(activeKey)
    val hrvMeta = activeKey?.let { state.feedMeta?.hrvBaselines?.get(it) }
    val hrvSource = activeKey?.let { state.sourceLabelFor(it) }
    val hrvMedian = if (state.core.missingPermission || activeKey == null) {
        null
    } else {
        hrvMeta?.baselineMedianMs ?: day?.hrvMedian(activeKey)
    }
    val hrvTrendMetric = if (activeKey?.method == HrvMethod.RMSSD) {
        TrendMetricKey.HrvRmssd
    } else {
        TrendMetricKey.HrvSdnn
    }
    val hrvSeries = remember(state.trendPoints, activeKey) {
        state.trendChartSeries(hrvTrendMetric, TrendWindow.Days7, hrvKeyOverride = activeKey)
    }
    val rhrSeries = remember(state.trendPoints) {
        state.trendChartSeries(TrendMetricKey.RestingHr, TrendWindow.Days7)
    }
    val hrvLineColor = if (activeKey?.method == HrvMethod.RMSSD) colors.hrvRmssd else colors.hrvSdnn

    val rhrValue = day?.restingBpm
    val rhrMeta = state.feedMeta?.rhrMeta
    val rhrSource = rhrMeta?.sourceLabel
    val rhrMedian = rhrMeta?.baselineMedianBpm

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (hrvKeys.size > 1 && activeKey != null) {
            SegmentedOptionRow(
                options = hrvKeys,
                selected = activeKey,
                onSelect = { onUiChange(state.selectHrvKey(it)) },
                labelFor = { "${it.method.name} · ${state.sourceLabelFor(it)}" },
                equalWidth = true,
                testTagPrefix = "health.vitals.method",
                modifier = Modifier.fillMaxWidth(),
            )
        }

        InfoBanner(
            title = "Strict HRV separation",
            message = "SDNN and RMSSD use distinct baselines and are never combined.",
            tone = HealthTone.Info,
            testTag = "health.vitals.nonMergeBanner",
        )

        // HRV Card
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HealthIndexLabel(
                    text = activeKey?.let { "HRV · ${it.method.name}" } ?: "HRV · OVERNIGHT",
                )
                if (state.canExplain(WhyTopic.Hrv)) {
                    WhyPill(
                        onClick = { onUiChange(state.openWhy(WhyTopic.Hrv)) },
                        testTag = "health.whyHrv",
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = hrvValue?.let { "$it ms" } ?: "—",
                    style = HealthType.heroMetric,
                    color = if (hrvValue != null) hrvLineColor else Brand.secondary,
                )
                Column(horizontalAlignment = Alignment.End) {
                    if (hrvValue != null && !hrvSource.isNullOrBlank()) {
                        Text(
                            text = hrvSource,
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    Text(
                        text = when {
                            state.core.missingPermission -> state.core.missingReason(Metric.Hrv)
                            hrvValue == null -> state.core.missingReason(Metric.Hrv)
                            hrvMedian != null -> {
                                val delta = hrvValue - hrvMedian.roundToInt()
                                val sign = if (delta >= 0) "+" else ""
                                "$sign$delta vs 28d med ${hrvMedian.roundToInt()} · ${activeKey?.method?.name.orEmpty()}"
                            }
                            else -> activeKey?.method?.name ?: "Overnight measurement"
                        },
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                    )
                }
            }

            if (hrvValue != null && hrvSeries.hasData) {
                TrendLineChart(
                    points = hrvSeries.points,
                    iqrLow = hrvSeries.iqrLow?.toFloat(),
                    iqrHigh = hrvSeries.iqrHigh?.toFloat(),
                    median = (hrvMedian ?: hrvSeries.median)?.toFloat(),
                    lineColor = hrvLineColor,
                    chartHeight = 96.dp,
                )
                Text(
                    text = hrvSeries.directionalReadout,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            } else if (hrvValue == null && state.core.missingPermission) {
                ActionChip(
                    text = "Grant Health Connect read",
                    onClick = onPermissions,
                    style = ActionChipStyle.Caution,
                    leadingIcon = Icons.Rounded.Lock,
                )
            }
        }

        // Resting HR Card (remains visible even when HRV/Sleep permission is off)
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HealthIndexLabel(text = "RESTING HEART RATE · OVERNIGHT")
                if (state.canExplain(WhyTopic.Rhr)) {
                    WhyPill(
                        onClick = { onUiChange(state.openWhy(WhyTopic.Rhr)) },
                        testTag = "health.whyRhr",
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = rhrValue?.let { "$it bpm" } ?: "—",
                    style = HealthType.heroMetric,
                    color = if (rhrValue != null) colors.rhr else Brand.secondary,
                )
                Column(horizontalAlignment = Alignment.End) {
                    if (rhrValue != null && !rhrSource.isNullOrBlank()) {
                        Text(
                            text = rhrSource,
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    Text(
                        text = when {
                            rhrValue == null -> state.core.missingReason(Metric.RestingHr)
                            rhrMedian != null -> {
                                val delta = rhrValue - rhrMedian.roundToInt()
                                val sign = if (delta >= 0) "+" else ""
                                "$sign$delta vs 28d med ${rhrMedian.roundToInt()}"
                            }
                            else -> "Overnight resting measurement"
                        },
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                    )
                }
            }

            if (rhrValue != null && rhrSeries.hasData) {
                TrendLineChart(
                    points = rhrSeries.points,
                    iqrLow = rhrSeries.iqrLow?.toFloat(),
                    iqrHigh = rhrSeries.iqrHigh?.toFloat(),
                    median = (rhrMedian ?: rhrSeries.median)?.toFloat(),
                    lineColor = colors.rhr,
                    chartHeight = 96.dp,
                )
                Text(
                    text = rhrSeries.directionalReadout,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        Text(
            text = "Training estimate · Not medical advice",
            style = HealthType.caption,
            color = Brand.secondary,
        )
    }
}

/**
 * Clarity Trends Detail screen (Screenshot 08).
 * Reads all 7d / 30d / 90d series strictly from Vault-backed [HealthV2UiState.trendPoints],
 * preserving `null` calendar gaps and rendering a calm honest empty state when unconnected.
 */
@Composable
internal fun TrendsDetail(
    state: HealthV2UiState,
    onUiChange: (HealthV2UiState) -> Unit,
) {
    val colors = rememberHealthColors()
    val window = state.trendWindow

    val readinessSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.Readiness, window)
    }
    val sleepSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.Sleep, window)
    }
    val strainSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.Strain, window)
    }
    val sdnnSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.HrvSdnn, window)
    }
    val rmssdSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.HrvRmssd, window)
    }
    val rhrSeries = remember(state.trendPoints, window) {
        state.trendChartSeries(TrendMetricKey.RestingHr, window)
    }
    val anySeriesHasData = listOf(
        readinessSeries,
        sleepSeries,
        strainSeries,
        sdnnSeries,
        rmssdSeries,
        rhrSeries,
    ).any { it.hasData }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SegmentedOptionRow(
                options = TrendWindow.entries,
                selected = window,
                onSelect = { onUiChange(state.selectTrendWindow(it)) },
                labelFor = { it.label },
                testTagPrefix = "health.trends.window",
            )
            if (anySeriesHasData) {
                Text(
                    text = "Shaded = IQR",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        if (state.trendLoading) {
            InfoBanner(
                message = "Loading ${window.label} history from your local Vault...",
                tone = HealthTone.Neutral,
                testTag = "health.trends.loading",
            )
        }

        if (!state.trendError.isNullOrBlank()) {
            InfoBanner(
                title = "Trend history unavailable",
                message = state.trendError,
                tone = HealthTone.Caution,
                testTag = "health.trends.error",
            )
        }

        if (state.trendPoints.isEmpty() || !anySeriesHasData) {
            ChamferedPlate(
                cut = HealthLayout.chamferMd,
                containerColor = Brand.surface,
                contentPadding = PaddingValues(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                testTag = "health.trends.empty",
            ) {
                HealthIndexLabel(text = "CLARITY TRENDS · ${window.label}")
                Text(
                    text = "No vault trend history yet",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
                Text(
                    text = "7d, 30d, and 90d baseline trends load directly from your local Vault history — never synthesized from phone-only workout logs.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        } else {
            InfoBanner(
                message = "Vault history (${window.label}) — missing calendar days stay blank and are never filled with zeros.",
                tone = HealthTone.Neutral,
                testTag = "health.trends.provenance",
            )

            TrendSeriesCard(
                title = "READINESS",
                trailingMeta = trendMetaLabel(readinessSeries, ""),
                series = readinessSeries,
                lineColor = Brand.success,
            )

            TrendSeriesCard(
                title = "SLEEP DURATION (HRS)",
                trailingMeta = "Goal ${state.sleepGoalHoursLabel}",
                series = sleepSeries,
                lineColor = Brand.accent,
                goalValue = (state.core.goalMinutes / 60.0).toFloat(),
                goalLabel = "Goal ${state.sleepGoalHoursLabel}",
            )

            TrendSeriesCard(
                title = "STRAIN (LINEAR LOAD)",
                trailingMeta = "Strength + Cardio + Steps",
                series = strainSeries,
                lineColor = Brand.accent,
            )

            TrendSeriesCard(
                title = sdnnSeries.sourceLabel?.let { "HRV · SDNN ($it)" } ?: "HRV · SDNN",
                trailingMeta = trendMetaLabel(sdnnSeries, " ms"),
                series = sdnnSeries,
                lineColor = colors.hrvSdnn,
            )

            InfoBanner(
                message = "SDNN and RMSSD use distinct baselines and are never combined.",
                tone = HealthTone.Info,
                testTag = "health.trends.hrvNonMerge",
            )

            TrendSeriesCard(
                title = rmssdSeries.sourceLabel?.let { "HRV · RMSSD ($it · SEPARATE)" } ?: "HRV · RMSSD (SEPARATE)",
                trailingMeta = trendMetaLabel(rmssdSeries, " ms"),
                series = rmssdSeries,
                lineColor = colors.hrvRmssd,
            )

            TrendSeriesCard(
                title = "RESTING HEART RATE (BPM)",
                trailingMeta = trendMetaLabel(rhrSeries, " bpm"),
                series = rhrSeries,
                lineColor = colors.rhr,
            )
        }

        Text(
            text = "Local trend summary · Training estimate · Not medical advice",
            style = HealthType.caption,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun TrendSeriesCard(
    title: String,
    trailingMeta: String,
    series: HealthV2TrendSeries,
    lineColor: Color,
    goalValue: Float? = null,
    goalLabel: String? = null,
) {
    ChamferedPlate(
        cut = HealthLayout.chamferSm,
        containerColor = Brand.surface,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HealthIndexLabel(
                text = title,
                modifier = Modifier.weight(1f),
            )
            if (trailingMeta.isNotBlank()) {
                Text(
                    text = trailingMeta,
                    style = HealthType.captionTabular,
                    color = Brand.secondary,
                )
            }
        }

        TrendLineChart(
            points = series.points,
            iqrLow = series.iqrLow?.toFloat(),
            iqrHigh = series.iqrHigh?.toFloat(),
            median = series.median?.toFloat(),
            lineColor = lineColor,
            goalValue = goalValue,
            goalLabel = goalLabel,
            emptyLabel = "No recorded data in this window",
        )

        Text(
            text = series.directionalReadout,
            style = HealthType.sub,
            color = Brand.text,
        )
    }
}

@Composable
internal fun ReadinessVernierOrRail(
    state: HealthV2UiState,
    accentColor: Color,
) {
    val day = state.core.day
    val score = state.readinessScore
    val readinessSeries = remember(state.trendPoints) {
        state.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days30)
    }
    val hasRealIqr = readinessSeries.iqrLow != null &&
        readinessSeries.iqrHigh != null &&
        readinessSeries.median != null

    when {
        score != null -> {
            HorizonVernierBand(
                value = score.toFloat(),
                iqrLow = readinessSeries.iqrLow?.toFloat() ?: 0f,
                iqrHigh = readinessSeries.iqrHigh?.toFloat() ?: 0f,
                median = readinessSeries.median?.toFloat() ?: 50f,
                accentColor = accentColor,
                showIqrBand = hasRealIqr,
                iqrLabel = if (hasRealIqr) {
                    "28D IQR ${readinessSeries.iqrLow!!.roundToInt()}–${readinessSeries.iqrHigh!!.roundToInt()}"
                } else {
                    null
                },
            )
        }

        !state.core.missingPermission &&
            day != null &&
            day.baselineNights in 1 until 7 &&
            day.mainSleep != null &&
            day.restingBpm != null &&
            day.hrvMs.isNotEmpty() -> {
            CalibrationRail(
                collectedNights = day.baselineNights,
                totalNights = 7,
            )
        }

        else -> {
            UnavailableHorizonRail()
        }
    }
}

@Composable
internal fun UnavailableHorizonRail() {
    val colors = rememberHealthColors()
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(shape)
                .background(colors.horizon.track, shape)
                .border(HealthLayout.hairline, colors.horizon.trackBorder, shape)
                .padding(horizontal = HealthLayout.space2),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "NO COMPOSITE SCORE · WAITING FOR ALL 3 INPUTS",
                style = HealthType.microLabel,
                color = Brand.secondary,
                maxLines = 1,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf("0", "25", "50", "75", "100").forEach { tick ->
                Text(
                    text = tick,
                    style = HealthType.microLabel,
                    color = Brand.secondary,
                )
            }
        }
    }
}

internal fun readinessAccentColor(tone: ReadinessTone, colors: HealthColors): Color = when (tone) {
    ReadinessTone.High -> colors.high.foreground
    ReadinessTone.Moderate -> colors.moderate.foreground
    ReadinessTone.Low -> colors.low.foreground // Calm amber, never alarm red
    ReadinessTone.Unavailable -> colors.unavailable.foreground
}

internal fun readinessPillTone(tone: ReadinessTone): HealthTone = when (tone) {
    ReadinessTone.High -> HealthTone.Success
    ReadinessTone.Moderate -> HealthTone.Info
    ReadinessTone.Low -> HealthTone.Caution
    ReadinessTone.Unavailable -> HealthTone.Neutral
}

internal fun readinessStatusLabel(state: HealthV2UiState): String {
    val day = state.core.day
    return when {
        state.readinessTone == ReadinessTone.High -> "Ready"
        state.readinessTone == ReadinessTone.Moderate -> "Steady"
        state.readinessTone == ReadinessTone.Low -> "Below baseline"
        state.core.missingPermission -> "Unavailable"
        day == null -> "Not linked"
        day.baselineNights in 1 until 7 &&
            day.mainSleep != null &&
            day.restingBpm != null &&
            day.hrvMs.isNotEmpty() -> "Building baseline"
        else -> "Unavailable"
    }
}

internal fun readinessDeltaOrReasonText(state: HealthV2UiState): String {
    val score = state.readinessScore ?: return state.readinessMissingReason ?: state.core.missingReason(Metric.Readiness)
    val readinessSeries = state.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days30)
    val med = readinessSeries.median?.roundToInt()
    return if (med != null) {
        val delta = score - med
        val sign = if (delta >= 0) "+" else ""
        "$sign$delta vs 28d med $med"
    } else {
        "28-day personal baseline"
    }
}

private fun trendMetaLabel(series: HealthV2TrendSeries, unitSuffix: String): String {
    val med = series.median ?: return ""
    val low = series.iqrLow
    val high = series.iqrHigh
    return if (low != null && high != null) {
        "Med ${formatTrendNum(med)}$unitSuffix · IQR ${formatTrendNum(low)}–${formatTrendNum(high)}"
    } else {
        "Med ${formatTrendNum(med)}$unitSuffix"
    }
}

private fun formatDetailDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)

private fun formatTrendNum(value: Double): String {
    val rounded = value.roundToInt().toDouble()
    return if (abs(value - rounded) < 0.05) {
        rounded.toInt().toString()
    } else {
        String.format(Locale.US, "%.1f", value)
    }
}

private fun formatDetailInt(value: Int): String =
    NumberFormat.getIntegerInstance(Locale.US).format(value)

internal fun formatDetailDuration(minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    val h = safe / 60
    val m = safe % 60
    return if (h > 0) "${h}h ${String.format(Locale.US, "%02d", m)}m" else "${m}m"
}

private fun formatSleepWindow(startMinute: Long, endMinute: Long): String {
    fun fmt(min: Long): String {
        val mod = ((min % 1440) + 1440) % 1440
        val h = mod / 60
        val m = mod % 60
        return String.format(Locale.US, "%02d:%02d", h, m)
    }
    return "${fmt(startMinute)}–${fmt(endMinute)}"
}

package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.core.HealthConnectFailureKind
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Readiness Detail screen.
 * Uses [LabeledReadinessGauge] (real bounds only) or [FirstWeekProgressBar] for `<7` nights,
 * 40/30/30 weighted signal rows, and a 1-tap trigger to the shared [BedtimeGoalSheet].
 */
@Composable
internal fun ReadinessDetail(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val resolvedReadiness = state.latestReadinessReading()
    val dateLabel = resolvedReadiness?.let { HealthV5Copy.readinessDateLabel(it.date, state.scoreDate) }
    val score = resolvedReadiness?.value
    val band = if (resolvedReadiness != null) {
        HealthV5Copy.readinessBand(
            score = resolvedReadiness.value,
            baselineNights = state.effectiveBaselineNights,
            hasDayData = true,
        )
    } else {
        state.readinessBand
    }
    val bandColors = colors.readinessColors(band)
    val deltaText = readinessDeltaOrReasonText(state, resolvedReadiness)

    val isFallback = resolvedReadiness?.isFallback == true
    val fallbackDay = if (resolvedReadiness != null && state.readinessScore == null) {
        state.trendDayFor(resolvedReadiness.date)
    } else {
        null
    }
    val useFallbackDay = fallbackDay != null

    val readinessKey = day?.readinessKey
        ?: fallbackDay?.hrv?.keys?.firstOrNull { it.method == HrvMethod.SDNN }
        ?: fallbackDay?.hrv?.keys?.firstOrNull()
        ?: state.effectiveHrvKey()
    val hrvVal = when {
        state.core.missingPermission -> null
        useFallbackDay -> readinessKey?.let { fallbackDay?.hrv?.get(it) }?.takeIf { it > 0 }
            ?: fallbackDay?.hrv?.values?.firstOrNull { it > 0 }
        readinessKey != null -> day?.hrvMs?.get(readinessKey)?.takeIf { it > 0 }
        else -> null
    }
    val hrvSource = if (hrvVal != null) state.hrvSourceLabel(readinessKey) else null
    val hrvMedian = if (state.core.missingPermission || readinessKey == null) {
        null
    } else {
        state.feedMeta?.hrvBaselines?.get(readinessKey)?.baselineMedianMs
            ?: day?.hrvMedian(readinessKey)
            ?: state.trendBaselineMedianForHrv(readinessKey)
    }
    val rhrVal = if (useFallbackDay) {
        fallbackDay?.restingBpm?.takeIf { it > 0 }
    } else {
        day?.restingBpm?.takeIf { it > 0 }
    }
    val rhrSource = if (!useFallbackDay) state.rhrSourceLabel() else null
    val rhrMedian = state.feedMeta?.rhrMeta?.baselineMedianBpm ?: state.trendBaselineMedianForRhr()
    val sleepVal = when {
        state.core.missingPermission -> null
        useFallbackDay -> fallbackDay?.sleepMinutes?.takeIf { it > 0 }
        else -> day?.mainSleep?.asleepMinutes?.takeIf { it > 0 }
    }
    val hcFailureKind = state.healthConnectFailureKind()
    val readinessFailureReason = when {
        score == null -> state.healthConnectDetailReason(Metric.Readiness)
        hcFailureKind == HealthConnectFailureKind.HistoryPermissionMissing ||
            hcFailureKind == HealthConnectFailureKind.ReadError -> state.healthConnectInlineReason()
        else -> null
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (readinessFailureReason != null) {
            HealthConnectDetailNotice(
                kind = hcFailureKind,
                reason = readinessFailureReason,
                onPermissions = onPermissions,
            )
        }

        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            if (dateLabel != null) {
                Text(
                    text = dateLabel,
                    style = HealthType.indexLabel,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("health.readiness.dateLabel"),
                )
            }

            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                Text(
                    text = score?.toString() ?: "—",
                    style = HealthType.heroMetric,
                    color = if (score != null) bandColors.foreground else Brand.secondary,
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .testTag("health.readinessValue"),
                )
                ColorBlindReadinessBadge(
                    band = band,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }

            Text(
                text = deltaText,
                style = HealthType.subTabular,
                color = Brand.secondary,
                modifier = Modifier.testTag("health.readinessReason"),
            )

            if (isFallback && dateLabel != null) {
                Text(
                    text = HealthV5Copy.latestCompletedReadingNote(dateLabel),
                    style = HealthType.caption,
                    color = Brand.accent,
                )
            }

            ReadinessGaugeOrFirstWeek(
                state = state,
                resolvedReadiness = resolvedReadiness,
            )

            Text(
                text = "Readiness requires all three overnight readings (heartbeat spacing, resting heart rate, and sleep) plus at least 7 recorded nights. Available readings stay visible below.",
                style = HealthType.caption,
                color = Brand.secondary,
            )

            if (state.core.missingPermission && readinessFailureReason == null) {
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
            HealthIndexLabel(
                text = if (isFallback && dateLabel != null) "Overnight readings · $dateLabel" else "Overnight readings",
            )

            WeightedSignalRow(
                label = readinessKey?.let { "Heartbeat spacing (${it.method.name})" } ?: "Heartbeat spacing (HRV)",
                value = hrvVal?.let { "$it ms" } ?: "—",
                detail = when {
                    hrvVal == null -> "40% · ${state.healthConnectDetailReason(Metric.Hrv) ?: state.emptyHrvReason(readinessKey)}"
                    else -> buildList {
                        add("40%")
                        hrvMedian?.let { add("Usual ${it.roundToInt()} ms") }
                        hrvSource?.let { add(it) }
                    }.joinToString(" · ")
                },
            )

            Rule()

            WeightedSignalRow(
                label = "Resting heart rate",
                value = rhrVal?.let { "$it bpm" } ?: "—",
                detail = when {
                    rhrVal == null -> "30% · ${state.healthConnectDetailReason(Metric.RestingHr) ?: state.emptyRhrReason()}"
                    else -> buildList {
                        add("30%")
                        rhrMedian?.let { add("Usual ${it.roundToInt()} bpm") }
                        rhrSource?.let { add(it) }
                    }.joinToString(" · ")
                },
            )

            Rule()

            WeightedSignalRow(
                label = "Main sleep",
                value = sleepVal?.let(::formatDetailDuration) ?: "—",
                detail = when {
                    sleepVal == null -> "30% · ${state.healthConnectDetailReason(Metric.Sleep) ?: state.emptySleepReason()}"
                    else -> buildList {
                        add("30%")
                        add("Goal ${state.sleepGoalHoursLabel}")
                        if (!isFallback) state.sleepSourceLabel()?.let { add(it) }
                    }.joinToString(" · ")
                },
            )
        }

        // Single Global Sleep Goal card opening shared BedtimeGoalSheet
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            testTag = "health.sleepGoal.card",
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HealthIndexLabel(text = "Sleep goal & bedtime")
                    Text(
                        text = "One target across all days (6.0h–10.0h)",
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
                Text(
                    text = state.sleepGoalHoursLabel,
                    style = HealthType.metricMd,
                    color = Brand.accent,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("health.sleepGoal.value"),
                )
            }
            state.resolvedBedtimeLabel?.let { bedtime ->
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                    Text(
                        text = state.bedtimeSurfaceSubtitle,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    BedtimeTokenPill(
                        timeText = bedtime,
                        onClick = { onUiChange(state.openBedtimeSheet()) },
                    )
                }
            }
            ActionChip(
                text = "Edit sleep goal",
                onClick = { onUiChange(state.openBedtimeSheet()) },
                style = ActionChipStyle.Secondary,
                testTag = "health.sleepGoal.edit",
            )
        }

        Text(
            text = HealthV5Copy.TRAINING_DISCLAIMER,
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
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Sleep Detail screen: stages bar + minute breakdown when real stages exist,
 * plain-language primary session selection note, Night Sleep (showing overlap collapse
 * ONLY when `entry.records.size > 1`), and daytime naps strictly separate.
 */
@Composable
internal fun SleepDetail(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val resolvedSleep = state.latestSleepReading()
    val dateLabel = resolvedSleep?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val isTodaySleep = resolvedSleep != null && !resolvedSleep.isFallback && day?.mainSleep != null
    val timeline = if (isTodaySleep) day?.sleepTimeline.orEmpty() else emptyList()
    val mainEntry = if (isTodaySleep) state.mainSleepEntry else null
    val stages = if (isTodaySleep) state.feedMeta?.sleepStages else null
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val hcFailureKind = state.healthConnectFailureKind()
    val sleepFailureReason = when {
        resolvedSleep == null -> state.healthConnectDetailReason(Metric.Sleep)
        hcFailureKind == HealthConnectFailureKind.HistoryPermissionMissing ||
            hcFailureKind == HealthConnectFailureKind.ReadError -> state.healthConnectInlineReason()
        else -> null
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (sleepFailureReason != null) {
            HealthConnectDetailNotice(
                kind = hcFailureKind,
                reason = sleepFailureReason,
                onPermissions = onPermissions,
            )
        }

        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            if (dateLabel != null) {
                Text(
                    text = dateLabel,
                    style = HealthType.indexLabel,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("health.sleep.dateLabel"),
                )
            }

            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space2) {
                Text(
                    text = resolvedSleep?.value?.let(::formatDetailDuration) ?: "—",
                    style = HealthType.heroMetric,
                    color = if (resolvedSleep != null) Brand.text else Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val goalLine = buildString {
                        stages?.efficiencyPercent?.let { append("$it% asleep · ") }
                        append("${state.sleepGoalHoursLabel} goal")
                    }
                    Text(
                        text = goalLine,
                        style = HealthType.subTabular,
                        color = Brand.secondary,
                    )
                    if (resolvedSleep != null) {
                        val goalDeltaMin = resolvedSleep.value - state.core.goalMinutes
                        val deltaSummary = when {
                            goalDeltaMin == 0 -> "Met sleep goal"
                            goalDeltaMin > 0 -> "+${formatDetailDuration(goalDeltaMin)} vs goal"
                            else -> "-${formatDetailDuration(abs(goalDeltaMin))} vs goal"
                        }
                        val secondaryLine = if (isTodaySleep && stages?.inBedMinutes != null) {
                            "${formatDetailDuration(stages.inBedMinutes)} in bed · $deltaSummary"
                        } else {
                            deltaSummary
                        }
                        Text(
                            text = secondaryLine,
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                    }
                }
            }

            if (resolvedSleep?.isFallback == true && dateLabel != null) {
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
                    barHeight = 12.dp,
                )
            } else if (resolvedSleep == null) {
                Text(
                    text = sleepFailureReason ?: state.emptySleepReason(),
                    style = HealthType.sub,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("health.sleep.emptyReason"),
                )
                Text(
                    text = "No overnight stages available.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                if (state.core.missingPermission && sleepFailureReason == null) {
                    ActionChip(
                        text = "Grant Health Connect read",
                        onClick = onPermissions,
                        style = ActionChipStyle.Caution,
                        leadingIcon = Icons.Rounded.Lock,
                    )
                }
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
                HealthIndexLabel(text = "Sleep stages")
                if (highFontScale) {
                    HealthMetricTile("Deep · $deepPct%", formatDetailDuration(stages.deepMinutes), dotColor = colors.sleep.deep)
                    HealthMetricTile("Core · $corePct%", formatDetailDuration(stages.coreMinutes), dotColor = colors.sleep.core)
                    HealthMetricTile("REM · $remPct%", formatDetailDuration(stages.remMinutes), dotColor = colors.sleep.rem)
                    HealthMetricTile("Awake · $awakePct%", formatDetailDuration(stages.awakeMinutes), dotColor = colors.sleep.awake)
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    ) {
                        HealthMetricTile(
                            label = "Deep · $deepPct%",
                            value = formatDetailDuration(stages.deepMinutes),
                            dotColor = colors.sleep.deep,
                            modifier = Modifier.weight(1f),
                        )
                        HealthMetricTile(
                            label = "Core · $corePct%",
                            value = formatDetailDuration(stages.coreMinutes),
                            dotColor = colors.sleep.core,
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
                            dotColor = colors.sleep.rem,
                            modifier = Modifier.weight(1f),
                        )
                        HealthMetricTile(
                            label = "Awake · $awakePct%",
                            value = formatDetailDuration(stages.awakeMinutes),
                            dotColor = colors.sleep.awake,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        if (isTodaySleep || resolvedSleep == null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthIndexLabel(text = "Sleep sessions")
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
                            text = sleepFailureReason ?: if (state.core.missingPermission) {
                                "Health Connect permission required to read sleep sessions."
                            } else {
                                state.emptySleepReason()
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
                            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                                Text(
                                    text = if (isMain) "Night sleep" else "Daytime nap",
                                    style = HealthType.sectionHeading,
                                    color = Brand.text,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                                HealthStatusPill(
                                    text = if (isMain) "Main sleep" else "Kept separate",
                                    tone = if (isMain) HealthTone.Success else HealthTone.Info,
                                )
                                Text(
                                    text = formatDetailDuration(entry.primary.asleepMinutes),
                                    style = HealthType.metricMd,
                                    color = Brand.text,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                            }
                            Text(
                                text = "${formatSleepWindow(entry.primary.startMinute, entry.primary.endMinute)} · ${entry.primary.source}",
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
                                    text = "Overlapping sleep from ${collapsedSources.joinToString(", ")} is combined into this single night so sleep is never double-counted.",
                                    style = HealthType.caption,
                                    color = Brand.secondary,
                                )
                            } else if (!isMain) {
                                Text(
                                    text = "Kept separate from main overnight sleep.",
                                    style = HealthType.caption,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            Text(
                text = "Sleep goal: ${state.sleepGoalHoursLabel} · ${HealthV5Copy.TRAINING_DISCLAIMER}",
                style = HealthType.caption,
                color = Brand.secondary,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            ActionChip(
                text = "Edit sleep goal",
                onClick = { onUiChange(state.openBedtimeSheet()) },
                style = ActionChipStyle.Outlined,
            )
        }
    }
}

/**
 * Daily Activity Load Detail screen (raw additive scale — never rescaled to 0–21).
 */
@Composable
internal fun StrainDetail(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onPermissions: () -> Unit = {},
) {
    val colors = rememberHealthColors()
    val totalLoad = state.core.metrics?.strain
    val sevenDayAvg = state.core.day?.averageLoad ?: state.feedMeta?.strainSevenDayAverage
    val stepsCount = state.core.day?.steps
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val hcFailureKind = state.healthConnectFailureKind()
    val strainFailureReason = when {
        totalLoad == null -> state.healthConnectDetailReason(Metric.Strain)
        hcFailureKind == HealthConnectFailureKind.HistoryPermissionMissing ||
            hcFailureKind == HealthConnectFailureKind.ReadError -> state.healthConnectInlineReason()
        else -> null
    }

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
        if (strainFailureReason != null) {
            HealthConnectDetailNotice(
                kind = hcFailureKind,
                reason = strainFailureReason,
                onPermissions = onPermissions,
            )
        }

        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                Text(
                    text = totalLoad?.let(::formatDetailDecimal) ?: "—",
                    style = HealthType.heroMetric,
                    color = if (totalLoad != null) Brand.accent else Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Text(
                    text = "daily activity load",
                    style = HealthType.sub,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                HealthStatusPill(
                    text = sevenDayAvg?.let { "7-day avg ${formatDetailDecimal(it)}" } ?: "Building 7-day avg",
                    tone = HealthTone.Neutral,
                )
            }

            if (totalLoad != null) {
                DailyActivityLoadBar(
                    liftingLoad = state.strengthStrainLoad.toFloat(),
                    cardioLoad = state.cardioStrainLoad.toFloat(),
                    stepsLoad = state.stepsStrainLoad.toFloat(),
                    sevenDayAvg = sevenDayAvg?.toFloat(),
                    showLegend = false,
                )

                if (highFontScale) {
                    HealthMetricTile(
                        label = "Lifting",
                        value = "+${formatDetailDecimal(state.strengthStrainLoad)}",
                        dotColor = colors.dailyActivityLoad.lifting,
                        supporting = strengthSummary,
                    )
                    HealthMetricTile(
                        label = "Cardio",
                        value = "+${formatDetailDecimal(state.cardioStrainLoad)}",
                        dotColor = colors.dailyActivityLoad.cardio,
                        supporting = cardioSummary,
                    )
                    HealthMetricTile(
                        label = "Steps",
                        value = "+${formatDetailDecimal(state.stepsStrainLoad)}",
                        dotColor = colors.dailyActivityLoad.steps,
                        supporting = stepsCount?.let { "${formatDetailInt(it)} steps" },
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                    ) {
                        HealthMetricTile(
                            label = "Lifting",
                            value = "+${formatDetailDecimal(state.strengthStrainLoad)}",
                            dotColor = colors.dailyActivityLoad.lifting,
                            supporting = strengthSummary,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        HealthMetricTile(
                            label = "Cardio",
                            value = "+${formatDetailDecimal(state.cardioStrainLoad)}",
                            dotColor = colors.dailyActivityLoad.cardio,
                            supporting = cardioSummary,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        HealthMetricTile(
                            label = "Steps",
                            value = "+${formatDetailDecimal(state.stepsStrainLoad)}",
                            dotColor = colors.dailyActivityLoad.steps,
                            supporting = stepsCount?.let { "${formatDetailInt(it)} steps" },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            } else {
                Text(
                    text = strainFailureReason ?: state.core.missingReason(Metric.Strain),
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Raw additive scale compared directly with your 7-day average — never rescaled to 0–21.",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
                Text(
                    text = HealthV5Copy.TRAINING_DISCLAIMER,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        // Formula card
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        ) {
            HealthIndexLabel(text = "How daily activity load adds up")
            Text(
                text = "Load = (Active minutes × Effort ÷ 5) + (Steps ÷ 1,000)",
                style = HealthType.bodyTabular.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Brand.accent,
            )
            Text(
                text = "Unreviewed workouts default to Effort 5/10 until you rate how hard they felt.",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }

        // Additive breakdown
        ChamferedPlate(
            cut = HealthLayout.chamferSm,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            HealthIndexLabel(text = "Today's breakdown")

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
                    val accent = if (isStrength) colors.dailyActivityLoad.lifting else colors.dailyActivityLoad.cardio
                    val activeMin = workout.minutesSource?.activeMinutes
                    val loadValue = workout.load
                    val detailPrefix = meta?.setsSummary
                        ?: meta?.distanceKm?.let { "${formatDetailDecimal(it)} km" }
                        ?: workout.sourceFor(RecordedField.Distance)?.fields?.get(RecordedField.Distance)
                    val mathLine = buildString {
                        if (!detailPrefix.isNullOrBlank()) append("$detailPrefix · ")
                        if (activeMin != null && loadValue != null) {
                            append("${activeMin} min × ${workout.effort} ÷ 5 = +${formatDetailDecimal(loadValue)}")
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
                                text = "${workout.title} · ${if (isStrength) "Lifting" else "Cardio"}",
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = loadValue?.let { "+${formatDetailDecimal(it)}" } ?: "—",
                                style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                                color = if (loadValue != null) accent else Brand.secondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Text(
                            text = mathLine,
                            style = HealthType.captionTabular,
                            color = Brand.secondary,
                        )
                        WrapRow(
                            spacing = HealthLayout.space2,
                            lineSpacing = HealthLayout.space1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                                .testTag("health.strain.effort.${workout.primary.id}")
                                .clickable(role = Role.Button) {
                                    onUiChange(state.openEffortReview(workout))
                                }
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
                                text = "(${if (workout.reviewedEffort != null) "reviewed" else "default"})",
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
                                text = "Daily steps (${formatDetailInt(stepsCount)})",
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = "${formatDetailInt(stepsCount)} ÷ 1,000",
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                        }
                        Text(
                            text = "+${formatDetailDecimal(state.stepsStrainLoad)}",
                            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                            color = colors.dailyActivityLoad.steps,
                            maxLines = 1,
                            softWrap = false,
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
                            text = "Daily total",
                            style = HealthType.sectionHeading,
                            color = Brand.text,
                        )
                        Text(
                            text = "${formatDetailDecimal(totalLoad)} load",
                            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                            color = Brand.text,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Heartbeat Spacing (HRV) & Resting Heart Rate Detail screen.
 * Keeps SDNN and RMSSD strictly separate with zero hardcoded baselines.
 */
@Composable
internal fun VitalsDetail(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
    onPermissions: () -> Unit,
) {
    val colors = rememberHealthColors()
    val day = state.core.day
    val availableKeys = if (state.core.missingPermission) emptyList() else state.availableHrvKeys()
    val activeKey = state.effectiveHrvKey()

    val resolvedHrv = state.latestHrvReading(activeKey)
    val hrvDateLabel = resolvedHrv?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val hrvValue = resolvedHrv?.value
    val hrvMeta = activeKey?.let { state.feedMeta?.hrvBaselines?.get(it) }
    val hrvSource = if (resolvedHrv != null) state.hrvSourceLabel(activeKey) else null
    val hrvMedian = if (state.core.missingPermission || activeKey == null) {
        null
    } else {
        hrvMeta?.baselineMedianMs
            ?: day?.hrvMedian(activeKey)
            ?: state.trendBaselineMedianForHrv(activeKey)
    }
    val hrvTrendMetric = if (activeKey?.method == HrvMethod.RMSSD) {
        TrendMetricKey.HrvRmssd
    } else {
        TrendMetricKey.HrvSdnn
    }
    val hrvSeries = remember(state.trendPoints, state.trendBaselines, activeKey) {
        state.trendChartSeries(hrvTrendMetric, TrendWindow.Days7, hrvKeyOverride = activeKey)
    }
    val rhrSeries = remember(state.trendPoints, state.trendBaselines) {
        state.trendChartSeries(TrendMetricKey.RestingHr, TrendWindow.Days7)
    }
    val hrvLineColor = if (activeKey?.method == HrvMethod.RMSSD) {
        colors.heart.fitbitHeartbeatSpacing
    } else {
        colors.heart.appleHeartbeatSpacing
    }

    val resolvedRhr = state.latestRhrReading()
    val rhrDateLabel = resolvedRhr?.let { HealthV5Copy.readingDateLabel(it.date, state.scoreDate) }
    val rhrValue = resolvedRhr?.value
    val rhrMeta = state.feedMeta?.rhrMeta
    val rhrSource = if (resolvedRhr != null && !resolvedRhr.isFallback) state.rhrSourceLabel() else null
    val rhrMedian = rhrMeta?.baselineMedianBpm ?: state.trendBaselineMedianForRhr()

    val hcFailureKind = state.healthConnectFailureKind()
    val hrvFailureReason = if (resolvedHrv == null) state.healthConnectDetailReason(Metric.Hrv) else null
    val rhrFailureReason = if (resolvedRhr == null) state.healthConnectDetailReason(Metric.RestingHr) else null
    val vitalsFailureReason = when {
        hrvFailureReason != null && rhrFailureReason != null && hrvFailureReason != rhrFailureReason ->
            state.healthConnectInlineReason() ?: hrvFailureReason
        hrvFailureReason != null -> hrvFailureReason
        rhrFailureReason != null -> rhrFailureReason
        hcFailureKind == HealthConnectFailureKind.HistoryPermissionMissing ||
            hcFailureKind == HealthConnectFailureKind.ReadError -> state.healthConnectInlineReason()
        else -> null
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        if (vitalsFailureReason != null) {
            HealthConnectDetailNotice(
                kind = hcFailureKind,
                reason = vitalsFailureReason,
                onPermissions = onPermissions,
            )
        }

        if (availableKeys.size > 1 && activeKey != null) {
            SegmentedOptionRow(
                options = availableKeys,
                selected = activeKey,
                onSelect = { onUiChange(state.selectHrvKey(it)) },
                labelFor = { "${state.sourceLabelFor(it)} · ${it.method.name}" },
                equalWidth = true,
                testTagPrefix = "health.vitals.method",
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (availableKeys.isNotEmpty()) {
            InfoBanner(
                title = "SDNN and RMSSD stay separate",
                message = "Heartbeat spacing methods use separate baselines and are never combined.",
                tone = HealthTone.Info,
                testTag = "health.vitals.nonMergeBanner",
            )
        }

        // Heartbeat spacing (HRV) card
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                HealthIndexLabel(
                    text = activeKey?.let { "Heartbeat spacing · ${it.method.name}" } ?: "Heartbeat spacing (HRV)",
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (hrvDateLabel != null) {
                    Text(
                        text = hrvDateLabel,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .testTag("health.vitals.hrvDateLabel"),
                    )
                }
                if (state.canExplain(WhyTopic.Hrv)) {
                    WhyPill(
                        onClick = { onUiChange(state.openWhy(WhyTopic.Hrv)) },
                        testTag = "health.whyHrv",
                    )
                }
            }

            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                Text(
                    text = hrvValue?.let { "$it ms" } ?: "—",
                    style = HealthType.heroMetric,
                    color = if (hrvValue != null) hrvLineColor else Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (hrvValue != null && !hrvSource.isNullOrBlank()) {
                        Text(
                            text = hrvSource,
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    Text(
                        text = when {
                            state.core.missingPermission || hrvValue == null ->
                                hrvFailureReason ?: state.emptyHrvReason(activeKey)
                            hrvMedian != null -> {
                                val delta = hrvValue - hrvMedian.roundToInt()
                                val sign = if (delta >= 0) "+" else ""
                                "$sign$delta vs usual ${hrvMedian.roundToInt()} ms"
                            }
                            else -> activeKey?.method?.name ?: "Overnight measurement"
                        },
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        modifier = Modifier.testTag("health.vitals.hrvReason"),
                    )
                }
            }

            if (resolvedHrv?.isFallback == true && hrvDateLabel != null) {
                Text(
                    text = HealthV5Copy.latestCompletedReadingNote(hrvDateLabel),
                    style = HealthType.caption,
                    color = Brand.accent,
                )
            }

            if (resolvedHrv != null && hrvSeries.hasData) {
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
            } else if (resolvedHrv == null && state.core.missingPermission && vitalsFailureReason == null) {
                ActionChip(
                    text = "Grant Health Connect read",
                    onClick = onPermissions,
                    style = ActionChipStyle.Caution,
                    leadingIcon = Icons.Rounded.Lock,
                )
            }
        }

        // Resting heart rate card (stays visible even when HRV/Sleep permission is off)
        ChamferedPlate(
            cut = HealthLayout.chamferMd,
            containerColor = Brand.surface,
            contentPadding = PaddingValues(HealthLayout.space4),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
        ) {
            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                HealthIndexLabel(
                    text = "Resting heart rate",
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (rhrDateLabel != null) {
                    Text(
                        text = rhrDateLabel,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .testTag("health.vitals.rhrDateLabel"),
                    )
                }
                if (state.canExplain(WhyTopic.Rhr)) {
                    WhyPill(
                        onClick = { onUiChange(state.openWhy(WhyTopic.Rhr)) },
                        testTag = "health.whyRhr",
                    )
                }
            }

            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                Text(
                    text = rhrValue?.let { "$it bpm" } ?: "—",
                    style = HealthType.heroMetric,
                    color = if (rhrValue != null) colors.heart.restingPulse else Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (rhrValue != null && !rhrSource.isNullOrBlank()) {
                        Text(
                            text = rhrSource,
                            style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    Text(
                        text = when {
                            rhrValue == null -> rhrFailureReason ?: state.emptyRhrReason()
                            rhrMedian != null -> {
                                val delta = rhrValue - rhrMedian.roundToInt()
                                val sign = if (delta >= 0) "+" else ""
                                "$sign$delta vs usual ${rhrMedian.roundToInt()} bpm"
                            }
                            else -> "Overnight resting measurement"
                        },
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        modifier = Modifier.testTag("health.vitals.rhrReason"),
                    )
                }
            }

            if (resolvedRhr?.isFallback == true && rhrDateLabel != null) {
                Text(
                    text = HealthV5Copy.latestCompletedReadingNote(rhrDateLabel),
                    style = HealthType.caption,
                    color = Brand.accent,
                )
            }

            if (resolvedRhr != null && rhrSeries.hasData) {
                TrendLineChart(
                    points = rhrSeries.points,
                    iqrLow = rhrSeries.iqrLow?.toFloat(),
                    iqrHigh = rhrSeries.iqrHigh?.toFloat(),
                    median = (rhrMedian ?: rhrSeries.median)?.toFloat(),
                    lineColor = colors.heart.restingPulse,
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
            text = HealthV5Copy.TRAINING_DISCLAIMER,
            style = HealthType.caption,
            color = Brand.secondary,
        )
    }
}

/**
 * 7D / 30D / 90D Trends Detail screen.
 * Preserves `null` calendar gaps via [ChartPoint] and renders an honest empty state
 * ("No vault trend history yet") when unconnected.
 */
@Composable
internal fun TrendsDetail(
    state: HealthV5UiState,
    onUiChange: (HealthV5UiState) -> Unit,
) {
    val colors = rememberHealthColors()
    val window = state.trendWindow

    val readinessSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.Readiness, window)
    }
    val sleepSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.Sleep, window)
    }
    val strainSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.Strain, window)
    }
    val sdnnSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.HrvSdnn, window)
    }
    val rmssdSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.HrvRmssd, window)
    }
    val rhrSeries = remember(state.trendPoints, state.trendBaselines, window) {
        state.trendChartSeries(TrendMetricKey.RestingHr, window)
    }
    val allSeries = listOf(
        readinessSeries,
        sleepSeries,
        strainSeries,
        sdnnSeries,
        rmssdSeries,
        rhrSeries,
    )
    val anySeriesHasData = allSeries.any { it.hasData }
    val anySeriesHasIqr = allSeries.any { it.iqrLow != null && it.iqrHigh != null }
    val anySeriesHasBaseline = allSeries.any { it.median != null }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
    ) {
        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
            SegmentedOptionRow(
                options = TrendWindow.entries,
                selected = window,
                onSelect = { onUiChange(state.selectTrendWindow(it)) },
                labelFor = { it.label },
                testTagPrefix = "health.trends.window",
            )
            if (anySeriesHasIqr) {
                Text(
                    text = "Shaded = usual range",
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            } else if (anySeriesHasBaseline) {
                Text(
                    text = "Dashed = 28-day usual",
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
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
                HealthIndexLabel(text = "Trends · ${window.label}")
                Text(
                    text = "No vault trend history yet",
                    style = HealthType.sectionHeading,
                    color = Brand.text,
                )
                Text(
                    text = if (!state.trendError.isNullOrBlank()) {
                        "7D, 30D, and 90D trends load directly from your local Vault history — never generated from phone-only workout logs."
                    } else {
                        state.emptyTrendsReason()
                    },
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("health.trends.emptyReason"),
                )
            }
        } else {
            InfoBanner(
                message = "Vault history (${window.label}) — missing days stay blank and are never filled with zeros.",
                tone = HealthTone.Neutral,
                testTag = "health.trends.provenance",
            )

            TrendSeriesCard(
                title = "Readiness",
                trailingMeta = trendMetaLabel(readinessSeries, ""),
                series = readinessSeries,
                lineColor = Brand.success,
            )

            TrendSeriesCard(
                title = "Sleep (hours)",
                trailingMeta = "Goal ${state.sleepGoalHoursLabel}",
                series = sleepSeries,
                lineColor = Brand.accent,
                goalValue = (state.core.goalMinutes / 60.0).toFloat(),
                goalLabel = "Goal ${state.sleepGoalHoursLabel}",
            )

            TrendSeriesCard(
                title = "Daily activity load",
                trailingMeta = "Lifting + Cardio + Steps",
                series = strainSeries,
                lineColor = Brand.accent,
            )

            TrendSeriesCard(
                title = sdnnSeries.sourceLabel?.let { "Heartbeat spacing · SDNN ($it)" } ?: "Heartbeat spacing · SDNN",
                trailingMeta = trendMetaLabel(sdnnSeries, " ms"),
                series = sdnnSeries,
                lineColor = colors.heart.appleHeartbeatSpacing,
            )

            InfoBanner(
                message = "SDNN and RMSSD use separate baselines and are never combined.",
                tone = HealthTone.Info,
                testTag = "health.trends.hrvNonMerge",
            )

            TrendSeriesCard(
                title = rmssdSeries.sourceLabel?.let { "Heartbeat spacing · RMSSD ($it · Separate)" }
                    ?: "Heartbeat spacing · RMSSD (Separate)",
                trailingMeta = trendMetaLabel(rmssdSeries, " ms"),
                series = rmssdSeries,
                lineColor = colors.heart.fitbitHeartbeatSpacing,
            )

            TrendSeriesCard(
                title = "Resting heart rate (bpm)",
                trailingMeta = trendMetaLabel(rhrSeries, " bpm"),
                series = rhrSeries,
                lineColor = colors.heart.restingPulse,
            )
        }

        Text(
            text = HealthV5Copy.TREND_DISCLAIMER,
            style = HealthType.caption,
            color = Brand.secondary,
        )
    }
}

@Composable
private fun TrendSeriesCard(
    title: String,
    trailingMeta: String,
    series: HealthV5TrendSeries,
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
        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
            HealthIndexLabel(text = title)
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
internal fun ReadinessGaugeOrFirstWeek(
    state: HealthV5UiState,
    resolvedReadiness: ResolvedReading<Int>? = null,
) {
    val score = resolvedReadiness?.value ?: state.readinessScore
    val band = if (resolvedReadiness != null) {
        HealthV5Copy.readinessBand(
            score = resolvedReadiness.value,
            baselineNights = state.effectiveBaselineNights,
            hasDayData = true,
        )
    } else {
        state.readinessBand
    }
    val firstWeek = state.firstWeek
    val readinessSeries = remember(state.trendPoints, state.trendBaselines) {
        state.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days30)
    }
    val usualLow = state.feedMeta?.usualReadinessLow ?: readinessSeries.iqrLow?.roundToInt()
    val usualHigh = state.feedMeta?.usualReadinessHigh ?: readinessSeries.iqrHigh?.roundToInt()
    val usualMid = state.feedMeta?.usualReadinessMidpoint ?: readinessSeries.median?.roundToInt()

    val gaugeA11y = HealthV5Copy.readinessGaugeA11yLabel(
        score = score,
        band = band,
        usualLow = usualLow,
        usualHigh = usualHigh,
        recordedNights = state.effectiveBaselineNights,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        when {
            score != null -> {
                if (firstWeek?.nightSevenJustArrived == true && resolvedReadiness?.isFallback != true) {
                    FirstWeekProgressBar(
                        recordedNights = 7,
                        accessibilityLabel = "7 of 7 nights recorded. Baseline ready.",
                        readyBannerText = HealthV5Copy.FIRST_WEEK_BASELINE_READY,
                    )
                }
                LabeledReadinessGauge(
                    score = score,
                    band = band,
                    usualLow = usualLow,
                    usualHigh = usualHigh,
                    usualMidpoint = usualMid,
                    accessibilityLabel = gaugeA11y,
                )
            }

            band == ReadinessBand.Building -> {
                val nights = state.effectiveBaselineNights.coerceIn(0, 7)
                FirstWeekProgressBar(
                    recordedNights = nights,
                    accessibilityLabel = gaugeA11y,
                    captionText = firstWeek?.subtitle ?: HealthV5Copy.baselineCountdown(nights),
                )
                Text(
                    text = HealthV5Copy.FIRST_WEEK_WAIT_EXPLAINER,
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }

            else -> {
                LabeledReadinessGauge(
                    score = null,
                    band = ReadinessBand.NoScore,
                    usualLow = null,
                    usualHigh = null,
                    usualMidpoint = null,
                    accessibilityLabel = gaugeA11y,
                    emptyTrackMessage = state.readinessMissingReason ?: state.emptyReadinessReason(),
                )
            }
        }
    }
}

internal fun readinessDeltaOrReasonText(
    state: HealthV5UiState,
    resolvedReadiness: ResolvedReading<Int>? = null,
): String {
    val score = resolvedReadiness?.value ?: state.readinessScore
        ?: return state.healthConnectDetailReason(Metric.Readiness) ?: state.emptyReadinessReason()
    val readinessSeries = state.trendChartSeries(TrendMetricKey.Readiness, TrendWindow.Days30)
    val med = state.feedMeta?.usualReadinessMidpoint ?: readinessSeries.median?.roundToInt()
    return if (med != null) {
        val delta = score - med
        val sign = if (delta >= 0) "+" else ""
        "$sign$delta vs usual $med"
    } else {
        "Personal baseline"
    }
}

@Composable
private fun HealthConnectDetailNotice(
    kind: HealthConnectFailureKind?,
    reason: String,
    onPermissions: () -> Unit,
    testTag: String = "health.detail.failureReason",
) {
    val title = when (kind) {
        HealthConnectFailureKind.NotInstalled -> "Health Connect not installed"
        HealthConnectFailureKind.UpdateRequired -> "Health Connect update required"
        HealthConnectFailureKind.PermissionMissing -> "Health Connect permission needed"
        HealthConnectFailureKind.HistoryPermissionMissing -> "30-day Health Connect history limit"
        HealthConnectFailureKind.ReadError -> "Health Connect read error"
        null -> "Health Connect status"
    }
    val tone = if (kind == HealthConnectFailureKind.ReadError) {
        HealthTone.Danger
    } else {
        HealthTone.Caution
    }
    val icon = when (kind) {
        HealthConnectFailureKind.ReadError -> Icons.Rounded.ErrorOutline
        HealthConnectFailureKind.PermissionMissing,
        HealthConnectFailureKind.HistoryPermissionMissing,
        -> Icons.Rounded.Lock
        else -> Icons.Rounded.WarningAmber
    }
    val actionLabel = when (kind) {
        HealthConnectFailureKind.PermissionMissing -> "Grant Health Connect read"
        HealthConnectFailureKind.HistoryPermissionMissing -> "Grant read"
        HealthConnectFailureKind.UpdateRequired -> "Update Health Connect"
        HealthConnectFailureKind.ReadError,
        HealthConnectFailureKind.NotInstalled,
        null,
        -> "Health Connect settings"
    }
    InfoBanner(
        title = title,
        message = reason,
        tone = tone,
        leadingIcon = icon,
        actionLabel = actionLabel,
        onAction = onPermissions,
        chamfered = true,
        testTag = testTag,
    )
}

private fun trendMetaLabel(series: HealthV5TrendSeries, unitSuffix: String): String {
    val med = series.median ?: return ""
    val low = series.iqrLow
    val high = series.iqrHigh
    return if (low != null && high != null) {
        "Usual ${formatTrendNum(low)}–${formatTrendNum(high)}$unitSuffix"
    } else {
        ""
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
        val mod = (((min % 1440L) + 1440L) % 1440L).toInt()
        val h24 = mod / 60
        val m = mod % 60
        val meridiem = if (h24 >= 12) "pm" else "am"
        val h12 = when (val h = h24 % 12) {
            0 -> 12
            else -> h
        }
        return String.format(Locale.US, "%d:%02d %s", h12, m, meridiem)
    }
    return "${fmt(startMinute)}–${fmt(endMinute)}"
}

package app.hearthfit.android.ui.today

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.health.FirstWeekProgressBar
import app.hearthfit.android.ui.health.sleepDuration
import app.hearthfit.android.ui.health.SLEEP_MINUTE
import java.time.LocalDate
import app.hearthfit.android.ui.health.HealthColors
import app.hearthfit.android.ui.health.HealthMotion
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV5Copy
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.LabeledReadinessGauge
import app.hearthfit.android.ui.health.ReadinessBand
import app.hearthfit.android.ui.health.rememberHealthColors
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.TabularFontFeatureSettings
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tint
import app.hearthfit.core.DistanceUnit
import app.hearthfit.core.TodayHeaderCollapseState
import app.hearthfit.core.TodayHeroLayoutMode
import app.hearthfit.core.TodayHistoricalRecovery
import app.hearthfit.core.TodayHistoricalSleep
import app.hearthfit.core.TodayLatestReadingDetail
import app.hearthfit.core.TodayMergeStatus
import app.hearthfit.core.TodayPastFeedCardModel
import app.hearthfit.core.TodayPastFeedSegment
import app.hearthfit.core.TodayRingDisplayModel
import app.hearthfit.core.TodayRingKind
import app.hearthfit.core.TodayRingState
import app.hearthfit.core.TodayRingVisualTone
import app.hearthfit.core.TodayScorecardConfig
import app.hearthfit.core.TodayStrainFormatter
import app.hearthfit.core.TodayTimelineBuilder
import app.hearthfit.core.TodayTimelineItem
import app.hearthfit.core.TodayTimelinePresentation
import app.hearthfit.core.TodayTimelinePresentationBuilder
import app.hearthfit.core.TodayWalkSummary
import app.hearthfit.core.WeekActivity
import app.hearthfit.core.WorkoutSourceName
import app.hearthfit.core.WorkoutStore
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

// MARK: - Semantic Color Mapping (100% Theme Tokens, Zero Hardcoded Hex)

internal fun TodayRingVisualTone.ringColor(colors: HealthColors): Color = when (this) {
    TodayRingVisualTone.High -> colors.high.foreground
    TodayRingVisualTone.Moderate -> colors.moderate.foreground
    TodayRingVisualTone.Low -> colors.low.foreground
    TodayRingVisualTone.Accent -> colors.strainLoad
    TodayRingVisualTone.Sleep -> colors.sleepRem
    TodayRingVisualTone.Unavailable -> colors.unavailable.foreground
}

internal fun TodayRingVisualTone.subtitleColor(colors: HealthColors): Color = when (this) {
    TodayRingVisualTone.High -> colors.high.foreground
    TodayRingVisualTone.Moderate -> colors.moderate.foreground
    TodayRingVisualTone.Low -> colors.low.foreground
    TodayRingVisualTone.Accent -> colors.brand.accent
    TodayRingVisualTone.Sleep -> colors.moderate.foreground
    TodayRingVisualTone.Unavailable -> colors.brand.secondary
}

internal fun TodayPastFeedSegment.Tone.color(colors: HealthColors): Color = when (this) {
    TodayPastFeedSegment.Tone.SleepDeep -> colors.sleepDeep
    TodayPastFeedSegment.Tone.SleepCore -> colors.sleepCore
    TodayPastFeedSegment.Tone.SleepRem -> colors.sleepRem
    TodayPastFeedSegment.Tone.SleepAwake -> colors.sleepAwake
    TodayPastFeedSegment.Tone.Zone1 -> colors.brand.secondary
    TodayPastFeedSegment.Tone.Zone2 -> colors.brand.success
    TodayPastFeedSegment.Tone.Zone3 -> colors.brand.accent
    TodayPastFeedSegment.Tone.Zone4 -> colors.brand.caution
    TodayPastFeedSegment.Tone.Zone5 -> colors.brand.danger
}

// MARK: - Live Adapter: HealthV5UiState + WorkoutStore -> TodayTimelinePresentation

internal object AndroidTodayTimelineAdapter {
    fun build(
        healthUi: HealthV5UiState,
        store: WorkoutStore,
        time: TodayTime,
    ): TodayTimelinePresentation {
        val now = time.instant
        val zone = time.zone
        val isOffline = healthUi.core.offline
        val needsPerm = healthUi.core.missingPermission
        val goalMinutes = healthUi.core.goalMinutes
        val cards = mutableListOf<TodayPastFeedCardModel>()

        // 1. Last night's primary sleep (always item #1 when available).
        val night = healthUi.sleepNights?.latest
        val sleepStages = buildSleepSegments(healthUi, night?.date ?: healthUi.scoreDate)
        val mainSleep = if (healthUi.scoreDate != now.atZone(zone).toLocalDate()) null
            else if (healthUi.sleepNights != null) night?.takeIf { it.date == healthUi.scoreDate }?.minutes
            else if (!needsPerm) healthUi.core.day?.mainSleep?.asleepMinutes else null
        val cardMinutes = night?.minutes ?: mainSleep
        if (cardMinutes != null && cardMinutes > 0) {
            val pct = (cardMinutes * 100.0 / goalMinutes.coerceAtLeast(1)).roundToInt().coerceAtMost(100)
            val goalShort = TodayTimelinePresentationBuilder.formatGoalShort(goalMinutes)
            val sleepDur = TodayTimelinePresentationBuilder.formatSleepSpaced(cardMinutes)
            cards.add(
                TodayPastFeedCardModel(
                    id = "sleep:main",
                    kind = TodayPastFeedCardModel.Kind.Sleep,
                    timestampLabel = night?.let { HealthV5Copy.readingDateLabel(it.date, healthUi.scoreDate) } ?: if (isOffline) "Yesterday · Cached" else (healthUi.wakeTimeLabel ?: "Last night"),
                    sourceLabel = night?.source ?: if (isOffline) "Cached" else "Last night",
                    title = "Sleep · $sleepDur",
                    metricSummary = "$pct% of $goalShort",
                    strainPoints = 0.0,
                    takeaway = night?.report?.headline ?: healthUi.sleepPrimarySelectionNote,
                    segments = sleepStages,
                    detailTarget = TodayRingKind.Sleep,
                ),
            )
        }

        // 2. Completed workouts from HealthV5 canonicalWorkouts + any local Hearth Fit sessions not yet synced.
        val seenIds = mutableSetOf<String>()
        val starts = mutableMapOf<String, Instant>()
        val today = now.atZone(zone).toLocalDate()
        val current = today == healthUi.scoreDate

        // The import feed below owns cardio visibility, local decisions and raw strain.
        val unit = DistanceUnit.resolve(healthSettings = store.log.health)
        val imports = store.health.state.value
        val cardioIds = (imports.workouts + imports.suppressed).filter { it.activity.isCardio }
            .mapTo(mutableSetOf()) { it.id.toString() }
        for (workout in healthUi.core.route.workouts) {
            if (workout.ids.any { it.lowercase(Locale.US) in cardioIds }) continue
            val minute = workout.primary.startMinute
            val start = when {
                minute == Long.MAX_VALUE -> null
                minute in 0..1439 -> today.atStartOfDay(zone).plusMinutes(minute).toInstant()
                else -> Instant.ofEpochSecond(minute * 60)
            }
            if (!current || (start != null && (start.atZone(zone).toLocalDate() != today || start > now))) continue
            if (workout.conflict != null) continue
            val isStrength = healthUi.isStrengthWorkout(workout)
            val meta = healthUi.workoutMetaFor(workout)
            val minutes = workout.minutesSource?.activeMinutes
            val meters = meta?.distanceKm?.times(1000)
            val activity = if (isStrength) WeekActivity.FullBody
                else WeekActivity.fromRecording(workout.title, meters, minutes?.times(60.0))
            val roundedStrain = TodayStrainFormatter.roundTenth(workout.load ?: 0.0)
            val sourceDisplay = WorkoutSourceName.resolve(
                identifier = workout.primary.source.ifBlank { if (isStrength) "Hearth Fit" else "Health Connect" },
            )
            val mergeStatus = when {
                workout.needsReview ->
                    TodayMergeStatus.PendingDuplicate("Possible duplicate")
                workout.recordings.size > 1 ->
                    TodayMergeStatus.Merged("Combined recordings")
                else -> TodayMergeStatus.None
            }
            val metricSummary = meta?.setsSummary
                ?: meta?.distanceKm?.let { String.format(Locale.US, "%.1f km", it) }
                ?: "${workout.effort}/10"
            val id = "canonical:${workout.ids.sorted().joinToString("-")}"
            if (start != null) starts[id] = start
            seenIds.addAll(workout.ids.map { it.lowercase(Locale.US) })
            cards.add(
                TodayPastFeedCardModel(
                    id = id,
                    kind = if (workout.needsReview) TodayPastFeedCardModel.Kind.ActivityBlock
                        else TodayPastFeedCardModel.Kind.forWorkout(activity),
                    walk = if (!workout.needsReview && activity == WeekActivity.Rest) {
                        TodayWalkSummary(minutes, meters, meta?.avgHrBpm?.toDouble(), unit)
                    } else null,
                    timestampLabel = start?.let(time::label) ?: "Today",
                    sourceLabel = sourceDisplay,
                    title = workout.title,
                    metricSummary = listOfNotNull(workout.primary.activeMinutes?.let { "${it}m" }, metricSummary).joinToString(" · "),
                    strainPoints = if (workout.needsReview) 0.0 else roundedStrain,
                    takeaway = meta?.plainSourceReason,
                    mergeStatus = mergeStatus,
                    detailTarget = TodayRingKind.Strain,
                    workoutId = workout.ids.firstOrNull(),
                ),
            )
        }

        // Merge local Hearth Fit completed sessions / imported workouts from today not already in canonicalWorkouts.
        val localSnapshot = TodayTimelineBuilder.build(
            now = now,
            sessions = store.log.history,
            importedWorkouts = store.health.workouts,
            sleepSessions = emptyList(),
            stepsToday = null,
            unit = unit,
            sleepGoalMinutes = goalMinutes,
            zone = zone,
        )
        for (item in localSnapshot.pastItems) {
            if (item.kind == TodayTimelineItem.Kind.sleep) continue
            if ((item.endTime ?: item.time) > now) continue
            if (listOfNotNull(item.sessionId, item.importedWorkoutId).any { it.toString().lowercase(Locale.US) in seenIds }) continue
            starts[item.id] = item.time
            val imported = item.importedWorkoutId?.let { id -> store.health.workouts.firstOrNull { it.id == id } }
            cards.add(
                TodayPastFeedCardModel(
                    id = item.id,
                    kind = item.activity?.let { TodayPastFeedCardModel.Kind.forWorkout(it) }
                        ?: TodayPastFeedCardModel.Kind.ActivityBlock,
                    timestampLabel = time.label(item.time),
                    sourceLabel = item.sourceName,
                    title = item.title,
                    walk = item.walk,
                    metricSummary = item.keyMetric,
                    takeaway = imported?.averageHeartRate?.let { "Average heart rate · ${it.roundToInt()} bpm" },
                    segments = imported?.heartRateZones.orEmpty().filter { it.fraction > 0 }.map {
                        TodayPastFeedSegment(it.zone.shortLabel, it.zone.shortLabel, it.fraction,
                            TodayPastFeedSegment.Tone.entries[TodayPastFeedSegment.Tone.Zone1.ordinal + it.zone.ordinal])
                    },
                    strainPoints = TodayStrainFormatter.roundTenth(item.strainContribution),
                    mergeStatus = if (item.sessionId != null && item.importedWorkoutId != null) {
                        TodayMergeStatus.Merged("Combined recordings")
                    } else {
                        TodayMergeStatus.None
                    },
                    detailTarget = TodayRingKind.Strain,
                    workoutId = (item.importedWorkoutId ?: item.sessionId)?.toString(),
                ),
            )
        }

        // 3. Daily steps card so pastFeedItems sums EXACTLY to the Strain ring value.
        cards.sortBy { if (it.kind == TodayPastFeedCardModel.Kind.Sleep) Instant.MIN else starts[it.id] ?: Instant.MAX }
        val steps = healthUi.core.day?.steps.takeIf { current }
        if (steps != null && steps > 0) {
            val stepsStrain = TodayStrainFormatter.roundTenth(steps / 1000.0)
            val formattedSteps = NumberFormat.getIntegerInstance(Locale.US).format(steps)
            cards.add(
                TodayPastFeedCardModel(
                    id = "steps:today",
                    kind = TodayPastFeedCardModel.Kind.Steps,
                    timestampLabel = time.nowLabel,
                    sourceLabel = if (isOffline) "Local" else "Activity",
                    title = "$formattedSteps steps",
                    metricSummary = "Day total",
                    strainPoints = stepsStrain,
                    takeaway = "Daily steps count toward today’s additive strain.",
                    detailTarget = TodayRingKind.Strain,
                ),
            )
        }

        // 4. Recovery & Sleep ring states + historical fallback (tapping any ring ALWAYS opens latest completed reading).
        val todayReadiness = healthUi.readinessScore
        val recoveryState: TodayRingState = if (todayReadiness != null) {
            TodayRingState.Available(
                value = todayReadiness.toDouble(),
                target = 100.0,
                progress = (todayReadiness / 100.0).coerceIn(0.0, 1.0),
                displayValue = todayReadiness.toString(),
                subtitle = healthUi.readinessBand.badgeText,
            )
        } else {
            TodayRingState.Missing(cause = healthUi.emptyReadinessReason())
        }

        val historicalRecovery = if (todayReadiness == null && !needsPerm) {
            healthUi.latestReadinessReading()?.let { reading ->
                val dateLbl = HealthV5Copy.readinessDateLabel(reading.date, healthUi.scoreDate)
                TodayHistoricalRecovery(
                    score = reading.value,
                    dateLabel = if (isOffline) "$dateLbl · Cached" else "$dateLbl · Latest reading",
                )
            }
        } else {
            null
        }

        val sleepState: TodayRingState = if (mainSleep != null && mainSleep > 0) {
            TodayRingState.Available(
                value = mainSleep.toDouble(),
                target = goalMinutes.toDouble(),
                progress = (mainSleep.toDouble() / goalMinutes.coerceAtLeast(1)).coerceIn(0.0, 1.0),
                displayValue = TodayTimelinePresentationBuilder.formatSleepSpaced(mainSleep),
                subtitle = "Goal ${TodayTimelinePresentationBuilder.formatGoalShort(goalMinutes)}",
            )
        } else {
            TodayRingState.Missing(cause = healthUi.emptySleepReason())
        }

        val historicalSleep = if (mainSleep == null && (!needsPerm || night != null)) {
            healthUi.latestSleepReading()?.let { reading ->
                val dateLbl = HealthV5Copy.readingDateLabel(reading.date, healthUi.scoreDate)
                TodayHistoricalSleep(
                    asleepMinutes = reading.value,
                    dateLabel = if (isOffline) "$dateLbl · Cached" else "$dateLbl · Latest reading",
                    source = night?.source ?: healthUi.sleepSourceLabel() ?: "Overnight sleep",
                )
            }
        } else {
            null
        }

        val effectiveRecoveryInt = todayReadiness ?: historicalRecovery?.score
        val strainTarget = TodayScorecardConfig.strainTarget(
            recovery = effectiveRecoveryInt,
            baselineAverageLoad = healthUi.core.day?.averageLoad ?: healthUi.feedMeta?.strainSevenDayAverage,
        )

        val hrvKey = healthUi.effectiveHrvKey()
        val hrvVal = healthUi.latestHrvReading(hrvKey)?.value
        val hrvMed = healthUi.trendBaselineMedianForHrv(hrvKey)
        val hrvSummary = when {
            needsPerm -> "Permission required"
            hrvVal != null && hrvKey != null -> {
                val medPart = hrvMed?.let {
                    val delta = hrvVal - it.roundToInt()
                    val sign = if (delta >= 0) "+" else ""
                    " · $sign$delta ms vs usual"
                }.orEmpty()
                "$hrvVal ms ${hrvKey.method.name}$medPart"
            }
            else -> healthUi.emptyHrvReason(hrvKey)
        }

        val rhrVal = healthUi.latestRhrReading()?.value
        val rhrMed = healthUi.trendBaselineMedianForRhr()
        val rhrSummary = when {
            needsPerm -> "Permission required"
            rhrVal != null -> {
                val medPart = rhrMed?.let {
                    val delta = rhrVal - it.roundToInt()
                    val sign = if (delta >= 0) "+" else ""
                    " · $sign$delta bpm vs usual"
                }.orEmpty()
                "$rhrVal bpm$medPart"
            }
            else -> healthUi.emptyRhrReason()
        }

        return TodayTimelinePresentationBuilder.assemblePresentation(
            cards = cards,
            hasStepsSignal = (steps ?: 0) > 0,
            historicalStrain = healthUi.trendPoints.filter { it.date < today && it.day?.strain != null }
                .maxByOrNull { it.date }?.let { point ->
                    point.day?.strain?.let { it to HealthV5Copy.readingDateLabel(point.date, today) }
                },
            wakeTime = healthUi.wakeTimeLabel,
            recoveryState = recoveryState,
            sleepState = sleepState,
            strainTarget = strainTarget,
            recoveryUsualLow = healthUi.feedMeta?.usualReadinessLow,
            recoveryUsualHigh = healthUi.feedMeta?.usualReadinessHigh,
            recoveryUsualMedian = healthUi.feedMeta?.usualReadinessMidpoint,
            historicalRecovery = historicalRecovery,
            historicalSleep = historicalSleep,
            baselineNights = healthUi.effectiveBaselineNights,
            needsHealthPermission = needsPerm,
            isOffline = isOffline,
            sleepGoalMinutes = goalMinutes,
            nowTimeLabel = time.nowLabel,
            hrvSummary = hrvSummary,
            rhrSummary = rhrSummary,
            sleepStages = sleepStages,
        )
    }

    fun buildSleepSegments(healthUi: HealthV5UiState, date: LocalDate = healthUi.scoreDate): List<TodayPastFeedSegment> {
        val night = healthUi.sleepNights?.nights?.get(date)
        val totals = night?.report?.totalsMs ?: run {
            if (healthUi.sleepNights != null || date != healthUi.scoreDate) return emptyList()
            val stages = healthUi.feedMeta?.sleepStages ?: return emptyList()
            mapOf("awake" to stages.awakeMinutes, "rem" to stages.remMinutes, "core" to stages.coreMinutes,
                "deep" to stages.deepMinutes).mapValues { it.value * SLEEP_MINUTE }
        }
        val asleep = totals.filterKeys { it != "awake" && it != "unknown" }.values.sum()
        val total = asleep + (totals["awake"] ?: 0L)
        return listOf(
            Triple("awake", "Awake", TodayPastFeedSegment.Tone.SleepAwake),
            Triple("rem", "REM", TodayPastFeedSegment.Tone.SleepRem),
            Triple("core", "Core / Light", TodayPastFeedSegment.Tone.SleepCore),
            Triple("deep", "Deep", TodayPastFeedSegment.Tone.SleepDeep),
            Triple("unspecified", "Asleep (unspecified)", TodayPastFeedSegment.Tone.SleepCore),
        ).mapNotNull { (key, name, tone) ->
            val ms = totals[key]?.takeIf { it > 0 } ?: return@mapNotNull null
            val value = if (key == "awake") sleepDuration(ms) else "${(ms * 100.0 / asleep).roundToInt()}%"
            TodayPastFeedSegment(id = key, label = "$name $value", fraction = ms.toDouble() / total, tone = tone)
        }
    }
}

// MARK: - Circular Ring Primitive (Color-Blind Safe + Dashed Missing Track)

internal class ScorecardRingGeometry(val diameter: Float) {
    val scale = diameter / 46f
    val radius = 19f * scale
    val inset = 4f * scale
    val stroke = 4.6f * scale
}

@Composable
internal fun TodayCircularRingDial(
    model: TodayRingDisplayModel,
    diameter: Dp = 44.dp,
    strokeWidth: Dp = 4.5.dp,
    compactText: Boolean = false,
) {
    val colors = rememberHealthColors()
    val trackColor = Brand.separator
    val activeColor = model.tone.ringColor(colors)

    Box(
        modifier = Modifier
            .size(diameter)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(diameter)) {
            val strokePx = strokeWidth.toPx()
            val inset = ScorecardRingGeometry(size.width).inset
            val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
            val topLeft = Offset(inset, inset)

            if (model.isDashed) {
                drawArc(
                    color = trackColor,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Butt,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(size.width * 3.5f / 46f, size.width * 4f / 46f), 0f),
                    ),
                )
            } else {
                drawArc(
                    color = trackColor.copy(alpha = 0.65f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
                val sweep = (model.progress.coerceIn(0.0, 1.0) * 360.0).toFloat()
                drawArc(
                    color = activeColor,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }

        Text(
            text = model.centerValue,
            color = Brand.text,
            fontSize = if (compactText || model.centerValue.length >= 4) 10.sp else 13.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            softWrap = false,
            style = HealthType.captionTabular.copy(fontFeatureSettings = TabularFontFeatureSettings),
        )
    }
}

// MARK: - Asymmetric Split Hero + 170ms Sticky Compact Bar

@Composable
internal fun TodayScorecardHero(
    verdictHeadline: String,
    showRest: Boolean,
    verdictTone: TodayRingVisualTone,
    reasonText: String?,
    baselineNights: Int?,
    showBaselineDots: Boolean,
    showBaselineReadyBar: Boolean,
    primaryActionLabel: String?,
    whyButtonLabel: String?,
    presentation: TodayTimelinePresentation,
    layoutMode: TodayHeroLayoutMode,
    isCollapsed: Boolean,
    onPrimaryAction: () -> Unit,
    onWhyAction: () -> Unit,
    onSelectRing: (TodayRingKind) -> Unit,
    onJumpToNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    val reducedMotion = isReduceMotionEnabled()
    val shape = RoundedCornerShape(if (isCollapsed) 16.dp else 20.dp)
    val borderColor = if (isCollapsed) colors.info.border else Brand.separator

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brand.surface)
            .border(1.dp, borderColor, shape),
    ) {
        AnimatedContent(
            targetState = isCollapsed,
            transitionSpec = {
                val dur = HealthMotion.durationMillis(reducedMotion, TodayHeaderCollapseState.TRANSITION_DURATION_MS)
                fadeIn(HealthMotion.transition(reducedMotion, dur)) togetherWith
                    fadeOut(HealthMotion.transition(reducedMotion, dur))
            },
            label = "todayHeroCollapse",
        ) { collapsed ->
            if (collapsed) {
                CompactStickyHeroBar(
                    verdictHeadline = verdictHeadline,
                    showRest = showRest,
                    presentation = presentation,
                    onSelectRing = onSelectRing,
                    onJumpToNow = onJumpToNow,
                )
            } else {
                ExpandedHeroCard(
                    verdictHeadline = verdictHeadline,
                    showRest = showRest,
                    verdictTone = verdictTone,
                    reasonText = reasonText,
                    baselineNights = baselineNights,
                    showBaselineDots = showBaselineDots,
                    showBaselineReadyBar = showBaselineReadyBar,
                    primaryActionLabel = primaryActionLabel,
                    whyButtonLabel = whyButtonLabel,
                    presentation = presentation,
                    layoutMode = layoutMode,
                    onPrimaryAction = onPrimaryAction,
                    onWhyAction = onWhyAction,
                    onSelectRing = onSelectRing,
                )
            }
        }
    }
}

@Composable
private fun ExpandedHeroCard(
    verdictHeadline: String,
    showRest: Boolean,
    verdictTone: TodayRingVisualTone,
    reasonText: String?,
    baselineNights: Int?,
    showBaselineDots: Boolean,
    showBaselineReadyBar: Boolean,
    primaryActionLabel: String?,
    whyButtonLabel: String?,
    presentation: TodayTimelinePresentation,
    layoutMode: TodayHeroLayoutMode,
    onPrimaryAction: () -> Unit,
    onWhyAction: () -> Unit,
    onSelectRing: (TodayRingKind) -> Unit,
) {
    if (layoutMode == TodayHeroLayoutMode.StackedRingsAboveVerdict) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("today.hero.expanded")
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StackedRingButton(presentation.recoveryRing, onSelectRing, Modifier.weight(1f))
                StackedRingButton(presentation.strainRing, onSelectRing, Modifier.weight(1f))
                StackedRingButton(presentation.sleepRing, onSelectRing, Modifier.weight(1f))
            }
            HorizontalDivider(color = Brand.separator)
            HeroVerdictColumn(
                verdictHeadline = verdictHeadline,
                showRest = showRest,
                verdictTone = verdictTone,
                reasonText = reasonText,
                baselineNights = baselineNights,
                showBaselineDots = showBaselineDots,
                showBaselineReadyBar = showBaselineReadyBar,
                primaryActionLabel = primaryActionLabel,
                whyButtonLabel = whyButtonLabel,
                onPrimaryAction = onPrimaryAction,
                onWhyAction = onWhyAction,
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("today.hero.expanded")
                .padding(start = 15.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeroVerdictColumn(
                verdictHeadline = verdictHeadline,
                showRest = showRest,
                verdictTone = verdictTone,
                reasonText = reasonText,
                baselineNights = baselineNights,
                showBaselineDots = showBaselineDots,
                showBaselineReadyBar = showBaselineReadyBar,
                primaryActionLabel = primaryActionLabel,
                whyButtonLabel = whyButtonLabel,
                onPrimaryAction = onPrimaryAction,
                onWhyAction = onWhyAction,
                modifier = Modifier.weight(1f),
            )
            Column(
                modifier = Modifier.width(136.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SideRingRowButton(presentation.recoveryRing, onSelectRing)
                SideRingRowButton(presentation.strainRing, onSelectRing)
                SideRingRowButton(presentation.sleepRing, onSelectRing)
            }
        }
    }
}

@Composable
private fun HeroVerdictColumn(
    verdictHeadline: String,
    showRest: Boolean,
    verdictTone: TodayRingVisualTone,
    reasonText: String?,
    baselineNights: Int?,
    showBaselineDots: Boolean,
    showBaselineReadyBar: Boolean,
    primaryActionLabel: String?,
    whyButtonLabel: String?,
    onPrimaryAction: () -> Unit,
    onWhyAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    val eyebrowColor = when (verdictTone) {
        TodayRingVisualTone.High -> colors.high.foreground
        TodayRingVisualTone.Low -> colors.low.foreground
        TodayRingVisualTone.Unavailable -> Brand.secondary
        else -> Brand.accent
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "✦ TRAINING ESTIMATE",
            color = eyebrowColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.6.sp,
        )

        Text(
            text = verdictHeadline,
            style = HealthType.pageTitle.copy(fontWeight = FontWeight.ExtraBold),
            color = Brand.text,
            modifier = Modifier
                .testTag("today.wake.headline")
                .semantics { heading() },
        )

        if (showRest) RestChip()
        if (!reasonText.isNullOrBlank()) {
            Text(
                text = reasonText,
                style = HealthType.sub,
                color = Brand.secondary,
                modifier = Modifier.testTag("today.wake.reason"),
            )
        }

        if (showBaselineReadyBar) {
            FirstWeekProgressBar(
                recordedNights = 7,
                accessibilityLabel = "7 of 7 nights recorded. Baseline ready.",
                readyBannerText = HealthV5Copy.FIRST_WEEK_BASELINE_READY,
            )
        } else if (showBaselineDots && baselineNights != null) {
            val filled = baselineNights.coerceIn(0, 7)
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.testTag("today.wake.baselineDots"),
            ) {
                repeat(7) { idx ->
                    val isFilled = idx < filled
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (isFilled) colors.nightFilled else colors.nightEmpty)
                            .border(
                                1.dp,
                                if (isFilled) colors.nightFilled else colors.nightEmptyBorder,
                                RoundedCornerShape(3.dp),
                            ),
                    )
                }
                Spacer(Modifier.width(2.dp))
                Text(
                    text = "Day ${filled.coerceAtLeast(1)} of 7",
                    style = HealthType.caption,
                    color = Brand.secondary,
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!primaryActionLabel.isNullOrBlank()) {
                Text(
                    text = "$primaryActionLabel ›",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .testTag("today.hero.primaryLink")
                        .clickable(role = Role.Button, onClick = onPrimaryAction)
                        .padding(vertical = 6.dp),
                )
            }
            if (!whyButtonLabel.isNullOrBlank()) {
                Text(
                    text = whyButtonLabel,
                    style = HealthType.sub.copy(
                        fontWeight = FontWeight.SemiBold,
                        textDecoration = TextDecoration.Underline,
                    ),
                    color = Brand.accent,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .testTag("today.whyReadiness")
                        .clickable(role = Role.Button, onClick = onWhyAction)
                        .padding(vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SideRingRowButton(
    ring: TodayRingDisplayModel,
    onSelectRing: (TodayRingKind) -> Unit,
) {
    val colors = rememberHealthColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .testTag("today.ring.${ring.kind.name.lowercase(Locale.US)}")
            .semantics {
                contentDescription = "${ring.accessibilityLabel} ${ring.accessibilityHint}"
                role = Role.Button
            }
            .clickable(role = Role.Button) { onSelectRing(ring.kind) }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TodayCircularRingDial(model = ring, diameter = 44.dp, strokeWidth = 4.5.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = ring.title,
                style = HealthType.caption.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = ring.subtitle,
                style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                color = ring.tone.subtitleColor(colors),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StackedRingButton(
    ring: TodayRingDisplayModel,
    onSelectRing: (TodayRingKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .testTag("today.ring.${ring.kind.name.lowercase(Locale.US)}")
            .semantics {
                contentDescription = "${ring.accessibilityLabel} ${ring.accessibilityHint}"
                role = Role.Button
            }
            .clickable(role = Role.Button) { onSelectRing(ring.kind) }
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        TodayCircularRingDial(model = ring, diameter = 44.dp, strokeWidth = 4.5.dp)
        Text(
            text = ring.title,
            style = HealthType.caption.copy(fontWeight = FontWeight.Bold),
            color = Brand.text,
            maxLines = 1,
        )
        Text(
            text = ring.subtitle,
            style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
            color = ring.tone.subtitleColor(colors),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RestChip() {
    val tint = WeekActivity.Rest.tint
    Text("☾ Rest", color = tint, style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.testTag("today.restChip")
            .background(tint.copy(alpha = 0.10f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun CompactStickyHeroBar(
    verdictHeadline: String,
    showRest: Boolean,
    presentation: TodayTimelinePresentation,
    onSelectRing: (TodayRingKind) -> Unit,
    onJumpToNow: () -> Unit,
) {
    val colors = rememberHealthColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 54.dp)
            .testTag("today.hero.compact")
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CompactMiniRingButton(presentation.recoveryRing, onSelectRing)
            CompactMiniRingButton(presentation.strainRing, onSelectRing)
            CompactMiniRingButton(presentation.sleepRing, onSelectRing)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = verdictHeadline,
                style = HealthType.sub.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showRest) RestChip()
            Text(
                text = "${presentation.recoveryRing.subtitle} · Strain ${presentation.strainRing.centerValue}",
                style = HealthType.captionTabular,
                color = Brand.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(CircleShape)
                .background(colors.info.surface)
                .border(1.dp, colors.info.border, CircleShape)
                .testTag("today.hero.compactNow")
                .clickable(role = Role.Button, onClick = onJumpToNow)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Now",
                style = HealthType.caption.copy(fontWeight = FontWeight.Bold),
                color = Brand.accent,
            )
        }
    }
}

@Composable
private fun CompactMiniRingButton(
    ring: TodayRingDisplayModel,
    onSelectRing: (TodayRingKind) -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .testTag("today.compactRing.${ring.kind.name.lowercase(Locale.US)}")
            .semantics {
                contentDescription = "${ring.accessibilityLabel} ${ring.accessibilityHint}"
                role = Role.Button
            }
            .clickable(role = Role.Button) { onSelectRing(ring.kind) },
        contentAlignment = Alignment.Center,
    ) {
        TodayCircularRingDial(model = ring, diameter = 36.dp, strokeWidth = 4.dp, compactText = true)
    }
}

// MARK: - Ring Latest Completed Reading Detail Sheet / In-Pane View

@Composable
internal fun TodayRingDetailContent(
    detail: TodayLatestReadingDetail,
    onOpenFullHealth: (() -> Unit)? = null,
    onOpenSleepGoal: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("today.ringDetail.${detail.kind.name.lowercase(Locale.US)}"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = detail.title,
                    style = HealthType.metricLg.copy(fontWeight = FontWeight.ExtraBold),
                    color = Brand.text,
                    modifier = Modifier.testTag("today.ringDetail.title"),
                )
                Text(
                    text = detail.readingTimestampLabel,
                    style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.secondary,
                    modifier = Modifier.testTag("today.ringDetail.timestamp"),
                )
            }
            if (onClose != null) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Brand.raised)
                        .border(1.dp, Brand.separator, CircleShape)
                        .testTag("today.ringDetail.close")
                        .clickable(role = Role.Button, onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close detail",
                        tint = Brand.text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Text(
            text = detail.summary,
            style = HealthType.body,
            color = Brand.secondary,
        )

        val recoveryScoreValue = detail.recoveryScore
        if (detail.kind == TodayRingKind.Recovery && recoveryScoreValue != null) {
            val band = when {
                recoveryScoreValue >= 75 -> ReadinessBand.High
                recoveryScoreValue >= 55 -> ReadinessBand.Steady
                else -> ReadinessBand.Lower
            }
            LabeledReadinessGauge(
                score = recoveryScoreValue,
                band = band,
                usualLow = detail.recoveryUsualLow,
                usualHigh = detail.recoveryUsualHigh,
                usualMidpoint = detail.recoveryUsualMedian,
                accessibilityLabel = HealthV5Copy.readinessGaugeA11yLabel(
                    score = recoveryScoreValue,
                    band = band,
                    usualLow = detail.recoveryUsualLow,
                    usualHigh = detail.recoveryUsualHigh,
                    recordedNights = 7,
                ),
                modifier = Modifier.testTag("today.ringDetail.recoveryGauge"),
            )
        }

        if (detail.sleepStageSegments.isNotEmpty()) {
            TodaySegmentBar(segments = detail.sleepStageSegments, height = 12.dp)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in detail.rows) {
                val rowBadge = row.badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brand.raised)
                        .border(1.dp, Brand.separator, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (rowBadge != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(colors.info.surface)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = rowBadge,
                                    style = HealthType.monoLabel.copy(fontSize = 11.sp),
                                    color = Brand.accent,
                                )
                            }
                        }
                        Text(
                            text = row.label,
                            style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = row.value,
                        style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                        color = if (detail.kind == TodayRingKind.Strain) Brand.accent else Brand.secondary,
                    )
                }
            }

            val totalFormatted = detail.strainTotalFormatted
            if (detail.kind == TodayRingKind.Strain && totalFormatted != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.info.surface)
                        .border(1.dp, colors.info.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Total daily strain",
                        style = HealthType.sub.copy(fontWeight = FontWeight.Bold),
                        color = Brand.text,
                    )
                    Text(
                        text = totalFormatted,
                        style = HealthType.subTabular.copy(fontWeight = FontWeight.Bold),
                        color = Brand.accent,
                        modifier = Modifier.testTag("today.ringDetail.strainTotal"),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (detail.kind == TodayRingKind.Sleep && onOpenSleepGoal != null) {
                Text(
                    text = "Adjust sleep goal",
                    style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clickable(role = Role.Button, onClick = onOpenSleepGoal)
                        .padding(vertical = 8.dp),
                )
            } else {
                Spacer(Modifier.width(1.dp))
            }

            if (onOpenFullHealth != null) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .testTag("today.ringDetail.openHealth")
                        .clickable(role = Role.Button, onClick = onOpenFullHealth)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Open in Health",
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

        if (detail.footerNote.isNotBlank()) {
            Text(
                text = detail.footerNote,
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
internal fun TodaySegmentBar(
    segments: List<TodayPastFeedSegment>,
    height: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val colors = rememberHealthColors()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (seg in segments) {
            val weight = seg.fraction.toFloat().coerceAtLeast(0.02f)
            Box(
                modifier = Modifier
                    .weight(weight)
                    .height(height)
                    .clip(RoundedCornerShape(3.dp))
                    .background(seg.tone.color(colors)),
            )
        }
    }
}
